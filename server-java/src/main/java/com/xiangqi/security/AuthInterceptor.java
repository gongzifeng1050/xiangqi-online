/** Bearer 认证；SSE 的 EventSource 无法设置请求头，故同时接受 token 查询参数。 */
package com.xiangqi.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xiangqi.repository.UserRepository;
import com.xiangqi.service.ApiException;
import com.xiangqi.service.RedisStateService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.Map;

@Component
public class AuthInterceptor implements HandlerInterceptor {

    private final UserRepository users;
    private final RedisStateService redis;
    private final ObjectMapper mapper = new ObjectMapper();

    public AuthInterceptor(UserRepository users, RedisStateService redis) {
        this.users = users;
        this.redis = redis;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        try {
            String header = request.getHeader("Authorization");
            String token = (header != null && header.startsWith("Bearer "))
                    ? header.substring(7).trim() : request.getParameter("token");
            if (token == null || token.isBlank()) throw ApiException.unauthorized("请先登录");

            // 优先 Redis 会话缓存（多节点共享，命中免去一次 MySQL 查询）
            String cached = redis.sessionValue(token);
            if (cached != null) {
                String[] parts = cached.split("\\|", 2);
                request.setAttribute("userId", parts[0]);
                request.setAttribute("nickname", parts.length > 1 ? parts[1] : parts[0]);
                request.setAttribute("token", token);
                return true;
            }
            // 未命中或 Redis 故障，回源 MySQL（Redis 会话与 DB 双写，DB 为真值）
            Map<String, Object> row = users.findSessionUser(token);
            if (row == null) throw ApiException.unauthorized("登录已失效，请重新登录");
            String userId = String.valueOf(row.get("id"));
            String nickname = String.valueOf(row.get("nickname"));
            request.setAttribute("userId", userId);
            request.setAttribute("nickname", nickname);
            request.setAttribute("token", token);
            return true;
        } catch (ApiException e) {
            // 拦截器抛出的异常不经过 @RestControllerAdvice，需在此直接写出 JSON 响应
            response.setStatus(e.status());
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write(mapper.writeValueAsString(Map.of("error", e.getMessage())));
            return false;
        }
    }
}
