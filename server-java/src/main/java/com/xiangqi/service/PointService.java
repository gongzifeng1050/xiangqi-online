/** 积分服务。规则：默认 0 分；每日签到 +1（每天一次）；对局胜 +3 / 和 +2 / 负 +1。
 *  所有积分变动都走 RocketMQ 持久化事件，消费端按确定性 eventId 幂等落库；
 *  查询走 Redis 优先、MySQL 兜底。 */
package com.xiangqi.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xiangqi.domain.Game;
import com.xiangqi.mq.PointEvent;
import com.xiangqi.repository.PointRepository;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.common.message.Message;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;

@Service
public class PointService {

    private static final Logger log = LoggerFactory.getLogger(PointService.class);
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final PointRepository points;
    private final RedisStateService redis;
    private final DefaultMQProducer producer;
    private final ObjectMapper mapper = new ObjectMapper();

    @Value("${app.rocketmq.topic-points}")
    private String topicPoints;

    public PointService(PointRepository points, RedisStateService redis, DefaultMQProducer producer) {
        this.points = points;
        this.redis = redis;
        this.producer = producer;
    }

    /** 每日签到：确定性 eventId 保证每天只能加一次分。
     *  Redis SETNX 做即时拦截（当天重复点击直接返回 already），MySQL 主键做最终幂等。 */
    public Map<String, Object> signin(String userId) {
        String date = LocalDate.now(ZONE).toString();
        // 标记过期到次日零点，跨天自动失效；用 epoch 差精确计算 TTL
        long ttlSeconds = ChronoUnit.SECONDS.between(
                java.time.LocalDateTime.now(ZONE),
                LocalDate.now(ZONE).plusDays(1).atStartOfDay(ZONE));
        Duration ttl = Duration.ofSeconds(Math.max(ttlSeconds, 60));

        if (!redis.trySignin(userId, date, ttl)) {
            return Map.of("ok", false, "status", "already", "message", "今日已签到，请明天再来");
        }

        String eventId = "signin:" + userId + ":" + date;
        // Redis 放行但 MySQL 已有该事件（如 Redis 曾故障期间的重复），仍判为已签到
        if (points.eventExists(eventId)) {
            return Map.of("ok", false, "status", "already", "message", "今日已签到，请明天再来");
        }
        try {
            publish(eventId, userId, "signin", 1);
        } catch (RuntimeException e) {
            // 消息没发出则回滚标记，避免用户当天既没加分又被锁住
            redis.evictSignin(userId, date);
            throw e;
        }
        return Map.of("ok", true, "status", "accepted", "eventId", eventId,
                "message", "签到成功 +1 分");
    }

    /** 对局结算：由 GameService.finishGame 调用，遍历真人玩家按胜负加分。
     *  AI 不参与积分。eventId = game:<对局ID>:<用户>，保证每局每人只结算一次。 */
    public void settleGame(Game g) {
        String winner = g.result == null ? null : String.valueOf(g.result.get("winner"));
        if (winner == null) return;
        // 对真人玩家结算；赢+3 / 和+2 / 负+1
        settlePlayer(g.id, g.redUserId, winner, "red");
        settlePlayer(g.id, g.blackUserId, winner, "black");
    }

    private void settlePlayer(String gameId, String userId, String winner, String side) {
        if (userId == null || userId.isBlank()) return; // AI 或空席不结算
        String type;
        int delta;
        if ("draw".equals(winner)) {
            type = "game_draw";
            delta = 2;
        } else if (winner.equals(side)) {
            type = "game_win";
            delta = 3;
        } else {
            type = "game_loss";
            delta = 1;
        }
        String eventId = "game:" + gameId + ":" + userId;
        try {
            publish(eventId, userId, type, delta);
            log.info("对局积分结算已发送 gameId={} userId={} type={} delta={}", gameId, userId, type, delta);
        } catch (Exception e) {
            // 结算失败不能影响对局结束本身，记录日志即可（事件未发出，该局积分不计）
            log.error("对局积分结算发送失败 gameId={} userId={}", gameId, userId, e);
        }
    }

    /** 发送一条积分事件到 RocketMQ。 */
    private void publish(String eventId, String userId, String eventType, int delta) {
        try {
            PointEvent event = new PointEvent(eventId, userId, eventType, delta, System.currentTimeMillis());
            byte[] body = mapper.writeValueAsBytes(event);
            Message msg = new Message(topicPoints, eventType, eventId, body);
            producer.send(msg);
            log.info("积分事件已发送 eventId={} userId={} type={} delta={}", eventId, userId, eventType, delta);
        } catch (Exception e) {
            log.error("积分事件发送失败 eventId={} userId={}", eventId, userId, e);
            throw new IllegalStateException("积分操作失败，请稍后重试", e);
        }
    }

    /** 积分排行榜：直接查 MySQL 真值取前 N 名（榜单对实时性要求不高，且积分由 MQ 异步落库）。 */
    public java.util.List<Map<String, Object>> leaderboard(int limit) {
        return points.leaderboard(limit);
    }

    /** 查询积分：先读 Redis 缓存，未命中回源 MySQL 并回填；签到状态 Redis 优先、MySQL 兜底。 */
    public Map<String, Object> get(String userId) {
        String date = LocalDate.now(ZONE).toString();
        Map<String, Object> row = points.findPoints(userId);
        Integer cached = redis.points(userId);
        int balance = cached != null ? cached : (Integer) row.get("points");
        if (cached == null) redis.cachePoints(userId, balance);

        Boolean signedFlag = redis.signedToday(userId, date);
        boolean signedToday = signedFlag != null ? signedFlag : points.signinExists(userId, date);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("userId", userId);
        out.put("points", balance);
        out.put("totalSignin", row.get("totalSignin"));
        out.put("wins", row.get("wins"));
        out.put("draws", row.get("draws"));
        out.put("losses", row.get("losses"));
        out.put("signedToday", signedToday);
        out.put("source", cached != null ? "cache" : "db");
        return out;
    }
}
