package com.smartcanteen.backend.service.scheduling;

import com.smartcanteen.backend.dto.response.scheduling.KitchenDispatchTaskResponseDTO;
import com.smartcanteen.backend.dto.response.scheduling.KitchenScheduleSnapshotResponseDTO;
import com.smartcanteen.backend.dto.response.scheduling.KitchenTaskExecutionResponseDTO;
import com.smartcanteen.backend.dto.response.scheduling.KitchenTaskExecutionSummaryDTO;

import com.smartcanteen.backend.dto.scheduling.SchedulingTask;

import com.smartcanteen.backend.entity.KitchenTaskExecution;
import com.smartcanteen.backend.entity.Order;
import com.smartcanteen.backend.entity.OrderItem;
import com.smartcanteen.backend.entity.OrderStatus;
import com.smartcanteen.backend.entity.TaskExecutionStatus;

import com.smartcanteen.backend.exception.OrderNotFoundException;
import com.smartcanteen.backend.events.KitchenTaskExecutionChangedEvent;

import com.smartcanteen.backend.repository.KitchenTaskExecutionRepository;
import com.smartcanteen.backend.repository.OrderRepository;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;

import org.springframework.stereotype.Service;

import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.smartcanteen.backend.entity.TaskExecutionStatus.*;
import static org.springframework.http.HttpStatus.*;

@Service
public class TaskExecutionService {

    private static final ApplicationEventPublisher NO_OP_EVENT_PUBLISHER =
            event -> {
            };

    private final OrderRepository orders;

    private final KitchenTaskExecutionRepository executions;

    private final KitchenTaskDecompositionService decomposition;

    private final AdaptivePreparationTimeEstimatorService
            adaptiveEstimator;

    private final boolean enabled;

    private final Clock clock;

    private final ApplicationEventPublisher eventPublisher;

    @Value("${kitchen.task-execution.adaptive-scheduling.enabled:false}")
    private boolean adaptiveSchedulingEnabled;


    @Autowired
    public TaskExecutionService(
            OrderRepository orders,
            KitchenTaskExecutionRepository executions,
            KitchenTaskDecompositionService decomposition,
            AdaptivePreparationTimeEstimatorService adaptiveEstimator,
            @Value("${kitchen.task-execution.enabled:false}")
            boolean enabled,
            ApplicationEventPublisher eventPublisher
    ) {

        this(
                orders,
                executions,
                decomposition,
                adaptiveEstimator,
                enabled,
                Clock.systemUTC(),
                eventPublisher
        );
    }

    public TaskExecutionService(
            OrderRepository orders,
            KitchenTaskExecutionRepository executions,
            KitchenTaskDecompositionService decomposition,
            AdaptivePreparationTimeEstimatorService adaptiveEstimator,
            boolean enabled
    ) {
        this(
                orders,
                executions,
                decomposition,
                adaptiveEstimator,
                enabled,
                Clock.systemUTC(),
                NO_OP_EVENT_PUBLISHER
        );
    }

    TaskExecutionService(
            OrderRepository orders,
            KitchenTaskExecutionRepository executions,
            KitchenTaskDecompositionService decomposition,
            AdaptivePreparationTimeEstimatorService adaptiveEstimator,
            boolean enabled,
            Clock clock
    ) {

        this(
                orders,
                executions,
                decomposition,
                adaptiveEstimator,
                enabled,
                clock,
                NO_OP_EVENT_PUBLISHER
        );
    }

    public TaskExecutionService(
            OrderRepository orders,
            KitchenTaskExecutionRepository executions,
            KitchenTaskDecompositionService decomposition,
            AdaptivePreparationTimeEstimatorService adaptiveEstimator,
            boolean enabled,
            Clock clock,
            ApplicationEventPublisher eventPublisher
    ) {

        this.orders = orders;

        this.executions = executions;

        this.decomposition = decomposition;

        this.adaptiveEstimator = adaptiveEstimator;

        this.enabled = enabled;

        this.clock = clock;

        this.eventPublisher = eventPublisher;
    }


    public record DispatchResult(
            KitchenTaskExecutionResponseDTO execution,
            boolean created
    ) {
    }


    public boolean isEnabled() {

        return enabled;
    }

    public boolean isExecutionAwareSchedulingEnabled() {
        return enabled && adaptiveSchedulingEnabled;
    }


    public void requireEnabled() {

        if (!enabled) {

            throw new ResponseStatusException(
                    NOT_FOUND,
                    "Task execution is unavailable"
            );
        }
    }


