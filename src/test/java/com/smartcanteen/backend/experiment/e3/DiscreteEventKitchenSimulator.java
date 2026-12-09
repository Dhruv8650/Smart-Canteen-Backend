package com.smartcanteen.backend.experiment.e3;

import com.smartcanteen.backend.entity.KitchenResourceType;
import com.smartcanteen.backend.experiment.ExperimentWorkload;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.LinkedHashSet;

/** Deterministic, non-preemptive simulator for Track B. */
public final class DiscreteEventKitchenSimulator {

    public SimulationResult run(
            ExperimentWorkload workload,
            ExperimentalModelAdapter adapter
    ) {
        Map<String, List<ExperimentWorkload.WorkloadRow>> rowsByOrder =
                new LinkedHashMap<>();
        Map<String, ExperimentWorkload.WorkloadRow> rowsByItem =
                new LinkedHashMap<>();
        for (ExperimentWorkload.WorkloadRow row : workload.rows()) {
            rowsByOrder.computeIfAbsent(row.orderId(), ignored -> new ArrayList<>())
                    .add(row);
            rowsByItem.put(row.orderItemId(), row);
        }

        PriorityQueue<Event> events = new PriorityQueue<>(
                Comparator.comparingLong(Event::time)
                        .thenComparingInt(event -> event.type().precedence)
                        .thenComparingLong(Event::sequence)
        );
        long sequence = 0L;
        for (List<ExperimentWorkload.WorkloadRow> rows : rowsByOrder.values()) {
            ExperimentWorkload.WorkloadRow first = rows.get(0);
            events.add(new Event(
                    first.arrivalSeconds(),
                    EventType.ORDER_ARRIVAL,
                    sequence++,
                    first.orderId()
            ));
        }
        for (ExperimentWorkload.WorkloadRow row : workload.rows()) {
            events.add(new Event(
                    row.eligibilitySeconds(),
                    EventType.TASK_ELIGIBLE,
                    sequence++,
                    row.orderItemId()
            ));
        }

        List<ExperimentWorkload.SchedulingInput> visibleInputs =
                new ArrayList<>();
        Set<String> completedItems = new HashSet<>();
        Map<String, ActiveTask> activeItems = new HashMap<>();
        Map<KitchenResourceType, String> occupied =
                new EnumMap<>(KitchenResourceType.class);
        List<TaskInterval> intervals = new ArrayList<>();
        Map<String, Long> orderCompletion = new HashMap<>();
        Map<String, Long> dispatchTimes = new HashMap<>();
        Map<String, String> orderStatuses = new HashMap<>();
        List<OverdueObservation> overdueObservations = new ArrayList<>();
        List<QueueObservation> queueObservations = new ArrayList<>();
        List<OrderEtaObservation> orderEtaObservations = new ArrayList<>();
        Map<String, Integer> checkpointSequences = new HashMap<>();
        Set<String> capturedArrivals = new HashSet<>();
        Set<String> capturedDispatches = new HashSet<>();
        Set<String> capturedStarts = new HashSet<>();

        while (!events.isEmpty()) {
            long virtualSeconds = events.peek().time();
            List<Event> due = new ArrayList<>();
            while (!events.isEmpty()
                    && events.peek().time() == virtualSeconds) {
                due.add(events.poll());
            }
            due.sort(Comparator
                    .comparingInt((Event event) -> event.type().precedence)
                    .thenComparingLong(Event::sequence));

            Set<String> arrivedOrders = new LinkedHashSet<>();
            Set<String> nonFinalCompletions = new LinkedHashSet<>();

            for (Event event : due) {
                if (event.type() == EventType.ORDER_ARRIVAL) {
                    orderStatuses.putIfAbsent(event.itemId(), "PENDING");
                    List<ExperimentWorkload.WorkloadRow> arrived = rowsByOrder
                            .get(event.itemId());
                    for (ExperimentWorkload.WorkloadRow row : arrived) {
                        visibleInputs.add(toInput(row));
                    }
                    arrivedOrders.add(event.itemId());
                } else if (event.type() == EventType.TASK_COMPLETE) {
                    ActiveTask active = activeItems.remove(event.itemId());
                    if (active == null) {
                        throw new IllegalStateException(
                                "Task completed without an active execution"
                        );
                    }
                    occupied.remove(active.resource());
                    completedItems.add(event.itemId());
                    adapter.complete(
                            toInput(rowsByItem.get(event.itemId())),
                            virtualSeconds
                    );
                    intervals.add(new TaskInterval(
                            event.itemId(),
                            active.orderId(),
                            active.resource(),
                            active.arrivalSeconds(),
                            active.startSeconds(),
                            virtualSeconds,
                            active.predictedSeconds(),
                            virtualSeconds - active.startSeconds()
                    ));
                    if (rowsByOrder.get(active.orderId()).stream()
                            .allMatch(row -> completedItems.contains(
                                    row.orderItemId()
                            ))) {
                        orderCompletion.put(active.orderId(), virtualSeconds);
                        orderStatuses.put(active.orderId(), "READY");
                    } else {
                        nonFinalCompletions.add(active.orderId());
                    }
                } else if (event.type() == EventType.PREDICTION_EXPIRED) {
                    ActiveTask active = activeItems.get(event.itemId());
                    if (active != null
                            && active.predictedSeconds() > 0L
                            && virtualSeconds >= Math.addExact(
                            active.startSeconds(),
                            active.predictedSeconds()
                    )) {
                        overdueObservations.add(new OverdueObservation(
                                event.itemId(),
                                virtualSeconds,
                                active.resource(),
                                event.itemId().equals(
                                        occupied.get(active.resource())
                                )
                        ));
                    }
                }
            }

            for (KitchenResourceType resource : KitchenResourceType.values()) {
                int queueLength = 0;
                for (ExperimentWorkload.SchedulingInput input : visibleInputs) {
                    if (input.resource() == resource
                            && input.arrivalSeconds() <= virtualSeconds
                            && input.eligibilitySeconds() <= virtualSeconds
                            && !completedItems.contains(input.orderItemId())
                            && !activeItems.containsKey(input.orderItemId())) {
                        queueLength++;
                    }
                }
                queueObservations.add(new QueueObservation(
                        virtualSeconds, resource, queueLength
                ));
            }

            ExperimentalModelAdapter.SchedulingDecision decision = adapter
                    .schedule(
                            List.copyOf(visibleInputs),
                            virtualSeconds,
                            Set.copyOf(completedItems),
                            activeItems.keySet()
                    );

            captureOrderEta(
                    orderEtaObservations,
                    checkpointSequences,
                    capturedArrivals,
                    workload,
                    adapter.model(),
                    arrivedOrders,
                    OrderEtaObservation.Checkpoint.ORDER_ARRIVAL,
                    virtualSeconds,
                    decision,
                    rowsByOrder,
                    orderCompletion
            );
            captureOrderEta(
                    orderEtaObservations,
                    checkpointSequences,
                    new HashSet<>(),
                    workload,
                    adapter.model(),
                    nonFinalCompletions,
                    OrderEtaObservation.Checkpoint.NON_FINAL_COMPLETION,
                    virtualSeconds,
                    decision,
                    rowsByOrder,
                    orderCompletion
            );

            Set<String> dispatchedOrders = new LinkedHashSet<>();
            for (KitchenResourceType resource : KitchenResourceType.values()) {
                if (occupied.containsKey(resource)) {
                    continue;
                }
                List<String> queue = decision.queueItemIds().get(resource);
                if (queue == null) {
                    continue;
                }
                for (String itemId : queue) {
                    if (completedItems.contains(itemId)
                            || activeItems.containsKey(itemId)) {
                        continue;
                    }
                    ExperimentWorkload.WorkloadRow row = rowsByItem.get(itemId);
                    if (row == null
                            || row.arrivalSeconds() > virtualSeconds
                            || row.eligibilitySeconds() > virtualSeconds) {
                        continue;
                    }
                    long actualDuration = row.actualTotalDurationSeconds();
                    if (actualDuration <= 0L) {
                        throw new IllegalStateException(
                                "Actual duration must be positive"
                        );
                    }
                    long predictedDuration = findPredictedDuration(
                            decision,
                            itemId
                    );
                    adapter.dispatch(
                            toInput(row),
                            virtualSeconds,
                            predictedDuration
                    );
                    adapter.start(toInput(row), virtualSeconds);
                    activeItems.put(
                            itemId,
                            new ActiveTask(
                                    row.orderId(),
                                    resource,
                                    row.arrivalSeconds(),
                                    virtualSeconds,
                                    predictedDuration
                            )
                    );
                    occupied.put(resource, itemId);
                    orderStatuses.put(row.orderId(), "PREPARING");
                    dispatchedOrders.add(row.orderId());
                    dispatchTimes.putIfAbsent(itemId, virtualSeconds);
                    events.add(new Event(
                            Math.addExact(virtualSeconds, actualDuration),
                            EventType.TASK_COMPLETE,
                            sequence++,
                            itemId
                    ));
                    if (predictedDuration > 0L) {
                        events.add(new Event(
                                Math.addExact(
                                        virtualSeconds,
                                        predictedDuration
                                ),
                                EventType.PREDICTION_EXPIRED,
                                sequence++,
                                itemId
                        ));
                    }
                    break;
                }
            }

            if (!dispatchedOrders.isEmpty()) {
                ExperimentalModelAdapter.SchedulingDecision afterStart = adapter
                        .schedule(
                                List.copyOf(visibleInputs),
                                virtualSeconds,
                                Set.copyOf(completedItems),
                                activeItems.keySet()
                        );
                captureOrderEta(
                        orderEtaObservations,
                        checkpointSequences,
                        capturedDispatches,
                        workload,
                        adapter.model(),
                        dispatchedOrders,
                        OrderEtaObservation.Checkpoint.FIRST_DISPATCH,
                        virtualSeconds,
                        afterStart,
                        rowsByOrder,
                        orderCompletion
                );
                captureOrderEta(
                        orderEtaObservations,
                        checkpointSequences,
                        capturedStarts,
                        workload,
                        adapter.model(),
                        dispatchedOrders,
                        OrderEtaObservation.Checkpoint.FIRST_START,
                        virtualSeconds,
                        afterStart,
                        rowsByOrder,
                        orderCompletion
                );
            }
        }

        List<OrderEtaObservation> completedEta = orderEtaObservations.stream()
                .map(observation -> {
                    Long completion = orderCompletion.get(observation.orderId());
                    return completion == null
                            ? observation
                            : observation.withActualCompletion(completion);
                })
                .toList();

        return new SimulationResult(
                adapter.model(),
                List.copyOf(intervals),
                Map.copyOf(orderCompletion),
                Map.copyOf(dispatchTimes),
                Map.copyOf(orderStatuses),
                completedItems.size(),
                List.copyOf(overdueObservations),
                List.copyOf(queueObservations),
                completedEta
        );
    }

