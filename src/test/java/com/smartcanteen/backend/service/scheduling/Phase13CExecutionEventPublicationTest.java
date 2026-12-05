package com.smartcanteen.backend.service.scheduling;

import com.smartcanteen.backend.entity.FoodCategory;
import com.smartcanteen.backend.entity.FoodItem;
import com.smartcanteen.backend.entity.ItemType;
import com.smartcanteen.backend.entity.KitchenResourceType;
import com.smartcanteen.backend.entity.KitchenTaskExecution;
import com.smartcanteen.backend.entity.Order;
import com.smartcanteen.backend.entity.OrderItem;
import com.smartcanteen.backend.entity.OrderStatus;
import com.smartcanteen.backend.entity.TaskExecutionStatus;
import com.smartcanteen.backend.events.KitchenTaskExecutionChangedEvent;
import com.smartcanteen.backend.repository.KitchenTaskExecutionRepository;
import com.smartcanteen.backend.repository.OrderRepository;
import com.smartcanteen.backend.service.scheduling.impl.KitchenTaskDecompositionServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import static com.smartcanteen.backend.entity.TaskExecutionStatus.ABANDONED;
import static com.smartcanteen.backend.entity.TaskExecutionStatus.COMPLETED;
import static com.smartcanteen.backend.entity.TaskExecutionStatus.IN_PROGRESS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class Phase13CExecutionEventPublicationTest {

    private static final long ORDER_ID = 10L;
    private static final long ITEM_ID = 20L;
    private static final long FOOD_ID = 30L;
    private static final Instant BASE =
            Instant.parse("2026-01-01T08:00:00Z");

    private final OrderRepository orders = mock(OrderRepository.class);
    private final KitchenTaskExecutionRepository executions =
            mock(KitchenTaskExecutionRepository.class);
    private final AdaptivePreparationTimeEstimatorService estimator =
            mock(AdaptivePreparationTimeEstimatorService.class);
    private final ApplicationEventPublisher publisher =
            mock(ApplicationEventPublisher.class);

    private final MutableClock clock = new MutableClock(BASE);
    private final List<KitchenTaskExecution> attempts = new ArrayList<>();

    private final Order order = new Order();
    private final OrderItem item = new OrderItem();
    private final FoodItem food = new FoodItem();

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(order, "id", ORDER_ID);
        ReflectionTestUtils.setField(item, "id", ITEM_ID);
        ReflectionTestUtils.setField(food, "id", FOOD_ID);

        order.setStatus(OrderStatus.PENDING);
        order.setOrderItems(List.of(item));

        item.setOrder(order);
        item.setFoodItem(food);
        item.setQuantity(1);

        food.setItemType(ItemType.COOKED);
        food.setCategory(FoodCategory.MAIN);
        food.setPrepTimeMinutes(5);
        food.setRequiredResource(KitchenResourceType.GRILL);

        when(orders.findByIdForUpdate(ORDER_ID))
                .thenReturn(Optional.of(order));

        when(executions
                .findFirstByOrderItem_IdOrderByScheduleGenerationDesc(ITEM_ID))
                .thenAnswer(invocation -> attempts.stream()
                        .max(Comparator.comparingLong(
                                KitchenTaskExecution::getScheduleGeneration
                        )));

        when(executions.findByOrderItem_IdAndScheduleGeneration(
                eq(ITEM_ID),
                anyLong()
        )).thenAnswer(invocation -> attempts.stream()
                .filter(execution -> execution.getScheduleGeneration()
                        == invocation.<Long>getArgument(1))
                .findFirst());

        when(executions.findByIdAndOrderItem_Id(
                anyLong(),
                eq(ITEM_ID)
        )).thenAnswer(invocation -> attempts.stream()
                .filter(execution -> execution.getId()
                        .equals(invocation.<Long>getArgument(0)))
                .findFirst());

        when(executions.findByOrderItem_Order_IdAndStatusIn(
                eq(ORDER_ID),
                any()
        )).thenAnswer(invocation -> {
            Collection<TaskExecutionStatus> statuses =
                    invocation.getArgument(1);
            return attempts.stream()
                    .filter(execution -> statuses.contains(
                            execution.getStatus()
                    ))
                    .toList();
        });

        when(executions.save(any(KitchenTaskExecution.class)))
                .thenAnswer(invocation -> {
                    KitchenTaskExecution execution = invocation.getArgument(0);
                    ReflectionTestUtils.setField(
                            execution,
                            "id",
                            (long) attempts.size() + 1L
                    );
                    attempts.add(execution);
                    return execution;
                });
    }

    @Test
    void genuineDispatchPublishesAndReplayDoesNot() {
        TaskExecutionService service = service(true, true);

        service.dispatch(ORDER_ID, ITEM_ID, null);
        service.dispatch(ORDER_ID, ITEM_ID, null);

        KitchenTaskExecutionChangedEvent event = publishedEvent();

        assertEquals(ORDER_ID, event.orderId());
        assertEquals(ITEM_ID, event.orderItemId());
        assertEquals(1L, event.executionId());
        assertEquals(1L, event.scheduleGeneration());
        assertEquals(TaskExecutionStatus.DISPATCHED, event.status());
        verify(publisher).publishEvent(any(KitchenTaskExecutionChangedEvent.class));
    }

    @Test
    void genuineRedispatchPublishesAndReplayDoesNot() {
        TaskExecutionService service = service(true, true);

        long firstId = service.dispatch(ORDER_ID, ITEM_ID, null)
                .execution().id();
        action(service, firstId, ABANDONED);

        service.dispatch(ORDER_ID, ITEM_ID, firstId);
        service.dispatch(ORDER_ID, ITEM_ID, firstId);

        verify(publisher, org.mockito.Mockito.times(3))
                .publishEvent(any(KitchenTaskExecutionChangedEvent.class));
        assertEquals(2L, attempts.get(1).getScheduleGeneration());
    }

    @Test
    void genuineStartAndReplayPublishOnlyOnce() {
        TaskExecutionService service = service(true, true);
        order.setStatus(OrderStatus.PREPARING);

        long id = service.dispatch(ORDER_ID, ITEM_ID, null)
                .execution().id();
        action(service, id, IN_PROGRESS);
        action(service, id, IN_PROGRESS);

        verify(publisher, org.mockito.Mockito.times(2))
                .publishEvent(any(KitchenTaskExecutionChangedEvent.class));
        assertEquals(IN_PROGRESS, publishedEvent().status());
    }

    @Test
    void completionLearnsBeforePublishingAndReplayDoesNotPublish() {
        TaskExecutionService service = service(true, true);
        order.setStatus(OrderStatus.PREPARING);

        long id = service.dispatch(ORDER_ID, ITEM_ID, null)
                .execution().id();
        action(service, id, IN_PROGRESS);
        clock.advanceSeconds(60);

        doAnswer(invocation -> {
            assertEquals(COMPLETED, invocation
                    .<KitchenTaskExecution>getArgument(0).getStatus());
            return null;
        }).when(estimator).learnFromCompletedExecution(any());

        clearInvocations(estimator, publisher);

        action(service, id, COMPLETED);
        action(service, id, COMPLETED);

        verify(estimator).learnFromCompletedExecution(any());
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(
                estimator,
                publisher
        );
        order.verify(estimator).learnFromCompletedExecution(any());
        order.verify(publisher).publishEvent(
                any(KitchenTaskExecutionChangedEvent.class)
        );
        verify(publisher, org.mockito.Mockito.times(1))
                .publishEvent(any(KitchenTaskExecutionChangedEvent.class));
        assertEquals(COMPLETED, publishedEvent().status());
    }

    @Test
    void genuineAbandonmentAndReplayPublishOnlyOnce() {
        TaskExecutionService service = service(true, true);
        long id = service.dispatch(ORDER_ID, ITEM_ID, null)
                .execution().id();

        action(service, id, ABANDONED);
        action(service, id, ABANDONED);

        verify(publisher, org.mockito.Mockito.times(2))
                .publishEvent(any(KitchenTaskExecutionChangedEvent.class));
        assertEquals(ABANDONED, publishedEvent().status());
    }

    @Test
    void invalidAndStaleRequestsDoNotPublish() {
        TaskExecutionService service = service(true, true);
        long firstId = service.dispatch(ORDER_ID, ITEM_ID, null)
                .execution().id();
        action(service, firstId, ABANDONED);
        long secondId = service.dispatch(ORDER_ID, ITEM_ID, firstId)
                .execution().id();

        assertThrows(
                ResponseStatusException.class,
                () -> action(service, firstId, IN_PROGRESS)
        );
        assertThrows(
                ResponseStatusException.class,
                () -> action(service, secondId, COMPLETED)
        );

        verify(publisher, org.mockito.Mockito.times(3))
                .publishEvent(any(KitchenTaskExecutionChangedEvent.class));
    }

    @Test
    void bothDisabledFlagCombinationsPreserveNoExecutionEvents() {
        TaskExecutionService taskExecutionDisabled = service(false, true);
        assertThrows(
                ResponseStatusException.class,
                () -> taskExecutionDisabled.dispatch(
                        ORDER_ID,
                        ITEM_ID,
                        null
                )
        );

        reset(publisher);
        attempts.clear();

        TaskExecutionService adaptiveSchedulingDisabled = service(true, false);
        adaptiveSchedulingDisabled.dispatch(ORDER_ID, ITEM_ID, null);

        verifyNoInteractions(publisher);
    }

    @Test
    void learningDisabledOrIneligibleSamplesStillPublishCompletion() {
        TaskExecutionService service = service(true, true);
        order.setStatus(OrderStatus.PREPARING);

        long id = service.dispatch(ORDER_ID, ITEM_ID, null)
                .execution().id();
        action(service, id, IN_PROGRESS);
        clock.advanceSeconds(60);

        when(estimator.isEnabled()).thenReturn(false);
        action(service, id, COMPLETED);

        verify(publisher, org.mockito.Mockito.times(3))
                .publishEvent(any(KitchenTaskExecutionChangedEvent.class));
    }

    @Test
    void ineligibleZeroDurationSampleStillPublishesCompletion() {
        TaskExecutionService service = service(true, true);
        order.setStatus(OrderStatus.PREPARING);

        long id = service.dispatch(ORDER_ID, ITEM_ID, null)
                .execution().id();
        action(service, id, IN_PROGRESS);
        action(service, id, COMPLETED);

        assertEquals(0L, attempts.get(0).getActualDurationSeconds());
        verify(publisher, org.mockito.Mockito.times(3))
                .publishEvent(any(KitchenTaskExecutionChangedEvent.class));
    }

    @Test
    void unchangedOrClampedEstimateStillPublishesCompletion() {
        TaskExecutionService service = service(true, true);
        order.setStatus(OrderStatus.PREPARING);

        long id = service.dispatch(ORDER_ID, ITEM_ID, null)
                .execution().id();
        action(service, id, IN_PROGRESS);
        clock.advanceSeconds(300);
        action(service, id, COMPLETED);

        verify(publisher, org.mockito.Mockito.times(3))
                .publishEvent(any(KitchenTaskExecutionChangedEvent.class));
    }

    @Test
    void automaticPreparationExitAbandonmentPublishesNoItemEvents() {
        TaskExecutionService service = service(true, true);
        service.dispatch(ORDER_ID, ITEM_ID, null);

        service.abandonOnPreparationExit(order, OrderStatus.CANCELLED);

        verify(publisher).publishEvent(any(KitchenTaskExecutionChangedEvent.class));
        verify(publisher, org.mockito.Mockito.times(1))
                .publishEvent(any(KitchenTaskExecutionChangedEvent.class));
        assertEquals(ABANDONED, attempts.get(0).getStatus());
    }

    private TaskExecutionService service(
            boolean taskExecutionEnabled,
            boolean adaptiveSchedulingEnabled
    ) {
        TaskExecutionService service = new TaskExecutionService(
                orders,
                executions,
                new KitchenTaskDecompositionServiceImpl(),
                estimator,
                taskExecutionEnabled,
                clock,
                publisher
        );

        ReflectionTestUtils.setField(
                service,
                "adaptiveSchedulingEnabled",
                adaptiveSchedulingEnabled
        );

        return service;
    }

    private void action(
            TaskExecutionService service,
            long executionId,
            TaskExecutionStatus status
    ) {
        service.transition(ORDER_ID, ITEM_ID, executionId, status);
    }

    private KitchenTaskExecutionChangedEvent publishedEvent() {
        var captor = org.mockito.ArgumentCaptor
                .forClass(KitchenTaskExecutionChangedEvent.class);
        verify(publisher, org.mockito.Mockito.atLeastOnce())
                .publishEvent(captor.capture());
        return captor.getAllValues().get(
                captor.getAllValues().size() - 1
        );
    }

    private static final class MutableClock extends Clock {
        private Instant current;

        private MutableClock(Instant current) {
            this.current = current;
        }

        private void advanceSeconds(long seconds) {
            current = current.plusSeconds(seconds);
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }
    }
}
