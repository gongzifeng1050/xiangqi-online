/** Alpha-Beta 剪枝搜索的人机 AI；难度 easy=1 层、normal=2 层、hard=3 层。 */
package com.xiangqi.service;

import com.xiangqi.domain.Piece;

import java.util.Comparator;
import java.util.List;

public final class XiangqiAI {

    private static final int WIN_SCORE = 100000;

    private XiangqiAI() {}

    public record Suggestion(int[] from, int[] to, int score, int nodes) {}

    private static int evaluate(Piece[][] board, String aiSide) {
        int score = 0;
        for (int y = 0; y < XiangqiRules.HEIGHT; y++) {
            for (int x = 0; x < XiangqiRules.WIDTH; x++) {
                Piece p = board[y][x];
                if (p == null) continue;
                int v = XiangqiRules.VALUE.getOrDefault(p.type(), 0);
                if ("pawn".equals(p.type())) {
                    int advance = "red".equals(p.side()) ? 9 - y : y;
                    v += advance * 9;
                    if (XiangqiRules.crossedRiver(p.side(), y)) v += 70;
                }
                if (List.of("horse", "cannon", "rook").contains(p.type())) v += (4 - Math.abs(x - 4)) * 5;
                score += "red".equals(p.side()) && "red".equals(aiSide) || "black".equals(p.side()) && "black".equals(aiSide)
                        ? v : -v;
            }
        }
        return score;
    }

    private static int moveScore(Piece[][] board, int[][] move) {
        Piece attacker = board[move[0][1]][move[0][0]];
        Piece victim = board[move[1][1]][move[1][0]];
        int s = victim == null ? 0 : XiangqiRules.VALUE.get(victim.type()) - XiangqiRules.VALUE.get(attacker.type()) / 10;
        if ("pawn".equals(attacker.type())) {
            s += ("red".equals(attacker.side()) ? 9 - move[1][1] : move[1][1]) * 3;
        }
        return s;
    }

    private static final class Context {
        int nodes;
        final int maxNodes;
        Context(int maxNodes) { this.maxNodes = maxNodes; }
    }

    private static int search(Piece[][] board, String side, int depth, int alpha, int beta,
                              String aiSide, Context ctx) {
        ctx.nodes++;
        List<int[][]> moves = XiangqiRules.allLegalMoves(board, side);
        if (moves.isEmpty()) return side.equals(aiSide) ? -(WIN_SCORE + depth) : (WIN_SCORE + depth);
        if (depth <= 0 || ctx.nodes >= ctx.maxNodes) return evaluate(board, aiSide);

        moves.sort(Comparator.comparingInt((int[][] m) -> moveScore(board, m)).reversed());
        boolean maximizing = side.equals(aiSide);
        int best = maximizing ? Integer.MIN_VALUE : Integer.MAX_VALUE;
        int a = alpha, b = beta;

        for (int[][] move : moves) {
            Piece[][] nb = XiangqiRules.applyMove(board, move[0], move[1]);
            int score = search(nb, XiangqiRules.other(side), depth - 1, a, b, aiSide, ctx);
            if (maximizing) {
                best = Math.max(best, score);
                a = Math.max(a, best);
            } else {
                best = Math.min(best, score);
                b = Math.min(b, best);
            }
            if (b <= a || ctx.nodes >= ctx.maxNodes) break;
        }
        return best;
    }

    /** @return 推荐走法；当前局面无棋可走时返回 null */
    public static Suggestion chooseMove(Piece[][] board, String side, String difficulty) {
        int level = "easy".equals(difficulty) ? 1 : ("hard".equals(difficulty) ? 3 : 2);
        Context ctx = new Context("hard".equals(difficulty) ? 90000 : 30000);
        List<int[][]> moves = XiangqiRules.allLegalMoves(board, side);
        if (moves.isEmpty()) return null;
        moves.sort(Comparator.comparingInt((int[][] m) -> moveScore(board, m)).reversed());

        int bestScore = Integer.MIN_VALUE;
        int[][] bestMove = moves.get(0);
        int alpha = Integer.MIN_VALUE;
        final int beta = Integer.MAX_VALUE;
        for (int[][] move : moves) {
            Piece[][] nb = XiangqiRules.applyMove(board, move[0], move[1]);
            int score = search(nb, XiangqiRules.other(side), level - 1, alpha, beta, side, ctx);
            if (score > bestScore) { bestScore = score; bestMove = move; }
            alpha = Math.max(alpha, score);
            if (ctx.nodes >= ctx.maxNodes) break;
        }
        return new Suggestion(bestMove[0], bestMove[1], bestScore, ctx.nodes);
    }
}
