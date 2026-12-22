package com.pbl4.network_server.controller;

import com.pbl4.network_server.entity.Admin;
import com.pbl4.network_server.entity.AlertThreshold;
import com.pbl4.network_server.repository.AdminRepository;
import com.pbl4.network_server.service.AlertService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/alerts")
public class AlertController {

    @Autowired
    private AlertService alertService;

    @Autowired
    private AdminRepository adminRepository;

    // Helper: lấy đối tượng Admin từ tài khoản đang đăng nhập
    private Admin getCurrentAdmin(Authentication auth) {
        if (auth == null || auth.getName() == null) {
            return null;
        }
        return adminRepository.findByUsername(auth.getName()).orElse(null);
    }

    // 1. Lấy thông số ngưỡng cấu hình RIÊNG của Admin đang đăng nhập
    @GetMapping("/thresholds")
    public ResponseEntity<?> getThresholds(Authentication auth) {
        Admin admin = getCurrentAdmin(auth);
        if (admin == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "Chưa đăng nhập hoặc tài khoản không tồn tại!"));
        }
        return ResponseEntity.ok(alertService.getThresholdsForAdmin(admin.getId()));
    }

    // 2. Lưu/Cập nhật cấu hình ngưỡng RIÊNG của Admin đang đăng nhập (và làm mới cache)
    @PostMapping("/thresholds")
    public ResponseEntity<?> updateThresholds(
            @RequestBody AlertThreshold newConfig,
            Authentication auth) {
        Admin admin = getCurrentAdmin(auth);
        if (admin == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "Chưa đăng nhập hoặc tài khoản không tồn tại!"));
        }
        java.util.List<String> errors = alertService.validate(admin.getId(), newConfig);
        if (!errors.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", String.join("; ", errors)));
        }
        AlertThreshold updated = alertService.updateThresholdsForAdmin(admin.getId(), newConfig);
        return ResponseEntity.ok(updated);
    }

    // 3. Nhật ký cảnh báo của tài khoản đang đăng nhập (SUPER_ADMIN xem toàn hệ thống)
    @GetMapping("/logs")
    public ResponseEntity<?> getAlertLogs(Authentication auth) {
        Admin admin = getCurrentAdmin(auth);
        if (admin == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "Chưa đăng nhập hoặc tài khoản không tồn tại!"));
        }
        return ResponseEntity.ok(alertService.getAlertLogs(admin));
    }
}
