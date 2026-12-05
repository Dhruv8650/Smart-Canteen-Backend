package com.smartcanteen.backend.service.scheduling.impl;

import com.smartcanteen.backend.dto.scheduling.SchedulingTask;
import com.smartcanteen.backend.dto.scheduling.SchedulingDuration;
import com.smartcanteen.backend.entity.FoodCategory;
import com.smartcanteen.backend.entity.FoodItem;
import com.smartcanteen.backend.entity.ItemType;
import com.smartcanteen.backend.entity.KitchenResourceType;
import com.smartcanteen.backend.entity.Order;
import com.smartcanteen.backend.entity.OrderItem;
import com.smartcanteen.backend.service.scheduling.KitchenTaskDecompositionService;
import com.smartcanteen.backend.service.scheduling.PreparationTimeEstimateService;

import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

@Service
public class KitchenTaskDecompositionServiceImpl
        implements KitchenTaskDecompositionService {

    private final PreparationTimeEstimateService estimates;
    private final boolean adaptiveSchedulingEnabled;

    public KitchenTaskDecompositionServiceImpl() {
        this.estimates = null;
        this.adaptiveSchedulingEnabled = false;
    }

    @org.springframework.beans.factory.annotation.Autowired
    public KitchenTaskDecompositionServiceImpl(
            PreparationTimeEstimateService estimates,
            @org.springframework.beans.factory.annotation.Value("${kitchen.task-execution.enabled:false}")
            boolean taskExecutionEnabled,
            @org.springframework.beans.factory.annotation.Value("${kitchen.task-execution.adaptive-scheduling.enabled:false}")
            boolean adaptiveSchedulingEnabled
    ) {
        this.estimates = Objects.requireNonNull(estimates);
        this.adaptiveSchedulingEnabled =
                taskExecutionEnabled && adaptiveSchedulingEnabled;
    }

    @Override
    public List<SchedulingTask> decompose(Order order) {

        if (order == null) {
            return List.of();
        }

        return decompose(
                order,
                loadEstimateContext(List.of(order))
        );
    }

    @Override
    public List<SchedulingTask> decompose(
            Order order,
            PreparationTimeEstimateService.EstimateContext context
    ) {

        List<SchedulingTask> tasks = new ArrayList<>();

        if (order == null || order.getOrderItems() == null) {
            return tasks;
        }

        for (OrderItem orderItem : order.getOrderItems()) {

            decomposeItem(order, orderItem, context)
                    .ifPresent(tasks::add);
        }

        return tasks;
    }


    @Override
    public Optional<SchedulingTask> decomposeItem(
            Order order,
            OrderItem orderItem
    ) {

        return decomposeItem(
                order,
                orderItem,
                null
        );
    }

    @Override
    public Optional<SchedulingTask> decomposeItem(
            Order order,
            OrderItem orderItem,
            PreparationTimeEstimateService.EstimateContext context
    ) {

        if (order == null || !isEligible(orderItem)) {
            return Optional.empty();
        }

        FoodItem foodItem = orderItem.getFoodItem();
        int quantity = orderItem.getQuantity();

        KitchenResourceType resource = resolveResource(foodItem);
        long durationSeconds = adaptiveSchedulingEnabled
                ? resolveAdaptiveDurationSeconds(
                foodItem,
                quantity,
                resource,
                context
        )
                : resolveLegacyDurationSeconds(
                foodItem,
                quantity
        );

        if (adaptiveSchedulingEnabled) {
            return Optional.of(
                    SchedulingTask.fromSeconds(
                        order.getId(),
                        orderItem.getId(),
                        foodItem.getId(),
                        quantity,
                        resource,
                        durationSeconds
                    )
            );
        }

        return Optional.of(
                new SchedulingTask(
                        order.getId(),
                        orderItem.getId(),
                        foodItem.getId(),
                        quantity,
                        resource,
                        Math.toIntExact(
                                durationSeconds
                                        / SchedulingDuration.SECONDS_PER_MINUTE
                        )
                )
        );
    }


    @Override
    public PreparationTimeEstimateService.EstimateContext
    loadEstimateContext(Collection<Order> orders) {

        if (!adaptiveSchedulingEnabled) {
            return null;
        }

        List<FoodItem> foodItems = new ArrayList<>();

        if (orders != null) {
            for (Order order : orders) {
                if (order == null || order.getOrderItems() == null) {
                    continue;
                }

                for (OrderItem item : order.getOrderItems()) {
                    if (isEligible(item)) {
                        foodItems.add(item.getFoodItem());
                    }
                }
            }
        }

        return estimates.loadContext(foodItems);
    }

    private boolean isEligible(OrderItem orderItem) {

        if (orderItem == null) {
            return false;
        }

        FoodItem foodItem = orderItem.getFoodItem();
        Integer quantity = orderItem.getQuantity();

        return foodItem != null
                && foodItem.getItemType() == ItemType.COOKED
                && quantity != null
                && quantity > 0;
    }

    private long resolveLegacyDurationSeconds(
            FoodItem foodItem,
            int quantity
    ) {
        try {
            long durationMinutes = Math.multiplyExact(
                    (long) foodItem.getPrepTimeMinutes(),
                    quantity
            );

            int checkedMinutes = Math.toIntExact(durationMinutes);

            return SchedulingDuration.minutesToSeconds(
                    checkedMinutes
            );
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException(
                    "Preparation duration is too large for scheduling",
                    exception
            );
        }
    }

    private long resolveAdaptiveDurationSeconds(
            FoodItem foodItem,
            int quantity,
            KitchenResourceType resource,
            PreparationTimeEstimateService.EstimateContext context
    ) {
        PreparationTimeEstimateService.EstimateContext effectiveContext =
                context;

        if (effectiveContext == null) {
            effectiveContext = estimates.loadContext(
                    List.of(foodItem)
            );
        }

        long perItemSeconds = effectiveContext.estimateSeconds(
                foodItem,
                resource
        );

        if (perItemSeconds < 0) {
            throw new IllegalArgumentException(
                    "Preparation estimate cannot be negative"
            );
        }

        try {
            long durationSeconds = Math.multiplyExact(
                    perItemSeconds,
                    (long) quantity
            );

            SchedulingDuration.secondsToMinutesCeilingInt(
                    durationSeconds
            );

            return durationSeconds;
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException(
                    "Preparation duration is too large for scheduling",
                    exception
            );
        }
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
