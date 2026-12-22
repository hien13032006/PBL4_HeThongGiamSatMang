package com.pbl4.network_server.controller;

import com.pbl4.network_server.config.AttemptLimiter;
import com.pbl4.network_server.entity.Admin;
import com.pbl4.network_server.repository.AdminRepository;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private static final int USERNAME_MAX = 50;
    private static final int FULLNAME_MAX = 100;
    private static final int PASSWORD_MIN = 8;
    private static final int PASSWORD_MAX_BYTES = 72; // BCrypt chỉ dùng 72 byte đầu
    // Không cho phép '@': tên chứa '@' (email) dành riêng cho tài khoản đăng nhập bằng Google,
    // tránh việc đăng ký trước một email của người khác để chiếm tài khoản Google của họ.
    private static final Pattern USERNAME_PATTERN = Pattern.compile("^[A-Za-z0-9._-]{3,50}$");
    private static final Pattern HAS_LETTER = Pattern.compile("\\p{L}");
    private static final Pattern HAS_DIGIT = Pattern.compile("\\d");

    private static final String TEMP_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz";
    private static final String TEMP_DIGITS = "23456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    @Autowired
    private AdminRepository adminRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private AttemptLimiter limiter;

    @PostMapping("/register")
    public ResponseEntity<?> register(@RequestBody Map<String, String> body, HttpServletRequest request) {
        String ipKey = "register-ip:" + request.getRemoteAddr();
        long wait = limiter.blockedSeconds(ipKey, AttemptLimiter.REGISTER_MAX_PER_IP, AttemptLimiter.REGISTER_WINDOW_MS);
        if (wait > 0) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(Map.of("error", "Bạn đã thử đăng ký quá nhiều lần. Vui lòng thử lại sau " + formatWait(wait) + "."));
        }
        limiter.record(ipKey);

        String username = body.get("username") != null ? body.get("username").trim() : "";
        String password = body.get("password") != null ? body.get("password") : "";
        String fullName = body.get("fullName") != null ? body.get("fullName").trim() : "";

        if (username.isEmpty() || password.isEmpty()) {
            return badRequest("Tên đăng nhập và mật khẩu không được để trống!");
        }
        if (!USERNAME_PATTERN.matcher(username).matches()) {
            return badRequest("Tên đăng nhập dài 3–" + USERNAME_MAX
                    + " ký tự, chỉ gồm chữ không dấu, số và các ký tự . _ - (không dùng email; "
                    + "muốn dùng email hãy chọn Đăng nhập bằng Google)");
        }
        String pwError = checkPassword(password);
        if (pwError != null) {
            return badRequest(pwError);
        }
        if (fullName.length() > FULLNAME_MAX) {
            return badRequest("Họ và tên không được dài quá " + FULLNAME_MAX + " ký tự!");
        }

        if (adminRepository.findByUsername(username).isPresent()) {
            return usernameTaken();
        }

        Admin admin = Admin.builder()
                .username(username)
                .password(passwordEncoder.encode(password))
                .fullName(!fullName.isEmpty() ? fullName : username)
                .role("ADMIN")
                .agentToken(UUID.randomUUID().toString().replace("-", ""))
                .build();

        Admin saved;
        try {
            saved = adminRepository.save(admin);
        } catch (DataIntegrityViolationException e) {
            // Hai người đăng ký cùng một tên đúng cùng lúc: ràng buộc unique của DB chặn người thứ hai
            return usernameTaken();
        }

        return ResponseEntity.ok(Map.of(
                "message", "Đăng ký tài khoản thành công!",
                "username", saved.getUsername(),
                "agentToken", saved.getAgentToken()
        ));
    }

    // Thông tin tài khoản đang đăng nhập (kể cả tài khoản Google) để xem lại Agent Token
    @GetMapping("/me")
    public ResponseEntity<?> me(Authentication auth) {
        if (auth == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return adminRepository.findByUsername(auth.getName())
                .<ResponseEntity<?>>map(a -> ResponseEntity.ok(Map.of(
                        "username", a.getUsername(),
                        "fullName", a.getFullName() != null ? a.getFullName() : a.getUsername(),
                        "role", a.getRole(),
                        "google", isGoogleAccount(a),
                        "agentToken", a.getAgentToken())))
                .orElseGet(() -> notFound());
    }

    // Cấp Agent Token mới (khi token cũ bị lộ). Các Agent đã đăng ký vẫn thuộc tài khoản này,
    // nhưng lần kết nối sau chúng phải dùng token mới, token cũ bị từ chối.
    @PostMapping("/token/rotate")
    public ResponseEntity<?> rotateToken(Authentication auth) {
        if (auth == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return adminRepository.findByUsername(auth.getName())
                .<ResponseEntity<?>>map(a -> {
                    a.setAgentToken(UUID.randomUUID().toString().replace("-", ""));
                    adminRepository.save(a);
                    return ResponseEntity.ok(Map.of("agentToken", a.getAgentToken()));
                })
                .orElseGet(() -> notFound());
    }

    // Đổi mật khẩu của chính mình (phải nhập đúng mật khẩu hiện tại)
    @PostMapping("/password")
    public ResponseEntity<?> changePassword(@RequestBody Map<String, String> body, Authentication auth) {
        if (auth == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        Admin admin = adminRepository.findByUsername(auth.getName()).orElse(null);
        if (admin == null) return notFound();
        if (isGoogleAccount(admin)) {
            return badRequest("Tài khoản Google đăng nhập bằng Google, không dùng mật khẩu riêng.");
        }

        String key = "password-user:" + admin.getUsername().toLowerCase();
        long wait = limiter.blockedSeconds(key, AttemptLimiter.PASSWORD_MAX_PER_USER, AttemptLimiter.PASSWORD_WINDOW_MS);
        if (wait > 0) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(Map.of("error", "Nhập sai mật khẩu hiện tại quá nhiều lần. Thử lại sau " + formatWait(wait) + "."));
        }

        String current = body.getOrDefault("currentPassword", "");
        String next = body.getOrDefault("newPassword", "");
        if (current == null || !passwordEncoder.matches(current, admin.getPassword())) {
            limiter.record(key);
            return badRequest("Mật khẩu hiện tại không đúng!");
        }
        String pwError = checkPassword(next == null ? "" : next);
        if (pwError != null) return badRequest(pwError);
        if (next.equals(current)) return badRequest("Mật khẩu mới phải khác mật khẩu hiện tại!");

        admin.setPassword(passwordEncoder.encode(next));
        adminRepository.save(admin);
        limiter.reset(key);
        return ResponseEntity.ok(Map.of("message", "Đã đổi mật khẩu."));
    }

    // Quên mật khẩu: hệ thống không gửi email nên quản trị viên cấp cao (SUPER_ADMIN) đặt lại
    // mật khẩu tạm cho tài khoản đó, người dùng đăng nhập bằng mật khẩu tạm rồi tự đổi.
    @PostMapping("/admin/reset-password")
    public ResponseEntity<?> resetPassword(@RequestBody Map<String, String> body, Authentication auth) {
        if (auth == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        Admin me = adminRepository.findByUsername(auth.getName()).orElse(null);
        if (me == null || !"SUPER_ADMIN".equals(me.getRole())) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("error", "Chỉ quản trị viên cấp cao mới được đặt lại mật khẩu."));
        }
        String username = body.get("username") != null ? body.get("username").trim() : "";
        Admin target = adminRepository.findByUsername(username).orElse(null);
        if (target == null) return notFound();
        if (isGoogleAccount(target)) {
            return badRequest("Tài khoản Google không dùng mật khẩu riêng, chỉ cần đăng nhập bằng Google.");
        }

        String temp = generateTempPassword();
        target.setPassword(passwordEncoder.encode(temp));
        adminRepository.save(target);
        limiter.reset(AttemptLimiter.loginUserKey(target.getUsername())); // mở khoá nếu đang bị khoá
        return ResponseEntity.ok(Map.of("username", target.getUsername(), "temporaryPassword", temp));
    }

    // Tài khoản tạo qua Google có username = email (tài khoản tự đăng ký không được chứa '@')
    private static boolean isGoogleAccount(Admin a) {
        return a.getUsername() != null && a.getUsername().contains("@");
    }

    private static String checkPassword(String p) {
        if (p.length() < PASSWORD_MIN) {
            return "Mật khẩu phải có ít nhất " + PASSWORD_MIN + " ký tự!";
        }
        if (p.getBytes(StandardCharsets.UTF_8).length > PASSWORD_MAX_BYTES) {
            return "Mật khẩu quá dài (tối đa 72 ký tự không dấu)!";
        }
        if (!HAS_LETTER.matcher(p).find() || !HAS_DIGIT.matcher(p).find()) {
            return "Mật khẩu phải có cả chữ và số!";
        }
        return null;
    }

    private static String generateTempPassword() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 8; i++) sb.append(TEMP_CHARS.charAt(RANDOM.nextInt(TEMP_CHARS.length())));
        for (int i = 0; i < 2; i++) sb.append(TEMP_DIGITS.charAt(RANDOM.nextInt(TEMP_DIGITS.length())));
        return sb.toString();
    }

    private static String formatWait(long seconds) {
        return seconds >= 60 ? ((seconds + 59) / 60) + " phút" : seconds + " giây";
    }

    private static ResponseEntity<?> usernameTaken() {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", "Tên đăng nhập đã tồn tại!"));
    }

    private static ResponseEntity<?> notFound() {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Không tìm thấy tài khoản"));
    }

    private ResponseEntity<?> badRequest(String message) {
        return ResponseEntity.badRequest().body(Map.of("error", message));
    }
}
