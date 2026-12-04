package com.smartcanteen.backend.dto.response.scheduling;

import com.fasterxml.jackson.annotation.JsonInclude;

import lombok.Data;

@Data
public class KitchenDispatchTaskResponseDTO {

    private Long orderId;

    private Long orderItemId;

    private Long foodItemId;

    private int durationMinutes;

    private int sequence;

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private KitchenTaskExecutionSummaryDTO execution;


    public KitchenDispatchTaskResponseDTO(
            Long orderId,
            Long orderItemId,
            Long foodItemId,
            int durationMinutes,
            int sequence
    ) {

        this.orderId = orderId;

        this.orderItemId = orderItemId;

        this.foodItemId = foodItemId;

        this.durationMinutes = durationMinutes;

        this.sequence = sequence;
    }
}