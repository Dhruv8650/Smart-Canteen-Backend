package com.smartcanteen.backend.experiment.e3;

import com.smartcanteen.backend.dto.scheduling.ResourceBottleneck;
import com.smartcanteen.backend.dto.scheduling.ResourceScheduleSnapshot;
import com.smartcanteen.backend.dto.scheduling.ResourceTimelineSnapshot;
import com.smartcanteen.backend.dto.scheduling.SchedulingTask;
import com.smartcanteen.backend.dto.scheduling.ScheduledResourceTask;
import com.smartcanteen.backend.entity.FoodItem;
import com.smartcanteen.backend.entity.KitchenResourceType;
import com.smartcanteen.backend.entity.KitchenTaskExecution;
import com.smartcanteen.backend.entity.Order;
import com.smartcanteen.backend.entity.OrderItem;
import com.smartcanteen.backend.entity.OrderStatus;
import com.smartcanteen.backend.entity.TaskExecutionStatus;
import com.smartcanteen.backend.experiment.DeterministicTrace;
import com.smartcanteen.backend.experiment.ExperimentWorkload;
import com.smartcanteen.backend.service.PriorityService;
import com.smartcanteen.backend.service.scheduling.ExecutionAwareSchedulingContext;
import com.smartcanteen.backend.service.scheduling.KitchenTaskDecompositionService;
import com.smartcanteen.backend.service.scheduling.PreparationTimeEstimateService;
import com.smartcanteen.backend.service.scheduling.ResourceAwareSchedulingService;
import com.smartcanteen.backend.service.scheduling.ResourceTimelineSchedulingService;
import com.smartcanteen.backend.service.scheduling.ResourceWorkloadService;
import com.smartcanteen.backend.service.scheduling.impl.KitchenTaskDecompositionServiceImpl;
import com.smartcanteen.backend.service.scheduling.impl.ResourceAwareSchedulingServiceImpl;
import com.smartcanteen.backend.service.scheduling.impl.ResourceBottleneckServiceImpl;
import com.smartcanteen.backend.service.scheduling.impl.ResourceTimelineSchedulingServiceImpl;
import com.smartcanteen.backend.service.scheduling.impl.ResourceWorkloadServiceImpl;

import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;

