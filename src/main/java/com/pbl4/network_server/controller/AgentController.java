package com.pbl4.network_server.controller;

import com.pbl4.network_server.entity.Agent;
import com.pbl4.network_server.repository.AgentRepository;
import com.pbl4.network_server.service.AgentService;
import com.pbl4.network_server.service.MetricsService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class AgentController {

    @Autowired
    private AgentService agentService;

    @Autowired
    private AgentRepository agentRepository;

    @Autowired
    private MetricsService metricsService;

    // Hàm kiểm tra quyền dùng chung cho Admin / Super Admin
    private boolean hasAccess(String agentId, Authentication auth) {
        if (auth == null) return false;
        boolean isSuperAdmin = auth.getAuthorities().stream()
                .anyMatch(a -> a.getAuthority().equals("ROLE_SUPER_ADMIN"));
        if (isSuperAdmin) {
            return agentRepository.existsById(agentId);
        }
        return agentRepository.findByAgentIdAndAdminUsername(agentId, auth.getName()).isPresent();
    }

    // API 1: Lấy danh sách Agent thuộc quyền quản lý của Admin đang đăng nhập -> URL: /api/agents
    @GetMapping("/agents")
    public List<Agent> getAllAgents(Authentication auth) {
        boolean isSuperAdmin = auth.getAuthorities().stream()
                .anyMatch(a -> a.getAuthority().equals("ROLE_SUPER_ADMIN"));
        if (isSuperAdmin) {
            return agentService.getAllAgents();
        }
        return agentRepository.findByAdminUsername(auth.getName());
    }

    // API 1b: Số liệu mới nhất của các Agent đang gửi dữ liệu (để trang Tổng quan hiện số ngay khi mở)
    @GetMapping("/agents/live")
    public Map<String, ?> getLiveMetrics(Authentication auth) {
        return metricsService.latestSnapshot(getAllAgents(auth).stream()
                .filter(a -> "ONLINE".equals(a.getStatus()))
                .map(Agent::getAgentId)
                .toList());
    }

    // API 2: Lấy 20 bản ghi lịch sử metrics mới nhất của 1 Agent -> URL: /api/metrics/{agentId}
    @GetMapping("/metrics/{agentId}")
    public ResponseEntity<?> getLatestMetrics(
            @PathVariable("agentId") String agentId,
            Authentication auth) {
        if (!hasAccess(agentId, auth)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("error", "Bạn không có quyền xem dữ liệu của Agent này!"));
        }
        return ResponseEntity.ok(agentService.getLatestMetrics(agentId));
    }

    // API 3: Lấy thông tin tóm tắt và % tải mạng -> URL: /api/agents/{agentId}/summary
    @GetMapping("/agents/{agentId}/summary")
    public ResponseEntity<?> getAgentSummary(
            @PathVariable("agentId") String agentId,
            Authentication auth) {
        if (!hasAccess(agentId, auth)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("error", "Bạn không có quyền xem Agent này!"));
        }
        Map<String, Object> summary = agentService.getAgentSummary(agentId);
        if (summary == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(summary);
    }

    // API 4: Tra cứu lịch sử Metrics theo khoảng thời gian -> URL: /api/history
    @GetMapping("/history")
    public ResponseEntity<?> getMetricsHistory(
            @RequestParam("agentId") String agentId,
            @RequestParam("start") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime start,
            @RequestParam("end") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime end,
            Authentication auth) {
        if (!hasAccess(agentId, auth)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("error", "Bạn không có quyền tra cứu lịch sử của Agent này!"));
        }
        Map<String, Object> history = agentService.getMetricsHistory(agentId, start, end);
        if (history == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(history);
    }

    // API 5: Xóa Agent và tất cả dữ liệu liên quan -> URL: /api/agents/{agentId}
    @DeleteMapping("/agents/{agentId}")
    public ResponseEntity<?> deleteAgent(
            @PathVariable("agentId") String agentId,
            Authentication auth) {
        if (!hasAccess(agentId, auth)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("error", "Bạn không có quyền xóa Agent này!"));
        }
        boolean deleted = agentService.deleteAgent(agentId);
        if (deleted) {
            return ResponseEntity.ok(Map.of("message", "Xóa Agent thành công!"));
        }
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(Map.of("error", "Không tìm thấy Agent cần xóa!"));
    }
}
