package com.pbl4.network_server.repository;

import com.pbl4.network_server.entity.AlertLog;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface AlertLogRepository extends JpaRepository<AlertLog, Long> {
    // Lấy 50 log cảnh báo mới nhất sắp xếp theo thời gian giảm dần
    List<AlertLog> findTop50ByOrderByCreatedAtDesc();
    List<AlertLog> findTop50ByAdminIdOrderByCreatedAtDesc(Long adminId);

    @org.springframework.transaction.annotation.Transactional
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("DELETE FROM AlertLog l WHERE l.agentId = :agentId")
    int deleteByAgentId(@org.springframework.data.repository.query.Param("agentId") String agentId);

    // Gán chủ sở hữu cho các cảnh báo cũ (trước khi có cột admin_id)
    @org.springframework.transaction.annotation.Transactional
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query(value = "UPDATE alert_logs SET admin_id = (SELECT g.admin_id FROM agents g WHERE g.agent_id = alert_logs.agent_id) WHERE admin_id IS NULL", nativeQuery = true)
    int backfillAdminIds();
    Optional<AlertLog> findFirstByAgentIdOrderByCreatedAtDesc(String agentId);
}