package com.pbl4.network_server.controller;

import com.pbl4.network_server.entity.Admin;
import com.pbl4.network_server.repository.AdminRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/auth")
@CrossOrigin(origins = "*")
public class AuthController {

    @Autowired
    private AdminRepository adminRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @PostMapping("/register")
    public ResponseEntity<?> register(@RequestBody Map<String, String> body) {
        String username = body.get("username");
        String password = body.get("password");
        String fullName = body.get("fullName");

        if (username == null || username.isBlank() || password == null || password.isBlank()) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "Username và password không được để trống!"));
        }

        if (adminRepository.findByUsername(username.trim()).isPresent()) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("error", "Tên đăng nhập đã tồn tại!"));
        }

        Admin admin = Admin.builder()
                .username(username.trim())
                .password(passwordEncoder.encode(password))
                .fullName(fullName != null && !fullName.isBlank() ? fullName.trim() : username.trim())
                .role("ADMIN")
                .agentToken(UUID.randomUUID().toString().replace("-", ""))
                .build();

        Admin saved = adminRepository.save(admin);

        return ResponseEntity.ok(Map.of(
                "message", "Đăng ký tài khoản thành công!",
                "username", saved.getUsername(),
                "agentToken", saved.getAgentToken()
        ));
    }
}
