package com.pbl4.network_server.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

@Entity
@Table(name = "alert_thresholds")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AlertThreshold {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // Liên kết 1-1: Mỗi Admin có đúng 1 bộ cấu hình ngưỡng riêng
    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "admin_id", unique = true)
    @JsonIgnore
    private Admin admin;

    // Warning
    private Double bwWarnPercent;
    private Integer bwWarnDuration;
    private Double latencyWarnMs;
    private Integer latencyWarnDuration;
    private Double lossWarnPercent;
    private Integer lossWarnDuration;

    // Critical
    private Double bwCritPercent;
    private Integer bwCritDuration;
    private Double latencyCritMs;
    private Integer latencyCritDuration;
    private Double lossCritPercent;
    private Integer lossCritDuration;
    private Double lossCritImmediate;

    // Ngưỡng tốc độ gói (RX + TX, gói/giây) coi là bất thường -> CRITICAL ngay
    private Double ppsCritThreshold;

    private LocalDateTime updatedAt;
}