    @Transactional
    public DispatchResult dispatch(
            long orderId,
            long itemId,
            Long previousExecutionId
    ) {

        requireEnabled();

        Order order = lockOrder(orderId);

        OrderItem item = requireItem(order, itemId);

        KitchenTaskExecution latest = executions

                .findFirstByOrderItem_IdOrderByScheduleGenerationDesc(
                        itemId
                )

                .orElse(null);


        long generation = 1;


        if (previousExecutionId == null) {

            if (latest != null) {

                KitchenTaskExecution first =
                        latest.getScheduleGeneration() == 1

                                ? latest

                                : executions
                                .findByOrderItem_IdAndScheduleGeneration(
                                        itemId,
                                        1
                                )
                                .orElseThrow();


                return new DispatchResult(
                        toResponse(order, first),
                        false
                );
            }

        } else {

            KitchenTaskExecution previous =
                    requireExecution(
                            itemId,
                            previousExecutionId
                    );


            if (previous.getStatus() != ABANDONED) {

                throw conflict(
                        "Only an abandoned execution can be redispatched"
                );
            }


            if (previous.getScheduleGeneration() == Long.MAX_VALUE) {

                throw conflict(
                        "Task execution generation limit reached"
                );
            }


            generation =
                    previous.getScheduleGeneration() + 1;


            if (latest == null) {

                throw conflict(
                        "Latest task execution is missing"
                );
            }


            if (!previous.getId().equals(latest.getId())) {

                KitchenTaskExecution successor = executions

                        .findByOrderItem_IdAndScheduleGeneration(
                                itemId,
                                generation
                        )

                        .orElseThrow(
                                () -> conflict(
                                        "Execution has been superseded"
                                )
                        );


                return new DispatchResult(
                        toResponse(order, successor),
                        false
                );
            }
        }


        requireActiveOrder(order);


        SchedulingTask task = decomposition

                .decomposeItem(order, item)

                .orElseThrow(
                        () -> new ResponseStatusException(
                                BAD_REQUEST,
                                "Order item is not eligible for kitchen task execution"
                        )
                );


        LocalDateTime dispatchedAt =
                latest == null

                        ? now()

                        : transitionTime(latest);


        KitchenTaskExecution execution = executions.save(

                new KitchenTaskExecution(

                        item,

                        task.requiredResource(),

                        generation,

                        task.durationSeconds(),

                        dispatchedAt

                )
        );

        publishExecutionChange(execution);


        return new DispatchResult(
                toResponse(order, execution),
                true
        );
    }


    @Transactional
    public KitchenTaskExecutionResponseDTO transition(
            long orderId,
            long itemId,
            long executionId,
            TaskExecutionStatus target
    ) {

        requireEnabled();


        if (target == null || target == DISPATCHED) {

            throw new ResponseStatusException(
                    BAD_REQUEST,
                    "Invalid execution action"
            );
        }


        Order order = lockOrder(orderId);

        requireItem(order, itemId);


        KitchenTaskExecution execution =
                requireExecution(itemId, executionId);


        KitchenTaskExecution latest = executions

                .findFirstByOrderItem_IdOrderByScheduleGenerationDesc(
                        itemId
                )

                .orElseThrow();


        if (!execution.getId().equals(latest.getId())) {

            throw conflict(
                    "Execution has been superseded"
            );
        }


        TaskExecutionStatus current = execution.getStatus();


        if (current == target) {

            return toResponse(order, execution);
        }


        switch (target) {

            case IN_PROGRESS -> {

                requirePreparing(order);


                if (current != DISPATCHED) {

                    throw conflict(
                            "Only a dispatched execution can be started"
                    );
                }


                execution.start(
                        transitionTime(execution)
                );

                publishExecutionChange(execution);
            }


            case COMPLETED -> {

                requirePreparing(order);


                if (current != IN_PROGRESS) {

                    throw conflict(
                            "Only an in-progress execution can be completed"
                    );
                }


                execution.complete(
                        transitionTime(execution)
                );
                adaptiveEstimator.learnFromCompletedExecution(
                        execution
                );

                publishExecutionChange(execution);
            }


            case ABANDONED -> {

                requireActiveOrder(order);


                if (current != DISPATCHED
                        && current != IN_PROGRESS) {

                    throw conflict(
                            "Only an open execution can be abandoned"
                    );
                }


                execution.abandon(
                        transitionTime(execution)
                );

                publishExecutionChange(execution);
            }


            default -> throw new IllegalStateException(
                    "Unrecognized execution action"
            );
        }


        return toResponse(order, execution);
    }


    /*
     * Called inside the order-status transaction.
     * The caller must already hold the parent order lock.
     */

    @Transactional(propagation = Propagation.MANDATORY)
    public void abandonOnPreparationExit(
            Order lockedOrder,
            OrderStatus newStatus
    ) {

        if (!enabled

                || (
                newStatus != OrderStatus.CANCELLED

                        && newStatus != OrderStatus.PACKING

                        && newStatus != OrderStatus.READY
        )) {

            return;
        }


        List<KitchenTaskExecution> openExecutions = executions

                .findByOrderItem_Order_IdAndStatusIn(

                        lockedOrder.getId(),

                        List.of(
                                DISPATCHED,
                                IN_PROGRESS
                        )
                );


        LocalDateTime abandonedAt = now();


        for (KitchenTaskExecution execution : openExecutions) {

            requireOrderedTime(
                    execution,
                    abandonedAt
            );

            execution.abandon(abandonedAt);
        }
    }


