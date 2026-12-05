package com.smartcanteen.backend.dto.scheduling;

import com.smartcanteen.backend.entity.KitchenResourceType;
import com.smartcanteen.backend.entity.TaskExecutionStatus;

import java.util.Objects;

public final class ScheduledResourceTask {

    private final Long orderId;
    private final Long orderItemId;
    private final Long foodItemId;
    private final KitchenResourceType resource;
    private final long durationSeconds;
    private final int sequence;
    private final SchedulingTask.ExecutionMetadata executionMetadata;
    private final boolean overdueActive;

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
                SchedulingDuration.minutesToSeconds(durationMinutes),
                sequence,
                null,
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
                SchedulingDuration.minutesToSeconds(durationMinutes),
                sequence,
                null,
                false
        );
    }

    private ScheduledResourceTask(
            Long orderId,
            Long orderItemId,
            Long foodItemId,
            KitchenResourceType resource,
            long durationSeconds,
            int sequence,
            SchedulingTask.ExecutionMetadata executionMetadata,
            boolean overdueActive
    ) {
        this.orderId = orderId;
        this.orderItemId = orderItemId;
        this.foodItemId = foodItemId;
        this.resource = resource;
        this.durationSeconds = durationSeconds;
        this.sequence = sequence;
        this.executionMetadata = executionMetadata;
        this.overdueActive = overdueActive;
    }

    public static ScheduledResourceTask fromSeconds(
            Long orderId,
            Long orderItemId,
            Long foodItemId,
            KitchenResourceType resource,
            long durationSeconds,
            int sequence
    ) {
        return fromSeconds(
                orderId,
                orderItemId,
                foodItemId,
                resource,
                durationSeconds,
                sequence,
                null,
                false
        );
    }

    public static ScheduledResourceTask fromSeconds(
            Long orderId,
            Long orderItemId,
            Long foodItemId,
            KitchenResourceType resource,
            long durationSeconds,
            int sequence,
            SchedulingTask.ExecutionMetadata executionMetadata,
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
                "Execution metadata does not match scheduled task"
            );
        }

        if (executionMetadata != null
                && (executionMetadata.status() == TaskExecutionStatus.DISPATCHED
                || executionMetadata.status() == TaskExecutionStatus.IN_PROGRESS)
                && (!Objects.equals(
                foodItemId,
                executionMetadata.foodItemId()
        )
                || resource != executionMetadata.resource())) {
            throw new IllegalArgumentException(
                    "Frozen execution identity does not match scheduled task"
            );
        }

        return new ScheduledResourceTask(
                orderId,
                orderItemId,
                foodItemId,
                resource,
                durationSeconds,
                sequence,
                executionMetadata,
                overdueActive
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

    public SchedulingTask.ExecutionMetadata executionMetadata() {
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
        if (this == other) return true;
        if (!(other instanceof ScheduledResourceTask that)) return false;
        return durationSeconds == that.durationSeconds
                && sequence == that.sequence
                && overdueActive == that.overdueActive
                && Objects.equals(orderId, that.orderId)
                && Objects.equals(orderItemId, that.orderItemId)
                && Objects.equals(foodItemId, that.foodItemId)
                && resource == that.resource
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
                resource,
                durationSeconds,
                sequence,
                executionMetadata,
                overdueActive
        );
    }
}
