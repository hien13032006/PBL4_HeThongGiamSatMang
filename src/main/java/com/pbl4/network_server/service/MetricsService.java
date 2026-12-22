package com.pbl4.network_server.service;

import com.pbl4.network_server.dto.MetricsMessageDto;
import com.pbl4.network_server.dto.MetricsMessageDto.MetricsDetailDto;
import com.pbl4.network_server.entity.Admin;
import com.pbl4.network_server.entity.Agent;
import com.pbl4.network_server.entity.AlertThreshold;
import com.pbl4.network_server.entity.MetricsHistory;
import com.pbl4.network_server.repository.AdminRepository;
import com.pbl4.network_server.repository.AgentRepository;
import com.pbl4.network_server.repository.MetricsHistoryRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

@Service
public class MetricsService {

    private static final Logger log = LoggerFactory.getLogger(MetricsService.class);

    /** Giữ số liệu đủ cho thời gian duy trì dài nhất được phép (+1 phút dự phòng). */
    private static final long WINDOW_MS = (AlertService.MAX_DURATION_MINUTES + 1) * 60_000L;
    /** Chỉ xét ngưỡng khi đã có số liệu phủ ít nhất 80% thời gian duy trì. */
    private static final double MIN_COVERAGE = 0.8;
    /** Lệch giờ tối đa chấp nhận giữa đồng hồ Agent và Server khi ghi lịch sử. */
    private static final long MAX_CLOCK_SKEW_MS = 5_000;

    private static final int LEVEL_NORMAL = 0, LEVEL_WARNING = 1, LEVEL_CRITICAL = 2;
    private static final String[] LEVEL_NAME = {"NORMAL", "WARNING", "CRITICAL"};

    @Autowired
    private AdminRepository adminRepository;

    @Autowired
    private AgentRepository agentRepository;

    @Autowired
    private MetricsHistoryRepository metricsHistoryRepository;

    @Autowired
    private AlertService alertService;

    @Autowired
    private AgentNotifier notifier;

    @Autowired
    private AgentService agentService;

    /** Một mẫu số liệu kèm thời điểm Server nhận (dùng cho cửa sổ trượt theo thời gian). */
    private record Sample(long at, MetricsDetailDto d) {
    }

    private final Map<String, Deque<Sample>> agentWindowMap = new ConcurrentHashMap<>();
    private final Map<String, Long> lastAlertTimeMap = new ConcurrentHashMap<>();

    /** Số liệu cũ hơn mốc này không trả về cho lần mở trang (Agent có thể đã ngừng gửi). */
    private static final long SNAPSHOT_MAX_AGE_MS = 5_000;

    /**
     * Số liệu mới nhất của các Agent trong danh sách, lấy từ cửa sổ trượt trong bộ nhớ
     * (không truy vấn CSDL) để giao diện hiện số ngay khi mở trang thay vì chờ gói WebSocket kế tiếp.
     */
    public Map<String, MetricsDetailDto> latestSnapshot(Collection<String> agentIds) {
        long minAt = System.currentTimeMillis() - SNAPSHOT_MAX_AGE_MS;
        Map<String, MetricsDetailDto> out = new HashMap<>();
        for (String id : agentIds) {
            Deque<Sample> window = agentWindowMap.get(id);
            if (window == null) continue;
            Sample last;
            synchronized (window) {
                last = window.peekLast();
            }
            if (last != null && last.at() >= minAt) out.put(id, last.d());
        }
        return out;
    }

    private boolean shouldTriggerAlert(String agentId, String alertKey, Integer durationMinutes) {
        String key = agentId + "_" + alertKey;
        long currentTime = System.currentTimeMillis();
        Long lastTime = lastAlertTimeMap.get(key);

        long cooldownMs = (durationMinutes != null && durationMinutes > 0) ? (long) durationMinutes * 60 * 1000 : 30000;

        if (lastTime == null || (currentTime - lastTime) >= cooldownMs) {
            lastAlertTimeMap.put(key, currentTime);
            return true;
        }
        return false;
    }

    /** Agent bị xóa: bỏ dữ liệu tạm trong RAM. */
    @EventListener
    public void onAgentDeleted(AgentNotifier.AgentDeletedEvent event) {
        agentWindowMap.remove(event.agentId());
        lastAlertTimeMap.keySet().removeIf(k -> k.startsWith(event.agentId() + "_"));
    }

    /**
     * Agent OFFLINE: bỏ cửa sổ số liệu. Nếu giữ lại, lúc Agent kết nối lại các mẫu cũ làm điều kiện
     * "đủ 80% thời gian duy trì" được thỏa ngay, và một mẫu mới duy nhất có thể gây cảnh báo.
     */
    @EventListener
    public void onAgentOffline(AgentNotifier.AgentOfflineEvent event) {
        agentWindowMap.remove(event.agentId());
    }

