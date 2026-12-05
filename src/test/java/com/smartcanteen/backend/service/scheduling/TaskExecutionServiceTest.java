package com.smartcanteen.backend.service.scheduling;

import com.smartcanteen.backend.dto.response.scheduling.KitchenTaskExecutionResponseDTO;
import com.smartcanteen.backend.entity.*;
import com.smartcanteen.backend.exception.OrderNotFoundException;
import com.smartcanteen.backend.repository.KitchenTaskExecutionRepository;
import com.smartcanteen.backend.repository.OrderRepository;
import com.smartcanteen.backend.service.scheduling.impl.KitchenTaskDecompositionServiceImpl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import static com.smartcanteen.backend.entity.TaskExecutionStatus.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class TaskExecutionServiceTest {

    private static final long ORDER = 10L;
    private static final long ITEM = 20L;
    private static final long FOOD = 30L;

    private static final Instant DISPATCHED_AT =
            Instant.parse("2026-01-01T08:00:00Z");

    private final OrderRepository orders =
            mock(OrderRepository.class);

    private final KitchenTaskExecutionRepository executions =
            mock(KitchenTaskExecutionRepository.class);

    private final Clock clock = mock(Clock.class);

    private final KitchenTaskDecompositionService decomposition =
            new KitchenTaskDecompositionServiceImpl();

    private final List<KitchenTaskExecution> attempts =
            new ArrayList<>();

    private final Order order = new Order();

    private final OrderItem item = new OrderItem();

    private final FoodItem food = new FoodItem();

    private final AdaptivePreparationTimeEstimatorService adaptiveEstimator =
            mock(AdaptivePreparationTimeEstimatorService.class);

    private final TaskExecutionService service =
            new TaskExecutionService(
                    orders,
                    executions,
                    decomposition,
                    adaptiveEstimator,
                    true,
                    clock
            );


    @BeforeEach
    void setUp() {

        at(0);

        ReflectionTestUtils.setField(order, "id", ORDER);
        ReflectionTestUtils.setField(item, "id", ITEM);
        ReflectionTestUtils.setField(food, "id", FOOD);

        order.setStatus(OrderStatus.PENDING);
        order.setOrderItems(List.of(item));

        item.setOrder(order);
        item.setFoodItem(food);
        item.setQuantity(2);

        food.setItemType(ItemType.COOKED);
        food.setCategory(FoodCategory.MAIN);
        food.setPrepTimeMinutes(5);

        when(orders.findByIdForUpdate(ORDER))
                .thenReturn(Optional.of(order));

        when(executions
                .findFirstByOrderItem_IdOrderByScheduleGenerationDesc(ITEM))
                .thenAnswer(invocation ->
                        attempts.stream()
                                .max(Comparator.comparingLong(
                                        KitchenTaskExecution::getScheduleGeneration
                                ))
                );

        when(executions.findByOrderItem_IdAndScheduleGeneration(
                eq(ITEM),
                anyLong()
        )).thenAnswer(invocation ->
                attempts.stream()
                        .filter(attempt ->
                                attempt.getScheduleGeneration()
                                        == invocation.<Long>getArgument(1))
                        .findFirst()
        );

        when(executions.findByIdAndOrderItem_Id(
                anyLong(),
                eq(ITEM)
        )).thenAnswer(invocation ->
                attempts.stream()
                        .filter(attempt ->
                                attempt.getId().equals(
                                        invocation.getArgument(0)
                                ))
                        .findFirst()
        );

        when(executions.save(any(KitchenTaskExecution.class)))
                .thenAnswer(invocation -> {

                    KitchenTaskExecution execution =
                            invocation.getArgument(0);

                    ReflectionTestUtils.setField(
                            execution,
                            "id",
                            attempts.size() + 1L
                    );

                    attempts.add(execution);

                    return execution;
                });
    }


    @Test
    void dispatchFreezesPredictionAndInitialRetryReturnsOriginalAttempt() {

        food.setRequiredResource(KitchenResourceType.GRILL);

        var initial = service.dispatch(ORDER, ITEM, null);

        assertTrue(initial.created());

        assertEquals(
                DISPATCHED,
                initial.execution().status()
        );

        assertEquals(
                DISPATCHED_AT,
                initial.execution().dispatchedAt()
        );

        assertEquals(
                1L,
                initial.execution().scheduleGeneration()
        );

        assertEquals(
                600L,
                initial.execution().predictedDurationSeconds()
        );

        assertEquals(
                KitchenResourceType.GRILL,
                initial.execution().resource()
        );

        food.setPrepTimeMinutes(50);

        food.setRequiredResource(KitchenResourceType.FRYER);

        var replay = service.dispatch(ORDER, ITEM, null);

        assertFalse(replay.created());

        assertEquals(initial.execution(), replay.execution());

        verify(executions, times(1))
                .save(any(KitchenTaskExecution.class));

        verify(orders, times(2))
                .findByIdForUpdate(ORDER);
    }


    @Test
    void validatesOrderItemAndExecutionMembership() {

        assertThrows(
                OrderNotFoundException.class,
                () -> service.dispatch(999L, ITEM, null)
        );

        expectStatus(
                HttpStatus.NOT_FOUND,
                () -> service.dispatch(ORDER, 999L, null)
        );

        expectStatus(
                HttpStatus.NOT_FOUND,
                () -> service.transition(
                        ORDER,
                        ITEM,
                        999L,
                        IN_PROGRESS
                )
        );

        verify(executions, never())
                .save(any(KitchenTaskExecution.class));
    }


    @Test
    void rejectsIneligibleItemsAndDurationOverflow() {

        food.setItemType(ItemType.READY_MADE);

        expectStatus(
                HttpStatus.BAD_REQUEST,
                () -> service.dispatch(ORDER, ITEM, null)
        );

        food.setItemType(ItemType.COOKED);

        item.setQuantity(0);

        expectStatus(
                HttpStatus.BAD_REQUEST,
                () -> service.dispatch(ORDER, ITEM, null)
        );

        item.setQuantity(null);

        expectStatus(
                HttpStatus.BAD_REQUEST,
                () -> service.dispatch(ORDER, ITEM, null)
        );

        item.setQuantity(2);

        food.setPrepTimeMinutes(Integer.MAX_VALUE);

        assertThrows(
                IllegalArgumentException.class,
                () -> service.dispatch(ORDER, ITEM, null)
        );

        verify(executions, never())
                .save(any(KitchenTaskExecution.class));
    }


    @Test
    void usesExistingResourceFallbackAndKeepsZeroPrediction() {

        food.setCategory(FoodCategory.BEVERAGE);

        food.setPrepTimeMinutes(0);

        var first =
                service.dispatch(ORDER, ITEM, null).execution();

        assertEquals(
                KitchenResourceType.BEVERAGE,
                first.resource()
        );

        assertEquals(0L, first.predictedDurationSeconds());

        action(first.id(), ABANDONED);

        food.setCategory(FoodCategory.MAIN);

        assertEquals(
                KitchenResourceType.PREPARATION,
                service.dispatch(
                        ORDER,
                        ITEM,
                        first.id()
                ).execution().resource()
        );
    }


    @Test
    void startsAndCompletesIdempotentlyAndKeepsLargeErrorsAsSamples() {

        long id = service.dispatch(
                ORDER,
                ITEM,
                null
        ).execution().id();

        order.setStatus(OrderStatus.PREPARING);

        at(10);

        var started = action(id, IN_PROGRESS);

        assertEquals(IN_PROGRESS, started.status());

        assertEquals(
                DISPATCHED_AT.plusSeconds(10),
                started.startedAt()
        );

        at(11);

        assertEquals(started, action(id, IN_PROGRESS));

        at(10_000);

        var completed = action(id, COMPLETED);

        assertEquals(COMPLETED, completed.status());

        assertEquals(
                9_990L,
                completed.actualDurationSeconds().longValue()
        );

        assertTrue(attempts.get(0).isHistoricalSample());

        order.setStatus(OrderStatus.READY);

        at(10_100);

        assertEquals(
                completed,
                action(id, COMPLETED)
        );

        assertEquals(
                completed,
                service.dispatch(
                        ORDER,
                        ITEM,
                        null
                ).execution()
        );

        expectStatus(
                HttpStatus.CONFLICT,
                () -> service.dispatch(ORDER, ITEM, id)
        );

        expectStatus(
                HttpStatus.CONFLICT,
                () -> action(id, ABANDONED)
        );
    }


    @Test
    void rejectsInvalidTransitionsAndClockReversal() {

        long id = service.dispatch(
                ORDER,
                ITEM,
                null
        ).execution().id();

        expectStatus(
                HttpStatus.CONFLICT,
                () -> action(id, IN_PROGRESS)
        );

        order.setStatus(OrderStatus.PREPARING);

        expectStatus(
                HttpStatus.CONFLICT,
                () -> action(id, COMPLETED)
        );

        at(-1);

        expectStatus(
                HttpStatus.CONFLICT,
                () -> action(id, IN_PROGRESS)
        );

        at(10);

        action(id, IN_PROGRESS);

        at(9);

        expectStatus(
                HttpStatus.CONFLICT,
                () -> action(id, COMPLETED)
        );

        expectStatus(
                HttpStatus.CONFLICT,
                () -> action(id, ABANDONED)
        );

        assertEquals(
                IN_PROGRESS,
                attempts.get(0).getStatus()
        );

        order.setStatus(OrderStatus.PACKING);

        expectStatus(
                HttpStatus.CONFLICT,
                () -> action(id, COMPLETED)
        );
    }


    @Test
    void abandonsEitherOpenStateAndRedispatchesOncePerPredecessor() {

        var initial =
                service.dispatch(ORDER, ITEM, null).execution();

        at(1);

        var abandoned = action(initial.id(), ABANDONED);

        assertAbandoned(abandoned);

        assertNull(abandoned.startedAt());

        assertEquals(
                abandoned,
                action(initial.id(), ABANDONED)
        );

        food.setRequiredResource(KitchenResourceType.FRYER);

        var redispatch =
                service.dispatch(ORDER, ITEM, initial.id());

        assertTrue(redispatch.created());

        var second = redispatch.execution();

        assertNotEquals(initial.id(), second.id());

        assertEquals(2L, second.scheduleGeneration());

        assertEquals(
                KitchenResourceType.FRYER,
                second.resource()
        );

        expectStatus(
                HttpStatus.CONFLICT,
                () -> action(initial.id(), IN_PROGRESS)
        );

        order.setStatus(OrderStatus.PREPARING);

        at(2);

        var started = action(second.id(), IN_PROGRESS);

        at(3);

        var secondAbandoned =
                action(second.id(), ABANDONED);

        assertAbandoned(secondAbandoned);

        assertEquals(
                started.startedAt(),
                secondAbandoned.startedAt()
        );

        var third =
                service.dispatch(ORDER, ITEM, second.id());

        assertEquals(
                3L,
                third.execution().scheduleGeneration()
        );

        var replay =
                service.dispatch(ORDER, ITEM, initial.id());

        assertFalse(replay.created());

        assertEquals(
                secondAbandoned,
                replay.execution()
        );

        assertEquals(
                initial.id(),
                service.dispatch(
                        ORDER,
                        ITEM,
                        null
                ).execution().id()
        );

        assertTrue(
                attempts.stream()
                        .noneMatch(KitchenTaskExecution::isHistoricalSample)
        );
    }


    @Test
    void sameSecondCompletionIsNotAHistoricalSample() {

        order.setStatus(OrderStatus.PREPARING);

        long id = service.dispatch(
                ORDER,
                ITEM,
                null
        ).execution().id();

        action(id, IN_PROGRESS);

        assertEquals(
                0L,
                action(id, COMPLETED)
                        .actualDurationSeconds()
                        .longValue()
        );

        assertFalse(attempts.get(0).isHistoricalSample());
    }


    @Test
    void completedEntityCannotBeRestartedOrAbandoned() {

        order.setStatus(OrderStatus.PREPARING);

        long id =
                service.dispatch(ORDER, ITEM, null)
                        .execution().id();

        action(id, IN_PROGRESS);

        at(10);

        action(id, COMPLETED);

        KitchenTaskExecution completed = attempts.get(0);

        assertThrows(
                IllegalStateException.class,
                () -> completed.start(completed.getUpdatedAt())
        );

        assertThrows(
                IllegalStateException.class,
                () -> completed.abandon(completed.getUpdatedAt())
        );

        assertThrows(
                IllegalStateException.class,
                () -> completed.complete(completed.getUpdatedAt())
        );

        assertEquals(COMPLETED, completed.getStatus());

        assertTrue(completed.isHistoricalSample());
    }


    @Test
    void disabledServiceReturns404BeforeAccessingPersistence() {

        TaskExecutionService disabled =
                new TaskExecutionService(
                        orders,
                        executions,
                        decomposition,
                        adaptiveEstimator,
                        false,
                        clock
                );

        expectStatus(
                HttpStatus.NOT_FOUND,
                () -> disabled.dispatch(ORDER, ITEM, null)
        );

        expectStatus(
                HttpStatus.NOT_FOUND,
                () -> disabled.transition(
                        ORDER,
                        ITEM,
                        1L,
                        COMPLETED
                )
        );

        disabled.enrichHttpSchedule(null);

        verifyNoInteractions(orders, executions);
        verifyNoInteractions(adaptiveEstimator);
    }


    private void at(long seconds) {

        when(clock.instant())
                .thenReturn(DISPATCHED_AT.plusSeconds(seconds));
    }


    private KitchenTaskExecutionResponseDTO action(
            long id,
            TaskExecutionStatus status
    ) {

        return service.transition(
                ORDER,
                ITEM,
                id,
                status
        );
    }


    private static void assertAbandoned(
            KitchenTaskExecutionResponseDTO execution
    ) {

        assertEquals(ABANDONED, execution.status());

        assertNotNull(execution.abandonedAt());

        assertNull(execution.completedAt());

        assertNull(execution.actualDurationSeconds());
    }


    private static void expectStatus(
            HttpStatus status,
            Runnable action
    ) {

        assertEquals(
                status,
                assertThrows(
                        ResponseStatusException.class,
                        action::run
                ).getStatusCode()
        );
    }

}