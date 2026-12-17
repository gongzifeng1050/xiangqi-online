/** 对局业务服务：内存镜像 + 事务落库 + SSE + AI 托管 + 提示。 */
package com.xiangqi.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xiangqi.domain.Game;
import com.xiangqi.domain.Piece;
import com.xiangqi.repository.GameRepository;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

@Service
public class GameService {

    private static final String CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final Map<String, String> REASON_LABEL = Map.of(
            "checkmate", "将死", "stalemate", "困毙（无棋可走）", "resign", "认输",
            "draw-agreement", "双方同意和棋", "sixty-move", "60 回合无吃子且无兵卒移动",
            "repetition", "同一局面出现三次", "insufficient-material", "子力不足，无法将死");

    private final GameRepository repo;
    private final PointService pointService;
    private final ObjectMapper mapper = new ObjectMapper();
    private final SecureRandom random = new SecureRandom();
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2);

    private final Map<String, Game> games = new ConcurrentHashMap<>();
    private final Map<String, Map<SseEmitter, String>> subscribers = new ConcurrentHashMap<>();
    private final Map<String, ScheduledFuture<?>> aiTimers = new ConcurrentHashMap<>();
    private final Map<String, Object> locks = new ConcurrentHashMap<>();

    public GameService(GameRepository repo, PointService pointService) {
        this.repo = repo;
        this.pointService = pointService;
    }

    @PostConstruct
    public void init() {
        List<Game> active = repo.loadActiveGames();
        for (Game g : active) games.put(g.id, g);
        System.out.println("[启动] MySQL 已装载活动对局 " + active.size() + " 局");
        for (Game g : active) {
            if ("playing".equals(g.status) && "pve".equals(g.mode) && g.turn.equals(g.aiSide)) scheduleAI(g.id);
        }
    }

    /* ---------------- 权限与工具 ---------------- */

    private Object lock(String gameId) { return locks.computeIfAbsent(gameId, k -> new Object()); }

    public Game own(String gameId, String userId) {
        Game g = games.get(gameId);
        if (g == null) g = repo.getGame(gameId);
        if (g == null) throw ApiException.notFound("对局不存在");
        if (!g.canAccess(userId)) throw ApiException.forbidden("无权访问该对局");
        return g;
    }

    private String actor(Game g, String userId) {
        String side = g.sideOf(userId);
        if (side == null) throw ApiException.forbidden("你不是该对局的棋手");
        return side;
    }

    public Game publicState(Game g, String userId) { return g.viewFor(userId); }

    private static String sideName(String side) { return "red".equals(side) ? "红方" : "黑方"; }
    private static String difficultyName(String level) {
        return "easy".equals(level) ? "简单" : ("hard".equals(level) ? "困难" : "普通");
    }

    private void addSystem(Game g, String text) {
        Game.Message msg = new Game.Message();
        msg.name = "系统"; msg.text = text; msg.system = true; msg.ts = System.currentTimeMillis();
        g.messages.add(msg);
        if (g.messages.size() > 100) g.messages.subList(0, g.messages.size() - 100).clear();
    }

    private Map<String, Object> event(String name, String detail) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("event", name);
        e.put("detail", detail);
        e.put("ts", System.currentTimeMillis());
        return e;
    }

    private void save(Game g, Map<String, Object>... events) {
        try {
            repo.persistGame(g, Arrays.asList(events));
        } catch (RuntimeException e) {
            // 事务已回滚：以数据库为准恢复内存镜像，避免脏状态在后续请求中反复报错
            try {
                Game fresh = repo.getGame(g.id);
                if (fresh != null) g.copyFrom(fresh);
            } catch (Exception ignore) {
                // 数据库不可用时保留原状，由上层返回错误
            }
            throw e;
        }
    }

    /* ---------------- SSE ---------------- */

    public SseEmitter subscribe(String gameId, String userId) {
        SseEmitter emitter = new SseEmitter(0L);
        subscribers.computeIfAbsent(gameId, k -> new ConcurrentHashMap<>()).put(emitter, userId);
        try {
            Game g = games.get(gameId);
            emitter.send(SseEmitter.event().name("state")
                    .data(mapper.writeValueAsString(g == null ? Map.of("error", "对局不存在") : publicState(g, userId))));
        } catch (Exception e) { emitter.completeWithError(e); }
        emitter.onCompletion(() -> unsubscribe(gameId, emitter));
        emitter.onTimeout(() -> unsubscribe(gameId, emitter));
        emitter.onError(e -> unsubscribe(gameId, emitter));
        return emitter;
    }

    private void unsubscribe(String gameId, SseEmitter emitter) {
        Map<SseEmitter, String> subs = subscribers.get(gameId);
        if (subs != null) {
            subs.remove(emitter);
            if (subs.isEmpty()) subscribers.remove(gameId);
        }
    }

    private void broadcast(String gameId) {
        Game g = games.get(gameId);
        Map<SseEmitter, String> subs = subscribers.get(gameId);
        if (g == null || subs == null) return;
        for (Map.Entry<SseEmitter, String> entry : subs.entrySet()) {
            try {
                String payload = mapper.writeValueAsString(publicState(g, entry.getValue()));
                entry.getKey().send(SseEmitter.event().name("state").data(payload));
            } catch (Exception e) { unsubscribe(gameId, entry.getKey()); }
        }
    }

    /* ---------------- 走子与结算 ---------------- */

    private String doMove(Game g, int[] from, int[] to) {
        // 走子前快照：悔棋据此精确回滚棋盘、回合、重复局面计数与消息水位
        Map<String, Object> snap = new LinkedHashMap<>();
        snap.put("msgCountBefore", g.messages.size());
        snap.put("turnBefore", g.turn);
        snap.put("halfmoveBefore", g.halfmoveClock);
        snap.put("currentKeyBefore", g.currentKey);
        snap.put("inCheckBefore", g.inCheck);
        snap.put("statusBefore", g.status);
        snap.put("boardBeforeRows", XiangqiRules.toRows(g.board));
        snap.put("positionCountsBefore", new LinkedHashMap<>(g.positionCounts));
        snap.put("lastMoveBefore", g.lastMove == null ? null
                : Map.of("from", g.lastMove.from(), "to", g.lastMove.to()));
        snap.put("drawOfferBefore", g.drawOffer);
        snap.put("resultBefore", g.result == null ? null : new LinkedHashMap<>(g.result));
        snap.put("finishedAtBefore", g.finishedAt);

        Piece piece = g.board[from[1]][from[0]];
        Piece captured = g.board[to[1]][to[0]];
        String notation = XiangqiRules.chineseNotation(g.board, from, to);
        String side = piece.side();

        g.board = XiangqiRules.applyMove(g.board, from, to);
        g.lastMove = new Game.LastMove(from.clone(), to.clone());
        Game.Move move = new Game.Move();
        move.n = g.moves.size() + 1;
        move.side = side;
        move.piece = XiangqiRules.label(piece);
        move.from = from.clone(); move.to = to.clone();
        move.notation = notation;
        move.captured = captured == null ? null : XiangqiRules.label(captured);
        move.boardAfter = XiangqiRules.cloneBoard(g.board);
        move.stateBefore = snap;
        move.ts = System.currentTimeMillis();
        g.moves.add(move);

        g.halfmoveClock = (captured != null || "pawn".equals(piece.type())) ? 0 : g.halfmoveClock + 1;
        g.turn = XiangqiRules.other(side);
        g.currentKey = XiangqiRules.boardKey(g.board, g.turn);
        g.positionCounts.merge(g.currentKey, 1, Integer::sum);
        g.updatedAt = System.currentTimeMillis();
        addSystem(g, sideName(side) + " " + notation + (captured == null ? "" : "，吃掉" + XiangqiRules.label(captured)));
        return notation;
    }

    private void finishGame(Game g, String winner, String reason) {
        g.status = "finished";
        g.finishedAt = System.currentTimeMillis();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("winner", winner);
        result.put("reason", reason);
        result.put("label", "draw".equals(winner) ? "和棋" : sideName(winner) + "胜");
        g.result = result;
        g.drawOffer = null;
        addSystem(g, "对局结束：" + result.get("label") + "（" + REASON_LABEL.getOrDefault(reason, reason) + "）");
        ScheduledFuture<?> timer = aiTimers.remove(g.id);
        if (timer != null) timer.cancel(false);
        // 结算积分：真人玩家按胜负 +3/+2/+1，AI 不参与。
        // 用确定性 eventId 保证每局每人只结算一次；失败不影响对局结束本身。
        try { pointService.settleGame(g); }
        catch (Exception e) { System.err.println("[警告] 对局积分结算失败：" + e.getMessage()); }
    }

    private void finalizeAfterMove(Game g, String notation) {
        XiangqiRules.Status st = XiangqiRules.status(g.board, g.turn, g.halfmoveClock,
                g.positionCounts.getOrDefault(g.currentKey, 0));
        g.inCheck = st.inCheck();
        if (st.over()) {
            finishGame(g, st.winner(), st.reason());
            save(g, event("move", notation == null ? "" : notation),
                    event("finished", g.result.get("label") + " / " + st.reason()));
        } else {
            if (g.inCheck) addSystem(g, sideName(g.turn) + "被将军！");
            save(g, event("move", notation == null ? "" : notation));
        }
        broadcast(g.id);
        if ("playing".equals(g.status) && "pve".equals(g.mode) && g.turn.equals(g.aiSide)) scheduleAI(g.id);
    }

    private void scheduleAI(String gameId) {
        ScheduledFuture<?> old = aiTimers.get(gameId);
        if (old != null) old.cancel(false);
        ScheduledFuture<?> future = scheduler.schedule(() -> {
            synchronized (lock(gameId)) {
                Game g = games.get(gameId);
                if (g == null || !"playing".equals(g.status) || !g.turn.equals(g.aiSide)) return;
                XiangqiAI.Suggestion move = null;
                try { move = XiangqiAI.chooseMove(g.board, g.aiSide, g.difficulty); }
                catch (Exception e) { System.err.println("[错误] AI 计算失败：" + e.getMessage()); }
                if (move == null) {
                    finishGame(g, XiangqiRules.other(g.aiSide),
                            XiangqiRules.isKingAttacked(g.board, g.aiSide) ? "checkmate" : "stalemate");
                    g.inCheck = XiangqiRules.isKingAttacked(g.board, g.aiSide);
                    save(g, event("finished", "AI 无棋可走"));
                    broadcast(gameId);
                    return;
                }
                finalizeAfterMove(g, doMove(g, move.from(), move.to()));
            }
        }, 550 + random.nextInt(350), TimeUnit.MILLISECONDS);
        aiTimers.put(gameId, future);
    }

    /* ---------------- 业务接口 ---------------- */

    public Map<String, Object> create(Map<String, Object> body, String userId) {
        String mode = "pve".equals(body.get("mode")) ? "pve" : "pvp";
        // PVP 是否需要邀请码：默认 false（公开对局，大厅可见、按 gameId 加入）
        boolean requireCode = "pvp".equals(mode) && Boolean.TRUE.equals(body.get("requireCode"));
        String humanSide = "black".equals(body.get("side")) ? "black" : "red";
        String difficulty = List.of("easy", "normal", "hard").contains(String.valueOf(body.get("difficulty")))
                ? String.valueOf(body.get("difficulty")) : "normal";

        Piece[][] board = XiangqiRules.initialBoard();
        String source = "normal";
        String goal = null;
        if (body.get("endgame") != null) {
            Endgames.Endgame eg = Endgames.get(String.valueOf(body.get("endgame")));
            if (eg == null) throw ApiException.bad("残局不存在");
            board = XiangqiRules.fromRows(eg.rows());
            source = "endgame:" + eg.id();
            goal = "红方先行，将死黑方";
        }

        String code;
        do {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 6; i++) sb.append(CODE_ALPHABET.charAt(random.nextInt(CODE_ALPHABET.length())));
            code = sb.toString();
        } while (repo.inviteCodeExists(code));

        long now = System.currentTimeMillis();
        Game g = new Game();
        g.id = java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        g.inviteCode = code;
        g.requireCode = requireCode;
        g.mode = mode;
        g.status = "waiting";
        g.board = board;
        g.initialBoard = XiangqiRules.cloneBoard(board);
        g.turn = "red";
        g.currentKey = XiangqiRules.boardKey(board, "red");
        g.positionCounts.put(g.currentKey, 1);
        g.halfmoveClock = 0;
        g.source = source;
        g.goal = goal;
        g.difficulty = difficulty;
        g.creatorId = userId;
        g.createdAt = now;
        g.updatedAt = now;
        g.players.put(humanSide, new Game.Player(userId, false, "", now));
        if ("red".equals(humanSide)) g.redUserId = userId; else g.blackUserId = userId;

        if ("pve".equals(mode)) {
            g.aiSide = XiangqiRules.other(humanSide);
            g.players.put(g.aiSide, new Game.Player(null, true, "AI", now));
            g.status = "playing";
            addSystem(g, "人机对局已创建，你执" + sideName(humanSide) + "，难度：" + difficultyName(difficulty));
        } else if (requireCode) {
            addSystem(g, "私密对局已创建，等待对手凭邀请码加入。邀请码：" + g.inviteCode);
        } else {
            addSystem(g, "公开对局已创建，等待其他玩家在大厅加入");
        }

        save(g, event("created", mode + " / " + source));
        games.put(g.id, g);
        if ("pve".equals(mode) && g.turn.equals(g.aiSide)) scheduleAI(g.id);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("gameId", g.id);
        out.put("inviteCode", g.inviteCode);
        out.put("color", humanSide);
        return out;
    }

    /** 加入对局：code=凭邀请码（私密/公开均可）；gameId=从公开大厅直接进入（仅限无需邀请码的对局）。 */
    public Map<String, Object> join(Map<String, Object> body, String userId) {
        String code = String.valueOf(body.get("code") == null ? "" : body.get("code")).trim().toUpperCase();
        String gameId = String.valueOf(body.get("gameId") == null ? "" : body.get("gameId")).trim();
        if (code.isEmpty() && gameId.isEmpty()) throw ApiException.bad("请提供邀请码或选择大厅对局");

        if (!gameId.isEmpty()) {
            Game target = games.get(gameId);
            if (target == null) target = repo.getGame(gameId);
            if (target == null) throw ApiException.notFound("对局不存在或已结束");
            if (!"pvp".equals(target.mode)) throw ApiException.bad("人机对局无需加入");
            if (target.requireCode && !target.canAccess(userId))
                throw ApiException.forbidden("该对局需要邀请码，请凭邀请码加入");
        } else {
            List<Map<String, Object>> rows = repo.query(
                    "SELECT id FROM games WHERE invite_code = ? AND mode = 'pvp' LIMIT 1", code);
            if (rows.isEmpty()) throw ApiException.notFound("邀请码无效或对局已开始");
            gameId = (String) rows.get(0).get("id");
        }

        synchronized (lock(gameId)) {
            Game g = games.computeIfAbsent(gameId, repo::getGame);
            if (g == null) throw ApiException.notFound("邀请码无效或对局已开始");
            if (!"pvp".equals(g.mode)) throw ApiException.bad("人机对局无需加入");

            // 参与者凭邀请码/大厅重入已开始的对局（刷新/换设备后回到原局），不改动棋盘，仅返回身份
            if (!"waiting".equals(g.status) && g.canAccess(userId)) {
                Map<String, Object> back = new LinkedHashMap<>();
                back.put("gameId", g.id);
                back.put("inviteCode", g.inviteCode);
                back.put("color", g.sideOf(userId));
                back.put("resumed", true);
                return back;
            }
            // 已开始/已结束的对局：第三人一律不得进入
            if (!"waiting".equals(g.status)) throw ApiException.conflict("对局已开始，不能加入第三人");
            // 同一用户不能在同一局占两个席位，否则违反 game_players.uk_players_user
            if (userId.equals(g.creatorId) || g.sideOf(userId) != null)
                throw ApiException.conflict("不能加入自己创建的对局");
            // 双人局上限 2 席；即便状态异常也不能溢出
            if (g.players.size() >= 2) throw ApiException.conflict("对局席位已满，不能加入第三人");
            String free = XiangqiRules.SIDES.stream().filter(s -> !g.players.containsKey(s)).findFirst()
                    .orElseThrow(() -> ApiException.conflict("对局席位已满，不能加入第三人"));
            g.players.put(free, new Game.Player(userId, false, "", System.currentTimeMillis()));
            if ("red".equals(free)) g.redUserId = userId; else g.blackUserId = userId;
            g.status = "playing";
            g.updatedAt = System.currentTimeMillis();
            addSystem(g, sideName(free) + "「" + userId + "」已加入，对局开始");
            save(g, event("joined", free));
            broadcast(gameId);

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("gameId", gameId);
            out.put("inviteCode", g.inviteCode);
            out.put("color", free);
            return out;
        }
    }

    /** 公开双人对局大厅：供其他玩家浏览并直接进入。 */
    public List<Map<String, Object>> lobby(String userId) { return repo.publicLobby(userId); }

    public Map<String, Object> move(String gameId, Map<String, Object> body, String userId) {
        synchronized (lock(gameId)) {
            Game g = own(gameId, userId);
            String color = actor(g, userId);
            if (!"playing".equals(g.status)) throw ApiException.conflict("对局已结束，不能再走棋");
            if (!g.turn.equals(color)) throw ApiException.forbidden("还没轮到你走棋");
            int[] from = coords(body.get("from"));
            int[] to = coords(body.get("to"));
            if (!XiangqiRules.isLegalMove(g.board, from, to, color)) throw ApiException.bad("非法走法，禁止落子");
            String notation = doMove(g, from, to);
            finalizeAfterMove(g, notation);
            return Map.of("ok", true, "notation", notation);
        }
    }

    /**
     * 悔棋：PVE 退回人类回合（撤回 AI 应手与己方本步）；PVP 仅可撤回自己刚走的最后一步。
     * 状态回滚依据走子前快照，保证棋盘、回合、重复局面计数、将军与胜负状态完全一致。
     */
    public Map<String, Object> undo(String gameId, String userId) {
        synchronized (lock(gameId)) {
            Game g = own(gameId, userId);
            String color = actor(g, userId);
            if (g.moves.isEmpty()) throw ApiException.bad("还没有可悔的棋步");

            int k; // 从第 k 步（0-based）起撤销
            if ("pve".equals(g.mode)) {
                k = g.moves.size();
                while (k > 0 && !color.equals(g.moves.get(k - 1).side)) k--; // 跳过末尾 AI 应手
                if (k == 0) throw ApiException.bad("还没有可悔的棋步");
                k = k - 1; // 定位到最后一步己方走子
            } else {
                if (!"playing".equals(g.status)) throw ApiException.conflict("对局已结束，不能悔棋");
                if (!color.equals(g.moves.get(g.moves.size() - 1).side))
                    throw ApiException.forbidden("只能悔自己刚走的棋");
                k = g.moves.size() - 1;
            }

            // 取消待执行的 AI 定时任务，避免悔棋后旧任务仍按旧局面落子
            ScheduledFuture<?> timer = aiTimers.remove(gameId);
            if (timer != null) timer.cancel(false);

            Game.Move target = g.moves.get(k);
            Map<String, Object> snap = target.stateBefore;
            if (snap == null) throw ApiException.bad("该棋步缺少状态快照，无法悔棋");

            int removed = g.moves.size() - k;
            restoreSnapshot(g, snap);
            g.moves = new ArrayList<>(g.moves.subList(0, k));
            g.updatedAt = System.currentTimeMillis();
            addSystem(g, sideName(color) + "悔棋，撤回 " + removed + " 步");
            save(g, event("undo", color + " x" + removed));
            broadcast(gameId);
            if ("playing".equals(g.status) && "pve".equals(g.mode) && g.turn.equals(g.aiSide)) scheduleAI(gameId);

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("undone", removed);
            out.put("turn", g.turn);
            return out;
        }
    }

    /** 依据走子前快照恢复权威状态；悔棋后对局重新进入 playing。 */
    private void restoreSnapshot(Game g, Map<String, Object> snap) {
        Object rows = snap.get("boardBeforeRows");
        if (rows instanceof List<?> list) {
            g.board = XiangqiRules.fromRows(list.stream().map(String::valueOf).toList());
        }
        Object turn = snap.get("turnBefore");
        if (turn != null) g.turn = String.valueOf(turn);
        Object hm = snap.get("halfmoveBefore");
        if (hm instanceof Number n) g.halfmoveClock = n.intValue();
        Object counts = snap.get("positionCountsBefore");
        if (counts instanceof Map<?, ?> m) {
            Map<String, Integer> pc = new HashMap<>();
            for (Map.Entry<?, ?> e : m.entrySet())
                pc.put(String.valueOf(e.getKey()), ((Number) e.getValue()).intValue());
            g.positionCounts = pc;
        }
        Object key = snap.get("currentKeyBefore");
        if (key != null) g.currentKey = String.valueOf(key);
        g.inCheck = Boolean.TRUE.equals(snap.get("inCheckBefore"));
        g.lastMove = parseLastMove(snap.get("lastMoveBefore"));
        Object offer = snap.get("drawOfferBefore");
        g.drawOffer = offer == null ? null : String.valueOf(offer);
        Object res = snap.get("resultBefore");
        if (res instanceof Map<?, ?> m) {
            Map<String, Object> r = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : m.entrySet()) r.put(String.valueOf(e.getKey()), e.getValue());
            g.result = r;
        } else {
            g.result = null;
        }
        Object fa = snap.get("finishedAtBefore");
        g.finishedAt = fa instanceof Number n ? n.longValue() : 0L;
        g.status = "playing";
        Object mc = snap.get("msgCountBefore");
        if (mc instanceof Number n) {
            int keep = Math.max(0, Math.min(n.intValue(), g.messages.size()));
            g.messages = new ArrayList<>(g.messages.subList(0, keep));
        }
    }

    private Game.LastMove parseLastMove(Object v) {
        if (!(v instanceof Map<?, ?> m)) return null;
        return new Game.LastMove(toIntArray(m.get("from")), toIntArray(m.get("to")));
    }

    private int[] toIntArray(Object v) {
        if (v instanceof List<?> list) {
            int[] out = new int[list.size()];
            for (int i = 0; i < list.size(); i++) out[i] = ((Number) list.get(i)).intValue();
            return out;
        }
        if (v instanceof int[] a) return a;
        return new int[0];
    }

    private int[] coords(Object value) {
        if (!(value instanceof List<?> list) || list.size() != 2) throw ApiException.bad("走子坐标格式错误");
        try {
            return new int[]{((Number) list.get(0)).intValue(), ((Number) list.get(1)).intValue()};
        } catch (Exception e) { throw ApiException.bad("走子坐标格式错误"); }
    }

    /** 智能走棋建议：仅轮走方可用，不落子 */
    public Map<String, Object> hint(String gameId, String userId) {
        Game g = own(gameId, userId);
        String color = actor(g, userId);
        if (!"playing".equals(g.status)) throw ApiException.conflict("对局已结束");
        if (!g.turn.equals(color)) throw ApiException.forbidden("还没轮到你走棋");
        String level = "easy".equals(g.difficulty) ? "normal" : g.difficulty;
        XiangqiAI.Suggestion suggestion = XiangqiAI.chooseMove(g.board, color, level);
        if (suggestion == null) throw ApiException.bad("当前局面没有可走的棋");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("from", suggestion.from());
        out.put("to", suggestion.to());
        out.put("notation", XiangqiRules.chineseNotation(g.board, suggestion.from(), suggestion.to()));
        out.put("piece", XiangqiRules.label(g.board[suggestion.from()[1]][suggestion.from()[0]]));
        out.put("nodes", suggestion.nodes());
        return out;
    }

    /** 规则落点提示：返回合法落点及中文规则说明，并解释被过滤的落点 */
    public List<Map<String, Object>> explainMoves(String gameId, int x, int y, String userId) {
        Game g = own(gameId, userId);
        String side = actor(g, userId);
        if (!XiangqiRules.inBoard(x, y)) throw ApiException.bad("坐标越界");
        Piece p = g.board[y][x];
        if (p == null || !p.side().equals(side)) throw ApiException.bad("请选中己方棋子");

        List<int[]> legal = XiangqiRules.legalMoves(g.board, x, y);
        List<int[]> pseudo = XiangqiRules.pseudoMoves(g.board, x, y);
        List<Map<String, Object>> out = new ArrayList<>();
        for (int[] to : pseudo) {
            boolean ok = legal.stream().anyMatch(m -> Arrays.equals(m, to));
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("to", to);
            item.put("legal", ok);
            item.put("text", ok ? describe(g, new int[]{x, y}, to) : "走后己方将/帅会被将军，禁止落子");
            out.add(item);
        }
        return out;
    }

    private String describe(Game g, int[] from, int[] to) {
        Piece p = g.board[from[1]][from[0]];
        Piece victim = g.board[to[1]][to[0]];
        String eat = victim == null ? "" : "，可吃" + XiangqiRules.label(victim);
        return switch (p.type()) {
            case "horse" -> "马走日字，马腿未被蹩" + eat;
            case "elephant" -> "象走田字，象眼未塞且未过河" + eat;
            case "cannon" -> victim == null ? "炮沿直线移动（无炮架不可吃子）" : "炮隔一子打，可吃" + XiangqiRules.label(victim);
            case "rook" -> "车沿直线行进" + eat;
            case "pawn" -> from[0] == to[0] ? "兵卒向前一步" + eat : "兵卒已过河，可横走" + eat;
            case "advisor" -> "士沿九宫斜线移动" + eat;
            case "king" -> victim != null && "king".equals(victim.type())
                    ? "将帅照面，直接将军" : "将/帅在九宫内直走一步" + eat;
            default -> "合法走法" + eat;
        };
    }

    public Map<String, Object> resign(String gameId, Map<String, Object> body, String userId) {
        synchronized (lock(gameId)) {
            Game g = own(gameId, userId);
            String color = actor(g, userId);
            if (!"playing".equals(g.status)) throw ApiException.conflict("对局已结束");
            finishGame(g, XiangqiRules.other(color), "resign");
            save(g, event("finished", "resign / " + color));
            broadcast(gameId);
            return Map.of("ok", true);
        }
    }

    public Map<String, Object> draw(String gameId, Map<String, Object> body, String userId) {
        synchronized (lock(gameId)) {
            Game g = own(gameId, userId);
            String color = actor(g, userId);
            if (!"playing".equals(g.status)) throw ApiException.conflict("对局已结束");
            String action = String.valueOf(body.get("action"));
            String ev;
            switch (action) {
                case "offer" -> { g.drawOffer = color; addSystem(g, sideName(color) + "提出和棋邀请"); ev = "draw-offered"; }
                case "decline" -> { g.drawOffer = null; addSystem(g, "和棋邀请已被拒绝"); ev = "draw-declined"; }
                case "accept" -> {
                    if (g.drawOffer == null || g.drawOffer.equals(color)) throw ApiException.bad("当前没有待应的和棋邀请");
                    finishGame(g, "draw", "draw-agreement");
                    ev = "finished";
                }
                default -> throw ApiException.bad("和棋操作无效");
            }
            save(g, event(ev, color));
            broadcast(gameId);
            return Map.of("ok", true);
        }
    }

    public Map<String, Object> chat(String gameId, Map<String, Object> body, String userId, String nickname) {
        synchronized (lock(gameId)) {
            Game g = own(gameId, userId);
            actor(g, userId);
            String text = String.valueOf(body.get("text") == null ? "" : body.get("text")).trim();
            if (text.isEmpty()) throw ApiException.bad("消息不能为空");
            if (text.length() > 200) text = text.substring(0, 200);
            Game.Message msg = new Game.Message();
            msg.name = nickname; msg.text = text; msg.ts = System.currentTimeMillis();
            g.messages.add(msg);
            if (g.messages.size() > 100) g.messages.subList(0, g.messages.size() - 100).clear();
            g.updatedAt = System.currentTimeMillis();
            save(g);
            broadcast(gameId);
            return Map.of("ok", true);
        }
    }

    public Map<String, Object> leave(String gameId, String userId) {
        synchronized (lock(gameId)) {
            Game g = own(gameId, userId);
            String color = actor(g, userId);
            if (!"waiting".equals(g.status)) throw ApiException.conflict("对局进行中，请使用认输结束对局");
            g.players.remove(color);
            if ("red".equals(color)) g.redUserId = null; else g.blackUserId = null;
            addSystem(g, sideName(color) + "离开了等待中的对局");
            if (g.players.isEmpty()) {
                ScheduledFuture<?> timer = aiTimers.remove(gameId);
                if (timer != null) timer.cancel(false);
                subscribers.remove(gameId);
                repo.removeGame(gameId);
                games.remove(gameId);
            } else {
                save(g, event("left", color));
            }
            return Map.of("ok", true);
        }
    }

    public List<Map<String, Object>> history(String userId) { return repo.historyForUser(userId); }

    /** 当前用户仍在进行中的对局（用于刷新恢复兜底），无则返回 null。 */
    public Map<String, Object> activeGame(String userId) {
        Game g = repo.activeGameForUser(userId);
        if (g == null) return null;
        return Map.of("gameId", g.id, "inviteCode", g.inviteCode, "status", g.status);
    }

    public Game replay(String gameId, String userId) {
        Game g = repo.getFinishedGameForUser(gameId, userId);
        if (g == null) throw ApiException.notFound("历史对局不存在或无权访问");
        return publicState(g, userId);
    }

    public Game state(String gameId, String userId) { return publicState(own(gameId, userId), userId); }
}