    /** Cắt chuỗi do Agent gửi cho vừa cột CSDL (MySQL strict mode sẽ báo lỗi nếu quá dài). */
    private static String fit(String value, int max) {
        if (value == null) return null;
        String v = value.trim();
        return v.length() > max ? v.substring(0, max) : v;
    }

    @Transactional
    public void processAndSaveMetrics(MetricsMessageDto message) {
        if (message == null || message.getAgentId() == null) {
            return;
        }

        String agentId = message.getAgentId();
        String type = message.getType();

        // Kết nối TCP đã đóng (xếp sau mọi gói còn lại của Agent trong cùng phân vùng hàng đợi)
        if (MetricsMessageDto.TYPE_DISCONNECT.equals(type)) {
            agentService.markAgentOffline(agentId);
            return;
        }

        boolean isRegister = "REGISTER".equalsIgnoreCase(type);
        if (isRegister) {
            message.setHostname(fit(message.getHostname(), 100));
            message.setIpAddress(fit(message.getIpAddress(), 45));
            message.setMacAddress(fit(message.getMacAddress(), 17));
            message.setOs(fit(message.getOs(), 50));
            message.setNicName(fit(message.getNicName(), 100));
        }

        Optional<Agent> optionalAgent = agentRepository.findById(agentId);

        // Token đã được TcpServerListener kiểm tra (gói đầu tiên của mỗi kết nối); ở đây chỉ cần tra chủ sở hữu
        Admin tokenOwner = null;
        if (message.getAgentToken() != null && !message.getAgentToken().isBlank()) {
            tokenOwner = adminRepository.findByAgentToken(message.getAgentToken().trim()).orElse(null);
        }

        // Chỉ gói REGISTER có token hợp lệ mới được tạo Agent mới.
        if (optionalAgent.isEmpty() && (!isRegister || tokenOwner == null)) {
            return;
        }

        // Tốc độ tối đa của card mạng: Agent gửi Mbps -> đổi sang MB/s. null = Agent không đọc được.
        Double maxSpeedMb = null;
        if (message.getMaxSpeed() != null && message.getMaxSpeed() > 0) {
            maxSpeedMb = message.getMaxSpeed() / 8.0;
        }

        Agent agent;
        boolean notifyAgent = false;
        if (optionalAgent.isPresent()) {
            agent = optionalAgent.get();
            if (!"ONLINE".equalsIgnoreCase(agent.getStatus())) {
                agent.setStatus("ONLINE");
                notifyAgent = true;
            }
            // Không chuyển chủ sở hữu ngầm: TcpServerListener đã từ chối token của tài khoản khác.
            // Chỉ gán chủ cho Agent chưa có chủ.
            if (agent.getAdmin() == null && tokenOwner != null) {
                agent.setAdmin(tokenOwner);
            }
            if (isRegister) {
                if (message.getHostname() != null) agent.setHostname(message.getHostname());
                if (message.getIpAddress() != null) agent.setIpAddress(message.getIpAddress());
                if (message.getMacAddress() != null) agent.setMacAddress(message.getMacAddress());
                if (message.getOs() != null) agent.setOs(message.getOs());
                if (message.getNicName() != null) agent.setNicName(message.getNicName());
                agent.setMaxSpeed(maxSpeedMb);   // REGISTER luôn mang giá trị mới nhất (kể cả "không biết")
                notifyAgent = true;
            }
        } else {
            agent = Agent.builder()
                    .agentId(agentId)
                    .hostname(message.getHostname() != null ? message.getHostname() : "Unknown")
                    .ipAddress(message.getIpAddress() != null ? message.getIpAddress() : "127.0.0.1")
                    .macAddress(message.getMacAddress() != null ? message.getMacAddress() : "00:00:00:00:00:00")
                    .os(message.getOs() != null ? message.getOs() : "Unknown")
                    .nicName(message.getNicName())
                    .maxSpeed(maxSpeedMb)
                    .status("ONLINE")
                    .qualityStatus("NORMAL")
                    .admin(tokenOwner)
                    .build();
            notifyAgent = true;
        }
        agent.setLastSeen(LocalDateTime.now());

        MetricsDetailDto detail = "METRICS".equalsIgnoreCase(type) ? message.getMetrics() : null;
        if (detail != null) {
            if (detail.getTotalRx() != null) agent.setTotalRxBytes(detail.getTotalRx());
            if (detail.getTotalTx() != null) agent.setTotalTxBytes(detail.getTotalTx());
        }
        agentRepository.save(agent);

        message.setAgent(agent);
        Admin owner = agent.getAdmin();
        String ownerUsername = owner != null ? owner.getUsername() : null;
        Long ownerAdminId = owner != null ? owner.getId() : null;

        if (notifyAgent) {
            notifier.agentChanged(agent);
        }

        if (detail == null) {
            return;
        }

        double rxRateMb = detail.getRxRate() != null ? (detail.getRxRate() / 1024.0) : 0.0;
        double txRateMb = detail.getTxRate() != null ? (detail.getTxRate() / 1024.0) : 0.0;
        detail.setRxRate(rxRateMb);
        detail.setTxRate(txRateMb);

        Double currentMaxSpeedMb = (agent.getMaxSpeed() != null && agent.getMaxSpeed() > 0) ? agent.getMaxSpeed() : null;
        detail.setMaxSpeed(currentMaxSpeedMb);
        detail.setNetworkUsagePercent(AgentService.usagePercent(rxRateMb, txRateMb, currentMaxSpeedMb));

        // Thời điểm đo: dùng giờ của Agent nếu lệch không quá 5 giây, ngược lại dùng giờ Server
        long nowMs = System.currentTimeMillis();
        long measuredMs = (message.getTimestamp() != null && Math.abs(message.getTimestamp() - nowMs) <= MAX_CLOCK_SKEW_MS)
                ? message.getTimestamp() : nowMs;
        LocalDateTime logTime = LocalDateTime.ofInstant(Instant.ofEpochMilli(measuredMs), ZoneId.systemDefault());

        metricsHistoryRepository.save(MetricsHistory.builder()
                .agent(agent)
                .timestamp(logTime)
                .rxRate(rxRateMb)
                .txRate(txRateMb)
                .rxPacketRate(detail.getRxPacketRate())
                .txPacketRate(detail.getTxPacketRate())
                .latency(detail.getLatency())
                .packetLoss(detail.getPacketLoss())
                .build());

        // Cửa sổ trượt theo thời gian (đủ cho thời gian duy trì dài nhất)
        Deque<Sample> window = agentWindowMap.computeIfAbsent(agentId, k -> new ArrayDeque<>());
        List<Sample> samples;
        synchronized (window) {
            window.addLast(new Sample(nowMs, detail));
            while (!window.isEmpty() && window.peekFirst().at() < nowMs - WINDOW_MS) {
                window.removeFirst();
            }
            samples = new ArrayList<>(window);
        }

        evaluateThresholds(agent, ownerAdminId, ownerUsername, samples, nowMs);

        // Đẩy số liệu từng giây CHỈ cho chủ sở hữu (và SUPER_ADMIN)
        notifier.metrics(ownerUsername, agentId, message);
    }

