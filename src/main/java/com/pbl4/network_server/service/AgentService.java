package com.pbl4.network_server.service;

import com.pbl4.network_server.entity.Agent;
import com.pbl4.network_server.entity.MetricsHistory;
import com.pbl4.network_server.repository.AgentRepository;
import com.pbl4.network_server.repository.AlertLogRepository;
import com.pbl4.network_server.repository.MetricsHistoryRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service
public class AgentService {

    @Autowired
    private AgentRepository agentRepository;

    @Autowired
    private MetricsHistoryRepository metricsHistoryRepository;

    @Autowired
    private AlertLogRepository alertLogRepository;

    @Autowired
    private AgentNotifier notifier;

    @Autowired
    private ApplicationEventPublisher eventPublisher;

    /**
     * Phần trăm sử dụng băng thông của liên kết full-duplex: mỗi chiều có thể đạt tốc độ tối đa
     * nên lấy chiều lớn hơn (không cộng RX + TX). Trả về null nếu chưa biết tốc độ card mạng.
     */
    public static Double usagePercent(Double rxMBps, Double txMBps, Double maxSpeedMBps) {
        if (maxSpeedMBps == null || maxSpeedMBps <= 0) return null;
        double busiest = Math.max(rxMBps != null ? rxMBps : 0.0, txMBps != null ? txMBps : 0.0);
        double percent = Math.min(100.0, busiest / maxSpeedMBps * 100.0);
        return Math.round(percent * 100.0) / 100.0;
    }

    // 1. Phương thức đánh dấu Agent OFFLINE khi ngắt kết nối TCP
    @Transactional
    public void markAgentOffline(String agentId) {
        Optional<Agent> optionalAgent = agentRepository.findById(agentId);
        if (optionalAgent.isPresent()) {
            Agent agent = optionalAgent.get();
            if ("ONLINE".equals(agent.getStatus())) {
                agent.setStatus("OFFLINE");
                agent.setQualityStatus("NORMAL"); // máy đã tắt thì không còn "đang vượt ngưỡng"
                agentRepository.save(agent);
                System.out.println("[OFFLINE] Agent " + agentId + " ngắt kết nối TCP.");
                // Bỏ số liệu tạm dùng để xét ngưỡng: lúc kết nối lại phải đo lại từ đầu
                eventPublisher.publishEvent(new AgentNotifier.AgentOfflineEvent(agentId));

                // Chỉ báo cho chủ sở hữu (và SUPER_ADMIN) để giao diện tự cập nhật
                notifier.agentChanged(agent);
            }
        }
    }

    // 2. Lấy danh sách tất cả Agent cho Controller
    public List<Agent> getAllAgents() {
        return agentRepository.findAll();
    }

    // 3. Lấy 20 bản ghi metrics gần nhất cho Controller
    public List<MetricsHistory> getLatestMetrics(String agentId) {
        return metricsHistoryRepository.findTop20ByAgentAgentIdOrderByTimestampDesc(agentId);
    }

    // 4. Lấy thông tin tổng quan summary (Dung lượng tích lũy & % Tải) cho Controller
    public Map<String, Object> getAgentSummary(String agentId) {
        Agent agent = agentRepository.findById(agentId).orElse(null);
        if (agent == null) {
            return null;
        }

        MetricsHistory latestMetrics = metricsHistoryRepository
                .findTopByAgentAgentIdOrderByTimestampDesc(agentId)
                .orElse(null);

        // Tổng dung lượng lấy từ bộ đếm byte chính xác do Agent gửi (từ lúc Agent khởi động),
        // không cộng dồn cả bảng lịch sử như trước.
        double totalRxGB = bytesToGB(agent.getTotalRxBytes());
        double totalTxGB = bytesToGB(agent.getTotalTxBytes());

        Double maxSpeedMb = (agent.getMaxSpeed() != null && agent.getMaxSpeed() > 0) ? agent.getMaxSpeed() : null;
        Double currentUsagePercent = latestMetrics != null
                ? usagePercent(latestMetrics.getRxRate(), latestMetrics.getTxRate(), maxSpeedMb)
                : (maxSpeedMb != null ? 0.0 : null);

        Map<String, Object> response = new HashMap<>();
        response.put("agent", agent);
        response.put("latestMetrics", latestMetrics);
        response.put("totalRxGB", totalRxGB);
        response.put("totalTxGB", totalTxGB);
        response.put("maxSpeedMBps", maxSpeedMb);           // null = chưa biết tốc độ card mạng
        response.put("networkUsagePercent", currentUsagePercent);

        return response;
    }

