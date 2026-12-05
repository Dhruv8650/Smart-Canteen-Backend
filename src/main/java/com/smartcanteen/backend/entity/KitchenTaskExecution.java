package com.smartcanteen.backend.entity;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Check;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Objects;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(
        name = "kitchen_task_executions",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_task_execution_item_generation",
                columnNames = {
                        "order_item_id",
                        "schedule_generation"
                }
        )
)
@Check(constraints = """
        quantity > 0
        and schedule_generation > 0
        and predicted_duration_seconds >= 0
        and (
            actual_duration_seconds is null
            or actual_duration_seconds >= 0
        )
        """)
public class KitchenTaskExecution {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(
            fetch = FetchType.LAZY,
            optional = false
    )
    @JoinColumn(
            name = "order_item_id",
            nullable = false,
            updatable = false
    )
    private OrderItem orderItem;

    @ManyToOne(
            fetch = FetchType.LAZY,
            optional = false
    )
    @JoinColumn(
            name = "food_item_id",
            nullable = false,
            updatable = false
    )
    private FoodItem foodItem;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    private KitchenResourceType resource;

    @Column(nullable = false, updatable = false)
    private int quantity;

    @Column(
            name = "schedule_generation",
            nullable = false,
            updatable = false
    )
    private long scheduleGeneration;

    @Column(
            name = "predicted_duration_seconds",
            nullable = false,
            updatable = false
    )
    private long predictedDurationSeconds;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private TaskExecutionStatus status;

    @Column(nullable = false, updatable = false)
    private LocalDateTime dispatchedAt;

    private LocalDateTime startedAt;

    private LocalDateTime completedAt;

    private Long actualDurationSeconds;

    private LocalDateTime abandonedAt;

    @Column(nullable = false)
    private LocalDateTime updatedAt;

    @Column(name = "adaptive_estimate_applied_at")
    private LocalDateTime adaptiveEstimateAppliedAt;

    @Version
    @Column(nullable = false)
    private Long version;


    public KitchenTaskExecution(
            OrderItem orderItem,
            KitchenResourceType resource,
            long scheduleGeneration,
            long predictedDurationSeconds,
            LocalDateTime dispatchedAt
    ) {

        this.orderItem = Objects.requireNonNull(
                orderItem,
                "Order item cannot be null"
        );

        this.foodItem = Objects.requireNonNull(
                orderItem.getFoodItem(),
                "Food item cannot be null"
        );

        this.resource = Objects.requireNonNull(
                resource,
                "Resource cannot be null"
        );

        Integer itemQuantity = orderItem.getQuantity();

        if (itemQuantity == null || itemQuantity <= 0) {
            throw new IllegalArgumentException(
                    "Quantity must be positive"
            );
        }

        if (scheduleGeneration <= 0) {
            throw new IllegalArgumentException(
                    "Schedule generation must be positive"
            );
        }

        if (predictedDurationSeconds < 0) {
            throw new IllegalArgumentException(
                    "Predicted duration cannot be negative"
            );
        }

        this.quantity = itemQuantity;

        this.scheduleGeneration = scheduleGeneration;

        this.predictedDurationSeconds =
                predictedDurationSeconds;

        this.dispatchedAt = Objects.requireNonNull(
                dispatchedAt,
                "Dispatch timestamp cannot be null"
        );

        this.updatedAt = dispatchedAt;

        this.status = TaskExecutionStatus.DISPATCHED;
    }


    public void start(LocalDateTime now) {

        if (status != TaskExecutionStatus.DISPATCHED) {
            throw new IllegalStateException(
                    "Only a dispatched execution can be started"
            );
        }

        validateTransitionTime(now);

        this.startedAt = now;
        this.updatedAt = now;
        this.status = TaskExecutionStatus.IN_PROGRESS;
    }


    public void complete(LocalDateTime now) {

        if (status != TaskExecutionStatus.IN_PROGRESS) {
            throw new IllegalStateException(
                    "Only an in-progress execution can be completed"
            );
        }

        if (startedAt == null) {
            throw new IllegalStateException(
                    "Execution start timestamp is missing"
            );
        }

        validateTransitionTime(now);

        this.actualDurationSeconds =
                Duration.between(startedAt, now).getSeconds();

        this.completedAt = now;
        this.updatedAt = now;
        this.status = TaskExecutionStatus.COMPLETED;
    }


    public void abandon(LocalDateTime now) {

        if (status != TaskExecutionStatus.DISPATCHED
                && status != TaskExecutionStatus.IN_PROGRESS) {

            throw new IllegalStateException(
                    "Only an open execution can be abandoned"
            );
        }

        validateTransitionTime(now);

        this.abandonedAt = now;
        this.updatedAt = now;
        this.status = TaskExecutionStatus.ABANDONED;
    }


    public boolean isHistoricalSample() {

        return status == TaskExecutionStatus.COMPLETED

                && quantity > 0

                && predictedDurationSeconds >= 0

                && dispatchedAt != null

                && startedAt != null

                && completedAt != null

                && abandonedAt == null

                && !startedAt.isBefore(dispatchedAt)

                && !completedAt.isBefore(startedAt)

                && actualDurationSeconds != null

                && actualDurationSeconds > 0

                && actualDurationSeconds ==
                Duration.between(
                        startedAt,
                        completedAt
                ).getSeconds();
    }


    private void validateTransitionTime(LocalDateTime now) {

        Objects.requireNonNull(
                now,
                "Execution timestamp cannot be null"
        );

        if (updatedAt != null && now.isBefore(updatedAt)) {

            throw new IllegalArgumentException(
                    "Execution timestamp cannot move backwards"
            );
        }
    }

    public void markAdaptiveEstimateApplied(
            LocalDateTime appliedAt
    ) {

        Objects.requireNonNull(
                appliedAt,
                "Adaptive estimate timestamp cannot be null"
        );

        if (!isHistoricalSample()) {

            throw new IllegalStateException(
                    "Only a valid completed execution can be marked as learned"
            );
        }

        if (appliedAt.isBefore(completedAt)) {

            throw new IllegalArgumentException(
                    "Adaptive estimate timestamp cannot precede completion"
            );
        }

        if (adaptiveEstimateAppliedAt == null) {

            adaptiveEstimateAppliedAt = appliedAt;
        }
    }
}