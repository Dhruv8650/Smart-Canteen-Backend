package com.smartcanteen.backend.dto.response.scheduling;

import com.smartcanteen.backend.entity.KitchenResourceType;
import com.smartcanteen.backend.entity.TaskExecutionStatus;

public record KitchenTaskExecutionSummaryDTO(

        Long id,

        TaskExecutionStatus status,

        KitchenResourceType resource

) {
}