/** 对局聚合对象：既是业务状态，也是返回给前端的 JSON 结构。 */
package com.xiangqi.domain;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class Game {

    public String id;
    public String inviteCode;
    /** PVP 是否需要邀请码才能加入：false=公开对局（大厅可见、按 gameId 加入） */
    public boolean requireCode = false;
    public String mode;
    public String status;
    public String turn;
    public Piece[][] board;
    public Piece[][] initialBoard;
    public int halfmoveClock;
    public Map<String, Integer> positionCounts = new HashMap<>();
    public String currentKey = "";
    public boolean inCheck;
    public LastMove lastMove;
    public String drawOffer;
    public Map<String, Object> result;
    public String source = "normal";
    public String goal;
    public String difficulty = "normal";
    public String aiSide;
    public String creatorId;
    public String redUserId;
    public String blackUserId;
    public long createdAt;
    public long updatedAt;
    public long finishedAt;
    public Map<String, Player> players = new LinkedHashMap<>();
    public List<Move> moves = new ArrayList<>();
    public List<Message> messages = new ArrayList<>();

    /** 该请求用户执哪一方，由控制器在返回前填充 */
    public String you;

    public record LastMove(int[] from, int[] to) {}

    public record Player(String userId, boolean isAI, String clientId, long joinedAt) {}

    public static class Move {
        public int n;
        public String side;
        public String piece;
        public int[] from;
        public int[] to;
        public String notation;
        public String captured;
        public Piece[][] boardAfter;
        /** 走子前完整状态快照，悔棋时据此精确回滚（旧数据为 null，可用重放兜底） */
        public Map<String, Object> stateBefore;
        public long ts;
    }

    public static class Message {
        public String name;
        public String text;
        public boolean system;
        public long ts;
    }

    public Game() {}

    /** 用数据库读回的权威状态覆盖内存镜像，保证事务失败后不残留脏状态。 */
    public void copyFrom(Game o) {
        this.id = o.id;
        this.inviteCode = o.inviteCode;
        this.requireCode = o.requireCode;
        this.mode = o.mode;
        this.status = o.status;
        this.turn = o.turn;
        this.board = o.board;
        this.initialBoard = o.initialBoard;
        this.halfmoveClock = o.halfmoveClock;
        this.positionCounts = o.positionCounts;
        this.currentKey = o.currentKey;
        this.inCheck = o.inCheck;
        this.lastMove = o.lastMove;
        this.drawOffer = o.drawOffer;
        this.result = o.result;
        this.source = o.source;
        this.goal = o.goal;
        this.difficulty = o.difficulty;
        this.aiSide = o.aiSide;
        this.creatorId = o.creatorId;
        this.redUserId = o.redUserId;
        this.blackUserId = o.blackUserId;
        this.createdAt = o.createdAt;
        this.updatedAt = o.updatedAt;
        this.finishedAt = o.finishedAt;
        this.players = o.players;
        this.moves = o.moves;
        this.messages = o.messages;
        // you 是每个请求视角，不覆盖
    }

    /** 生成带请求者视角的只读副本，避免 SSE 广播把某一方的 you 发给另一方。 */
    public Game viewFor(String userId) {
        Game view = new Game();
        view.copyFrom(this);
        view.you = sideOf(userId);
        return view;
    }

    public String sideOf(String userId) {
        if (userId == null) return null;
        Player red = players.get("red");
        if (red != null && !red.isAI() && userId.equals(red.userId())) return "red";
        Player black = players.get("black");
        if (black != null && !black.isAI() && userId.equals(black.userId())) return "black";
        return null;
    }

    public boolean canAccess(String userId) {
        if (userId == null) return false;
        return userId.equals(creatorId) || userId.equals(redUserId) || userId.equals(blackUserId);
    }
}
