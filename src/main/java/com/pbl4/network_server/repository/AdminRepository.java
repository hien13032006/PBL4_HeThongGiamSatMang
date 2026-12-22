package com.pbl4.network_server.repository;

import com.pbl4.network_server.entity.Admin;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface AdminRepository extends JpaRepository<Admin, Long> {
    Optional<Admin> findByUsername(String username);
    Optional<Admin> findByAgentToken(String agentToken);
    java.util.List<Admin> findByRole(String role);
}
