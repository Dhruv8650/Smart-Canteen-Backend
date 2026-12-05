package com.smartcanteen.backend.service.scheduling.impl;

import com.smartcanteen.backend.dto.scheduling.SchedulingDuration;
import com.smartcanteen.backend.dto.scheduling.SchedulingTask;
import com.smartcanteen.backend.entity.FoodCategory;
import com.smartcanteen.backend.entity.FoodItem;
import com.smartcanteen.backend.entity.ItemType;
import com.smartcanteen.backend.entity.KitchenResourceType;
import com.smartcanteen.backend.entity.KitchenTaskExecution;
import com.smartcanteen.backend.entity.Order;
import com.smartcanteen.backend.entity.OrderItem;
import com.smartcanteen.backend.repository.KitchenTaskExecutionRepository;
import com.smartcanteen.backend.service.scheduling.ExecutionAwareSchedulingContext;
import com.smartcanteen.backend.service.scheduling.KitchenTaskDecompositionService;
import com.smartcanteen.backend.service.scheduling.PreparationTimeEstimateService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

@Service
public class KitchenTaskDecompositionServiceImpl
        implements KitchenTaskDecompositionService {

    private final PreparationTimeEstimateService estimates;
    private final KitchenTaskExecutionRepository executions;
    private final boolean adaptiveSchedulingEnabled;

    public KitchenTaskDecompositionServiceImpl() {
        this(null, null, false, false, true);
    }

    public KitchenTaskDecompositionServiceImpl(
            PreparationTimeEstimateService estimates,
            boolean taskExecutionEnabled,
            boolean adaptiveSchedulingEnabled
    ) {
        this(
                estimates,
                null,
                taskExecutionEnabled,
                adaptiveSchedulingEnabled,
                true
        );
    }

    @Autowired
    public KitchenTaskDecompositionServiceImpl(
            PreparationTimeEstimateService estimates,
            KitchenTaskExecutionRepository executions,
            @Value("${kitchen.task-execution.enabled:false}")
            boolean taskExecutionEnabled,
            @Value("${kitchen.task-execution.adaptive-scheduling.enabled:false}")
            boolean adaptiveSchedulingEnabled
    ) {
        this(
                estimates,
                executions,
                taskExecutionEnabled,
                adaptiveSchedulingEnabled,
                true
        );
    }

    private KitchenTaskDecompositionServiceImpl(
            PreparationTimeEstimateService estimates,
            KitchenTaskExecutionRepository executions,
            boolean taskExecutionEnabled,
            boolean adaptiveSchedulingEnabled,
            boolean constructorMarker
    ) {
        this.estimates = estimates;
        this.executions = executions;
        this.adaptiveSchedulingEnabled =
                taskExecutionEnabled && adaptiveSchedulingEnabled;
    }

    @Override
    public List<SchedulingTask> decompose(Order order) {
        if (order == null) {
            return List.of();
        }

        PreparationTimeEstimateService.EstimateContext context =
                loadEstimateContext(List.of(order));

        return decompose(order, context);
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

        PreparationTimeEstimateService.EstimateContext effectiveContext =
                context;

        if (adaptiveSchedulingEnabled && effectiveContext == null) {
            effectiveContext = loadEstimateContext(List.of(order));
        }

        for (OrderItem orderItem : order.getOrderItems()) {
            decomposeItem(
                    order,
                    orderItem,
                    effectiveContext
            ).ifPresent(tasks::add);
        }

        return tasks;
    }

    @Override
    public List<SchedulingTask> decompose(
            Order order,
            ExecutionAwareSchedulingContext context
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
                (PreparationTimeEstimateService.EstimateContext) null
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

        PreparationTimeEstimateService.EstimateContext effectiveContext =
                context;

        if (adaptiveSchedulingEnabled && effectiveContext == null) {
            effectiveContext = estimates.loadContext(
                    List.of(orderItem.getFoodItem())
            );
        }

        FoodItem foodItem = orderItem.getFoodItem();
        int quantity = orderItem.getQuantity();
        KitchenResourceType resource = resolveResource(foodItem);

        long durationSeconds = adaptiveSchedulingEnabled
                ? resolveAdaptiveDurationSeconds(
                        foodItem,
                        quantity,
                        resource,
                        effectiveContext
                )
                : resolveLegacyDurationSeconds(
                        foodItem,
                        quantity
                );

        return Optional.of(
                adaptiveSchedulingEnabled
                        ? SchedulingTask.fromSeconds(
                        order.getId(),
                        orderItem.getId(),
                        foodItem.getId(),
                        quantity,
                        resource,
                        durationSeconds
                )
                        : new SchedulingTask(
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
    public Optional<SchedulingTask> decomposeItem(
            Order order,
            OrderItem orderItem,
            ExecutionAwareSchedulingContext context
    ) {
        if (order == null || orderItem == null) {
            return Optional.empty();
        }

        if (context == null || !adaptiveSchedulingEnabled) {
            return decomposeItem(
                    order,
                    orderItem,
                    (PreparationTimeEstimateService.EstimateContext) null
            );
        }

        SchedulingTask.ExecutionMetadata execution =
                context.executionFor(orderItem.getId());

        if (execution != null) {
            validateExecutionAssociation(order, orderItem, execution);
        }

        if (execution != null) {
            return decomposeExistingExecution(
                    order,
                    orderItem,
                    execution,
                    context
            );
        }

        if (!isEligible(orderItem)) {
            return Optional.empty();
        }

        FoodItem foodItem = orderItem.getFoodItem();
        int quantity = orderItem.getQuantity();
        KitchenResourceType resource = resolveResource(foodItem);

        long durationSeconds = resolveAdaptiveDurationSeconds(
                foodItem,
                quantity,
                resource,
                context.estimateContext()
        );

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

    @Override
    public ExecutionAwareSchedulingContext loadSchedulingContext(
            Collection<Order> orders,
            LocalDateTime referenceTime
    ) {
        if (!adaptiveSchedulingEnabled) {
            return null;
        }

        Objects.requireNonNull(
                referenceTime,
                "referenceTime must not be null"
        );

        PreparationTimeEstimateService.EstimateContext estimateContext =
                loadEstimateContext(orders);

        Map<Long, Long> requestedOrderByItem = new HashMap<>();
        Set<Long> itemIds = new LinkedHashSet<>();

        if (orders != null) {
            for (Order order : orders) {
                if (order == null || order.getId() == null
                        || order.getOrderItems() == null) {
                    continue;
                }

                for (OrderItem item : order.getOrderItems()) {
                    if (item == null || item.getId() == null) {
                        continue;
                    }

                    Long previous = requestedOrderByItem.putIfAbsent(
                            item.getId(),
                            order.getId()
                    );

                    if (previous != null
                            && !previous.equals(order.getId())) {
                        throw new IllegalStateException(
                                "Order item is associated with multiple orders"
                        );
                    }

                    itemIds.add(item.getId());
                }
            }
        }

        if (itemIds.isEmpty()) {
            return new ExecutionAwareSchedulingContext(
                    referenceTime,
                    estimateContext,
                    Map.of()
            );
        }

        if (executions == null) {
            throw new IllegalStateException(
                    "KitchenTaskExecutionRepository is required when "
                            + "execution-aware scheduling is enabled"
            );
        }

        Map<Long, SchedulingTask.ExecutionMetadata> snapshots =
                new HashMap<>();

        for (KitchenTaskExecution execution :
                executions.findLatestForItems(itemIds)) {

            if (execution == null
                    || execution.getId() == null
                    || execution.getOrderItem() == null
                    || execution.getOrderItem().getId() == null
                    || execution.getOrderItem().getOrder() == null
                    || execution.getOrderItem().getOrder().getId() == null
                    || execution.getFoodItem() == null
                    || execution.getFoodItem().getId() == null) {
                throw new IllegalStateException(
                        "Latest execution contains an incomplete association"
                );
            }

            Long itemId = execution.getOrderItem().getId();
            Long orderId = execution.getOrderItem().getOrder().getId();

            if (!itemIds.contains(itemId)
                    || !Objects.equals(
                    requestedOrderByItem.get(itemId),
                    orderId
            )) {
                throw new IllegalStateException(
                        "Latest execution association does not match "
                                + "the requested order item"
                );
            }

            if (snapshots.put(
                    itemId,
                    toExecutionMetadata(execution)
            ) != null) {
                throw new IllegalStateException(
                        "Multiple latest executions returned for one item"
                );
            }
        }

        return new ExecutionAwareSchedulingContext(
                referenceTime,
                estimateContext,
                snapshots
        );
    }

    private Optional<SchedulingTask> decomposeExistingExecution(
            Order order,
            OrderItem orderItem,
            SchedulingTask.ExecutionMetadata execution,
            ExecutionAwareSchedulingContext context
    ) {
        return switch (execution.status()) {
            case COMPLETED -> Optional.empty();

            case DISPATCHED -> Optional.of(
                    SchedulingTask.fromSeconds(
                            order.getId(),
                            execution.orderItemId(),
                            execution.foodItemId(),
                            execution.quantity(),
                            execution.resource(),
                            execution.predictedDurationSeconds(),
                            execution,
                            false
                    )
            );

            case IN_PROGRESS -> {
                long elapsed = elapsedSeconds(
                        execution.startedAt(),
                        context.referenceTime()
                );

                long predicted = execution.predictedDurationSeconds();
                boolean overdue = elapsed >= predicted;
                long remaining = overdue
                        ? 0L
                        : predicted - elapsed;

                yield Optional.of(
                        SchedulingTask.fromSeconds(
                                order.getId(),
                                execution.orderItemId(),
                                execution.foodItemId(),
                                execution.quantity(),
                                execution.resource(),
                                remaining,
                                execution,
                                overdue
                        )
                );
            }

            case ABANDONED -> {
                if (!isEligible(orderItem)) {
                    yield Optional.empty();
                }

                FoodItem foodItem = orderItem.getFoodItem();
                int quantity = orderItem.getQuantity();
                KitchenResourceType resource = resolveResource(foodItem);

                long durationSeconds = resolveAdaptiveDurationSeconds(
                        foodItem,
                        quantity,
                        resource,
                        context.estimateContext()
                );

                yield Optional.of(
                        SchedulingTask.fromSeconds(
                                order.getId(),
                                orderItem.getId(),
                                foodItem.getId(),
                                quantity,
                                resource,
                                durationSeconds,
                                execution,
                                false
                        )
                );
            }
        };
    }

    private SchedulingTask.ExecutionMetadata toExecutionMetadata(
            KitchenTaskExecution execution
    ) {
        return new SchedulingTask.ExecutionMetadata(
                execution.getId(),
                execution.getOrderItem().getOrder().getId(),
                execution.getOrderItem().getId(),
                execution.getFoodItem().getId(),
                execution.getQuantity(),
                execution.getScheduleGeneration(),
                execution.getStatus(),
                execution.getResource(),
                execution.getPredictedDurationSeconds(),
                execution.getDispatchedAt(),
                execution.getStartedAt()
        );
    }

    private void validateExecutionAssociation(
            Order order,
            OrderItem item,
            SchedulingTask.ExecutionMetadata execution
    ) {
        if (!Objects.equals(order.getId(), execution.orderId())
                || !Objects.equals(item.getId(), execution.orderItemId())) {
            throw new IllegalStateException(
                    "Execution does not belong to the scheduled order item"
            );
        }
    }

    private long elapsedSeconds(
            LocalDateTime startedAt,
            LocalDateTime referenceTime
    ) {
        if (startedAt == null || startedAt.isAfter(referenceTime)) {
            return 0L;
        }

        return Math.max(
                0L,
                Duration.between(startedAt, referenceTime)
                        .getSeconds()
        );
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
        long perItemSeconds = context == null
                ? estimates.estimateSeconds(foodItem, resource)
                : context.estimateSeconds(foodItem, resource);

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

    private KitchenResourceType resolveResource(FoodItem foodItem) {
        if (foodItem.getRequiredResource() != null) {
            return foodItem.getRequiredResource();
        }

        if (foodItem.getCategory() == FoodCategory.BEVERAGE) {
            return KitchenResourceType.BEVERAGE;
        }

        return KitchenResourceType.PREPARATION;
    }
}
