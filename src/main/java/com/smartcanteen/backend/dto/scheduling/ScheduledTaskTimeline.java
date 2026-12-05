package com.smartcanteen.backend.dto.scheduling;

import com.smartcanteen.backend.entity.KitchenResourceType;

import java.time.LocalDateTime;
import java.util.Objects;

public final class ScheduledTaskTimeline {

    private final Long orderId;
    private final Long orderItemId;
    private final Long foodItemId;
    private final KitchenResourceType resource;
    private final long durationSeconds;
    private final int sequence;
    private final LocalDateTime startTime;
    private final LocalDateTime endTime;

    public ScheduledTaskTimeline(
            Long orderId,
            Long orderItemId,
            Long foodItemId,
            KitchenResourceType resource,
            int durationMinutes,
            int sequence,
            LocalDateTime startTime,
            LocalDateTime endTime
    ) {
        this(
                orderId, orderItemId, foodItemId, resource,
                (long) durationMinutes, sequence, startTime, endTime,
                false
        );
    }

    public ScheduledTaskTimeline(
            Long orderId,
            Long orderItemId,
            Long foodItemId,
            KitchenResourceType resource,
            long durationMinutes,
            int sequence,
            LocalDateTime startTime,
            LocalDateTime endTime
    ) {
        this(
                orderId, orderItemId, foodItemId, resource,
                durationMinutes, sequence, startTime, endTime, false
        );
    }

    private ScheduledTaskTimeline(
            Long orderId,
            Long orderItemId,
            Long foodItemId,
            KitchenResourceType resource,
            long duration,
            int sequence,
            LocalDateTime startTime,
            LocalDateTime endTime,
            boolean durationIsSeconds
    ) {
        this.orderId = orderId;
        this.orderItemId = orderItemId;
        this.foodItemId = foodItemId;
        this.resource = resource;
        this.durationSeconds = durationIsSeconds
                ? duration
                : SchedulingDuration.minutesToSeconds(duration);
        this.sequence = sequence;
        this.startTime = startTime;
        this.endTime = endTime;
    }

    public static ScheduledTaskTimeline fromSeconds(
            Long orderId,
            Long orderItemId,
            Long foodItemId,
            KitchenResourceType resource,
            long durationSeconds,
            int sequence,
            LocalDateTime startTime,
            LocalDateTime endTime
    ) {
        return new ScheduledTaskTimeline(
                orderId, orderItemId, foodItemId, resource,
                SchedulingDuration.requireNonNegativeSeconds(
                        durationSeconds
                ), sequence, startTime, endTime, true
        );
    }

    public Long orderId() { return orderId; }
    public Long orderItemId() { return orderItemId; }
    public Long foodItemId() { return foodItemId; }
    public KitchenResourceType resource() { return resource; }
    public long durationSeconds() { return durationSeconds; }

    public int durationMinutes() {
        return Math.toIntExact(
                SchedulingDuration.legacyPresentationMinutes(
                        durationSeconds
                )
        );
    }

    public int sequence() { return sequence; }
    public LocalDateTime startTime() { return startTime; }
    public LocalDateTime endTime() { return endTime; }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof ScheduledTaskTimeline that)) return false;
        return durationSeconds == that.durationSeconds
                && sequence == that.sequence
                && Objects.equals(orderId, that.orderId)
                && Objects.equals(orderItemId, that.orderItemId)
                && Objects.equals(foodItemId, that.foodItemId)
                && resource == that.resource
                && Objects.equals(startTime, that.startTime)
                && Objects.equals(endTime, that.endTime);
    }

    @Override
    public int hashCode() {
        return Objects.hash(
                orderId, orderItemId, foodItemId, resource,
                durationSeconds, sequence, startTime, endTime
        );
    }
}