    private void captureOrderEta(
            List<OrderEtaObservation> observations,
            Map<String, Integer> checkpointSequences,
            Set<String> captured,
            ExperimentWorkload workload,
            ExperimentalModel model,
            Set<String> orderIds,
            OrderEtaObservation.Checkpoint checkpoint,
            long observedAtSeconds,
            ExperimentalModelAdapter.SchedulingDecision decision,
            Map<String, List<ExperimentWorkload.WorkloadRow>> rowsByOrder,
            Map<String, Long> orderCompletion
    ) {
        for (String orderId : orderIds) {
            if (!captured.add(orderId + "|" + checkpoint)) {
                continue;
            }
            List<ExperimentWorkload.WorkloadRow> rows = rowsByOrder.get(orderId);
            if (rows == null || rows.isEmpty()) {
                continue;
            }
            Long predicted = null;
            String reason = "MODEL_UNSUPPORTED";
            if (model != ExperimentalModel.M1_CONVENTIONAL_STATIC) {
                predicted = decision.resourceTimeline().orderReadyAt().get(
                        ProductionSchedulingAdapter.stableId("order", orderId)
                ) == null
                        ? null
                        : Math.addExact(
                        observedAtSeconds,
                        java.time.Duration.between(
                                decision.resourceTimeline().schedulingTime(),
                                decision.resourceTimeline().orderReadyAt().get(
                                        ProductionSchedulingAdapter.stableId(
                                                "order", orderId
                                        )
                                )
                        ).getSeconds()
                );
                reason = predicted == null
                        ? unavailableReason(decision, orderId)
                        : null;
            }
            int sequence = checkpointSequences.merge(orderId, 1, Integer::sum);
            observations.add(OrderEtaObservation.frozen(
                    workload,
                    model,
                    rows.get(0),
                    checkpoint,
                    sequence,
                    observedAtSeconds,
                    predicted,
                    reason,
                    orderCompletion.get(orderId)
            ));
        }
    }

