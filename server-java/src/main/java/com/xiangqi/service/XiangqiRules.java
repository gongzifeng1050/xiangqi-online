/**
 * 中国象棋规则引擎（Java 权威实现）
 * 坐标：board[y][x]，x 0..8 左→右，y 0..9 上→下；黑在上、红在下。
 * 覆盖九宫、蹩马腿、塞象眼、炮架、过河兵、白脸将、将军/将死/困毙/和棋与中文记谱。
 */
package com.xiangqi.service;

import com.xiangqi.domain.Piece;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

public final class XiangqiRules {

    public static final int WIDTH = 9;
    public static final int HEIGHT = 10;
    public static final List<String> SIDES = List.of("red", "black");

    public static final Map<String, Integer> VALUE = Map.of(
            "king", 100000, "rook", 900, "cannon", 450, "horse", 400,
            "advisor", 130, "elephant", 130, "pawn", 100);

    private static final Map<String, Map<String, String>> LABELS = Map.of(
            "red", Map.of("king", "帅", "advisor", "仕", "elephant", "相", "horse", "马",
                    "rook", "车", "cannon", "炮", "pawn", "兵"),
            "black", Map.of("king", "将", "advisor", "士", "elephant", "象", "horse", "马",
                    "rook", "车", "cannon", "炮", "pawn", "卒"));

    private static final Map<Character, String[]> CHAR_TO_PIECE = Map.ofEntries(
            Map.entry('K', new String[]{"red", "king"}), Map.entry('A', new String[]{"red", "advisor"}),
            Map.entry('B', new String[]{"red", "elephant"}), Map.entry('N', new String[]{"red", "horse"}),
            Map.entry('R', new String[]{"red", "rook"}), Map.entry('C', new String[]{"red", "cannon"}),
            Map.entry('P', new String[]{"red", "pawn"}),
            Map.entry('k', new String[]{"black", "king"}), Map.entry('a', new String[]{"black", "advisor"}),
            Map.entry('b', new String[]{"black", "elephant"}), Map.entry('n', new String[]{"black", "horse"}),
            Map.entry('r', new String[]{"black", "rook"}), Map.entry('c', new String[]{"black", "cannon"}),
            Map.entry('p', new String[]{"black", "pawn"}));

    private static final String[] CN_NUM = {"", "一", "二", "三", "四", "五", "六", "七", "八", "九"};
    private static final int[][] ORTHO = {{0, 1}, {0, -1}, {1, 0}, {-1, 0}};
    private static final int[][] HORSE = {{2, 1}, {2, -1}, {-2, 1}, {-2, -1}, {1, 2}, {1, -2}, {-1, 2}, {-1, -2}};

    private XiangqiRules() {}

    public static String other(String side) { return "red".equals(side) ? "black" : "red"; }

    public static String label(Piece p) {
        if (p == null) return "";
        return LABELS.get(p.side()).get(p.type());
    }

    public static boolean inBoard(int x, int y) { return x >= 0 && x < WIDTH && y >= 0 && y < HEIGHT; }
    public static boolean isOwn(Piece p, String side) { return p != null && p.side().equals(side); }
    public static boolean crossedRiver(String side, int y) { return "red".equals(side) ? y <= 4 : y >= 5; }

    public static boolean inPalace(String side, int x, int y) {
        if (x < 3 || x > 5) return false;
        return "black".equals(side) ? y >= 0 && y <= 2 : y >= 7 && y <= 9;
    }

    public static Piece[][] cloneBoard(Piece[][] board) {
        Piece[][] copy = new Piece[HEIGHT][WIDTH];
        for (int y = 0; y < HEIGHT; y++) copy[y] = board[y].clone();
        return copy;
    }

