/** 对局聚合的 JDBC 持久化：整局在单事务内落库，历史查询在 SQL 层强制数据隔离。 */
package com.xiangqi.repository;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xiangqi.domain.Game;
import com.xiangqi.domain.Piece;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Repository
public class GameRepository {

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper = new ObjectMapper();

    public GameRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /* ---------------- 工具 ---------------- */

    public List<Map<String, Object>> query(String sql, Object... args) { return jdbc.queryForList(sql, args); }

    private String json(Object value) {
        if (value == null) return null;
        try { return mapper.writeValueAsString(value); }
        catch (Exception e) { throw new IllegalStateException("JSON 序列化失败", e); }
    }

    private <T> T parse(String text, Class<T> type, T fallback) {
        if (text == null || text.isBlank()) return fallback;
        try { return mapper.readValue(text, type); }
        catch (Exception e) { return fallback; }
    }

    private Piece[][] parseBoard(String text) {
        Piece[][] empty = new Piece[10][9];
        return parse(text, Piece[][].class, empty);
    }

    private Map<String, Integer> parseCounts(String text) {
        if (text == null || text.isBlank()) return new HashMap<>();
        try { return mapper.readValue(text, new TypeReference<Map<String, Integer>>() {}); }
        catch (Exception e) { return new HashMap<>(); }
    }

    private static Long ms(Object v) {
        if (v == null) return null;
        if (v instanceof Timestamp t) return t.getTime();
        if (v instanceof java.util.Date d) return d.getTime();
        if (v instanceof java.time.LocalDateTime ldt) return ldt.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
        if (v instanceof java.time.LocalDate ld) return ld.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
        if (v instanceof java.time.OffsetDateTime odt) return odt.toInstant().toEpochMilli();
        return ((Number) v).longValue();
    }

    private static Timestamp ts(long value) { return new Timestamp(value); }

    private static boolean boolVal(Object v) {
        if (v instanceof Boolean b) return b;
        if (v instanceof Number n) return n.intValue() != 0;
        return false;
    }

    /* ---------------- 写入 ---------------- */