    private String unavailableReason(
            ExperimentalModelAdapter.SchedulingDecision decision,
            String orderId
    ) {
        long stableOrderId = ProductionSchedulingAdapter.stableId(
                "order", orderId
        );
        boolean unknown = decision.resourceTimeline().timelinesByResource()
                .values().stream()
                .flatMap(timeline -> timeline.tasks().stream())
                .anyMatch(task -> stableOrderId == task.orderId()
                        && task.endTime() == null);
        return unknown
                ? "OVERDUE_RESOURCE_OCCUPANCY"
                : "NO_FINITE_ORDER_TIMELINE";
    }

    private long findPredictedDuration(
            ExperimentalModelAdapter.SchedulingDecision decision,
            String itemId
    ) {
        for (List<com.smartcanteen.backend.dto.scheduling.ScheduledResourceTask> tasks
                : decision.resourceSchedule().tasksByResource().values()) {
            for (com.smartcanteen.backend.dto.scheduling.ScheduledResourceTask task
                    : tasks) {
                if (task.orderItemId() != null
                        && task.orderItemId().equals(
                        ProductionSchedulingAdapter.stableId("item", itemId)
                )) {
                    return task.durationSeconds();
                }
            }
        }
        throw new IllegalStateException(
                "No scheduled prediction exists for " + itemId
        );
    }

