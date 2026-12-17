/** 认证：登录凭据为「系统ID + 6 位数字密码」；用户自填用户名全局唯一、可修改。 */
package com.xiangqi.controller;

import com.xiangqi.repository.UserRepository;
import com.xiangqi.service.ApiException;
import com.xiangqi.service.AuthService;
import com.xiangqi.service.RedisStateService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService auth;
    private final UserRepository users;
    private final RedisStateService redis;
    private final long sessionDays;

    public AuthController(AuthService auth, UserRepository users, RedisStateService redis,
                          @Value("${app.session-days}") long sessionDays) {
        this.auth = auth;
        this.users = users;
        this.redis = redis;
        this.sessionDays = sessionDays;
    }

    /** 限流：优先 Redis（多节点共享）；Redis 故障（返回 null）时降级到本地内存。 */
    private void checkRate(HttpServletRequest request) {
        String ip = clientIp(request);
        Boolean over = redis.rateLimited(ip, 12, Duration.ofSeconds(60));
        boolean limited = over != null ? over : auth.rateLimited(ip);
        if (limited) throw new ApiException("尝试过于频繁，请稍后再试", 429);
    }

    /** 取真实客户端 IP：优先 X-Forwarded-For（经 Nginx 反代），避免所有用户共用一个限流桶。 */
    private String clientIp(HttpServletRequest request) {
        String xff = request.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) return xff.split(",")[0].trim();
        return request.getRemoteAddr();
    }

    @PostMapping("/register")
    public Map<String, Object> register(@RequestBody(required = false) Map<String, Object> body,
                                        HttpServletRequest request) {
        String username = str(body, "username").trim();
        String password = str(body, "password");
        if (!auth.isUsernameValid(username))
            throw ApiException.bad("用户名需 1-16 个字符，仅用于展示");
        if (!auth.isPasswordValid(password)) throw ApiException.bad("密码需为 6 位数字");
        checkRate(request);
        // 用户名全局唯一：先做应用层校验给出友好提示；并发下由数据库唯一索引兜底（见 DuplicateKey 异常处理）
        if (users.usernameExists(username)) throw ApiException.conflict("用户名已被占用，请换一个");

        String id = auth.newUserId();
        String nickname = username;
        String salt = auth.newSalt();
        String passwordKey = auth.passwordKey(password);
        users.insert(id, username, nickname, passwordKey, auth.hashPassword(password, salt), salt,
                System.currentTimeMillis());
        return issue(id, username, true);
    }

    @PostMapping("/login")
    public Map<String, Object> login(@RequestBody(required = false) Map<String, Object> body,
                                     HttpServletRequest request) {
        String id = str(body, "id").trim().toUpperCase(java.util.Locale.ROOT);
        String password = str(body, "password");
        if (id.isEmpty() || password.isEmpty()) throw ApiException.bad("请输入用户ID与密码");
        if (!auth.isPasswordValid(password)) throw ApiException.bad("密码需为 6 位数字");
        checkRate(request);

        Map<String, Object> user = users.findById(id);
        if (user == null || !auth.verifyPassword(password, String.valueOf(user.get("salt")),
                String.valueOf(user.get("password_hash")))) {
            throw ApiException.unauthorized("用户ID或密码错误");
        }
        users.touchLogin(id);
        return issue(id, String.valueOf(user.get("username")), false);
    }

    private Map<String, Object> issue(String id, String username, boolean isNew) {
        String token = auth.newSessionToken();
        long expiresAt = System.currentTimeMillis() + sessionDays * 24 * 3600 * 1000;
        users.createSession(token, id, expiresAt);
        users.purgeExpiredSessions();
        // 会话缓存到 Redis，多节点共享；value 存 id|昵称，昵称变更时不失效（下次登录刷新）
        redis.cacheSession(token, id + "|" + username,
                Duration.ofMillis(expiresAt - System.currentTimeMillis()));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("token", token);
        out.put("expiresAt", expiresAt);
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("id", id);
        info.put("username", username);
        info.put("isNew", isNew);
        out.put("user", info);
        return out;
    }

    private static String str(Map<String, Object> body, String key) {
        return body == null || body.get(key) == null ? "" : String.valueOf(body.get(key));
    }
}
