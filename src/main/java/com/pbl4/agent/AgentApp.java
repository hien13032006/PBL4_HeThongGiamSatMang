package com.pbl4.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.pbl4.agent.capture.PacketCaptureService;
import com.pbl4.agent.config.AgentConfig;
import com.pbl4.agent.metrics.NetworkMetricsService;
import com.pbl4.agent.model.AgentRegistration;
import com.pbl4.agent.socket.TcpSocketClient;
import com.pbl4.agent.util.AgentIdentity;
import com.pbl4.agent.util.HostInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.function.Supplier;

public class AgentApp {
    private static final Logger log = LoggerFactory.getLogger(AgentApp.class);

    public static void main(String[] args) {
        AgentConfig config = new AgentConfig();
        AgentIdentity identity;
        try {
            identity = AgentIdentity.loadOrCreate();
        } catch (Exception e) {
            log.error("Unable to load or persist the agent identity", e);
            System.exit(1);
            return;
        }

        String token = config.getAgentToken();
        if (token.isEmpty()) {
            // Không có token thì Server luôn từ chối: dừng ngay thay vì kết nối lại mãi
            log.error("agent.token chưa được cấu hình nên Server sẽ từ chối Agent. Đặt -Dagent.token=... "
                    + "hoặc biến môi trường PBL4_AGENT_TOKEN (lấy token ở mục Agent Token trên giao diện web).");
            System.exit(2);
            return;
        }

        log.info("Agent identity loaded: {}", identity.agentId());
        log.info("Agent config loaded. Server host={}, port={}, ping target={}",
                config.getServerHost(), config.getServerPort(), config.getPingTarget());

        ObjectMapper objectMapper = new ObjectMapper();
        objectMapper.registerModule(new JavaTimeModule());
        objectMapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

        // Thông tin đăng ký được lấy lại mỗi lần kết nối tới Server, vì IP / card mạng có thể đã đổi
        // (DHCP cấp IP mới, chuyển Wi-Fi sang cáp...). Tốc độ card được HostInfo nhớ tạm nên không chậm.
        Supplier<AgentRegistration> registrationSupplier = () -> {
            HostInfo.NetworkDetails nic = HostInfo.getPrimaryNetworkDetails(config.getServerHost(), config.getServerPort());
            AgentRegistration registration = new AgentRegistration(
                    identity.agentId(),
                    token,
                    HostInfo.getHostname(),
                    nic.ipAddress(),
                    nic.macAddress(),
                    HostInfo.getOsName(),
                    nic.nicName(),
                    nic.maxSpeedMbps(),
                    Instant.now().toEpochMilli());
            logRegistration(objectMapper, registration, token);
            return registration;
        };

        // Card chính lúc khởi động: dùng để chọn card bắt gói
        HostInfo.NetworkDetails primary = HostInfo.getPrimaryNetworkDetails(config.getServerHost(), config.getServerPort());

        PacketCaptureService packetCaptureService = new PacketCaptureService();
        NetworkMetricsService metricsService = new NetworkMetricsService(packetCaptureService);

        try (TcpSocketClient client = new TcpSocketClient(
                config.getServerHost(),
                config.getServerPort(),
                identity.agentId(),
                registrationSupplier,
                config.getReconnectDelayMs(),
                config.getCollectIntervalMs(),
                metricsService)) {
            packetCaptureService.start(primary.ipAddress());
            client.start();
            client.startConnectivityProbes(config.getPingTarget(), config.getProbeIntervalMs(),
                    config.getProbeTimeoutMs());
            new CountDownLatch(1).await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.error("Agent runtime interrupted", e);
        } finally {
            packetCaptureService.stop();
        }
    }

    // Ghi gói đăng ký ra log nhưng che token
    private static void logRegistration(ObjectMapper objectMapper, AgentRegistration registration, String token) {
        try {
            String json = objectMapper.writeValueAsString(registration);
            String masked = token.substring(0, Math.min(4, token.length())) + "****";
            json = json.replace("\"agentToken\":" + objectMapper.writeValueAsString(token),
                    "\"agentToken\":\"" + masked + "\"");
            log.info("Agent registration payload: {}", json);
        } catch (Exception e) {
            log.warn("Failed to serialize agent registration payload", e);
        }
    }
}
