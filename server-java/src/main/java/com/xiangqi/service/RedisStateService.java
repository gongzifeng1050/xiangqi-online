/** Redis 共享可序列化状态：会话缓存、认证限流计数、积分快照。
 *  所有方法均带降级：Redis 不可用时返回空/放行，由调用方回源 MySQL 或本地内存，
 *  确保单点 Redis 故障不会导致登录整体不可用。 */
package com.xiangqi.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;

@Service
public class RedisStateService {

    private static final Logger log = LoggerFactory.getLogger(RedisStateService.class);
    private static final String PREFIX_SESSION = "xq:session:";
    private static final String PREFIX_RATE = "xq:rate:";
    private static final String PREFIX_POINTS = "xq:points:";
    private static final String PREFIX_SIGNIN = "xq:signin:";

    private final StringRedisTemplate redis;

    public RedisStateService(StringRedisTemplate redis) {
        this.redis = redis;
    }

    // ---------- 会话缓存 ----------

    /** 读取会话缓存，返回原始 value（格式 id|昵称）；未命中或 Redis 故障返回 null。 */
    public String sessionValue(String token) {
        try {
            return redis.opsForValue().get(PREFIX_SESSION + token);
        } catch (Exception e) {
            log.warn("Redis 会话读取失败，降级回源 MySQL: {}", e.getMessage());
            return null;
        }
    }

    /** 写入会话缓存，TTL 与会话有效期一致。value 仅存 userId，昵称回源用户表。 */
    public void cacheSession(String token, String userId, Duration ttl) {
        try {
            redis.opsForValue().set(PREFIX_SESSION + token, userId, ttl);
        } catch (Exception e) {
            log.warn("Redis 会话写入失败: {}", e.getMessage());
        }
    }

    public void evictSession(String token) {
        try {
            redis.delete(PREFIX_SESSION + token);
        } catch (Exception e) {
            log.warn("Redis 会话删除失败: {}", e.getMessage());
        }
    }

    // ---------- 认证限流计数（多节点共享） ----------

    /** 60 秒固定窗口内计数，超过 limit 返回 true；返回 null 表示 Redis 故障，
     *  由调用方降级到本地内存计数。此三态设计避免 Redis 正常时与本地重复计数。 */
    public Boolean rateLimited(String ip, int limit, Duration window) {
        try {
            String key = PREFIX_RATE + ip;
            Long n = redis.opsForValue().increment(key);
            if (n != null && n == 1L) redis.expire(key, window);
            return n != null && n > limit;
        } catch (Exception e) {
            log.warn("Redis 限流不可用，调用方需降级: {}", e.getMessage());
            return null;
        }
    }

    // ---------- 积分缓存 ----------

    /** 读积分快照；未命中/故障返回 null。 */
    public Integer points(String userId) {
        try {
            String v = redis.opsForValue().get(PREFIX_POINTS + userId);
            return v == null ? null : Integer.valueOf(v);
        } catch (Exception e) {
            log.warn("Redis 积分读取失败: {}", e.getMessage());
            return null;
        }
    }

    public void cachePoints(String userId, int points) {
        try {
            redis.opsForValue().set(PREFIX_POINTS + userId, String.valueOf(points));
        } catch (Exception e) {
            log.warn("Redis 积分写入失败: {}", e.getMessage());
        }
    }

    // ---------- 每日签到标记（仅加速拦截，真值幂等仍在 MySQL 主键） ----------

    /** 尝试占领当日签到标记。返回 true=本次可签到；false=今日已签到。
     *  过期时间到次日起点，跨天自动失效。Redis 故障时返回 true（放行），
     *  由 MySQL 的确定性 event_id 主键承担最终幂等，避免 Redis 宕机阻断签到。 */
    public boolean trySignin(String userId, String date, Duration ttl) {
        try {
            return Boolean.TRUE.equals(
                    redis.opsForValue().setIfAbsent(PREFIX_SIGNIN + userId + ":" + date, "1", ttl));
        } catch (Exception e) {
            log.warn("Redis 签到标记失败，放行由 MySQL 幂等兜底: {}", e.getMessage());
            return true;
        }
    }

    /** 回滚当日签到标记（MQ 发送失败时调用，允许用户重试）。 */
    public void evictSignin(String userId, String date) {
        try {
            redis.delete(PREFIX_SIGNIN + userId + ":" + date);
        } catch (Exception e) {
            log.warn("Redis 签到标记回滚失败: {}", e.getMessage());
        }
    }

    /** 查询当日是否已签到；Redis 故障返回 null 表示未知，调用方回源 MySQL。 */
    public Boolean signedToday(String userId, String date) {
        try {
            return Boolean.TRUE.equals(redis.hasKey(PREFIX_SIGNIN + userId + ":" + date));
        } catch (Exception e) {
            log.warn("Redis 签到查询失败: {}", e.getMessage());
            return null;
        }
    }
}
