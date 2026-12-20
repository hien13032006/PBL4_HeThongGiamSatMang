package com.pbl4.network_server.repository;

import com.pbl4.network_server.entity.AlertThreshold;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface AlertThresholdRepository extends JpaRepository<AlertThreshold, Long> {
    Optional<AlertThreshold> findByAdminId(Long adminId);
    Optional<AlertThreshold> findByAdminUsername(String username);
}
