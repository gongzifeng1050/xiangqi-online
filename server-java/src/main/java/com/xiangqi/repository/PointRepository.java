/** 积分余额与事件流水的 JDBC 访问。消费幂等依赖 point_events 主键冲突。 */
package com.xiangqi.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.util.List;
import java.util.Map;

@Repository
public class PointRepository {

    private final JdbcTemplate jdbc;

    public PointRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** 读取积分余额与统计；无记录时全部返回 0。 */
    public Map<String, Object> findPoints(String userId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT points, total_signin, wins, draws, losses FROM user_points WHERE user_id = ?", userId);
        if (rows.isEmpty()) return Map.of("points", 0, "totalSignin", 0,
                "wins", 0, "draws", 0, "losses", 0);
        Map<String, Object> row = rows.get(0);
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("points", num(row.get("points")));
        out.put("totalSignin", num(row.get("total_signin")));
        out.put("wins", num(row.get("wins")));
        out.put("draws", num(row.get("draws")));
        out.put("losses", num(row.get("losses")));
        return out;
    }

    private static int num(Object v) { return v instanceof Number n ? n.intValue() : 0; }

    /** 积分排行榜：按余额降序取前 N 名，积分相同则胜局多者优先，最后按用户ID保证稳定。
     *  展示名取 users.nickname（可修改的展示名），只统计已有积分记录的用户。 */
    public List<Map<String, Object>> leaderboard(int limit) {
        return jdbc.queryForList(
                "SELECT p.user_id AS userId, u.nickname AS nickname, p.points AS points, "
                        + "p.wins AS wins, p.draws AS draws, p.losses AS losses "
                        + "FROM user_points p JOIN users u ON p.user_id = u.id "
                        + "ORDER BY p.points DESC, p.wins DESC, p.user_id ASC LIMIT ?", limit);
    }

    /** 记录事件（pending）。返回 1 表示新事件，0 表示重复（幂等命中）。 */
    public int insertEvent(String eventId, String userId, String eventType, int delta, long createdAt) {
        return jdbc.update("INSERT IGNORE INTO point_events (event_id, user_id, event_type, delta, status, created_at) "
                        + "VALUES (?, ?, ?, ?, 'pending', ?)",
                eventId, userId, eventType, delta, new Timestamp(createdAt));
    }

    /** 应用积分：按事件类型更新余额与对应统计列。由 insertEvent==1 的消费者调用。 */
    public void applyPoints(String userId, String eventType, int delta) {
        String statCol = switch (eventType) {
            case "signin" -> "total_signin";
            case "game_win" -> "wins";
            case "game_draw" -> "draws";
            case "game_loss" -> "losses";
            default -> null;
        };
        if (statCol == null) {
            jdbc.update("INSERT INTO user_points (user_id, points, version) VALUES (?, ?, 1) "
                            + "ON DUPLICATE KEY UPDATE points = points + ?, version = version + 1",
                    userId, Math.max(delta, 0), delta);
            return;
        }
        jdbc.update("INSERT INTO user_points (user_id, points, " + statCol + ", version) VALUES (?, ?, 1, 1) "
                        + "ON DUPLICATE KEY UPDATE points = points + ?, " + statCol + " = " + statCol + " + 1, "
                        + "version = version + 1",
                userId, Math.max(delta, 0), delta);
    }

    /** 标记事件已应用。 */
    public void markApplied(String eventId) {
        jdbc.update("UPDATE point_events SET status = 'applied', applied_at = NOW(3) WHERE event_id = ?", eventId);
    }

    /** 回源 MySQL 判断某确定性事件是否已存在（签到/结算幂等的真值判断）。 */
    public boolean eventExists(String eventId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM point_events WHERE event_id = ?", Integer.class, eventId);
        return n != null && n > 0;
    }

    /** 按确定性前缀查当日签到事件是否存在，供 Redis 故障降级时用。eventId = signin:<用户>:<日期> */
    public boolean signinExists(String userId, String date) {
        return eventExists("signin:" + userId + ":" + date);
    }
}
