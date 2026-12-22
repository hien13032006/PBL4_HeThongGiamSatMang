package com.pbl4.network_server.config;

import com.pbl4.network_server.entity.Admin;
import com.pbl4.network_server.repository.AdminRepository;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

@Configuration
@EnableWebSecurity
public class SecurityConfig {

    // Độ dài tối đa của email (RFC 5321) = độ dài cột admins.username
    public static final int EMAIL_MAX = 254;

    @Autowired
    private AdminRepository adminRepository;

    @Autowired
    private AttemptLimiter limiter;

    private final SecurityContextRepository securityContextRepository = new HttpSessionSecurityContextRepository();

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    // Xác thực đăng nhập form từ bảng admins trong MySQL
    @Bean
    public UserDetailsService userDetailsService() {
        return username -> adminRepository.findByUsername(username)
                .map(admin -> User.builder()
                        .username(admin.getUsername())
                        .password(admin.getPassword()) // Mật khẩu đã mã hóa BCrypt
                        .roles(admin.getRole())        // Tự động gắn tiền tố ROLE_
                        .build())
                .orElseThrow(() -> new UsernameNotFoundException("Không tìm thấy tài khoản: " + username));
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        // CSRF: token nằm trong cookie XSRF-TOKEN (JS đọc được), trang gửi lại qua header X-XSRF-TOKEN
        // (js/csrf.js tự gắn cho mọi fetch) hoặc trường ẩn _csrf (form đăng nhập).
        // Đặt tên thuộc tính = null để token được nạp ở mọi request, nhờ đó cookie luôn có sẵn.
        CsrfTokenRequestAttributeHandler csrfHandler = new CsrfTokenRequestAttributeHandler();
        csrfHandler.setCsrfRequestAttributeName(null);

        http
            .csrf(csrf -> csrf
                .csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse())
                .csrfTokenRequestHandler(csrfHandler)
                // SockJS gửi khung dữ liệu bằng POST; kênh này chỉ nhận dữ liệu, đã yêu cầu đăng nhập
                .ignoringRequestMatchers("/ws-network-monitor/**")
            )
            .addFilterBefore(new LoginLockFilter(), UsernamePasswordAuthenticationFilter.class)
            .authorizeHttpRequests(auth -> auth
                .requestMatchers(
                    "/login.html",
                    "/register.html",
                    "/api/auth/register",
                    "/error",   // để lỗi trả về đúng mã (400/500) thay vì bị chuyển sang trang đăng nhập
                    "/css/**", "/js/**", "/images/**"
                ).permitAll()
                .anyRequest().authenticated()
            )
            .formLogin(form -> form
                .loginPage("/login.html")
                .loginProcessingUrl("/login")
                .successHandler((request, response, authentication) -> {
                    limiter.reset(AttemptLimiter.loginUserKey(authentication.getName()));
                    response.sendRedirect("/");
                })
                .failureHandler((request, response, exception) -> {
                    String userKey = AttemptLimiter.loginUserKey(request.getParameter("username"));
                    String ipKey = AttemptLimiter.loginIpKey(request.getRemoteAddr());
                    limiter.record(userKey);
                    limiter.record(ipKey);
                    long wait = lockSeconds(userKey, ipKey);
                    response.sendRedirect(wait > 0 ? "/login.html?locked=" + wait : "/login.html?error=true");
                })
                .permitAll()
            )
            .oauth2Login(oauth2 -> oauth2
                .loginPage("/login.html")
                // Người dùng huỷ ở trang Google hoặc Google báo lỗi
                .failureUrl("/login.html?error=google")
                .successHandler((request, response, authentication) -> {
                    OAuth2User oAuth2User = (OAuth2User) authentication.getPrincipal();
                    String email = oAuth2User.getAttribute("email");
                    String name = oAuth2User.getAttribute("name");
                    Object verified = oAuth2User.getAttribute("email_verified");

                    // Chỉ chấp nhận email đã được Google xác minh và vừa cột username
                    if (email == null || email.isBlank() || email.length() > EMAIL_MAX
                            || !(Boolean.TRUE.equals(verified) || "true".equalsIgnoreCase(String.valueOf(verified)))) {
                        rejectLogin(request, response);
                        return;
                    }
                    email = email.trim().toLowerCase();

                    // Tên đăng nhập tự đăng ký không được chứa '@', nên tài khoản có username = email
                    // chắc chắn là tài khoản Google, không thể bị người khác đăng ký chiếm trước.
                    Admin admin;
                    try {
                        admin = findOrCreateGoogleAdmin(email, name);
                    } catch (RuntimeException ex) {
                        rejectLogin(request, response);
                        return;
                    }

                    UsernamePasswordAuthenticationToken newAuth =
                        new UsernamePasswordAuthenticationToken(
                            admin.getUsername(),
                            null,
                            List.of(new SimpleGrantedAuthority("ROLE_" + admin.getRole()))
                        );
                    // Thay phiên OAuth2 (tên = mã "sub" của Google) bằng phiên mang username = email
                    // và LƯU vào session; nếu chỉ đặt vào SecurityContextHolder thì Spring Security 6
                    // không lưu lại, các request sau vẫn dùng phiên gốc nên không tìm thấy Admin.
                    SecurityContext context = SecurityContextHolder.createEmptyContext();
                    context.setAuthentication(newAuth);
                    SecurityContextHolder.setContext(context);
                    securityContextRepository.saveContext(context, request, response);

                    response.sendRedirect("/");
                })
            )
            .logout(logout -> logout
                .logoutUrl("/logout")   // khi bật CSRF, đăng xuất phải là POST kèm token
                .logoutSuccessUrl("/login.html?logout=true")
                .permitAll()
            );

