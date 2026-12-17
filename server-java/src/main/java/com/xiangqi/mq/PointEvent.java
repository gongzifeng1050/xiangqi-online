/** 积分事件消息体：eventId 为确定性业务键（signin:用户:日期 / game:对局:用户），
 *  消费端据此幂等——既防 MQ 重复投递，也保证每日签到一次、每局结算一次。 */
package com.xiangqi.mq;

public class PointEvent {
    private String eventId;
    private String userId;
    /** signin / game_win / game_draw / game_loss */
    private String eventType;
    private int delta;
    private long createdAt;

    public PointEvent() { }

    public PointEvent(String eventId, String userId, String eventType, int delta, long createdAt) {
        this.eventId = eventId;
        this.userId = userId;
        this.eventType = eventType;
        this.delta = delta;
        this.createdAt = createdAt;
    }

    public String getEventId() { return eventId; }
    public void setEventId(String eventId) { this.eventId = eventId; }
    public String getUserId() { return userId; }
    public void setUserId(String userId) { this.userId = userId; }
    public String getEventType() { return eventType; }
    public void setEventType(String eventType) { this.eventType = eventType; }
    public int getDelta() { return delta; }
    public void setDelta(int delta) { this.delta = delta; }
    public long getCreatedAt() { return createdAt; }
    public void setCreatedAt(long createdAt) { this.createdAt = createdAt; }
}
