package com.pbl4.network_server.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Hibernate (ddl-auto=update) chỉ thêm cột mới, không nới độ dài cột cũ.
 * Lớp này nới admins.username lên 254 ký tự cho các DB tạo từ bản cũ (50 ký tự),
 * để đăng nhập Google bằng email dài không bị lỗi. Chạy một lần, các lần sau bỏ qua.
 */
@Component
public class SchemaUpgrade {

    private static final Logger log = LoggerFactory.getLogger(SchemaUpgrade.class);

    private final JdbcTemplate jdbc;

    public SchemaUpgrade(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void widenUsernameColumn() {
        try {
            Long len = jdbc.queryForObject(
                    "SELECT CHARACTER_MAXIMUM_LENGTH FROM information_schema.COLUMNS " +
                    "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'admins' AND COLUMN_NAME = 'username'",
                    Long.class);
            if (len != null && len < 254) {
                jdbc.execute("ALTER TABLE admins MODIFY username VARCHAR(254) NOT NULL");
                log.info("Đã nới cột admins.username từ {} lên 254 ký tự", len);
            }
        } catch (Exception e) {
            log.warn("Không nới được cột admins.username: {}", e.getMessage());
        }
    }
}