    @Transactional(readOnly = true)
    public void enrichHttpSchedule(
            KitchenScheduleSnapshotResponseDTO snapshot
    ) {

        if (!enabled || isExecutionAwareSchedulingEnabled()) {

            return;
        }


        List<KitchenDispatchTaskResponseDTO> tasks =

                snapshot.getResources()

                        .stream()

                        .flatMap(
                                resource ->
                                        resource.getDispatchQueue().stream()
                        )

                        .toList();


        if (tasks.isEmpty()) {

            return;
        }


        List<Long> itemIds = tasks

                .stream()

                .map(
                        KitchenDispatchTaskResponseDTO
                                ::getOrderItemId
                )

                .distinct()

                .toList();


        Map<Long, KitchenTaskExecutionSummaryDTO> summaries =
                new HashMap<>();


        for (KitchenTaskExecution execution :
                executions.findLatestForItems(itemIds)) {


            summaries.put(

                    execution.getOrderItem().getId(),

                    new KitchenTaskExecutionSummaryDTO(

                            execution.getId(),

                            execution.getStatus(),

                            execution.getResource()
                    )
            );
        }


        for (KitchenDispatchTaskResponseDTO task : tasks) {

            task.setExecution(

                    summaries.get(
                            task.getOrderItemId()
                    )
            );
        }
    }


    private Order lockOrder(long orderId) {

        return orders.findByIdForUpdate(orderId)

                .orElseThrow(
                        () -> new OrderNotFoundException(
                                "Order not found"
                        )
                );
    }


    private OrderItem requireItem(
            Order order,
            long itemId
    ) {

        return order.getOrderItems()

                .stream()

                .filter(
                        item -> Long.valueOf(itemId)
                                .equals(item.getId())
                )

                .findFirst()

                .orElseThrow(
                        () -> new ResponseStatusException(
                                NOT_FOUND,
                                "Order item not found"
                        )
                );
    }


    private KitchenTaskExecution requireExecution(
            long itemId,
            long executionId
    ) {

        return executions

                .findByIdAndOrderItem_Id(
                        executionId,
                        itemId
                )

                .orElseThrow(
                        () -> new ResponseStatusException(
                                NOT_FOUND,
                                "Task execution not found"
                        )
                );
    }


    private void requireActiveOrder(Order order) {

        if (order.getStatus() != OrderStatus.PENDING

                && order.getStatus() != OrderStatus.PREPARING) {

            throw conflict(
                    "Order is no longer awaiting or undergoing preparation"
            );
        }
    }


    private void requirePreparing(Order order) {

        if (order.getStatus() != OrderStatus.PREPARING) {

            throw conflict(
                    "Order must be preparing"
            );
        }
    }


    private LocalDateTime transitionTime(
            KitchenTaskExecution execution
    ) {

        LocalDateTime time = now();

        requireOrderedTime(execution, time);

        return time;
    }


    private LocalDateTime now() {

        return LocalDateTime

                .ofInstant(
                        clock.instant(),
                        ZoneOffset.UTC
                )

                .truncatedTo(ChronoUnit.MICROS);
    }


    private void requireOrderedTime(
            KitchenTaskExecution execution,
            LocalDateTime time
    ) {

        if (time.isBefore(execution.getUpdatedAt())) {

            throw conflict(
                    "Execution clock moved backwards"
            );
        }
    }

    private void publishExecutionChange(
            KitchenTaskExecution execution
    ) {
        if (isExecutionAwareSchedulingEnabled()) {
            eventPublisher.publishEvent(
                    KitchenTaskExecutionChangedEvent.from(execution)
            );
        }
    }


    private static ResponseStatusException conflict(
            String message
    ) {

        return new ResponseStatusException(
                CONFLICT,
                message
        );
    }


    private static KitchenTaskExecutionResponseDTO toResponse(
            Order order,
            KitchenTaskExecution execution
    ) {

        return new KitchenTaskExecutionResponseDTO(

                execution.getId(),

                order.getId(),

                execution.getOrderItem().getId(),

                execution.getFoodItem().getId(),

                execution.getResource(),

                execution.getQuantity(),

                execution.getScheduleGeneration(),

                execution.getPredictedDurationSeconds(),

                execution.getStatus(),

                toInstant(execution.getDispatchedAt()),

                toInstant(execution.getStartedAt()),

                toInstant(execution.getCompletedAt()),

                execution.getActualDurationSeconds(),

                toInstant(execution.getAbandonedAt()),

                toInstant(execution.getUpdatedAt())
        );
    }


    private static Instant toInstant(LocalDateTime time) {

        return time == null

                ? null

                : time.toInstant(ZoneOffset.UTC);
    }
}