    private ExperimentWorkload.SchedulingInput toInput(
            ExperimentWorkload.WorkloadRow row
    ) {
        return new ExperimentWorkload.SchedulingInput(
                row.experimentId(), row.scenarioId(), row.traceId(), row.seed(),
                row.cohort(), row.orderId(), row.orderItemId(), row.foodItemId(),
                row.foodCategory(), row.itemType(), row.resource(), row.quantity(),
                row.arrivalSeconds(), row.eligibilitySeconds(),
                row.initialPerItemEstimateSeconds(),
                row.initialTotalPredictionSeconds(), row.scenarioChangePoint(),
                row.arrivalBurst(), row.priorityStatus(),
                row.priorityTotalPrepTimeMinutes(), row.priorityCreatedSeconds(),
                row.orderItemCount()
        );
    }

    private record Event(
            long time,
            EventType type,
            long sequence,
            String itemId
    ) {
    }

    private enum EventType {
        ORDER_ARRIVAL(0),
        TASK_COMPLETE(1),
        PREDICTION_EXPIRED(2),
        TASK_ELIGIBLE(3);

        private final int precedence;

        EventType(int precedence) {
            this.precedence = precedence;
        }
    }

    private record ActiveTask(
            String orderId,
            KitchenResourceType resource,
            long arrivalSeconds,
            long startSeconds,
            long predictedSeconds
    ) {
    }

    public record TaskInterval(
            String orderItemId,
            String orderId,
            KitchenResourceType resource,
            long arrivalSeconds,
            long startSeconds,
            long completionSeconds,
            long predictedSeconds,
            long actualSeconds
    ) {
        public long waitingSeconds() {
            return startSeconds - arrivalSeconds;
        }
    }

    public record OverdueObservation(
            String orderItemId,
            long observedAtSeconds,
            KitchenResourceType resource,
            boolean resourceStillOccupied
    ) {
    }

    public record QueueObservation(
            long observedAtSeconds,
            KitchenResourceType resource,
            int queueLength
    ) {
    }

    public record SimulationResult(
            ExperimentalModel model,
            List<TaskInterval> taskIntervals,
            Map<String, Long> orderCompletionSeconds,
            Map<String, Long> dispatchSeconds,
            Map<String, String> orderStatuses,
            int completedTaskCount,
            List<OverdueObservation> overdueObservations,
            List<QueueObservation> queueObservations
            , List<OrderEtaObservation> orderEtaObservations
    ) {

        public long makespanSeconds() {
            return orderCompletionSeconds.values().stream()
                    .mapToLong(Long::longValue)
                    .max()
                    .orElse(0L);
        }

        public long resourceBusySeconds(
                KitchenResourceType resource,
                long windowStartSeconds,
                long windowEndSeconds
        ) {
            validateWindow(windowStartSeconds, windowEndSeconds);
            long busy = 0L;
            for (TaskInterval interval : taskIntervals) {
                if (interval.resource() != resource) {
                    continue;
                }
                long start = Math.max(
                        interval.startSeconds(),
                        windowStartSeconds
                );
                long end = Math.min(
                        interval.completionSeconds(),
                        windowEndSeconds
                );
                if (end > start) {
                    busy = Math.addExact(busy, end - start);
                }
            }
            return busy;
        }

        public long resourceIdleSeconds(
                KitchenResourceType resource,
                long windowStartSeconds,
                long windowEndSeconds
        ) {
            validateWindow(windowStartSeconds, windowEndSeconds);
            long window = windowEndSeconds - windowStartSeconds;
            return window - resourceBusySeconds(
                    resource,
                    windowStartSeconds,
                    windowEndSeconds
            );
        }

        public double resourceUtilization(
                KitchenResourceType resource,
                long windowStartSeconds,
                long windowEndSeconds
        ) {
            validateWindow(windowStartSeconds, windowEndSeconds);
            long window = windowEndSeconds - windowStartSeconds;
            if (window == 0L) {
                return 0.0;
            }
            return resourceBusySeconds(
                    resource,
                    windowStartSeconds,
                    windowEndSeconds
            ) / (double) window;
        }

        public double queueTimeWeightedMean(
                KitchenResourceType resource,
                long windowStartSeconds,
                long windowEndSeconds
        ) {
            return EtaMetrics.timeWeightedMean(
                    queueObservations,
                    resource,
                    windowStartSeconds,
                    windowEndSeconds
            );
        }

        private static void validateWindow(
                long windowStartSeconds,
                long windowEndSeconds
        ) {
            if (windowStartSeconds < 0L
                    || windowEndSeconds < windowStartSeconds) {
                throw new IllegalArgumentException(
                        "Invalid simulation observation window"
                );
            }
        }
    }
}