    public static int[] findKing(Piece[][] board, String side) {
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                Piece p = board[y][x];
                if (p != null && p.side().equals(side) && p.type().equals("king")) return new int[]{x, y};
            }
        }
        return null;
    }

    public static Piece[][] initialBoard() {
        Piece[][] b = new Piece[HEIGHT][WIDTH];
        String[] back = {"rook", "horse", "elephant", "advisor", "king", "advisor", "elephant", "horse", "rook"};
        for (int x = 0; x < WIDTH; x++) {
            b[0][x] = Piece.black(back[x]);
            b[9][x] = Piece.red(back[x]);
        }
        b[2][1] = Piece.black("cannon"); b[2][7] = Piece.black("cannon");
        b[7][1] = Piece.red("cannon");   b[7][7] = Piece.red("cannon");
        for (int x : new int[]{0, 2, 4, 6, 8}) {
            b[3][x] = Piece.black("pawn");
            b[6][x] = Piece.red("pawn");
        }
        return b;
    }

    /** 由 10 行 9 列字符串构造棋盘：大写红、小写黑，'.' 为空 */
    public static Piece[][] fromRows(List<String> rows) {
        if (rows == null || rows.size() != HEIGHT) throw new IllegalArgumentException("棋盘必须是 10 行");
        Piece[][] b = new Piece[HEIGHT][WIDTH];
        for (int y = 0; y < HEIGHT; y++) {
            String row = rows.get(y);
            if (row.length() != WIDTH) throw new IllegalArgumentException("每行必须有 9 个字符");
            for (int x = 0; x < WIDTH; x++) {
                String[] def = CHAR_TO_PIECE.get(row.charAt(x));
                b[y][x] = def == null ? null : new Piece(def[0], def[1]);
            }
        }
        return b;
    }

    public static List<String> toRows(Piece[][] board) {
        List<String> rows = new ArrayList<>();
        for (int y = 0; y < HEIGHT; y++) {
            StringBuilder sb = new StringBuilder();
            for (int x = 0; x < WIDTH; x++) {
                Piece p = board[y][x];
                sb.append(p == null ? "." : p.code());
            }
            rows.add(sb.toString());
        }
        return rows;
    }

    /** 伪合法走法：不考虑走后己方是否被将军 */
    public static List<int[]> pseudoMoves(Piece[][] board, int x, int y) {
        List<int[]> out = new ArrayList<>();
        if (!inBoard(x, y)) return out;
        Piece p = board[y][x];
        if (p == null) return out;
        String side = p.side();

        java.util.function.BiConsumer<Integer, Integer> push = (tx, ty) -> {
            if (!inBoard(tx, ty)) return;
            Piece q = board[ty][tx];
            if (q == null || !q.side().equals(side)) out.add(new int[]{tx, ty});
        };

        switch (p.type()) {
            case "king" -> {
                for (int[] d : ORTHO) {
                    int tx = x + d[0], ty = y + d[1];
                    if (inPalace(side, tx, ty)) push.accept(tx, ty);
                }
                int[] foe = findKing(board, other(side));
                if (foe != null && foe[0] == x) {
                    boolean blocked = false;
                    int lo = Math.min(y, foe[1]), hi = Math.max(y, foe[1]);
                    for (int yy = lo + 1; yy < hi; yy++) if (board[yy][x] != null) { blocked = true; break; }
                    if (!blocked) out.add(new int[]{foe[0], foe[1]});
                }
            }
            case "advisor" -> {
                for (int[] d : new int[][]{{1, 1}, {1, -1}, {-1, 1}, {-1, -1}}) {
                    if (inPalace(side, x + d[0], y + d[1])) push.accept(x + d[0], y + d[1]);
                }
            }
            case "elephant" -> {
                for (int[] d : new int[][]{{2, 2}, {2, -2}, {-2, 2}, {-2, -2}}) {
                    int tx = x + d[0], ty = y + d[1];
                    if (!inBoard(tx, ty)) continue;
                    if ("red".equals(side) ? ty < 5 : ty > 4) continue;
                    if (board[y + d[1] / 2][x + d[0] / 2] != null) continue;
                    push.accept(tx, ty);
                }
            }
            case "horse" -> {
                for (int[] d : HORSE) {
                    if (!inBoard(x + d[0], y + d[1])) continue;
                    int legX = Math.abs(d[0]) == 2 ? x + Integer.signum(d[0]) : x;
                    int legY = Math.abs(d[1]) == 2 ? y + Integer.signum(d[1]) : y;
                    if (board[legY][legX] != null) continue;
                    push.accept(x + d[0], y + d[1]);
                }
            }
            case "rook", "cannon" -> {
                boolean cannon = "cannon".equals(p.type());
                for (int[] d : ORTHO) {
                    int cx = x + d[0], cy = y + d[1];
                    boolean screen = false;
                    while (inBoard(cx, cy)) {
                        Piece q = board[cy][cx];
                        if (!cannon) {
                            if (q == null) out.add(new int[]{cx, cy});
                            else { push.accept(cx, cy); break; }
                        } else if (!screen) {
                            if (q == null) out.add(new int[]{cx, cy});
                            else screen = true;
                        } else if (q != null) {
                            push.accept(cx, cy);
                            break;
                        }
                        cx += d[0]; cy += d[1];
                    }
                }
            }
            case "pawn" -> {
                int forward = "red".equals(side) ? -1 : 1;
                push.accept(x, y + forward);
                if (crossedRiver(side, y)) {
                    push.accept(x - 1, y);
                    push.accept(x + 1, y);
                }
            }
            default -> { }
        }
        return out;
    }

    public static Piece[][] applyMove(Piece[][] board, int[] from, int[] to) {
        Piece[][] nb = cloneBoard(board);
        nb[to[1]][to[0]] = nb[from[1]][from[0]];
        nb[from[1]][from[0]] = null;
        return nb;
    }

    public static boolean isKingAttacked(Piece[][] board, String side) {
        int[] k = findKing(board, side);
        if (k == null) return true;
        String foe = other(side);
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                if (!isOwn(board[y][x], foe)) continue;
                for (int[] m : pseudoMoves(board, x, y)) {
                    if (m[0] == k[0] && m[1] == k[1]) return true;
                }
            }
        }
        return false;
    }

    public static List<int[]> legalMoves(Piece[][] board, int x, int y) {
        List<int[]> out = new ArrayList<>();
        if (!inBoard(x, y) || board[y][x] == null) return out;
        String side = board[y][x].side();
        for (int[] to : pseudoMoves(board, x, y)) {
            Piece[][] nb = applyMove(board, new int[]{x, y}, to);
            if (!isKingAttacked(nb, side)) out.add(to);
        }
        return out;
    }

    /** 返回 {from, to} 二元组列表 */
    public static List<int[][]> allLegalMoves(Piece[][] board, String side) {
        List<int[][]> out = new ArrayList<>();
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                if (!isOwn(board[y][x], side)) continue;
                for (int[] to : legalMoves(board, x, y)) out.add(new int[][]{{x, y}, to});
            }
        }
        return out;
    }

    public static boolean isLegalMove(Piece[][] board, int[] from, int[] to, String side) {
        if (from == null || to == null || from.length != 2 || to.length != 2) return false;
        if (!inBoard(from[0], from[1]) || !inBoard(to[0], to[1])) return false;
        if (!isOwn(board[from[1]][from[0]], side)) return false;
        for (int[] m : legalMoves(board, from[0], from[1])) {
            if (Arrays.equals(m, to)) return true;
        }
        return false;
    }

    public static boolean insufficientMaterial(Piece[][] board) {
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                Piece p = board[y][x];
                if (p != null && List.of("rook", "cannon", "horse", "pawn").contains(p.type())) return false;
            }
        }
        return true;
    }

    public record Status(boolean over, boolean inCheck, String winner, String reason) {}

    public static Status status(Piece[][] board, String sideToMove, int halfmoveClock, int repetition) {
        boolean inCheck = isKingAttacked(board, sideToMove);
        if (allLegalMoves(board, sideToMove).isEmpty()) {
            return new Status(true, inCheck, other(sideToMove), inCheck ? "checkmate" : "stalemate");
        }
        if (halfmoveClock >= 120) return new Status(true, inCheck, "draw", "sixty-move");
        if (repetition >= 3) return new Status(true, inCheck, "draw", "repetition");
        if (insufficientMaterial(board)) return new Status(true, inCheck, "draw", "insufficient-material");
        return new Status(false, inCheck, null, null);
    }

    public static String boardKey(Piece[][] board, String side) {
        StringBuilder sb = new StringBuilder();
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                Piece p = board[y][x];
                sb.append(p == null ? "--" : ("red".equals(p.side()) ? "R" : "B") + p.code());
            }
            if (y < HEIGHT - 1) sb.append('/');
        }
        return sb.append('|').append(side).toString();
    }

    private static int fileNumber(String side, int x) { return "red".equals(side) ? 9 - x : x + 1; }
    private static String numText(String side, int n) { return "red".equals(side) ? CN_NUM[n] : String.valueOf(n); }

    public static String chineseNotation(Piece[][] board, int[] from, int[] to) {
        Piece p = board[from[1]][from[0]];
        if (p == null) return "";
        String side = p.side();
        String name = label(p);
        List<Integer> sameFile = new ArrayList<>();
        for (int y = 0; y < HEIGHT; y++) {
            Piece q = board[y][from[0]];
            if (q != null && q.side().equals(side) && q.type().equals(p.type())) sameFile.add(y);
        }
        String prefix;
        if (sameFile.size() == 2) {
            int front = "red".equals(side) ? Math.min(sameFile.get(0), sameFile.get(1))
                    : Math.max(sameFile.get(0), sameFile.get(1));
            prefix = (from[1] == front ? "前" : "后") + name;
        } else {
            prefix = name + numText(side, fileNumber(side, from[0]));
        }
        String tf = numText(side, fileNumber(side, to[0]));
        String action, num;
        if (from[1] == to[1]) {
            action = "平"; num = tf;
        } else {
            boolean advancing = "red".equals(side) ? to[1] < from[1] : to[1] > from[1];
            action = advancing ? "进" : "退";
            boolean diagonal = List.of("horse", "advisor", "elephant").contains(p.type());
            num = diagonal ? tf : numText(side, Math.abs(to[1] - from[1]));
        }
        return prefix + action + num;
    }
}