    /**
     * Đánh giá ngưỡng theo cấu hình riêng của chủ sở hữu, ghi cảnh báo và cập nhật qualityStatus.
     */
    private void evaluateThresholds(Agent agent, Long adminId, String ownerUsername, List<Sample> samples, long now) {
        if (samples.isEmpty()) return;
        String agentId = agent.getAgentId();
        String host = agent.getHostname() != null ? agent.getHostname() : agentId;
        MetricsDetailDto latest = samples.get(samples.size() - 1).d();
        AlertThreshold cfg = alertService.getThresholdsForAdmin(adminId);
        if (cfg == null) return;

        int level = LEVEL_NORMAL;

        // 0. Tốc độ gói bất thường (nghi tấn công flood / quét mạng) -> CRITICAL ngay
        double ppsThreshold = cfg.getPpsCritThreshold() != null ? cfg.getPpsCritThreshold() : AlertService.DEFAULT_PPS_CRIT;
        long totalPps = (latest.getRxPacketRate() != null ? latest.getRxPacketRate() : 0)
                + (long) (latest.getTxPacketRate() != null ? latest.getTxPacketRate() : 0);
        if (totalPps > ppsThreshold) {
            level = LEVEL_CRITICAL;
            if (shouldTriggerAlert(agentId, "PACKET_RATE_ANOMALY", 0)) {
                log.error("[CRITICAL - PACKET RATE ANOMALY] Agent {} ({}) tốc độ gói bất thường: {} pps", host, agentId, totalPps);
                alertService.addAlertLog(agentId, adminId, ownerUsername, host, "Packet Rate Anomaly", "CRITICAL",
                        totalPps, "pps", ppsThreshold);
            }
        }

        // 1. Mất gói: vượt "Loss khẩn cấp" ở mẫu mới nhất -> CRITICAL ngay; còn lại xét trung bình theo thời gian
        Double lossImmediate = cfg.getLossCritImmediate();
        if (latest.getPacketLoss() != null && lossImmediate != null && latest.getPacketLoss() > lossImmediate) {
            level = LEVEL_CRITICAL;
            if (shouldTriggerAlert(agentId, "LOSS_IMMEDIATE", 0)) {
                alertService.addAlertLog(agentId, adminId, ownerUsername, host, "Packet Loss", "CRITICAL",
                        latest.getPacketLoss(), "%", lossImmediate);
            }
        } else {
            level = Math.max(level, checkRule(agentId, adminId, ownerUsername, host, samples, now,
                    "Packet Loss", "%", "LOSS", MetricsDetailDto::getPacketLoss,
                    cfg.getLossCritPercent(), cfg.getLossCritDuration(), cfg.getLossWarnPercent(), cfg.getLossWarnDuration()));
        }

        // 2. Độ trễ (chỉ tính các lần ping thành công; mất gói 100% đã được bắt ở mục 1)
        level = Math.max(level, checkRule(agentId, adminId, ownerUsername, host, samples, now,
                "Latency", "ms", "LATENCY", MetricsDetailDto::getLatency,
                cfg.getLatencyCritMs(), cfg.getLatencyCritDuration(), cfg.getLatencyWarnMs(), cfg.getLatencyWarnDuration()));

        // 3. Băng thông (bỏ qua nếu chưa biết tốc độ card mạng)
        level = Math.max(level, checkRule(agentId, adminId, ownerUsername, host, samples, now,
                "Bandwidth", "%", "BW", MetricsDetailDto::getNetworkUsagePercent,
                cfg.getBwCritPercent(), cfg.getBwCritDuration(), cfg.getBwWarnPercent(), cfg.getBwWarnDuration()));

        String quality = LEVEL_NAME[level];
        if (!quality.equalsIgnoreCase(agent.getQualityStatus())) {
            agent.setQualityStatus(quality);
            agentRepository.save(agent);
            notifier.agentChanged(agent);
        }
    }

