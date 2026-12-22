package com.pbl4.network_server.socket;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pbl4.network_server.dto.MetricsMessageDto;
import com.pbl4.network_server.entity.Admin;
import com.pbl4.network_server.repository.AdminRepository;
import com.pbl4.network_server.repository.AgentRepository;
import com.pbl4.network_server.service.AgentNotifier;
import org.springframework.context.event.EventListener;
import com.pbl4.network_server.service.AgentService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

// Tạo một luồng chạy ngầm khi Spring Boot khởi động để mở ServerSocket, 
// lắng nghe kết nối TCP từ Agent và đưa dữ liệu vào hàng đợi để xử lý

@Component
public class TcpServerListener {

    private static final int PORT = 9999;
    private static final int BACKLOG = 500; //hàng đợi chờ kết nối TCP 
    // agentId do Agent tự sinh (UUID); chỉ nhận ký tự an toàn vì nó nằm trong URL, kênh WebSocket và khóa CSDL
    private static final java.util.regex.Pattern AGENT_ID_PATTERN = java.util.regex.Pattern.compile("^[A-Za-z0-9._:-]{1,50}$");
    private static final int MAX_BAD_LINES = 20;
    
    private final ExecutorService threadPool = Executors.newCachedThreadPool();
    
    // Tái sử dụng ObjectMapper (Thread-safe) tránh new liên tục trong while
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Autowired
    private DataQueueManager queueManager;

    @Autowired
    private AgentService agentService; 

    @Autowired
    private AdminRepository adminRepository;

    @Autowired
    private AgentRepository agentRepository;

    // Kết nối đang mở của từng Agent (để đóng khi Agent bị xóa)
    private final Map<String, Socket> activeSockets = new ConcurrentHashMap<>();

    private ServerSocket serverSocket;
    private volatile boolean isRunning = true;

    @PostConstruct
    public void startServer() {
        new Thread(() -> {
            try {
                // Khởi tạo ServerSocket kèm tham số Backlog
                serverSocket = new ServerSocket(PORT, BACKLOG);
                System.out.println("TCP Server đang lắng nghe trên cổng " + PORT + " (Backlog: " + BACKLOG + ")...");

                while (isRunning) {
                    Socket clientSocket = serverSocket.accept();
                    
                    // Tối ưu Socket Buffer cho từng Client
                    clientSocket.setTcpNoDelay(true); // Gửi gói tin ngay không chờ Nagle Algorithm
                    clientSocket.setSoTimeout(15000); // 15s Không có dữ liệu sẽ Timeout

                    // Giao cho Thread Pool xử lý
                    threadPool.submit(() -> handleClient(clientSocket));
                }
            } catch (Exception e) {
                if (isRunning) {
                    System.err.println("Lỗi ServerSocket: " + e.getMessage());
                }
            }
        }).start();
    }

