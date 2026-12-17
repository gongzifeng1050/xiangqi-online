package com.xiangqi.controller;

import com.xiangqi.repository.UserRepository;
import com.xiangqi.service.ApiException;
import com.xiangqi.service.AuthService;
import com.xiangqi.service.RedisStateService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/users")
public class UserController {

    private final UserRepository users;
    private final AuthService auth;
    private final RedisStateService redis;

    public UserController(UserRepository users, AuthService auth, RedisStateService redis) {
        this.users = users;
        this.auth = auth;
        this.redis = redis;
    }

    @GetMapping("/me")
    public Map<String, Object> me(HttpServletRequest request) {
        return Map.of("user", Map.of(
                "id", request.getAttribute("userId"),
                "nickname", request.getAttribute("nickname")));
    }

    @PatchMapping("/me/nickname")
    public Map<String, Object> nickname(@RequestBody Map<String, Object> body, HttpServletRequest request) {
        String nickname = String.valueOf(body.get("nickname") == null ? "" : body.get("nickname")).trim();
        if (!auth.isNicknameValid(nickname)) throw ApiException.bad("昵称需为 2 到 16 个字符");
        String userId = String.valueOf(request.getAttribute("userId"));
        // 改昵称同时改用户名，用户名需全局唯一；排除自己当前 ID，允许保留原名提交
        if (users.usernameExistsForOther(nickname, userId)) throw ApiException.conflict("用户名已被占用，请换一个");
        users.updateNickname(userId, nickname);
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("id", request.getAttribute("userId"));
        user.put("nickname", nickname);
        return Map.of("user", user);
    }

    @PostMapping("/logout")
    public Map<String, Object> logout(HttpServletRequest request) {
        String token = String.valueOf(request.getAttribute("token"));
        users.deleteSession(token);
        redis.evictSession(token);
        return Map.of("ok", true);
    }
}