    /**
     * Xét một chỉ số theo 2 mức: CRITICAL trước, nếu không thì WARNING.
     * Mỗi mức lấy trung bình các giá trị (khác null) trong "thời gian duy trì" gần nhất,
     * chỉ xét khi số liệu đã phủ ít nhất 80% khoảng thời gian đó.
     * @return mức của riêng chỉ số này (không bị chỉ số khác ảnh hưởng)
     */
    private int checkRule(String agentId, Long adminId, String owner, String host, List<Sample> samples, long now,
                          String type, String unit, String key, Function<MetricsDetailDto, Double> metric,
                          Double critValue, Integer critMinutes, Double warnValue, Integer warnMinutes) {
        Double avgCrit = average(samples, now, critMinutes, metric);
        if (critValue != null && avgCrit != null && avgCrit > critValue) {
            if (shouldTriggerAlert(agentId, key + "_CRITICAL", critMinutes)) {
                log.error("[CRITICAL - {}] Agent {} ({}) trung bình {} {}", type, host, agentId, String.format("%.1f", avgCrit), unit);
                alertService.addAlertLog(agentId, adminId, owner, host, type, "CRITICAL", avgCrit, unit, critValue);
            }
            return LEVEL_CRITICAL;
        }
        Double avgWarn = average(samples, now, warnMinutes, metric);
        if (warnValue != null && avgWarn != null && avgWarn > warnValue) {
            if (shouldTriggerAlert(agentId, key + "_WARNING", warnMinutes)) {
                log.warn("[WARNING - {}] Agent {} ({}) trung bình {} {}", type, host, agentId, String.format("%.1f", avgWarn), unit);
                alertService.addAlertLog(agentId, adminId, owner, host, type, "WARNING", avgWarn, unit, warnValue);
            }
            return LEVEL_WARNING;
        }
        return LEVEL_NORMAL;
    }

    /** Trung bình giá trị khác null trong `minutes` phút gần nhất; null nếu chưa đủ dữ liệu. */
    private static Double average(List<Sample> samples, long now, Integer minutes,
                                  Function<MetricsDetailDto, Double> metric) {
        if (minutes == null || minutes <= 0 || samples.isEmpty()) return null;
        long span = minutes * 60_000L;
        // Đủ độ phủ: mẫu cũ nhất trong cửa sổ phải cách hiện tại ít nhất 80% thời gian duy trì
        if (now - samples.get(0).at() < span * MIN_COVERAGE) return null;
        long from = now - span;
        double sum = 0;
        int n = 0;
        for (Sample s : samples) {
            if (s.at() < from) continue;
            Double v = metric.apply(s.d());
            if (v != null) {
                sum += v;
                n++;
            }
        }
        return n == 0 ? null : sum / n;
    }
}