    private void handleClient(Socket socket) {
        String currentAgentId = null;   // chỉ có giá trị sau khi REGISTER hợp lệ
        String clientIp = socket.getInetAddress().getHostAddress();

        try (BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
             PrintWriter writer = new PrintWriter(socket.getOutputStream(), true, StandardCharsets.UTF_8)) {
            String line;
            int badLines = 0;
            while ((line = reader.readLine()) != null) {
                if (line.trim().isEmpty()) continue;

                // Parse JSON thành DTO; một dòng hỏng thì bỏ qua, không cắt cả kết nối
                MetricsMessageDto message;
                try {
                    message = objectMapper.readValue(line, MetricsMessageDto.class);
                } catch (Exception parseError) {
                    if (++badLines > MAX_BAD_LINES) {
                        System.err.println("[TCP] " + clientIp + " gửi quá nhiều dữ liệu không hợp lệ, đóng kết nối.");
                        return;
                    }
                    continue;
                }
                if (message == null || message.getAgentId() == null) continue;
                if (MetricsMessageDto.TYPE_DISCONNECT.equals(message.getType())) continue; // loại nội bộ, Agent không được gửi

                if (currentAgentId == null) {
                    // Gói đầu tiên của mỗi kết nối bắt buộc là REGISTER kèm agentToken hợp lệ
                    String reason = null;
                    if (!"REGISTER".equalsIgnoreCase(message.getType())) {
                        reason = "Gói tin đầu tiên phải là REGISTER";
                    } else if (!AGENT_ID_PATTERN.matcher(message.getAgentId()).matches()) {
                        reason = "agentId không hợp lệ (tối đa 50 ký tự: chữ, số và . _ : -)";
                    } else if (message.getAgentToken() == null || message.getAgentToken().isBlank()) {
                        reason = "Thiếu agentToken";
                    } else {
                        Optional<Admin> owner = adminRepository.findByAgentToken(message.getAgentToken().trim());
                        if (owner.isEmpty()) {
                            reason = "agentToken không hợp lệ";
                        } else {
                            // Agent đã thuộc tài khoản khác thì không cho chuyển ngầm (tránh lộ lịch sử cho người khác).
                            // Muốn chuyển: chủ cũ xóa Agent trên giao diện, rồi chạy lại Agent với token mới.
                            Optional<Long> currentOwnerId = agentRepository.findAdminIdByAgentId(message.getAgentId());
                            if (currentOwnerId.isPresent() && !currentOwnerId.get().equals(owner.get().getId())) {
                                reason = "Agent này đang thuộc tài khoản khác. Chủ cũ cần xóa Agent trước khi đăng ký bằng token mới";
                            }
                        }
                    }
                    if (reason != null) {
                        System.err.println("[TCP] Từ chối Agent " + message.getAgentId() + " (" + clientIp + "): " + reason);
                        writer.println(objectMapper.writeValueAsString(java.util.Map.of("type", "ERROR", "message", reason)));
                        return; // đóng kết nối
                    }
                    currentAgentId = message.getAgentId();
                    Socket previous = activeSockets.put(currentAgentId, socket);
                    if (previous != null && previous != socket) {
                        try { previous.close(); } catch (Exception ignored) {} // kết nối cũ của cùng Agent
                    }
                } else if (!currentAgentId.equals(message.getAgentId())) {
                    // Một kết nối chỉ được gửi dữ liệu của đúng Agent đã đăng ký
                    continue;
                }

                // Gán IP kết nối nếu trong DTO bị thiếu
                if (message.getIpAddress() == null || message.getIpAddress().isEmpty()) {
                    message.setIpAddress(clientIp);
                }

                // Đẩy vào Queue xử lý bất đồng bộ (Producer)
                queueManager.putData(message);
            }
        } catch (Exception e) {
            // Xử lý khi Agent ngắt kết nối hoặc mất mạng (Socket Timeout / Connection Reset)
            System.out.println("Agent " + (currentAgentId != null ? currentAgentId : clientIp) + " đã ngắt kết nối.");
        } finally {
            // Cập nhật trạng thái OFFLINE vào CSDL và bắn WebSocket nếu Agent thoát
            // (chỉ khi đây vẫn là kết nối hiện hành của Agent, tránh đánh OFFLINE nhầm lúc Agent vừa kết nối lại)
            // Đi qua hàng đợi (cùng phân vùng với dữ liệu của Agent) để được xử lý SAU các gói còn trong hàng đợi,
            // nếu không thì gói METRICS cuối cùng có thể bật Agent về ONLINE sau khi đã đánh OFFLINE.
            if (currentAgentId != null && activeSockets.remove(currentAgentId, socket)) {
                MetricsMessageDto offline = new MetricsMessageDto();
                offline.setType(MetricsMessageDto.TYPE_DISCONNECT);
                offline.setAgentId(currentAgentId);
                if (!queueManager.putData(offline)) {
                    agentService.markAgentOffline(currentAgentId);
                }
            }
            try {
                if (!socket.isClosed()) socket.close();
            } catch (Exception ignored) {}
        }
    }

    /** Agent bị xóa: đóng kết nối đang mở để Agent kết nối lại (và đăng ký lại nếu còn chạy). */
    @EventListener
    public void onAgentDeleted(AgentNotifier.AgentDeletedEvent event) {
        Socket s = activeSockets.remove(event.agentId());
        if (s != null) {
            try { s.close(); } catch (Exception ignored) {}
        }
    }

    @PreDestroy
    public void stopServer() {
        isRunning = false;
        try {
            if (serverSocket != null && !serverSocket.isClosed()) {
                serverSocket.close();
            }
            threadPool.shutdown();
        } catch (Exception e) {
            e.printStackTrace();
        }
    }
}