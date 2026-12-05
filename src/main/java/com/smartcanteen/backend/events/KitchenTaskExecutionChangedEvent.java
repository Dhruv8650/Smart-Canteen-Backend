package com.smartcanteen.backend.events;

import com.smartcanteen.backend.entity.KitchenTaskExecution;
import com.smartcanteen.backend.entity.OrderItem;
import com.smartcanteen.backend.entity.TaskExecutionStatus;

import java.util.Objects;

/**
 * Immutable notification that a persisted kitchen execution changed state.
 * The event deliberately contains identifiers only so that listeners must
 * reload committed state before calculating a schedule.
 */
public record KitchenTaskExecutionChangedEvent(
        Long orderId,
        Long orderItemId,
        Long executionId,
        long scheduleGeneration,
        TaskExecutionStatus status
) {

    public KitchenTaskExecutionChangedEvent {
        requirePositive(orderId, "orderId");
        requirePositive(orderItemId, "orderItemId");
        requirePositive(executionId, "executionId");

        if (scheduleGeneration <= 0) {
            throw new IllegalArgumentException(
                    "scheduleGeneration must be positive"
            );
        }

        Objects.requireNonNull(status, "status");
    }

    public static KitchenTaskExecutionChangedEvent from(
            KitchenTaskExecution execution
    ) {
        Objects.requireNonNull(execution, "execution");

        OrderItem item = Objects.requireNonNull(
                execution.getOrderItem(),
                "execution.orderItem"
        );

        if (item.getOrder() == null) {
            throw new IllegalStateException(
                    "Execution order item is not associated with an order"
            );
        }

        return new KitchenTaskExecutionChangedEvent(
                item.getOrder().getId(),
                item.getId(),
                execution.getId(),
                execution.getScheduleGeneration(),
                execution.getStatus()
        );
    }

    private static void requirePositive(Long value, String name) {
        if (value == null || value <= 0) {
            throw new IllegalArgumentException(
                    name + " must be a positive identifier"
            );
        }
    }
}
