package com.pbl4.network_server.repository;

import com.pbl4.network_server.entity.Agent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface AgentRepository extends JpaRepository<Agent, String> {
    List<Agent> findByStatus(String status);

    // Lấy danh sách Agent ONLINE nhưng quá thời gian chỉ định không gửi dữ liệu
    List<Agent> findByStatusAndLastSeenBefore(String status, LocalDateTime thresholdTime);

    // Tìm Agent theo địa chỉ MAC
    Optional<Agent> findByMacAddress(String macAddress);

    // Lấy id chủ sở hữu mà không cần nạp cả đối tượng Admin (dùng ở luồng TCP)
    @org.springframework.data.jpa.repository.Query("SELECT a.admin.id FROM Agent a WHERE a.agentId = :agentId")
    Optional<Long> findAdminIdByAgentId(@org.springframework.data.repository.query.Param("agentId") String agentId);

    // Lấy danh sách Agent thuộc quyền quản lý của một Admin cụ thể
    List<Agent> findByAdminUsername(String username);

    // Kiểm tra quyền sở hữu trước khi xem lịch sử / xóa (kiểu ID là String)
    Optional<Agent> findByAgentIdAndAdminUsername(String agentId, String username);
}
