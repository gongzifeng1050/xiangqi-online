/** 残局题库（与前端展示数据一致） */
package com.xiangqi.service;

import java.util.List;
import java.util.Map;

public final class Endgames {

    public record Endgame(String id, String name, String level, String description, List<String> rows) {}

    private static final List<Endgame> ALL = List.of(
            new Endgame("rook-basic", "单车杀将", "入门",
                    "单车残局，利用车的直线控制压缩黑将活动空间。红方先行，目标：将死黑方。",
                    List.of("....k....", "R........", "...a.....", ".........", ".........",
                            ".........", ".........", ".........", ".........", "...K.....")),
            new Endgame("horse-cannon", "马后炮", "进阶",
                    "经典「马后炮」杀法：先把马跳到将门作为炮架并控制两肋，再由炮隔马照将。红方先行，目标：将死黑方。",
                    List.of("....k....", ".........", ".........", "..N......", ".........",
                            "....C....", ".........", ".........", ".........", "K........")),
            new Endgame("double-rook", "双车错", "进阶",
                    "双车轮换照将，交替封锁九宫两路。红方先行，目标：将死黑方。",
                    List.of("....k....", ".........", "...a.a...", ".........", "R.......R",
                            ".........", ".........", ".........", ".........", "...K.....")),
            new Endgame("pawns-attack", "兵临城下", "挑战",
                    "三兵已过河逼近九宫，需要协同推进、互相掩护。红方先行，目标：将死黑方。",
                    List.of("....k....", "...a.a...", ".........", "....P....", "...P.P...",
                            ".........", ".........", ".........", ".........", "....K...."))
    );

    private Endgames() {}

    public static List<Map<String, Object>> list() {
        List<Map<String, Object>> out = new java.util.ArrayList<>();
        for (Endgame e : ALL) {
            Map<String, Object> m = new java.util.HashMap<>();
            m.put("id", e.id());
            m.put("name", e.name());
            m.put("level", e.level());
            m.put("description", e.description());
            out.add(m);
        }
        return out;
    }

    public static Endgame get(String id) {
        return ALL.stream().filter(e -> e.id().equals(id)).findFirst().orElse(null);
    }
}
