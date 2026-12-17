/** 积分事件消费者：接收 MQ 消息，做幂等落库 + 刷新 Redis 缓存。 */
package com.xiangqi.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xiangqi.repository.PointRepository;
import com.xiangqi.service.RedisStateService;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyContext;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.client.consumer.listener.MessageListenerConcurrently;
import org.apache.rocketmq.common.message.MessageExt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.List;

@Component
public class PointConsumer implements MessageListenerConcurrently {

    private static final Logger log = LoggerFactory.getLogger(PointConsumer.class);

    private final PointRepository points;
    private final RedisStateService redis;
    private final ObjectMapper mapper = new ObjectMapper();

    public PointConsumer(PointRepository points, RedisStateService redis) {
        this.points = points;
        this.redis = redis;
    }

    @Override
    public ConsumeConcurrentlyStatus consumeMessage(List<MessageExt> msgs, ConsumeConcurrentlyContext ctx) {
        for (MessageExt msg : msgs) {
            try {
                PointEvent event = mapper.readValue(msg.getBody(), PointEvent.class);
                // 幂等：主键冲突时 insertEvent 返回 0，说明该事件已消费过，直接跳过
                int inserted = points.insertEvent(event.getEventId(), event.getUserId(),
                        event.getEventType(), event.getDelta(), event.getCreatedAt());
                if (inserted == 1) {
                    points.applyPoints(event.getUserId(), event.getEventType(), event.getDelta());
                    points.markApplied(event.getEventId());
                }
                // 无论是否新事件，都按数据库真值刷新缓存，避免缓存与库不一致
                int balance = ((Number) points.findPoints(event.getUserId()).get("points")).intValue();
                redis.cachePoints(event.getUserId(), balance);
                log.info("积分事件消费成功 eventId={} userId={} delta={} duplicate={}",
                        event.getEventId(), event.getUserId(), event.getDelta(), inserted == 0);
            } catch (Exception e) {
                log.error("积分事件消费失败 msgId={}, 稍后重试", msg.getMsgId(), e);
                // 返回 RECONSUME_LATER，RocketMQ 按重试队列重投，保证最终一致
                return ConsumeConcurrentlyStatus.RECONSUME_LATER;
            }
        }
        return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
    }
}
