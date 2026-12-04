package com.smartcanteen.backend.service.scheduling;

import com.smartcanteen.backend.dto.scheduling.SchedulingTask;
import com.smartcanteen.backend.entity.Order;
import com.smartcanteen.backend.entity.OrderItem;

import java.util.List;
import java.util.Optional;

public interface KitchenTaskDecompositionService {

    List<SchedulingTask> decompose(Order order);

    Optional<SchedulingTask> decomposeItem(
            Order order,
            OrderItem orderItem
    );
}