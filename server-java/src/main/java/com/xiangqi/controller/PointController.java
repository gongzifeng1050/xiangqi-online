/** 积分接口：每日签到与查询。均需登录。 */
package com.xiangqi.controller;

import com.xiangqi.service.PointService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/points")
public class PointController {

    private final PointService service;

    public PointController(PointService service) { this.service = service; }

    /** 每日签到 +1：每天一次，消息入队即返回，落库异步完成。 */
    @PostMapping("/signin")
    public Map<String, Object> signin(HttpServletRequest req) {
        return service.signin(String.valueOf(req.getAttribute("userId")));
    }

    /** 查询当前用户积分与签到状态（Redis 优先，MySQL 兜底）。 */
    @GetMapping("/me")
    public Map<String, Object> me(HttpServletRequest req) {
        return service.get(String.valueOf(req.getAttribute("userId")));
    }

    /** 积分排行榜 Top5（按积分降序），需登录。 */
    @GetMapping("/leaderboard")
    public Map<String, Object> leaderboard() {
        return Map.of("leaderboard", service.leaderboard(5));
    }
}