/** Production scheduling adapter used by M2, M3 and M4. */
public final class ProductionSchedulingAdapter
        implements ExperimentalModelAdapter {

    private static final Instant EPOCH =
            Instant.parse("2026-01-01T00:00:00Z");

    private final ExperimentalModel model;
    private final ExperimentalEstimateState estimateState;
    private final KitchenTaskDecompositionService decomposition;
    private final ResourceWorkloadService workloadService =
            new ResourceWorkloadServiceImpl(30);
    private final ResourceBottleneckServiceImpl bottleneckService =
            new ResourceBottleneckServiceImpl();
    private final ResourceAwareSchedulingService schedulingService =
            new ResourceAwareSchedulingServiceImpl();
    private final ResourceTimelineSchedulingService timelineService =
            new ResourceTimelineSchedulingServiceImpl();
    private final PriorityService productionPriorityService =
            new PriorityService();
    private final DeterministicPriorityAdapter priorityAdapter =
            new DeterministicPriorityAdapter();
    private final Map<String, FoodItem> foodItems = new LinkedHashMap<>();
    private final Map<String, Order> orders = new LinkedHashMap<>();
    private final Map<String, OrderItem> orderItems = new LinkedHashMap<>();
    private final Map<Long, String> itemKeyById = new HashMap<>();
    private final Map<String, SchedulingTask.ExecutionMetadata> metadata =
            new HashMap<>();
    private final Map<String, KitchenTaskExecution> executions =
            new HashMap<>();

    public ProductionSchedulingAdapter(
            ExperimentalModel model,
            ExperimentalEstimateState estimateState
    ) {
        if (model != ExperimentalModel.M2_STATIC_RESOURCE_AWARE
                && model != ExperimentalModel.M3_STATIC_EXECUTION_AWARE
                && model != ExperimentalModel.M4_ADAPTIVE_EXECUTION_AWARE) {
            throw new IllegalArgumentException(
                    "ProductionSchedulingAdapter supports M2, M3 and M4"
            );
        }
        this.model = Objects.requireNonNull(model, "model");
        this.estimateState = Objects.requireNonNull(
                estimateState,
                "estimateState"
        );
        boolean executionAware = model != ExperimentalModel.M2_STATIC_RESOURCE_AWARE;
        this.decomposition = new KitchenTaskDecompositionServiceImpl(
                estimateState.estimateService(),
                executionAware,
                executionAware
        );
    }

    @Override
    public ExperimentalModel model() {
        return model;
    }

    @Override
    public long predictSeconds(
            ExperimentWorkload.SchedulingInput input,
            long virtualSeconds
    ) {
        EntityBundle bundle = ensureEntities(input);
        PreparationTimeEstimateService.EstimateContext estimateContext =
                estimateState.estimateService().loadContext(
                        List.of(bundle.foodItem())
                );
        Optional<SchedulingTask> task;
        if (isExecutionAware()) {
            ExecutionAwareSchedulingContext context =
                    executionContext(virtualSeconds, input.orderItemId());
            task = decomposition.decomposeItem(
                    bundle.order(),
                    bundle.orderItem(),
                    context
            );
        } else {
            task = decomposition.decomposeItem(
                    bundle.order(),
                    bundle.orderItem(),
                    estimateContext
            );
        }
        return task.map(SchedulingTask::durationSeconds).orElse(0L);
    }

    @Override
    public ExperimentalModelAdapter.SchedulingDecision schedule(
            List<ExperimentWorkload.SchedulingInput> visibleInputs,
            long virtualSeconds,
            Set<String> completedItems,
            Set<String> activeItems
    ) {
        Objects.requireNonNull(visibleInputs, "visibleInputs");
        Set<String> completed = completedItems == null
                ? Set.of()
                : completedItems;
        Set<String> visibleOrderIds = new LinkedHashSet<>();
        for (ExperimentWorkload.SchedulingInput input : visibleInputs) {
            ensureEntities(input);
            visibleOrderIds.add(input.orderId());
        }

        LocalDateTime referenceTime = toTime(virtualSeconds);
        Map<Long, List<SchedulingTask>> tasksByOrderId = new LinkedHashMap<>();
        List<Order> visibleOrders = new ArrayList<>();
        PreparationTimeEstimateService.EstimateContext estimateContext =
                estimateState.estimateService().loadContext(foodItems.values());

        for (String orderId : visibleOrderIds) {
            Order order = orders.get(orderId);
            if (order == null || isFullyCompleted(order, completed)) {
                continue;
            }
            List<SchedulingTask> tasks;
            if (isExecutionAware()) {
                tasks = decomposition.decompose(
                        order,
                        executionContextForOrder(
                                referenceTime,
                                order
                        )
                );
            } else {
                tasks = decomposition.decompose(order, estimateContext);
            }
            visibleOrders.add(order);
            tasksByOrderId.put(order.getId(), tasks);
        }

        List<SchedulingTask> allTasks = tasksByOrderId.values().stream()
                .flatMap(List::stream)
                .toList();
        Map<KitchenResourceType, com.smartcanteen.backend.dto.scheduling.ResourceWorkload>
                workloads = workloadService.calculateWorkload(allTasks);
        Optional<ResourceBottleneck> bottleneck = bottleneckService
                .detectBottleneck(workloads);
        int queueLoad = isExecutionAware()
                ? (int) tasksByOrderId.values().stream()
                .filter(tasks -> tasks != null && !tasks.isEmpty())
                .count()
                : visibleOrders.size();

        visibleOrders.sort(
                Comparator
                        .comparingDouble((Order order) -> priority(
                                order,
                                queueLoad,
                                tasksByOrderId.get(order.getId()),
                                workloads,
                                bottleneck,
                                referenceTime
                        ))
                        .reversed()
                        .thenComparing(Order::getCreatedAt)
        );

        ResourceScheduleSnapshot snapshot = schedulingService
                .buildDispatchSnapshot(
                        visibleOrders,
                        tasksByOrderId,
                        bottleneck
                );
        ResourceTimelineSnapshot timeline = timelineService.buildTimeline(
                snapshot,
                referenceTime
        );
        Map<KitchenResourceType, List<String>> queueItemIds = queueItemIds(
                snapshot
        );
        return new ExperimentalModelAdapter.SchedulingDecision(
                snapshot,
                timeline,
                Map.copyOf(tasksByOrderId),
                queueItemIds
        );
    }

    private boolean isFullyCompleted(
            Order order,
            Set<String> completedItems
    ) {
        if (order.getOrderItems() == null || order.getOrderItems().isEmpty()) {
            return false;
        }

        return order.getOrderItems().stream()
                .allMatch(item -> item.getId() != null
                        && completedItems.contains(
                        itemKeyById.get(item.getId())
                ));
    }

    @Override
    public void dispatch(
            ExperimentWorkload.SchedulingInput input,
            long virtualSeconds,
            long predictedSeconds
    ) {
        if (!isExecutionAware()) {
            return;
        }
        EntityBundle bundle = ensureEntities(input);
        LocalDateTime dispatchedAt = toTime(virtualSeconds);
        long executionId = stableId("execution", input.orderItemId());
        KitchenTaskExecution execution = new KitchenTaskExecution(
                bundle.orderItem(),
                input.resource(),
                1L,
                predictedSeconds,
                dispatchedAt
        );
        setId(execution, executionId);
        executions.put(input.orderItemId(), execution);
        metadata.put(
                input.orderItemId(),
                new SchedulingTask.ExecutionMetadata(
                        executionId,
                        bundle.order().getId(),
                        bundle.orderItem().getId(),
                        bundle.foodItem().getId(),
                        input.quantity(),
                        1L,
                        TaskExecutionStatus.DISPATCHED,
                        input.resource(),
                        predictedSeconds,
                        dispatchedAt,
                        null
                )
        );
    }

    @Override
    public void start(
            ExperimentWorkload.SchedulingInput input,
            long virtualSeconds
    ) {
        if (!isExecutionAware()) {
            return;
        }
        KitchenTaskExecution execution = requireExecution(input);
        LocalDateTime startedAt = toTime(virtualSeconds);
        execution.start(startedAt);
        SchedulingTask.ExecutionMetadata previous = requireMetadata(input);
        metadata.put(
                input.orderItemId(),
                new SchedulingTask.ExecutionMetadata(
                        previous.executionId(),
                        previous.orderId(),
                        previous.orderItemId(),
                        previous.foodItemId(),
                        previous.quantity(),
                        previous.scheduleGeneration(),
                        TaskExecutionStatus.IN_PROGRESS,
                        previous.resource(),
                        previous.predictedDurationSeconds(),
                        previous.dispatchedAt(),
                        startedAt
                )
        );
    }

    @Override
    public void complete(
            ExperimentWorkload.SchedulingInput input,
            long virtualSeconds
    ) {
        if (!isExecutionAware()) {
            return;
        }
        KitchenTaskExecution execution = requireExecution(input);
        execution.complete(toTime(virtualSeconds));
        SchedulingTask.ExecutionMetadata previous = requireMetadata(input);
        metadata.put(
                input.orderItemId(),
                new SchedulingTask.ExecutionMetadata(
                        previous.executionId(),
                        previous.orderId(),
                        previous.orderItemId(),
                        previous.foodItemId(),
                        previous.quantity(),
                        previous.scheduleGeneration(),
                        TaskExecutionStatus.COMPLETED,
                        previous.resource(),
                        previous.predictedDurationSeconds(),
                        previous.dispatchedAt(),
                        previous.startedAt()
                )
        );
        if (model == ExperimentalModel.M4_ADAPTIVE_EXECUTION_AWARE) {
            estimateState.adaptiveEstimator().learnFromCompletedExecution(
                    execution
            );
        }
    }

    @Override
    public OptionalLong learnedEstimate(
            ExperimentWorkload.SchedulingInput input
    ) {
        return estimateState.estimateSeconds(
                stableId("food", input.foodItemId()),
                input.resource()
        );
    }

    private double priority(
            Order order,
            int queueLoad,
            List<SchedulingTask> tasks,
            Map<KitchenResourceType, com.smartcanteen.backend.dto.scheduling.ResourceWorkload>
                    workloads,
            Optional<ResourceBottleneck> bottleneck,
            LocalDateTime referenceTime
    ) {
        return isExecutionAware()
                ? productionPriorityService.calculateExecutionAwarePriority(
                order,
                queueLoad,
                tasks,
                workloads,
                bottleneck,
                referenceTime
        )
                : priorityAdapter.calculateResourceAwarePriority(
                order,
                queueLoad,
                tasks,
                workloads,
                bottleneck,
                referenceTime
        );
    }

    private ExecutionAwareSchedulingContext executionContext(
            long virtualSeconds,
            String itemId
    ) {
        PreparationTimeEstimateService.EstimateContext estimates =
                estimateState.estimateService().loadContext(foodItems.values());
        SchedulingTask.ExecutionMetadata itemMetadata = metadata.get(itemId);
        Map<Long, SchedulingTask.ExecutionMetadata> latest = itemMetadata == null
                ? Map.of()
                : Map.of(itemMetadata.orderItemId(), itemMetadata);
        return new ExecutionAwareSchedulingContext(
                toTime(virtualSeconds),
                estimates,
                latest
        );
    }

    private ExecutionAwareSchedulingContext executionContextForOrder(
            LocalDateTime referenceTime,
            Order order
    ) {
        PreparationTimeEstimateService.EstimateContext estimates =
                estimateState.estimateService().loadContext(foodItems.values());
        Map<Long, SchedulingTask.ExecutionMetadata> latest = new HashMap<>();
        for (OrderItem item : order.getOrderItems()) {
            SchedulingTask.ExecutionMetadata value = metadata.get(
                    keyForItem(item)
            );
            if (value != null) {
                latest.put(item.getId(), value);
            }
        }
        return new ExecutionAwareSchedulingContext(
                referenceTime,
                estimates,
                latest
        );
    }

    private Map<KitchenResourceType, List<String>> queueItemIds(
            ResourceScheduleSnapshot snapshot
    ) {
        Map<KitchenResourceType, List<String>> result =
                new EnumMap<>(KitchenResourceType.class);
        for (KitchenResourceType resource : KitchenResourceType.values()) {
            List<String> ids = new ArrayList<>();
            List<ScheduledResourceTask> tasks = snapshot.tasksByResource()
                    .get(resource);
            if (tasks != null) {
                for (ScheduledResourceTask task : tasks) {
                    String itemId = itemKeyById.get(task.orderItemId());
                    if (itemId != null) {
                        ids.add(itemId);
                    }
                }
            }
            result.put(resource, List.copyOf(ids));
        }
        return Map.copyOf(result);
    }

    private EntityBundle ensureEntities(
            ExperimentWorkload.SchedulingInput input
    ) {
        FoodItem foodItem = foodItems.computeIfAbsent(
                input.foodItemId(),
                ignored -> createFoodItem(input)
        );
        estimateState.register(foodItem);
        Order order = orders.computeIfAbsent(
                input.orderId(),
                ignored -> createOrder(input)
        );
        OrderItem orderItem = orderItems.computeIfAbsent(
                input.orderItemId(),
                ignored -> {
                    OrderItem value = new OrderItem();
                    setId(value, stableId("item", input.orderItemId()));
                    value.setOrder(order);
                    value.setFoodItem(foodItem);
                    value.setQuantity(input.quantity());
                    order.getOrderItems().add(value);
                    itemKeyById.put(value.getId(), input.orderItemId());
                    return value;
                }
        );
        return new EntityBundle(order, orderItem, foodItem);
    }

    private FoodItem createFoodItem(
            ExperimentWorkload.SchedulingInput input
    ) {
        FoodItem foodItem = new FoodItem();
        setId(foodItem, stableId("food", input.foodItemId()));
        foodItem.setName(input.foodItemId());
        foodItem.setCategory(input.foodCategory());
        foodItem.setPrice(BigDecimal.ONE);
        foodItem.setItemType(input.itemType());
        foodItem.setPrepTimeMinutes(
                Math.toIntExact(input.initialPerItemEstimateSeconds() / 60L)
        );
        foodItem.setRequiredResource(input.resource());
        foodItem.setAvailable(true);
        foodItem.setIsPreparedItem(true);
        return foodItem;
    }

    private Order createOrder(
            ExperimentWorkload.SchedulingInput input
    ) {
        Order order = new Order();
        setId(order, stableId("order", input.orderId()));
        order.setStatus(OrderStatus.PENDING);
        setField(
                order,
                "createdAt",
                toTime(input.priorityCreatedSeconds())
        );
        order.setOrderItems(new ArrayList<>());
        order.setTotalPrepTime(input.priorityTotalPrepTimeMinutes());
        order.setHasCookedItems(true);
        order.setHasReadyMadeItems(false);
        return order;
    }

    private String keyForItem(OrderItem item) {
        return itemKeyById.get(item.getId());
    }

    private KitchenTaskExecution requireExecution(
            ExperimentWorkload.SchedulingInput input
    ) {
        KitchenTaskExecution execution = executions.get(input.orderItemId());
        if (execution == null) {
            throw new IllegalStateException(
                    "No execution exists for " + input.orderItemId()
            );
        }
        return execution;
    }

    private SchedulingTask.ExecutionMetadata requireMetadata(
            ExperimentWorkload.SchedulingInput input
    ) {
        SchedulingTask.ExecutionMetadata value = metadata.get(
                input.orderItemId()
        );
        if (value == null) {
            throw new IllegalStateException(
                    "No execution metadata exists for " + input.orderItemId()
            );
        }
        return value;
    }

    private boolean isExecutionAware() {
        return model != ExperimentalModel.M2_STATIC_RESOURCE_AWARE;
    }

    static long stableId(String prefix, String value) {
        String digest = DeterministicTrace.sha256(prefix + ":" + value);
        long id = Long.parseUnsignedLong(digest.substring(0, 15), 16);
        return id == 0L ? 1L : id;
    }

    static LocalDateTime toTime(long virtualSeconds) {
        if (virtualSeconds < 0L) {
            throw new IllegalArgumentException("Virtual time cannot be negative");
        }
        return LocalDateTime.ofInstant(
                EPOCH.plusSeconds(virtualSeconds),
                ZoneOffset.UTC
        );
    }

    private static void setId(Object entity, long id) {
        setField(entity, "id", id);
    }

    private static void setField(Object entity, String name, Object value) {
        try {
            Field field = entity.getClass().getDeclaredField(name);
            field.setAccessible(true);
            field.set(entity, value);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException(
                    "Unable to assign deterministic entity identity",
                    exception
            );
        }
    }

    private record EntityBundle(
            Order order,
            OrderItem orderItem,
            FoodItem foodItem
    ) {
    }
}
