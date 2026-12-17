package com.xiangqi.domain;

/** 棋子：side 为 red/black，type 为 king/advisor/elephant/horse/rook/cannon/pawn。 */
public record Piece(String side, String type) {

    public static Piece red(String type) { return new Piece("red", type); }
    public static Piece black(String type) { return new Piece("black", type); }

    public String code() {
        String c = switch (type) {
            case "king" -> "K";
            case "advisor" -> "A";
            case "elephant" -> "B";
            case "horse" -> "N";
            case "rook" -> "R";
            case "cannon" -> "C";
            case "pawn" -> "P";
            default -> "?";
        };
        return "red".equals(side) ? c : c.toLowerCase();
    }
}
