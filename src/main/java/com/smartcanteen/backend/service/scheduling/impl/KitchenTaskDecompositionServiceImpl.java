package com.smartcanteen.backend.service.scheduling.impl;

import com.smartcanteen.backend.dto.scheduling.SchedulingTask;
import com.smartcanteen.backend.entity.FoodCategory;
import com.smartcanteen.backend.entity.FoodItem;
import com.smartcanteen.backend.entity.ItemType;
import com.smartcanteen.backend.entity.KitchenResourceType;
import com.smartcanteen.backend.entity.Order;
import com.smartcanteen.backend.entity.OrderItem;
import com.smartcanteen.backend.service.scheduling.KitchenTaskDecompositionService;

import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Service
public class KitchenTaskDecompositionServiceImpl
        implements KitchenTaskDecompositionService {

    @Override
    public List<SchedulingTask> decompose(Order order) {

        List<SchedulingTask> tasks = new ArrayList<>();

        if (order == null || order.getOrderItems() == null) {
            return tasks;
        }

        for (OrderItem orderItem : order.getOrderItems()) {

            decomposeItem(order, orderItem)
                    .ifPresent(tasks::add);
        }

        return tasks;
    }


    @Override
    public Optional<SchedulingTask> decomposeItem(
            Order order,
            OrderItem orderItem
    ) {

        if (order == null || orderItem == null) {
            return Optional.empty();
        }

        FoodItem foodItem = orderItem.getFoodItem();

        if (foodItem == null
                || foodItem.getItemType() != ItemType.COOKED) {

            return Optional.empty();
        }

        Integer quantity = orderItem.getQuantity();

        if (quantity == null || quantity <= 0) {
            return Optional.empty();
        }

        long durationMinutes =
                (long) foodItem.getPrepTimeMinutes() * quantity;

        if (durationMinutes > Integer.MAX_VALUE) {

            throw new IllegalArgumentException(
                    "Preparation duration is too large for scheduling"
            );
        }

        KitchenResourceType resource = resolveResource(foodItem);

        return Optional.of(
                new SchedulingTask(
                        order.getId(),
                        orderItem.getId(),
                        foodItem.getId(),
                        quantity,
                        resource,
                        (int) durationMinutes
                )
        );
    }


    private KitchenResourceType resolveResource(
            FoodItem foodItem
    ) {

        if (foodItem.getRequiredResource() != null) {

            return foodItem.getRequiredResource();
        }

        if (foodItem.getCategory() == FoodCategory.BEVERAGE) {

            return KitchenResourceType.BEVERAGE;
        }

        return KitchenResourceType.PREPARATION;
    }
}