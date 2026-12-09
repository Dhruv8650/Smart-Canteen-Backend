package com.smartcanteen.backend.experiment.e3;

import com.smartcanteen.backend.dto.scheduling.ResourceBottleneck;
import com.smartcanteen.backend.dto.scheduling.ResourceWorkload;
import com.smartcanteen.backend.dto.scheduling.SchedulingTask;
import com.smartcanteen.backend.entity.KitchenResourceType;
import com.smartcanteen.backend.entity.Order;
import com.smartcanteen.backend.entity.OrderStatus;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Test-only equivalent of PriorityService with an explicit virtual clock.
 * Production PriorityService remains unchanged because its legacy methods use
 * the wall clock directly.
 */
final class DeterministicPriorityAdapter {

    private final double resourceCongestionWeight;
    private final double bottleneckBonusWeight;
    private final double resourceAdjustmentCap;

    DeterministicPriorityAdapter() {
        this(1.0, 0.5, 1.5);
    }

    private DeterministicPriorityAdapter(
            double resourceCongestionWeight,
            double bottleneckBonusWeight,
            double resourceAdjustmentCap
    ) {
        this.resourceCongestionWeight = resourceCongestionWeight;
        this.bottleneckBonusWeight = bottleneckBonusWeight;
        this.resourceAdjustmentCap = resourceAdjustmentCap;
    }

    double calculatePriority(
            Order order,
            int queueLoad,
            LocalDateTime referenceTime
    ) {
        Objects.requireNonNull(order, "order");
        Objects.requireNonNull(referenceTime, "referenceTime");

        long waitingMinutes = waitingMinutes(order, referenceTime);
        long cappedWaiting = Math.min(waitingMinutes, 60L);
        int totalPrepTime = order.getTotalPrepTime() == null
                || order.getTotalPrepTime() <= 0
                ? 1
                : order.getTotalPrepTime();
        double waitingWeight = queueLoad >= 10 ? 0.3 : 0.7;
        double prepWeight = queueLoad >= 10 ? 2.0 : 1.0;
        double statusBoost = order.getStatus() == OrderStatus.PREPARING
                ? 0.5
                : 0.0;

        return (prepWeight / totalPrepTime)
                + cappedWaiting * waitingWeight
                + statusBoost;
    }

    double calculateResourceAwarePriority(
            Order order,
            int queueLoad,
            List<SchedulingTask> orderTasks,
            Map<KitchenResourceType, ResourceWorkload> workloads,
            Optional<ResourceBottleneck> bottleneck,
            LocalDateTime referenceTime
    ) {
        return calculatePriority(order, queueLoad, referenceTime)
                + resourceAdjustment(orderTasks, workloads, bottleneck);
    }

    double calculateExecutionAwarePriority(
            Order order,
            int queueLoad,
            List<SchedulingTask> orderTasks,
            Map<KitchenResourceType, ResourceWorkload> workloads,
            Optional<ResourceBottleneck> bottleneck,
            LocalDateTime referenceTime
    ) {
        Objects.requireNonNull(order, "order");
        Objects.requireNonNull(referenceTime, "referenceTime");

        long remainingSeconds = 0L;
        if (orderTasks != null) {
            for (SchedulingTask task : orderTasks) {
                if (task != null && task.durationSeconds() > 0) {
                    remainingSeconds = Math.addExact(
                            remainingSeconds,
                            task.durationSeconds()
                    );
                }
            }
        }

        long waitingMinutes = waitingMinutes(order, referenceTime);
        long cappedWaiting = Math.min(waitingMinutes, 60L);
        double waitingWeight = queueLoad >= 10 ? 0.3 : 0.7;
        double prepWeight = queueLoad >= 10 ? 2.0 : 1.0;
        double remainingMinutes = remainingSeconds / 60.0;
        double preparationFactor = remainingSeconds <= 0
                ? 0.0
                : prepWeight / Math.max(1.0, remainingMinutes);
        double statusBoost = order.getStatus() == OrderStatus.PREPARING
                ? 0.5
                : 0.0;

        return preparationFactor
                + cappedWaiting * waitingWeight
                + statusBoost
                + resourceAdjustment(orderTasks, workloads, bottleneck);
    }

    private long waitingMinutes(Order order, LocalDateTime referenceTime) {
        if (order.getCreatedAt() == null) {
            return 0L;
        }
        try {
            return Math.max(
                    0L,
                    Duration.between(
                            order.getCreatedAt(),
                            referenceTime
                    ).toMinutes()
            );
        } catch (DateTimeException | ArithmeticException exception) {
            return 0L;
        }
    }

    private double resourceAdjustment(
            List<SchedulingTask> orderTasks,
            Map<KitchenResourceType, ResourceWorkload> workloads,
            Optional<ResourceBottleneck> bottleneck
    ) {
        if (orderTasks == null || orderTasks.isEmpty()
                || workloads == null || workloads.isEmpty()) {
            return 0.0;
        }

        long totalDurationSeconds = 0L;
        double weightedPressure = 0.0;
        long bottleneckDurationSeconds = 0L;
        KitchenResourceType bottleneckResource = bottleneck == null
                ? null
                : bottleneck.map(ResourceBottleneck::resource).orElse(null);
        double bottleneckPressure = bottleneck == null
                ? 0.0
                : bottleneck.map(ResourceBottleneck::pressure).orElse(0.0);
        bottleneckPressure = clamp01(bottleneckPressure);

        for (SchedulingTask task : orderTasks) {
            if (task == null || task.requiredResource() == null
                    || task.durationSeconds() <= 0) {
                continue;
            }

            long durationSeconds = task.durationSeconds();
            ResourceWorkload workload = workloads.get(task.requiredResource());
            double pressure = workload == null
                    ? 0.0
                    : clamp01(workload.pressure());
            totalDurationSeconds = Math.addExact(
                    totalDurationSeconds,
                    durationSeconds
            );
            weightedPressure += durationSeconds * pressure;
            if (task.requiredResource() == bottleneckResource) {
                bottleneckDurationSeconds = Math.addExact(
                        bottleneckDurationSeconds,
                        durationSeconds
                );
            }
        }

        if (totalDurationSeconds <= 0) {
            return 0.0;
        }

        double orderResourcePressure =
                weightedPressure / totalDurationSeconds;
        double bottleneckShare =
                bottleneckDurationSeconds / (double) totalDurationSeconds;
        double adjustment = resourceCongestionWeight
                * orderResourcePressure
                + bottleneckBonusWeight
                * bottleneckPressure
                * bottleneckShare;
        return Math.min(
                resourceAdjustmentCap,
                Math.max(0.0, adjustment)
        );
    }

    private double clamp01(double value) {
        return Math.max(0.0, Math.min(1.0, value));
    }
}
