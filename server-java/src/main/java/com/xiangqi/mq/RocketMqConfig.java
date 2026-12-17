/** RocketMQ 原生客户端生命周期管理：生产者同步发送积分事件，消费者推模式幂等消费。
 *  采用原生 API 而非 starter，避免 starter 2.3.x(javax/Spring Boot 2.7) 与
 *  本项目 Spring Boot 3.3(jakarta) 的兼容问题，且与 broker 5.3.0 版本一致。 */
package com.xiangqi.mq;

import jakarta.annotation.PreDestroy;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.common.consumer.ConsumeFromWhere;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RocketMqConfig {

    private static final Logger log = LoggerFactory.getLogger(RocketMqConfig.class);

    private DefaultMQProducer producer;
    private DefaultMQPushConsumer consumer;

    @Value("${app.rocketmq.name-server}")
    private String nameServer;

    @Value("${app.rocketmq.topic-points}")
    private String topicPoints;

    @Value("${app.rocketmq.consumer-group}")
    private String consumerGroup;

    @Value("${app.rocketmq.producer-group}")
    private String producerGroup;

    @Bean
    public DefaultMQProducer pointProducer() throws Exception {
        producer = new DefaultMQProducer(producerGroup);
        producer.setNamesrvAddr(nameServer);
        producer.setSendMsgTimeout(5000);
        producer.setRetryTimesWhenSendFailed(2);
        producer.start();
        log.info("RocketMQ 生产者启动 nameServer={} group={}", nameServer, producerGroup);
        return producer;
    }

    @Bean
    public DefaultMQPushConsumer rocketMqPushConsumer(PointConsumer listener) throws Exception {
        consumer = new DefaultMQPushConsumer(consumerGroup);
        consumer.setNamesrvAddr(nameServer);
        consumer.setConsumeFromWhere(ConsumeFromWhere.CONSUME_FROM_LAST_OFFSET);
        consumer.setMaxReconsumeTimes(16);
        consumer.subscribe(topicPoints, "*");
        consumer.registerMessageListener(listener);
        consumer.start();
        log.info("RocketMQ 消费者启动 nameServer={} topic={} group={}", nameServer, topicPoints, consumerGroup);
        return consumer;
    }

    @PreDestroy
    public void shutdown() {
        if (producer != null) producer.shutdown();
        if (consumer != null) consumer.shutdown();
        log.info("RocketMQ 生产者/消费者已关闭");
    }
}
