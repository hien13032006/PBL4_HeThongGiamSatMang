package com.pbl4.network_server.config;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Đếm số lần thử (đăng nhập sai, đăng ký, đổi mật khẩu sai...) trong một khoảng thời gian trượt,
 * để chặn dò mật khẩu và tạo tài khoản rác hàng loạt. Lưu trong bộ nhớ, khởi động lại Server thì xoá.
 */
@Component
public class AttemptLimiter {

    // Đăng nhập sai: 5 lần / tài khoản và 20 lần / địa chỉ IP trong 5 phút
    public static final int LOGIN_MAX_PER_USER = 5;
    public static final int LOGIN_MAX_PER_IP = 20;
    public static final long LOGIN_WINDOW_MS = 5 * 60_000L;
    // Đăng ký: 10 lần / IP trong 10 phút
    public static final int REGISTER_MAX_PER_IP = 10;
    public static final long REGISTER_WINDOW_MS = 10 * 60_000L;
    // Nhập sai mật khẩu hiện tại khi đổi mật khẩu: 5 lần / tài khoản trong 5 phút
    public static final int PASSWORD_MAX_PER_USER = 5;
    public static final long PASSWORD_WINDOW_MS = 5 * 60_000L;

    private static final long MAX_WINDOW_MS = 10 * 60_000L;

    private final Map<String, Deque<Long>> attempts = new ConcurrentHashMap<>();

    /** Số giây còn phải chờ nếu khoá {@code key} đã đủ {@code max} lần thử trong {@code windowMs}, ngược lại 0. */
    public long blockedSeconds(String key, int max, long windowMs) {
        Deque<Long> q = attempts.get(key);
        if (q == null) return 0;
        long now = System.currentTimeMillis();
        synchronized (q) {
            prune(q, now, windowMs);
            if (q.size() < max) return 0;
            long oldest = q.peekFirst();
            return Math.max(1, (oldest + windowMs - now + 999) / 1000);
        }
    }

    public void record(String key) {
        long now = System.currentTimeMillis();
        Deque<Long> q = attempts.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (q) {
            prune(q, now, MAX_WINDOW_MS);
            q.addLast(now);
        }
    }

    public void reset(String key) {
        attempts.remove(key);
    }

    private static void prune(Deque<Long> q, long now, long windowMs) {
        while (!q.isEmpty() && q.peekFirst() <= now - windowMs) q.pollFirst();
    }

    // Dọn các khoá đã hết hạn để bộ nhớ không tăng mãi
    @Scheduled(fixedRate = 10 * 60_000L)
    public void cleanup() {
        long now = System.currentTimeMillis();
        attempts.entrySet().removeIf(e -> {
            synchronized (e.getValue()) {
                prune(e.getValue(), now, MAX_WINDOW_MS);
                return e.getValue().isEmpty();
            }
        });
    }

    public static String loginUserKey(String username) {
        return "login-user:" + (username == null ? "" : username.trim().toLowerCase());
    }

    public static String loginIpKey(String ip) {
        return "login-ip:" + ip;
    }
}
