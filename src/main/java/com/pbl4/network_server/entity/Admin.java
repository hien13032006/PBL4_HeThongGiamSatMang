package com.pbl4.network_server.entity;

import jakarta.persistence.*;
import lombok.*;

@Entity
@Table(name = "admins")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Admin {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 50)
    private String username;

    @Column(nullable = false, length = 255)
    private String password; // Lưu mật khẩu đã mã hóa BCrypt

    @Column(name = "full_name", length = 100)
    private String fullName;

    @Column(nullable = false, length = 20)
    private String role; // "SUPER_ADMIN" hoặc "ADMIN"

    @Column(name = "agent_token", nullable = false, unique = true, length = 64)
    private String agentToken;
}
