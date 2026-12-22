package com.pbl4.network_server.repository;

import com.pbl4.network_server.entity.MetricsHistory;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface MetricsHistoryRepository extends JpaRepository<MetricsHistory, Long> {
    
    // 1. Truy vấn lịch sử metrics của 1 agent trong khoảng thời gian để vẽ biểu đồ
    List<MetricsHistory> findByAgentAgentIdAndTimestampBetweenOrderByTimestampAsc(
            String agentId, LocalDateTime start, LocalDateTime end);

    // 2. Lấy 20 bản ghi mới nhất của 1 Agent 
    List<MetricsHistory> findTop20ByAgentAgentIdOrderByTimestampDesc(String agentId);

    // 3. Lấy 1 bản ghi mới nhất trong CSDL của 1 Agent
    Optional<MetricsHistory> findTopByAgentAgentIdOrderByTimestampDesc(String agentId);

    // 4. Số bản ghi trong khoảng thời gian (để quyết định có cần gom điểm không)
    long countByAgentAgentIdAndTimestampBetween(String agentId, LocalDateTime start, LocalDateTime end);

    // 5. Gom số liệu theo từng khoảng `bucket` giây tính từ `start` (trung bình mỗi khoảng),
    //    dùng khi tra cứu khoảng thời gian dài để không trả về hàng trăm nghìn dòng
    @Query(value = "SELECT FLOOR(TIMESTAMPDIFF(SECOND, :start, m.timestamp) / :bucket) AS b, " +
            "AVG(m.rx_rate), AVG(m.tx_rate), AVG(m.rx_packet_rate), AVG(m.tx_packet_rate), " +
            "AVG(m.latency), AVG(m.packet_loss) " +
            "FROM metrics_history m WHERE m.agent_id = :agentId AND m.timestamp BETWEEN :start AND :end " +
            "GROUP BY b ORDER BY b", nativeQuery = true)
    List<Object[]> aggregateByBucket(@Param("agentId") String agentId, @Param("start") LocalDateTime start,
                                     @Param("end") LocalDateTime end, @Param("bucket") long bucketSeconds);

    // 6. Xóa tất cả bản ghi của 1 Agent bằng MỘT câu lệnh (cách sinh tự động của Spring xóa từng dòng một)
    @org.springframework.data.jpa.repository.Modifying
    @Query("DELETE FROM MetricsHistory m WHERE m.agent.agentId = :agentId")
    int deleteByAgentAgentId(@Param("agentId") String agentId);

    // 7. Dọn số liệu cũ theo từng lô (tránh khóa bảng lâu)
    @org.springframework.transaction.annotation.Transactional
    @org.springframework.data.jpa.repository.Modifying
    @Query(value = "DELETE FROM metrics_history WHERE timestamp < :before LIMIT 5000", nativeQuery = true)
    int deleteOlderThan(@Param("before") LocalDateTime before);
}