/** 用户与会话的 JDBC 访问 */
package com.xiangqi.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.util.List;
import java.util.Map;

@Repository
public class UserRepository {

    private final JdbcTemplate jdbc;

    public UserRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** 账号唯一由主键 ID 定位；用户名全局唯一、仅作展示（唯一索引兜底）。 */
    public Map<String, Object> findById(String id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM users WHERE id = ? LIMIT 1", id);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public void insert(String id, String username, String nickname, String passwordKey,
                       String hash, String salt, long createdAt) {
        jdbc.update("INSERT INTO users (id, username, nickname, password_key, password_hash, salt, "
                        + "created_at, updated_at, last_login_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, username, nickname, passwordKey, hash, salt,
                new Timestamp(createdAt), new Timestamp(createdAt), new Timestamp(createdAt));
    }

    /** 用户名是否已被占用（唯一展示名，注册场景校验）。 */
    public boolean usernameExists(String username) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE username = ?", Integer.class, username);
        return n != null && n > 0;
    }

    /** 用户名是否被「其他」用户占用（改昵称场景校验，排除自己当前 ID）。 */
    public boolean usernameExistsForOther(String username, String userId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE username = ? AND id <> ?",
                Integer.class, username, userId);
        return n != null && n > 0;
    }

    public void updateNickname(String id, String nickname) {
        jdbc.update("UPDATE users SET username = ?, nickname = ?, updated_at = NOW(3) WHERE id = ?",
                nickname, nickname, id);
    }

    public void touchLogin(String id) {
        jdbc.update("UPDATE users SET last_login_at = NOW(3) WHERE id = ?", id);
    }

    public void createSession(String token, String userId, long expiresAt) {
        jdbc.update("INSERT INTO sessions (token, user_id, created_at, expires_at) VALUES (?, ?, NOW(3), ?)",
                token, userId, new Timestamp(expiresAt));
    }

    public Map<String, Object> findSessionUser(String token) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT s.token, s.expires_at, u.id, u.nickname, u.created_at FROM sessions s "
                        + "JOIN users u ON u.id = s.user_id WHERE s.token = ? AND s.expires_at > NOW(3) LIMIT 1",
                token);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public void deleteSession(String token) {
        jdbc.update("DELETE FROM sessions WHERE token = ?", token);
    }

    public void purgeExpiredSessions() {
        jdbc.update("DELETE FROM sessions WHERE expires_at <= NOW(3)");
    }
}
