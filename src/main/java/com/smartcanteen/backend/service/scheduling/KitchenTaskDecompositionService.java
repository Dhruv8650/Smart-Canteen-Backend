package com.smartcanteen.backend.service.scheduling;

import com.smartcanteen.backend.dto.scheduling.SchedulingTask;
import com.smartcanteen.backend.entity.Order;
import com.smartcanteen.backend.entity.OrderItem;

import java.util.List;
import java.util.Optional;
import java.util.Collection;
import java.time.LocalDateTime;

public interface KitchenTaskDecompositionService {

    List<SchedulingTask> decompose(Order order);

    Optional<SchedulingTask> decomposeItem(
            Order order,
            OrderItem orderItem
    );

    default PreparationTimeEstimateService.EstimateContext
    loadEstimateContext(Collection<Order> orders) {
        return null;
    }

    default ExecutionAwareSchedulingContext loadSchedulingContext(
            Collection<Order> orders,
            LocalDateTime referenceTime
    ) {
        return null;
    }

    default List<SchedulingTask> decompose(
            Order order,
            PreparationTimeEstimateService.EstimateContext context
    ) {
        return decompose(order);
    }

    default Optional<SchedulingTask> decomposeItem(
            Order order,
            OrderItem orderItem,
            PreparationTimeEstimateService.EstimateContext context
    ) {
        return decomposeItem(order, orderItem);
    }

    default List<SchedulingTask> decompose(
            Order order,
            ExecutionAwareSchedulingContext context
    ) {
        return decompose(order);
    }

    default Optional<SchedulingTask> decomposeItem(
            Order order,
            OrderItem orderItem,
            ExecutionAwareSchedulingContext context
    ) {
        return decomposeItem(order, orderItem);
    }
}
