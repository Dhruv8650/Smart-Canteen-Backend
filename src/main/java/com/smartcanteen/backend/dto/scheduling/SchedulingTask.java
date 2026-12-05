package com.smartcanteen.backend.dto.scheduling;

import com.smartcanteen.backend.entity.KitchenResourceType;
import com.smartcanteen.backend.entity.TaskExecutionStatus;

import java.time.LocalDateTime;
import java.util.Objects;

public final class SchedulingTask {

    private final Long orderId;
    private final Long orderItemId;
    private final Long foodItemId;
    private final Integer quantity;
    private final KitchenResourceType requiredResource;
    private final long durationSeconds;
    private final ExecutionMetadata executionMetadata;
    private final boolean overdueActive;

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
                null,
                false
        );
    }

    private SchedulingTask(
            Long orderId,
            Long orderItemId,
            Long foodItemId,
            Integer quantity,
            KitchenResourceType requiredResource,
            long durationSeconds,
            ExecutionMetadata executionMetadata,
            boolean overdueActive
    ) {
        this.orderId = orderId;
        this.orderItemId = orderItemId;
        this.foodItemId = foodItemId;
        this.quantity = quantity;
        this.requiredResource = requiredResource;
        this.durationSeconds = durationSeconds;
        this.executionMetadata = executionMetadata;
        this.overdueActive = overdueActive;
    }

    public static SchedulingTask fromSeconds(
            Long orderId,
            Long orderItemId,
            Long foodItemId,
            Integer quantity,
            KitchenResourceType requiredResource,
            long durationSeconds
    ) {
        return fromSeconds(
                orderId,
                orderItemId,
                foodItemId,
                quantity,
                requiredResource,
                durationSeconds,
                null,
                false
        );
    }

    public static SchedulingTask fromSeconds(
            Long orderId,
            Long orderItemId,
            Long foodItemId,
            Integer quantity,
            KitchenResourceType requiredResource,
            long durationSeconds,
            ExecutionMetadata executionMetadata,
            boolean overdueActive
    ) {
        SchedulingDuration.requireNonNegativeSeconds(durationSeconds);

        if (overdueActive && (executionMetadata == null
                || executionMetadata.status() != TaskExecutionStatus.IN_PROGRESS
                || durationSeconds != 0L)) {
            throw new IllegalArgumentException(
                    "Only zero-duration in-progress tasks can be overdue"
            );
        }

        if (executionMetadata != null
                && (!Objects.equals(orderId, executionMetadata.orderId())
                || !Objects.equals(
                orderItemId,
                executionMetadata.orderItemId()
        ))) {
            throw new IllegalArgumentException(
                    "Execution metadata does not match scheduling task"
                );
        }

        if (executionMetadata != null
                && (executionMetadata.status() == TaskExecutionStatus.DISPATCHED
                || executionMetadata.status() == TaskExecutionStatus.IN_PROGRESS)
                && (!Objects.equals(
                foodItemId,
                executionMetadata.foodItemId()
        )
                || !Objects.equals(
                quantity,
                executionMetadata.quantity()
        )
                || requiredResource != executionMetadata.resource())) {
            throw new IllegalArgumentException(
                    "Frozen execution identity does not match scheduling task"
            );
        }

        return new SchedulingTask(
                orderId,
                orderItemId,
                foodItemId,
                quantity,
                requiredResource,
                durationSeconds,
                executionMetadata,
                overdueActive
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

    public ExecutionMetadata executionMetadata() {
        return executionMetadata;
    }

    public TaskExecutionStatus executionStatus() {
        return executionMetadata == null
                ? null
                : executionMetadata.status();
    }

    public boolean isInProgress() {
        return executionStatus() == TaskExecutionStatus.IN_PROGRESS;
    }

    public boolean isDispatched() {
        return executionStatus() == TaskExecutionStatus.DISPATCHED;
    }

    public boolean isActiveExecution() {
        return isInProgress() || isDispatched();
    }

    public boolean isOverdueActive() {
        return overdueActive;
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
                && overdueActive == that.overdueActive
                && Objects.equals(orderId, that.orderId)
                && Objects.equals(orderItemId, that.orderItemId)
                && Objects.equals(foodItemId, that.foodItemId)
                && Objects.equals(quantity, that.quantity)
                && requiredResource == that.requiredResource
                && Objects.equals(
                executionMetadata,
                that.executionMetadata
        );
    }

    @Override
    public int hashCode() {
        return Objects.hash(
                orderId,
                orderItemId,
                foodItemId,
                quantity,
                requiredResource,
                durationSeconds,
                executionMetadata,
                overdueActive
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
                + ", executionMetadata=" + executionMetadata
                + ", overdueActive=" + overdueActive
                + ']';
    }

    public record ExecutionMetadata(
            Long executionId,
            Long orderId,
            Long orderItemId,
            Long foodItemId,
            int quantity,
            long scheduleGeneration,
            TaskExecutionStatus status,
            KitchenResourceType resource,
            long predictedDurationSeconds,
            LocalDateTime dispatchedAt,
            LocalDateTime startedAt
    ) {
        public ExecutionMetadata {
            Objects.requireNonNull(executionId, "executionId must not be null");
            Objects.requireNonNull(orderId, "orderId must not be null");
            Objects.requireNonNull(orderItemId, "orderItemId must not be null");
            Objects.requireNonNull(foodItemId, "foodItemId must not be null");
            Objects.requireNonNull(status, "status must not be null");
            Objects.requireNonNull(resource, "resource must not be null");
            Objects.requireNonNull(dispatchedAt, "dispatchedAt must not be null");

            if (quantity <= 0) {
                throw new IllegalArgumentException("quantity must be positive");
            }
            if (scheduleGeneration <= 0) {
                throw new IllegalArgumentException(
                        "scheduleGeneration must be positive"
                );
            }
            if (predictedDurationSeconds < 0) {
                throw new IllegalArgumentException(
                        "predictedDurationSeconds cannot be negative"
                );
            }
        }
    }
}