        return http.build();
    }

    private Admin findOrCreateGoogleAdmin(String email, String name) {
        return adminRepository.findByUsername(email).orElseGet(() -> {
            String fullName = (name != null && !name.isBlank()) ? name.trim() : email;
            if (fullName.length() > 100) fullName = fullName.substring(0, 100);
            try {
                return adminRepository.save(Admin.builder()
                        .username(email)
                        .password(passwordEncoder().encode(UUID.randomUUID().toString()))
                        .fullName(fullName)
                        .role("ADMIN")
                        .agentToken(UUID.randomUUID().toString().replace("-", ""))
                        .build());
            } catch (DataIntegrityViolationException e) {
                // Hai lần đăng nhập Google cùng lúc: lần kia đã tạo tài khoản trước
                return adminRepository.findByUsername(email).orElseThrow(() -> e);
            }
        });
    }

    private static void rejectLogin(HttpServletRequest request, HttpServletResponse response) throws IOException {
        SecurityContextHolder.clearContext();
        HttpSession session = request.getSession(false);
        if (session != null) session.invalidate();
        response.sendRedirect("/login.html?error=google");
    }

    private long lockSeconds(String userKey, String ipKey) {
        return Math.max(
                limiter.blockedSeconds(userKey, AttemptLimiter.LOGIN_MAX_PER_USER, AttemptLimiter.LOGIN_WINDOW_MS),
                limiter.blockedSeconds(ipKey, AttemptLimiter.LOGIN_MAX_PER_IP, AttemptLimiter.LOGIN_WINDOW_MS));
    }

    // Chặn POST /login khi tài khoản hoặc IP đang bị khoá tạm vì nhập sai quá nhiều lần.
    // Không đăng ký thành bean để Spring Boot không gắn nó thêm lần nữa vào chuỗi filter của servlet.
    private class LoginLockFilter extends OncePerRequestFilter {
        @Override
        protected boolean shouldNotFilter(HttpServletRequest request) {
            return !("POST".equals(request.getMethod()) && "/login".equals(request.getServletPath()));
        }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            long wait = lockSeconds(AttemptLimiter.loginUserKey(request.getParameter("username")),
                                    AttemptLimiter.loginIpKey(request.getRemoteAddr()));
            if (wait > 0) {
                response.sendRedirect("/login.html?locked=" + wait);
                return;
            }
            chain.doFilter(request, response);
        }
    }
}
