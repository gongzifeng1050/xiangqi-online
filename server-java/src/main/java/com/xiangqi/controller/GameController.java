package com.xiangqi.controller;

import com.xiangqi.repository.GameRepository;
import com.xiangqi.service.Endgames;
import com.xiangqi.service.GameService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;

@RestController
public class GameController {

    private final GameService service;
    private final GameRepository repo;

    public GameController(GameService service, GameRepository repo) {
        this.service = service;
        this.repo = repo;
    }

    @GetMapping("/api/health")
    public Map<String, Object> health() {
        return Map.of("ok", true, "time", System.currentTimeMillis(), "database", repo.stats());
    }

    @GetMapping("/api/db/stats")
    public Map<String, Object> stats() { return repo.stats(); }

    @GetMapping("/api/endgames")
    public Map<String, Object> endgames() { return Map.of("endgames", Endgames.list()); }

    @PostMapping("/api/games")
    public Map<String, Object> create(@RequestBody(required = false) Map<String, Object> body, HttpServletRequest req) {
        return service.create(body == null ? Map.of() : body, uid(req));
    }

    @PostMapping("/api/games/join")
    public Map<String, Object> join(@RequestBody(required = false) Map<String, Object> body, HttpServletRequest req) {
        return service.join(body == null ? Map.of() : body, uid(req));
    }

    /** 公开双人对局大厅（无需邀请码、等待中、未满员），已登录用户可见。 */
    @GetMapping("/api/games/lobby")
    public Map<String, Object> lobby(HttpServletRequest req) {
        return Map.of("games", service.lobby(uid(req)));
    }

    @GetMapping("/api/games/{id}/state")
    public Object state(@PathVariable String id, HttpServletRequest req) {
        return service.state(id, uid(req));
    }

    @GetMapping("/api/games/{id}/events")
    public SseEmitter events(@PathVariable String id, HttpServletRequest req) {
        service.state(id, uid(req));
        return service.subscribe(id, uid(req));
    }

    @PostMapping("/api/games/{id}/move")
    public Map<String, Object> move(@PathVariable String id, @RequestBody(required = false) Map<String, Object> body,
                                    HttpServletRequest req) {
        return service.move(id, body == null ? Map.of() : body, uid(req));
    }

    @PostMapping("/api/games/{id}/undo")
    public Map<String, Object> undo(@PathVariable String id, HttpServletRequest req) {
        return service.undo(id, uid(req));
    }

    @GetMapping("/api/games/{id}/hint")
    public Map<String, Object> hint(@PathVariable String id, HttpServletRequest req) {
        return service.hint(id, uid(req));
    }

    @GetMapping("/api/games/{id}/explain")
    public List<Map<String, Object>> explain(@PathVariable String id, @RequestParam int x, @RequestParam int y,
                                             HttpServletRequest req) {
        return service.explainMoves(id, x, y, uid(req));
    }

    @PostMapping("/api/games/{id}/resign")
    public Map<String, Object> resign(@PathVariable String id, @RequestBody(required = false) Map<String, Object> body,
                                      HttpServletRequest req) {
        return service.resign(id, body == null ? Map.of() : body, uid(req));
    }

    @PostMapping("/api/games/{id}/draw")
    public Map<String, Object> draw(@PathVariable String id, @RequestBody(required = false) Map<String, Object> body,
                                    HttpServletRequest req) {
        return service.draw(id, body == null ? Map.of() : body, uid(req));
    }

    @PostMapping("/api/games/{id}/chat")
    public Map<String, Object> chat(@PathVariable String id, @RequestBody(required = false) Map<String, Object> body,
                                    HttpServletRequest req) {
        return service.chat(id, body == null ? Map.of() : body, uid(req), String.valueOf(req.getAttribute("nickname")));
    }

    @PostMapping("/api/games/{id}/leave")
    public Map<String, Object> leave(@PathVariable String id, HttpServletRequest req) {
        return service.leave(id, uid(req));
    }

    @GetMapping("/api/history")
    public Map<String, Object> history(HttpServletRequest req) {
        return Map.of("history", service.history(uid(req)));
    }

    @GetMapping("/api/games/active")
    public Object activeGame(HttpServletRequest req) {
        Map<String, Object> g = service.activeGame(uid(req));
        return g == null ? Map.of("game", java.util.Collections.emptyMap()) : Map.of("game", g);
    }

    @GetMapping("/api/history/{id}")
    public Map<String, Object> replay(@PathVariable String id, HttpServletRequest req) {
        return Map.of("game", service.replay(id, uid(req)));
    }

    private String uid(HttpServletRequest req) { return String.valueOf(req.getAttribute("userId")); }
}
