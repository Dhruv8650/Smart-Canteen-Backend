package com.smartcanteen.backend.dto.scheduling;

import com.smartcanteen.backend.entity.KitchenResourceType;

import java.util.Objects;

public final class SchedulingTask {

    private final Long orderId;
    private final Long orderItemId;
    private final Long foodItemId;
    private final Integer quantity;
    private final KitchenResourceType requiredResource;
    private final long durationSeconds;

    public SchedulingTask(
            Long orderId,
            Long orderItemId,
            Long foodItemId,
            Integer quantity,
            KitchenResourceType requiredResource,
            int durationMinutes
    ) {
        this(
                orderId,
                orderItemId,
                foodItemId,
                quantity,
                requiredResource,
                (long) durationMinutes
        );
    }

    public SchedulingTask(
            Long orderId,
            Long orderItemId,
            Long foodItemId,
            Integer quantity,
            KitchenResourceType requiredResource,
            long durationMinutes
    ) {
        this(
                orderId,
                orderItemId,
                foodItemId,
                quantity,
                requiredResource,
                SchedulingDuration.minutesToSeconds(durationMinutes),
                true
        );
    }

    private SchedulingTask(
            Long orderId,
            Long orderItemId,
            Long foodItemId,
            Integer quantity,
            KitchenResourceType requiredResource,
            long durationSeconds,
            boolean internal
    ) {
        this.orderId = orderId;
        this.orderItemId = orderItemId;
        this.foodItemId = foodItemId;
        this.quantity = quantity;
        this.requiredResource = requiredResource;
        this.durationSeconds = durationSeconds;
    }

    public static SchedulingTask fromSeconds(
            Long orderId,
            Long orderItemId,
            Long foodItemId,
            Integer quantity,
            KitchenResourceType requiredResource,
            long durationSeconds
    ) {
        return new SchedulingTask(
                orderId,
                orderItemId,
                foodItemId,
                quantity,
                requiredResource,
                SchedulingDuration.requireNonNegativeSeconds(
                        durationSeconds
                ),
                true
        );
    }

    public Long orderId() {
        return orderId;
    }

    public Long orderItemId() {
        return orderItemId;
    }

    public Long foodItemId() {
        return foodItemId;
    }

    public Integer quantity() {
        return quantity;
    }

    public KitchenResourceType requiredResource() {
        return requiredResource;
    }

    public long durationSeconds() {
        return durationSeconds;
    }

    public int durationMinutes() {
        return Math.toIntExact(
                SchedulingDuration.legacyPresentationMinutes(
                        durationSeconds
                )
        );
    }

    @Override
    public boolean equals(Object other) {

        if (this == other) {
            return true;
        }

        if (!(other instanceof SchedulingTask that)) {
            return false;
        }

        return durationSeconds == that.durationSeconds
                && Objects.equals(orderId, that.orderId)
                && Objects.equals(orderItemId, that.orderItemId)
                && Objects.equals(foodItemId, that.foodItemId)
                && Objects.equals(quantity, that.quantity)
                && requiredResource == that.requiredResource;
    }

    @Override
    public int hashCode() {

        return Objects.hash(
                orderId,
                orderItemId,
                foodItemId,
                quantity,
                requiredResource,
                durationSeconds
        );
    }

    @Override
    public String toString() {

        return "SchedulingTask["
                + "orderId=" + orderId
                + ", orderItemId=" + orderItemId
                + ", foodItemId=" + foodItemId
                + ", quantity=" + quantity
                + ", requiredResource=" + requiredResource
                + ", durationSeconds=" + durationSeconds
                + ']';
    }
}