package com.pbl4.network_server.service;

import com.pbl4.network_server.repository.MetricsHistoryRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * Tự xóa số liệu chi tiết cũ hơn N ngày (app.metrics.retention-days). Mỗi Agent ghi 1 dòng/giây,
 * tức ~86.400 dòng/ngày, nên không dọn thì bảng metrics_history phình rất nhanh.
 * Mặc định 0 = TẮT (không xóa gì), để không mất dữ liệu demo khi chưa chủ động bật.
 */
@Component
public class MetricsRetentionJob {

    private static final Logger log = LoggerFactory.getLogger(MetricsRetentionJob.class);

    private final MetricsHistoryRepository repository;
    private final int retentionDays;

    public MetricsRetentionJob(MetricsHistoryRepository repository,
                               @Value("${app.metrics.retention-days:0}") int retentionDays) {
        this.repository = repository;
        this.retentionDays = retentionDays;
    }

    // Chạy mỗi giờ (lần đầu sau khi khởi động 2 phút)
    @Scheduled(initialDelay = 120_000, fixedDelay = 3_600_000)
    public void purgeOldMetrics() {
        if (retentionDays <= 0) return;
        LocalDateTime before = LocalDateTime.now().minusDays(retentionDays);
        long total = 0;
        int deleted;
        do {
            deleted = repository.deleteOlderThan(before);   // từng lô 5000 dòng
            total += deleted;
        } while (deleted > 0);
        if (total > 0) {
            log.info("Đã xóa {} dòng số liệu cũ hơn {} ngày", total, retentionDays);
        }
    }
}
