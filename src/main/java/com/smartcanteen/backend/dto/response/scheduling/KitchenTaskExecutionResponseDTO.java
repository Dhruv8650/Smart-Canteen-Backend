package com.smartcanteen.backend.dto.response.scheduling;

import com.smartcanteen.backend.entity.KitchenResourceType;
import com.smartcanteen.backend.entity.TaskExecutionStatus;

import java.time.Instant;

public record KitchenTaskExecutionResponseDTO(

        Long id,

        Long orderId,

        Long orderItemId,

        Long foodItemId,

        KitchenResourceType resource,

        int quantity,

        long scheduleGeneration,

        long predictedDurationSeconds,

        TaskExecutionStatus status,

        Instant dispatchedAt,

        Instant startedAt,

        Instant completedAt,

        Long actualDurationSeconds,

        Instant abandonedAt,

        Instant updatedAt

) {
}