package com.pbl4.network_server.service;

import com.pbl4.network_server.entity.Admin;
import com.pbl4.network_server.entity.AlertLog;
import com.pbl4.network_server.entity.AlertThreshold;
import com.pbl4.network_server.repository.AdminRepository;
import com.pbl4.network_server.repository.AlertLogRepository;
import com.pbl4.network_server.repository.AlertThresholdRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class AlertService {

    /** Thời gian duy trì tối đa cho phép (phút). MetricsService giữ đủ số liệu cho khoảng này. */
    public static final int MAX_DURATION_MINUTES = 10;
    public static final double DEFAULT_PPS_CRIT = 30000.0;

    @Autowired
    private AlertThresholdRepository alertThresholdRepository;

    @Autowired
    private AdminRepository adminRepository;

    @Autowired
    private AlertLogRepository alertLogRepository;

    @Autowired
    private AgentNotifier notifier;

    // Cache bộ ngưỡng trên RAM theo từng adminId (tránh query MySQL mỗi giây)
    private final Map<Long, AlertThreshold> adminThresholdCache = new ConcurrentHashMap<>();

    /** Gán chủ sở hữu cho các cảnh báo cũ (được tạo trước khi bảng có cột admin_id). */
    @EventListener(ApplicationReadyEvent.class)
    public void backfillAlertOwners() {
        try {
            int n = alertLogRepository.backfillAdminIds();
            if (n > 0) System.out.println("[ALERT] Đã gán chủ sở hữu cho " + n + " cảnh báo cũ.");
        } catch (Exception e) {
            System.err.println("[ALERT] Không gán được chủ sở hữu cho cảnh báo cũ: " + e.getMessage());
        }
    }

    /** Bộ ngưỡng mặc định (không lưu CSDL). */
    private static AlertThreshold defaults(Admin admin) {
        return AlertThreshold.builder()
                .admin(admin)
                .bwWarnPercent(80.0).bwWarnDuration(5)
                .latencyWarnMs(80.0).latencyWarnDuration(3)
                .lossWarnPercent(1.0).lossWarnDuration(2)
                .bwCritPercent(95.0).bwCritDuration(3)
                .latencyCritMs(150.0).latencyCritDuration(2)
                .lossCritPercent(5.0).lossCritDuration(1)
                .lossCritImmediate(10.0)
                .ppsCritThreshold(DEFAULT_PPS_CRIT)
                .updatedAt(LocalDateTime.now())
                .build();
    }

    /**
     * Lấy bộ ngưỡng RIÊNG của từng Admin (có cache trên RAM).
     * Nếu Admin chưa có cấu hình -> tạo bộ mặc định và lưu CSDL.
     * adminId null (Agent chưa có chủ) -> dùng bộ mặc định, không đụng tới cấu hình của ai.
     */
    @Transactional
    public AlertThreshold getThresholdsForAdmin(Long adminId) {
        if (adminId == null) {
            return defaults(null);
        }
        AlertThreshold cfg = adminThresholdCache.computeIfAbsent(adminId, id ->
                alertThresholdRepository.findByAdminId(id).orElseGet(() -> {
                    Admin admin = adminRepository.findById(id).orElse(null);
                    return admin == null ? defaults(null) : alertThresholdRepository.save(defaults(admin));
                })
        );
        if (cfg.getPpsCritThreshold() == null) {   // cấu hình tạo trước khi có trường này
            cfg.setPpsCritThreshold(DEFAULT_PPS_CRIT);
        }
        return cfg;
    }

    /** Xóa cache ngưỡng của một Admin khi có thay đổi */
    public void evictThresholdCache(Long adminId) {
        if (adminId != null) {
            adminThresholdCache.remove(adminId);
        }
    }

    /**
     * Kiểm tra cấu hình ngưỡng gửi lên (chỉ các trường có giá trị).
     * Trả về danh sách lỗi, rỗng nếu hợp lệ.
     */
    public List<String> validate(Long adminId, AlertThreshold n) {
        List<String> errors = new ArrayList<>();
        checkPercent(errors, "Băng thông WARNING", n.getBwWarnPercent());
        checkPercent(errors, "Băng thông CRITICAL", n.getBwCritPercent());
        checkPercent(errors, "Mất gói WARNING", n.getLossWarnPercent());
        checkPercent(errors, "Mất gói CRITICAL", n.getLossCritPercent());
        checkPercent(errors, "Loss khẩn cấp", n.getLossCritImmediate());
        checkPositive(errors, "Độ trễ WARNING (ms)", n.getLatencyWarnMs());
        checkPositive(errors, "Độ trễ CRITICAL (ms)", n.getLatencyCritMs());
        checkPositive(errors, "Ngưỡng tốc độ gói (gói/giây)", n.getPpsCritThreshold());
        for (Object[] d : new Object[][]{
                {"Thời gian băng thông WARNING", n.getBwWarnDuration()},
                {"Thời gian băng thông CRITICAL", n.getBwCritDuration()},
                {"Thời gian độ trễ WARNING", n.getLatencyWarnDuration()},
                {"Thời gian độ trễ CRITICAL", n.getLatencyCritDuration()},
                {"Thời gian mất gói WARNING", n.getLossWarnDuration()},
                {"Thời gian mất gói CRITICAL", n.getLossCritDuration()}}) {
            Integer v = (Integer) d[1];
            if (v != null && (v < 1 || v > MAX_DURATION_MINUTES)) {
                errors.add(d[0] + " phải từ 1 đến " + MAX_DURATION_MINUTES + " phút");
            }
        }
        // Ngưỡng WARNING phải nhỏ hơn CRITICAL (so với giá trị sẽ có sau khi lưu)
        AlertThreshold cur = getThresholdsForAdmin(adminId);
        checkOrder(errors, "băng thông", pick(n.getBwWarnPercent(), cur.getBwWarnPercent()), pick(n.getBwCritPercent(), cur.getBwCritPercent()));
        checkOrder(errors, "độ trễ", pick(n.getLatencyWarnMs(), cur.getLatencyWarnMs()), pick(n.getLatencyCritMs(), cur.getLatencyCritMs()));
        checkOrder(errors, "mất gói", pick(n.getLossWarnPercent(), cur.getLossWarnPercent()), pick(n.getLossCritPercent(), cur.getLossCritPercent()));
        return errors;
    }

    private static Double pick(Double incoming, Double current) {
        return incoming != null ? incoming : current;
    }

    private static void checkPercent(List<String> errors, String name, Double v) {
        if (v != null && (v.isNaN() || v <= 0 || v > 100)) errors.add(name + " phải lớn hơn 0 và không quá 100%");
    }

    private static void checkPositive(List<String> errors, String name, Double v) {
        if (v != null && (v.isNaN() || v <= 0)) errors.add(name + " phải lớn hơn 0");
    }

    private static void checkOrder(List<String> errors, String name, Double warn, Double crit) {
        if (warn != null && crit != null && warn >= crit) {
            errors.add("Ngưỡng WARNING của " + name + " phải nhỏ hơn ngưỡng CRITICAL");
        }
    }

    /** Cập nhật bộ ngưỡng RIÊNG cho từng Admin và làm mới cache ngay lập tức */
    @Transactional
    public AlertThreshold updateThresholdsForAdmin(Long adminId, AlertThreshold newConfig) {
        AlertThreshold current = getThresholdsForAdmin(adminId);
        applyThresholdUpdates(current, newConfig);
        AlertThreshold saved = alertThresholdRepository.save(current);

        // Xóa cache để gói tin tiếp theo áp dụng ngay ngưỡng mới
        evictThresholdCache(adminId);
        return saved;
    }

    // Helper dùng chung để gán các trường không null
    private void applyThresholdUpdates(AlertThreshold current, AlertThreshold newConfig) {
        if (newConfig.getBwWarnPercent() != null) current.setBwWarnPercent(newConfig.getBwWarnPercent());
        if (newConfig.getBwWarnDuration() != null) current.setBwWarnDuration(newConfig.getBwWarnDuration());
        if (newConfig.getLatencyWarnMs() != null) current.setLatencyWarnMs(newConfig.getLatencyWarnMs());
        if (newConfig.getLatencyWarnDuration() != null) current.setLatencyWarnDuration(newConfig.getLatencyWarnDuration());
        if (newConfig.getLossWarnPercent() != null) current.setLossWarnPercent(newConfig.getLossWarnPercent());
        if (newConfig.getLossWarnDuration() != null) current.setLossWarnDuration(newConfig.getLossWarnDuration());

        if (newConfig.getBwCritPercent() != null) current.setBwCritPercent(newConfig.getBwCritPercent());
        if (newConfig.getBwCritDuration() != null) current.setBwCritDuration(newConfig.getBwCritDuration());
        if (newConfig.getLatencyCritMs() != null) current.setLatencyCritMs(newConfig.getLatencyCritMs());
        if (newConfig.getLatencyCritDuration() != null) current.setLatencyCritDuration(newConfig.getLatencyCritDuration());
        if (newConfig.getLossCritPercent() != null) current.setLossCritPercent(newConfig.getLossCritPercent());
        if (newConfig.getLossCritDuration() != null) current.setLossCritDuration(newConfig.getLossCritDuration());
        if (newConfig.getLossCritImmediate() != null) current.setLossCritImmediate(newConfig.getLossCritImmediate());
        if (newConfig.getPpsCritThreshold() != null) current.setPpsCritThreshold(newConfig.getPpsCritThreshold());

        current.setUpdatedAt(LocalDateTime.now());
    }

    /**
     * Ghi nhận cảnh báo mới vào CSDL kèm chủ sở hữu và gửi thông báo nổi
     * CHỈ cho chủ sở hữu Agent (và SUPER_ADMIN).
     */
    @Transactional
    public void addAlertLog(String agentId, Long adminId, String ownerUsername, String hostname, String type,
                            String severity, double value, String unit, double threshold) {
        AlertLog log = AlertLog.builder()
                .agentId(agentId)
                .adminId(adminId)
                .hostname(hostname)
                .type(type)
                .severity(severity)
                .metricValue(Math.round(value * 10.0) / 10.0)
                .unit(unit)
                .thresholdValue(threshold)
                .createdAt(LocalDateTime.now())
                .build();

        AlertLog savedLog = alertLogRepository.saveAndFlush(log);
        notifier.alert(ownerUsername, savedLog);
    }

    /** 50 cảnh báo gần nhất của tài khoản (SUPER_ADMIN xem toàn hệ thống). */
    @Transactional(readOnly = true)
    public List<AlertLog> getAlertLogs(Admin admin) {
        if ("SUPER_ADMIN".equals(admin.getRole())) {
            return alertLogRepository.findTop50ByOrderByCreatedAtDesc();
        }
        return alertLogRepository.findTop50ByAdminIdOrderByCreatedAtDesc(admin.getId());
    }
}