    private static double bytesToGB(Long bytes) {
        if (bytes == null || bytes <= 0) return 0.0;
        return Math.round(bytes / (1024.0 * 1024.0 * 1024.0) * 100.0) / 100.0;
    }

    // 5. Tra cứu lịch sử Metrics theo khoảng thời gian cho Controller
    public Map<String, Object> getMetricsHistory(String agentId, LocalDateTime start, LocalDateTime end) {
        Agent agent = agentRepository.findById(agentId).orElse(null);
        if (agent == null) {
            return null;
        }

        if (end.isBefore(start)) {
            LocalDateTime t = start; start = end; end = t;
        }

        Double maxSpeedMb = (agent.getMaxSpeed() != null && agent.getMaxSpeed() > 0) ? agent.getMaxSpeed() : null;
        Map<String, Object> response = new HashMap<>();
        response.put("agentId", agentId);
        response.put("hostname", agent.getHostname());
        response.put("maxSpeedMBps", maxSpeedMb);

        long count = metricsHistoryRepository.countByAgentAgentIdAndTimestampBetween(agentId, start, end);
        response.put("totalRecords", count);

        if (count <= MAX_HISTORY_POINTS) {
            response.put("aggregated", false);
            response.put("data", metricsHistoryRepository
                    .findByAgentAgentIdAndTimestampBetweenOrderByTimestampAsc(agentId, start, end));
            return response;
        }

        // Quá nhiều bản ghi (khoảng thời gian dài): gom thành tối đa ~MAX_HISTORY_POINTS điểm, mỗi điểm là trung bình
        long rangeSeconds = Math.max(1, java.time.Duration.between(start, end).getSeconds());
        long bucket = Math.max(2, (rangeSeconds + MAX_HISTORY_POINTS - 1) / MAX_HISTORY_POINTS);
        List<Map<String, Object>> points = new java.util.ArrayList<>();
        for (Object[] row : metricsHistoryRepository.aggregateByBucket(agentId, start, end, bucket)) {
            Map<String, Object> p = new HashMap<>();
            long index = ((Number) row[0]).longValue();
            p.put("timestamp", start.plusSeconds(index * bucket));
            p.put("rxRate", num(row[1]));
            p.put("txRate", num(row[2]));
            p.put("rxPacketRate", row[3] != null ? Math.round(((Number) row[3]).doubleValue()) : null);
            p.put("txPacketRate", row[4] != null ? Math.round(((Number) row[4]).doubleValue()) : null);
            p.put("latency", num(row[5]));
            p.put("packetLoss", num(row[6]));
            points.add(p);
        }
        response.put("aggregated", true);
        response.put("bucketSeconds", bucket);
        response.put("data", points);
        return response;
    }

    /** Số điểm tối đa trả về cho một lần tra cứu lịch sử; nhiều hơn thì gom theo khoảng thời gian. */
    static final int MAX_HISTORY_POINTS = 3000;

    private static Double num(Object v) {
        return v == null ? null : ((Number) v).doubleValue();
    }

    // 6. Xóa Agent và tất cả dữ liệu liên quan cho Controller
    @Transactional
    public boolean deleteAgent(String agentId) {
        Optional<Agent> optionalAgent = agentRepository.findById(agentId);
        if (optionalAgent.isEmpty()) {
            return false;
        }
        Agent agent = optionalAgent.get();
        String owner = agent.getAdmin() != null ? agent.getAdmin().getUsername() : null;

        // 1. Xóa lịch sử số liệu và nhật ký cảnh báo của Agent (trước khi xóa Agent vì khóa ngoại)
        metricsHistoryRepository.deleteByAgentAgentId(agentId);
        alertLogRepository.deleteByAgentId(agentId);

        // 2. Xóa Agent khỏi CSDL
        agentRepository.delete(agent);

        // 3. Báo cho các thành phần khác: đóng kết nối TCP đang mở, xóa dữ liệu tạm trong RAM.
        //    Nếu Agent vẫn đang chạy với token hợp lệ, nó sẽ tự kết nối lại và đăng ký như Agent mới.
        eventPublisher.publishEvent(new AgentNotifier.AgentDeletedEvent(agentId));

        // 4. Báo giao diện của chủ sở hữu bỏ Agent khỏi danh sách
        notifier.agentDeleted(agentId, owner);
        return true;
    }
}