    public boolean inviteCodeExists(String code) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM games WHERE invite_code = ?", Integer.class, code);
        return n != null && n > 0;
    }

    @Transactional
    public void persistGame(Game g, List<Map<String, Object>> events) {
        jdbc.update(
                "INSERT INTO games (id, invite_code, require_code, mode, status, board, initial_board, turn, halfmove_clock, "
                        + "position_counts, current_key, in_check, last_move, draw_offer, result, source, goal, "
                        + "difficulty, ai_side, creator_id, red_user_id, black_user_id, created_at, updated_at, finished_at) "
                        + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) "
                        + "ON DUPLICATE KEY UPDATE invite_code=VALUES(invite_code), require_code=VALUES(require_code), mode=VALUES(mode), status=VALUES(status), "
                        + "board=VALUES(board), initial_board=VALUES(initial_board), turn=VALUES(turn), "
                        + "halfmove_clock=VALUES(halfmove_clock), position_counts=VALUES(position_counts), "
                        + "current_key=VALUES(current_key), in_check=VALUES(in_check), last_move=VALUES(last_move), "
                        + "draw_offer=VALUES(draw_offer), result=VALUES(result), source=VALUES(source), goal=VALUES(goal), "
                        + "difficulty=VALUES(difficulty), ai_side=VALUES(ai_side), red_user_id=VALUES(red_user_id), "
                        + "black_user_id=VALUES(black_user_id), updated_at=VALUES(updated_at), finished_at=VALUES(finished_at)",
                g.id, g.inviteCode, g.requireCode ? 1 : 0, g.mode, g.status, json(g.board), json(g.initialBoard), g.turn,
                g.halfmoveClock, json(g.positionCounts), g.currentKey, g.inCheck ? 1 : 0,
                json(g.lastMove), g.drawOffer, json(g.result), g.source, g.goal, g.difficulty, g.aiSide,
                g.creatorId, g.redUserId, g.blackUserId, ts(g.createdAt), ts(g.updatedAt),
                g.finishedAt == 0 ? null : ts(g.finishedAt));

        jdbc.update("DELETE FROM game_players WHERE game_id = ?", g.id);
        for (String side : List.of("red", "black")) {
            Game.Player p = g.players.get(side);
            if (p == null) continue;
            jdbc.update("INSERT INTO game_players (game_id, side, user_id, is_ai, client_id, joined_at) VALUES (?,?,?,?,?,?)",
                    g.id, side, p.userId(), p.isAI() ? 1 : 0, p.clientId() == null ? "" : p.clientId(),
                    ts(p.joinedAt() == 0 ? g.createdAt : p.joinedAt()));
        }

        jdbc.update("DELETE FROM moves WHERE game_id = ?", g.id);
        for (Game.Move m : g.moves) {
            jdbc.update("INSERT INTO moves (game_id, move_no, side, piece, from_x, from_y, to_x, to_y, notation, captured, board_after, state_before, created_at) "
                            + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    g.id, m.n, m.side, m.piece, m.from[0], m.from[1], m.to[0], m.to[1],
                    m.notation, m.captured, json(m.boardAfter), json(m.stateBefore), ts(m.ts == 0 ? g.createdAt : m.ts));
        }

        jdbc.update("DELETE FROM messages WHERE game_id = ?", g.id);
        int seq = 0;
        for (Game.Message m : g.messages) {
            seq++;
            jdbc.update("INSERT INTO messages (game_id, seq, author, text, is_system, created_at) VALUES (?,?,?,?,?,?)",
                    g.id, seq, m.name, m.text, m.system ? 1 : 0, ts(m.ts == 0 ? g.createdAt : m.ts));
        }

        if (events != null) {
            for (Map<String, Object> ev : events) {
                Object t = ev.get("ts");
                long at = t instanceof Number n ? n.longValue() : System.currentTimeMillis();
                jdbc.update("INSERT INTO game_events (game_id, event, detail, created_at) VALUES (?,?,?,?)",
                        g.id, ev.get("event"), ev.get("detail"), ts(at));
            }
        }
    }

    @Transactional
    public void removeGame(String id) { jdbc.update("DELETE FROM games WHERE id = ?", id); }

    /* ---------------- 读取 ---------------- */

    private Game hydrate(Map<String, Object> row) {
        Game g = new Game();
        g.id = (String) row.get("id");
        g.inviteCode = (String) row.get("invite_code");
        Object rc = row.get("require_code");
        g.requireCode = rc instanceof Number n ? n.intValue() != 0 : Boolean.TRUE.equals(rc);
        g.mode = (String) row.get("mode");
        g.status = (String) row.get("status");
        g.board = parseBoard((String) row.get("board"));
        g.initialBoard = parseBoard((String) row.get("initial_board"));
        g.turn = (String) row.get("turn");
        g.halfmoveClock = ((Number) row.get("halfmove_clock")).intValue();
        g.positionCounts = parseCounts((String) row.get("position_counts"));
        g.currentKey = (String) row.get("current_key");
        Object chk = row.get("in_check");
        g.inCheck = chk instanceof Number n ? n.intValue() != 0 : Boolean.TRUE.equals(chk);
        g.lastMove = parse((String) row.get("last_move"), Game.LastMove.class, null);
        g.drawOffer = (String) row.get("draw_offer");
        g.result = parse((String) row.get("result"), new TypeReference<Map<String, Object>>() {}, null);
        g.source = (String) row.get("source");
        g.goal = (String) row.get("goal");
        g.difficulty = (String) row.get("difficulty");
        g.aiSide = (String) row.get("ai_side");
        g.creatorId = (String) row.get("creator_id");
        g.redUserId = (String) row.get("red_user_id");
        g.blackUserId = (String) row.get("black_user_id");
        g.createdAt = ms(row.get("created_at")) == null ? 0 : ms(row.get("created_at"));
        g.updatedAt = ms(row.get("updated_at")) == null ? 0 : ms(row.get("updated_at"));
        g.finishedAt = ms(row.get("finished_at")) == null ? 0 : ms(row.get("finished_at"));

        for (Map<String, Object> p : jdbc.queryForList("SELECT * FROM game_players WHERE game_id = ? ORDER BY side", g.id)) {
            g.players.put((String) p.get("side"), new Game.Player(
                    (String) p.get("user_id"),
                    boolVal(p.get("is_ai")),
                    (String) p.get("client_id"),
                    ms(p.get("joined_at")) == null ? 0 : ms(p.get("joined_at"))));
        }
        for (Map<String, Object> m : jdbc.queryForList("SELECT * FROM moves WHERE game_id = ? ORDER BY move_no", g.id)) {
            Game.Move mv = new Game.Move();
            mv.n = ((Number) m.get("move_no")).intValue();
            mv.side = (String) m.get("side");
            mv.piece = (String) m.get("piece");
            mv.from = new int[]{((Number) m.get("from_x")).intValue(), ((Number) m.get("from_y")).intValue()};
            mv.to = new int[]{((Number) m.get("to_x")).intValue(), ((Number) m.get("to_y")).intValue()};
            mv.notation = (String) m.get("notation");
            mv.captured = (String) m.get("captured");
            mv.boardAfter = parseBoard((String) m.get("board_after"));
            mv.stateBefore = parse((String) m.get("state_before"), new TypeReference<Map<String, Object>>() {}, null);
            mv.ts = ms(m.get("created_at")) == null ? 0 : ms(m.get("created_at"));
            g.moves.add(mv);
        }
        for (Map<String, Object> m : jdbc.queryForList("SELECT * FROM messages WHERE game_id = ? ORDER BY seq", g.id)) {
            Game.Message msg = new Game.Message();
            msg.name = (String) m.get("author");
            msg.text = (String) m.get("text");
            msg.system = boolVal(m.get("is_system"));
            msg.ts = ms(m.get("created_at")) == null ? 0 : ms(m.get("created_at"));
            g.messages.add(msg);
        }
        return g;
    }

    private <T> T parse(String text, TypeReference<T> type, T fallback) {
        if (text == null || text.isBlank()) return fallback;
        try { return mapper.readValue(text, type); }
        catch (Exception e) { return fallback; }
    }

    public Game getGame(String id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM games WHERE id = ? LIMIT 1", id);
        return rows.isEmpty() ? null : hydrate(rows.get(0));
    }

    public List<Game> loadActiveGames() {
        List<Game> out = new ArrayList<>();
        for (Map<String, Object> row : jdbc.queryForList(
                "SELECT * FROM games WHERE status IN ('waiting','playing') ORDER BY created_at ASC")) {
            out.add(hydrate(row));
        }
        return out;
    }

    /** 查询某用户仍在进行中（未结束）的对局，按最近更新排序，用于刷新恢复兜底。 */
    public Game activeGameForUser(String userId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM games WHERE status IN ('waiting','playing') "
                        + "AND (creator_id = ? OR red_user_id = ? OR black_user_id = ?) "
                        + "ORDER BY updated_at DESC LIMIT 1", userId, userId, userId);
        return rows.isEmpty() ? null : hydrate(rows.get(0));
    }

    /** 公开对局大厅：仅 PVP、等待中、不需要邀请码、未满 2 人；排除本人已 seated 的对局。 */
    public List<Map<String, Object>> publicLobby(String userId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT g.id, g.status, g.source, g.created_at, g.creator_id, "
                        + "(SELECT COUNT(*) FROM game_players p WHERE p.game_id = g.id) AS seats, "
                        + "(SELECT nickname FROM users u WHERE u.id = g.creator_id) AS creator_name, "
                        + "CASE WHEN g.red_user_id = ? THEN 'red' ELSE 'black' END AS creator_side "
                        + "FROM games g WHERE g.mode = 'pvp' AND g.status = 'waiting' AND g.require_code = 0 "
                        + "AND g.creator_id <> ? "
                        + "AND (g.red_user_id IS NULL OR g.red_user_id <> ?) "
                        + "AND (g.black_user_id IS NULL OR g.black_user_id <> ?) "
                        + "ORDER BY g.created_at DESC LIMIT 50", userId, userId, userId, userId);

        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> item = new HashMap<>();
            item.put("gameId", r.get("id"));
            item.put("creatorName", r.get("creator_name") == null ? r.get("creator_id") : r.get("creator_name"));
            item.put("creatorSide", r.get("creator_side"));
            item.put("source", r.get("source"));
            item.put("createdAt", ms(r.get("created_at")));
            item.put("seats", ((Number) r.get("seats")).intValue());
            out.add(item);
        }
        return out;
    }

    /** 数据隔离：只返回该用户创建或参与且已结束的对局 */
    public List<Map<String, Object>> historyForUser(String userId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT g.id, g.mode, g.source, g.goal, g.result, g.created_at, g.updated_at, "
                        + "(SELECT COUNT(*) FROM moves m WHERE m.game_id = g.id) AS move_count, "
                        + "(SELECT nickname FROM users u WHERE u.id = g.red_user_id) AS red_name, "
                        + "(SELECT nickname FROM users u WHERE u.id = g.black_user_id) AS black_name, "
                        + "(SELECT COUNT(*) FROM game_players p WHERE p.game_id = g.id AND p.is_ai = 1) AS ai_seats "
                        + "FROM games g WHERE g.status = 'finished' "
                        + "AND (g.creator_id = ? OR g.red_user_id = ? OR g.black_user_id = ?) "
                        + "ORDER BY g.updated_at DESC", userId, userId, userId);

        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> item = new HashMap<>();
            item.put("id", r.get("id"));
            item.put("mode", r.get("mode"));
            item.put("source", r.get("source"));
            item.put("goal", r.get("goal"));
            item.put("result", parse((String) r.get("result"), new TypeReference<Map<String, Object>>() {}, null));
            int ai = ((Number) r.get("ai_seats")).intValue();
            String red = (String) r.get("red_name");
            String black = (String) r.get("black_name");
            item.put("players", Map.of("red", red == null ? (ai > 0 ? "电脑" : "空位") : red,
                    "black", black == null ? (ai > 0 ? "电脑" : "空位") : black));
            item.put("moveCount", ((Number) r.get("move_count")).intValue());
            item.put("createdAt", ms(r.get("created_at")));
            item.put("updatedAt", ms(r.get("updated_at")));
            out.add(item);
        }
        return out;
    }

    public Game getFinishedGameForUser(String id, String userId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM games WHERE id = ? AND status = 'finished' "
                        + "AND (creator_id = ? OR red_user_id = ? OR black_user_id = ?) LIMIT 1",
                id, userId, userId, userId);
        return rows.isEmpty() ? null : hydrate(rows.get(0));
    }

    public Map<String, Object> stats() {
        Map<String, Object> out = new HashMap<>();
        out.put("driver", "mysql");
        out.put("version", jdbc.queryForObject("SELECT VERSION()", String.class));
        for (String table : List.of("users", "sessions", "games", "game_players", "moves", "messages", "game_events")) {
            out.put(table, jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class));
        }
        return out;
    }
}
