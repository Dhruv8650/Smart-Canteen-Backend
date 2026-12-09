package com.smartcanteen.backend.experiment.e3;

import com.smartcanteen.backend.dto.scheduling.ResourceScheduleSnapshot;
import com.smartcanteen.backend.dto.scheduling.ResourceTimelineSnapshot;
import com.smartcanteen.backend.dto.scheduling.ScheduledResourceTask;
import com.smartcanteen.backend.dto.scheduling.SchedulingTask;
import com.smartcanteen.backend.entity.KitchenResourceType;
import com.smartcanteen.backend.entity.Order;
import com.smartcanteen.backend.entity.OrderStatus;
import com.smartcanteen.backend.experiment.ExperimentWorkload;
import com.smartcanteen.backend.service.scheduling.impl.ResourceTimelineSchedulingServiceImpl;

import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;

/** M1 conventional static comparator with deterministic virtual waiting time. */
public final class ConventionalSchedulingAdapter
        implements ExperimentalModelAdapter {

    private final DeterministicPriorityAdapter priority =
            new DeterministicPriorityAdapter();
    private final ResourceTimelineSchedulingServiceImpl timelineService =
            new ResourceTimelineSchedulingServiceImpl();

    @Override
    public ExperimentalModel model() {
        return ExperimentalModel.M1_CONVENTIONAL_STATIC;
    }

    @Override
    public long predictSeconds(
            ExperimentWorkload.SchedulingInput input,
            long virtualSeconds
    ) {
        return Math.multiplyExact(
                (long) input.initialPerItemEstimateSeconds(),
                input.quantity()
        );
    }

    @Override
    public SchedulingDecision schedule(
            List<ExperimentWorkload.SchedulingInput> visibleInputs,
            long virtualSeconds,
            Set<String> completedItems,
            Set<String> activeItems
    ) {
        Map<String, List<ExperimentWorkload.SchedulingInput>> byOrder =
                new LinkedHashMap<>();
        for (ExperimentWorkload.SchedulingInput input : visibleInputs) {
            byOrder.computeIfAbsent(input.orderId(), ignored -> new ArrayList<>())
                    .add(input);
        }
        Set<String> completed = completedItems == null
                ? Set.of()
                : completedItems;
        byOrder.entrySet().removeIf(entry ->
                !entry.getValue().isEmpty()
                        && entry.getValue().stream().allMatch(input ->
                        completed.contains(input.orderItemId())
                )
        );

        List<OrderEntry> entries = new ArrayList<>();
        for (Map.Entry<String, List<ExperimentWorkload.SchedulingInput>> entry
                : byOrder.entrySet()) {
            Order order = toOrder(entry.getValue().get(0));
            List<SchedulingTask> tasks = new ArrayList<>();
            for (ExperimentWorkload.SchedulingInput input : entry.getValue()) {
                tasks.add(SchedulingTask.fromSeconds(
                        order.getId(),
                        ProductionSchedulingAdapter.stableId(
                                "item",
                                input.orderItemId()
                        ),
                        ProductionSchedulingAdapter.stableId(
                                "food",
                                input.foodItemId()
                        ),
                        input.quantity(),
                        input.resource(),
                        predictSeconds(input, virtualSeconds)
                ));
            }
            entries.add(new OrderEntry(order, tasks, entry.getValue()));
        }

        int queueLoad = entries.size();
        LocalDateTime reference = ProductionSchedulingAdapter.toTime(
                virtualSeconds
        );
        entries.sort(
                Comparator
                        .comparingDouble((OrderEntry entry) -> priority
                                .calculatePriority(
                                        entry.order(),
                                        queueLoad,
                                        reference
                        ))
                        .reversed()
                        .thenComparing(entry -> entry.order().getCreatedAt())
        );

        Map<Long, List<SchedulingTask>> tasksByOrder = new LinkedHashMap<>();
        Map<KitchenResourceType, List<ScheduledResourceTask>> queues =
                new EnumMap<>(KitchenResourceType.class);
        Map<KitchenResourceType, List<String>> queueItemIds =
                new EnumMap<>(KitchenResourceType.class);
        for (KitchenResourceType resource : KitchenResourceType.values()) {
            queues.put(resource, new ArrayList<>());
            queueItemIds.put(resource, new ArrayList<>());
        }

        Map<KitchenResourceType, Integer> sequence =
                new EnumMap<>(KitchenResourceType.class);
        for (KitchenResourceType resource : KitchenResourceType.values()) {
            sequence.put(resource, 0);
        }

        for (OrderEntry entry : entries) {
            tasksByOrder.put(entry.order().getId(), entry.tasks());
            for (int index = 0; index < entry.tasks().size(); index++) {
                SchedulingTask task = entry.tasks().get(index);
                ExperimentWorkload.SchedulingInput input =
                        entry.inputs().get(index);
                int nextSequence = sequence.merge(
                        task.requiredResource(),
                        1,
                        Integer::sum
                );
                queues.get(task.requiredResource()).add(
                        ScheduledResourceTask.fromSeconds(
                                task.orderId(),
                                task.orderItemId(),
                                task.foodItemId(),
                                task.requiredResource(),
                                task.durationSeconds(),
                                nextSequence
                        )
                );
                queueItemIds.get(task.requiredResource()).add(
                        input.orderItemId()
                );
            }
        }

        ResourceScheduleSnapshot snapshot = new ResourceScheduleSnapshot(
                queues,
                null,
                queues.values().stream().mapToInt(List::size).sum()
        );
        ResourceTimelineSnapshot timeline = timelineService.buildTimeline(
                snapshot,
                reference
        );
        Map<KitchenResourceType, List<String>> immutableIds =
                new EnumMap<>(KitchenResourceType.class);
        queueItemIds.forEach((resource, ids) ->
                immutableIds.put(resource, List.copyOf(ids))
        );
        return new SchedulingDecision(
                snapshot,
                timeline,
                Map.copyOf(tasksByOrder),
                Map.copyOf(immutableIds)
        );
    }

    @Override
    public void dispatch(
            ExperimentWorkload.SchedulingInput input,
            long virtualSeconds,
            long predictedSeconds
    ) {
    }

    @Override
    public void start(
            ExperimentWorkload.SchedulingInput input,
            long virtualSeconds
    ) {
    }

    @Override
    public void complete(
            ExperimentWorkload.SchedulingInput input,
            long virtualSeconds
    ) {
    }

    @Override
    public OptionalLong learnedEstimate(
            ExperimentWorkload.SchedulingInput input
    ) {
        return OptionalLong.empty();
    }

    private Order toOrder(ExperimentWorkload.SchedulingInput input) {
        Order order = new Order();
        setField(
                order,
                "id",
                ProductionSchedulingAdapter.stableId("order", input.orderId())
        );
        setField(
                order,
                "createdAt",
                ProductionSchedulingAdapter.toTime(
                        input.priorityCreatedSeconds()
                )
        );
        order.setStatus(OrderStatus.PENDING);
        order.setTotalPrepTime(input.priorityTotalPrepTimeMinutes());
        order.setTotalAmount(BigDecimal.ONE);
        return order;
    }

    private static void setField(Object target, String name, Object value) {
        try {
            Field field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            field.set(target, value);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException(
                    "Unable to construct deterministic conventional order",
                    exception
            );
        }
    }

    private record OrderEntry(
            Order order,
            List<SchedulingTask> tasks,
            List<ExperimentWorkload.SchedulingInput> inputs
    ) {
    }
}
