package com.pbl4.network_server.service;

import com.pbl4.network_server.entity.Admin;
import com.pbl4.network_server.entity.Agent;
import com.pbl4.network_server.repository.AdminRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Gửi thông báo WebSocket theo đúng chủ sở hữu.
 * Mọi tin chỉ đi tới kênh riêng /user/queue/... của Admin sở hữu Agent và các SUPER_ADMIN,
 * không phát lên /topic/... (nơi mọi người dùng đều nghe được).
 */
@Component
public class AgentNotifier {

    private static final long SUPER_ADMIN_CACHE_MS = 30_000;

    @Autowired
    private SimpMessagingTemplate messagingTemplate;

    @Autowired
    private AdminRepository adminRepository;

    private volatile List<String> superAdminCache = List.of();
    private volatile long superAdminCachedAt = 0;

    private List<String> superAdmins() {
        long now = System.currentTimeMillis();
        if (now - superAdminCachedAt > SUPER_ADMIN_CACHE_MS) {
            superAdminCache = adminRepository.findByRole("SUPER_ADMIN").stream().map(Admin::getUsername).toList();
            superAdminCachedAt = now;
        }
        return superAdminCache;
    }

    private void sendToOwner(String ownerUsername, String destination, Object payload) {
        Set<String> users = new LinkedHashSet<>();
        if (ownerUsername != null) users.add(ownerUsername);
        users.addAll(superAdmins());
        for (String user : users) {
            messagingTemplate.convertAndSendToUser(user, destination, payload);
        }
    }

    /** Trạng thái / thông tin của 1 Agent thay đổi (REGISTER, ONLINE, OFFLINE, chất lượng mạng). */
    public void agentChanged(Agent agent) {
        String owner = agent.getAdmin() != null ? agent.getAdmin().getUsername() : null;
        sendToOwner(owner, "/queue/agents", agent);
    }

    /** Agent đã bị xóa: giao diện bỏ Agent khỏi danh sách. */
    public void agentDeleted(String agentId, String ownerUsername) {
        sendToOwner(ownerUsername, "/queue/agents", Map.of("agentId", agentId, "deleted", true));
    }

    /** Số liệu mỗi giây của 1 Agent. */
    public void metrics(String ownerUsername, String agentId, Object payload) {
        sendToOwner(ownerUsername, "/queue/metrics/" + agentId, payload);
    }

    /** Cảnh báo mới (thông báo nổi). */
    public void alert(String ownerUsername, Object alertLog) {
        sendToOwner(ownerUsername, "/queue/alerts/toast", alertLog);
    }

    /** Sự kiện nội bộ phát ra khi một Agent bị xóa. */
    public record AgentDeletedEvent(String agentId) {
    }

    /** Sự kiện nội bộ phát ra khi một Agent chuyển OFFLINE (ngắt kết nối hoặc quá thời gian heartbeat). */
    public record AgentOfflineEvent(String agentId) {
    }
}
