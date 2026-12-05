package com.smartcanteen.backend.dto.scheduling;

import com.smartcanteen.backend.entity.KitchenResourceType;

import java.util.Objects;

public final class ScheduledResourceTask {

    private final Long orderId;
    private final Long orderItemId;
    private final Long foodItemId;
    private final KitchenResourceType resource;
    private final long durationSeconds;
    private final int sequence;

    public ScheduledResourceTask(
            Long orderId,
            Long orderItemId,
            Long foodItemId,
            KitchenResourceType resource,
            int durationMinutes,
            int sequence
    ) {
        this(
                orderId,
                orderItemId,
                foodItemId,
                resource,
                (long) durationMinutes,
                sequence,
                false
        );
    }

    public ScheduledResourceTask(
            Long orderId,
            Long orderItemId,
            Long foodItemId,
            KitchenResourceType resource,
            long durationMinutes,
            int sequence
    ) {
        this(
                orderId,
                orderItemId,
                foodItemId,
                resource,
                durationMinutes,
                sequence,
                false
        );
    }

    private ScheduledResourceTask(
            Long orderId,
            Long orderItemId,
            Long foodItemId,
            KitchenResourceType resource,
            long duration,
            int sequence,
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
    }

    public static ScheduledResourceTask fromSeconds(
            Long orderId,
            Long orderItemId,
            Long foodItemId,
            KitchenResourceType resource,
            long durationSeconds,
            int sequence
    ) {
        return new ScheduledResourceTask(
                orderId,
                orderItemId,
                foodItemId,
                resource,
                SchedulingDuration.requireNonNegativeSeconds(
                        durationSeconds
                ),
                sequence,
                true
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

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof ScheduledResourceTask that)) return false;
        return durationSeconds == that.durationSeconds
                && sequence == that.sequence
                && Objects.equals(orderId, that.orderId)
                && Objects.equals(orderItemId, that.orderItemId)
                && Objects.equals(foodItemId, that.foodItemId)
                && resource == that.resource;
    }

    @Override
    public int hashCode() {
        return Objects.hash(
                orderId, orderItemId, foodItemId, resource,
                durationSeconds, sequence
        );
    }
}
