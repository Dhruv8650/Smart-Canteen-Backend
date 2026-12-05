package com.smartcanteen.backend.service.scheduling;

import com.smartcanteen.backend.dto.scheduling.SchedulingTask;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.Objects;

public record ExecutionAwareSchedulingContext(
        LocalDateTime referenceTime,
        PreparationTimeEstimateService.EstimateContext estimateContext,
        Map<Long, SchedulingTask.ExecutionMetadata> latestExecutions
) {

    public ExecutionAwareSchedulingContext {
        referenceTime = Objects.requireNonNull(
                referenceTime,
                "referenceTime must not be null"
        );
        estimateContext = Objects.requireNonNull(
                estimateContext,
                "estimateContext must not be null"
        );

        if (latestExecutions == null || latestExecutions.isEmpty()) {
            latestExecutions = Map.of();
        } else {
            for (Map.Entry<Long, SchedulingTask.ExecutionMetadata> entry :
                    latestExecutions.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null) {
                    throw new IllegalArgumentException(
                            "Execution context entries must not be null"
                    );
                }
                if (!entry.getKey().equals(
                        entry.getValue().orderItemId())) {
                    throw new IllegalArgumentException(
                            "Execution context key does not match order item"
                    );
                }
            }
            latestExecutions = Map.copyOf(latestExecutions);
        }
    }

    public SchedulingTask.ExecutionMetadata executionFor(
            Long orderItemId
    ) {
        return orderItemId == null
                ? null
                : latestExecutions.get(orderItemId);
    }
}
