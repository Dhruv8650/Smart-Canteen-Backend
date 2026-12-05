package com.smartcanteen.backend.repository;

import com.smartcanteen.backend.dto.response.scheduling.KitchenDispatchTaskResponseDTO;
import com.smartcanteen.backend.dto.response.scheduling.KitchenOrderReadyTimeResponseDTO;
import com.smartcanteen.backend.dto.response.scheduling.KitchenResourceScheduleResponseDTO;
import com.smartcanteen.backend.dto.response.scheduling.KitchenScheduleSnapshotResponseDTO;
import com.smartcanteen.backend.dto.response.scheduling.KitchenTimelineTaskResponseDTO;
import com.smartcanteen.backend.dto.response.OrderResponseDTO;
import com.smartcanteen.backend.entity.FoodCategory;
import com.smartcanteen.backend.entity.FoodItem;
import com.smartcanteen.backend.entity.FulfillmentType;
import com.smartcanteen.backend.entity.ItemType;
import com.smartcanteen.backend.entity.KitchenResourceType;
import com.smartcanteen.backend.entity.KitchenTaskExecution;
import com.smartcanteen.backend.entity.Order;
import com.smartcanteen.backend.entity.OrderItem;
import com.smartcanteen.backend.entity.OrderStatus;
import com.smartcanteen.backend.entity.OrderType;
import com.smartcanteen.backend.entity.PaymentMethod;
import com.smartcanteen.backend.entity.PaymentStatus;
import com.smartcanteen.backend.entity.Role;
import com.smartcanteen.backend.entity.TaskExecutionStatus;
import com.smartcanteen.backend.entity.User;
import com.smartcanteen.backend.events.KitchenTaskExecutionChangedEvent;
import com.smartcanteen.backend.events.OrderStatusUpdatedEvent;
import com.smartcanteen.backend.events.OrderWebSocketListener;
import com.smartcanteen.backend.security.QrSecurityUtil;
import com.smartcanteen.backend.service.CanteenService;
import com.smartcanteen.backend.service.CartService;
import com.smartcanteen.backend.service.PriorityService;
import com.smartcanteen.backend.service.RoutingService;
import com.smartcanteen.backend.service.impl.OrderServiceImpl;
import com.smartcanteen.backend.service.scheduling.AdaptivePreparationTimeEstimatorService;
import com.smartcanteen.backend.service.scheduling.KitchenSchedulePublicationCoordinator;
import com.smartcanteen.backend.service.scheduling.KitchenScheduleRefreshService;
import com.smartcanteen.backend.service.scheduling.TaskExecutionService;
import com.smartcanteen.backend.service.scheduling.impl.KitchenTaskDecompositionServiceImpl;
import com.smartcanteen.backend.service.scheduling.impl.ResourceAwareSchedulingServiceImpl;
import com.smartcanteen.backend.service.scheduling.impl.ResourceBottleneckServiceImpl;
import com.smartcanteen.backend.service.scheduling.impl.ResourceTimelineSchedulingServiceImpl;
import com.smartcanteen.backend.service.scheduling.impl.ResourceWorkloadServiceImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.smartcanteen.backend.entity.KitchenResourceType.GRILL;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.times;

@DataJpaTest(properties = {
        "kitchen.task-execution.enabled=true",
        "kitchen.task-execution.adaptive-estimation.enabled=true",
        "kitchen.task-execution.adaptive-scheduling.enabled=true",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver",
        "spring.datasource.url=jdbc:tc:postgresql:16-alpine:///phase13c",
        "spring.datasource.username=test",
        "spring.datasource.password=test",
        "spring.jpa.hibernate.ddl-auto=update",
        "spring.jpa.properties.hibernate.jdbc.time_zone=UTC",
        "spring.sql.init.mode=never"
})
@AutoConfigureTestDatabase(
        replace = AutoConfigureTestDatabase.Replace.NONE
)
@Import({
        OrderServiceImpl.class,
        PriorityService.class,
        KitchenTaskDecompositionServiceImpl.class,
        ResourceAwareSchedulingServiceImpl.class,
        ResourceBottleneckServiceImpl.class,
        ResourceTimelineSchedulingServiceImpl.class,
        ResourceWorkloadServiceImpl.class,
        com.smartcanteen.backend.service.scheduling.PreparationTimeEstimateService.class,
        AdaptivePreparationTimeEstimatorService.class,
        TaskExecutionService.class,
        KitchenScheduleRefreshService.class,
        KitchenSchedulePublicationCoordinator.class,
        com.smartcanteen.backend.events.OrderWebSocketListener.class,
        Phase13CExecutionAwareSchedulingPersistenceTest.ClockConfiguration.class
})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class Phase13CExecutionAwareSchedulingPersistenceTest {

    private static final Instant BASE =
            Instant.parse("2026-01-01T08:00:00Z");

    @Autowired
    private UserRepository users;

    @Autowired
    private FoodItemRepository foods;

    @Autowired
    private OrderRepository orders;

    @Autowired
    private KitchenTaskExecutionRepository executions;

    @Autowired
    private FoodItemResourceEstimateRepository estimates;

    @Autowired
    private TaskExecutionService taskExecution;

    @Autowired
    private AdaptivePreparationTimeEstimatorService adaptiveEstimator;

    @Autowired
    private OrderWebSocketListener orderWebSocketListener;

    @Autowired
    private OrderServiceImpl orderService;

    @Autowired
    private PlatformTransactionManager transactions;

    @Autowired
    private JdbcTemplate jdbc;

    @SpyBean
    private ResourceWorkloadServiceImpl workload;

    @Autowired
    private MutableClock clock;

    @SpyBean
    private KitchenSchedulePublicationCoordinator coordinator;

    @MockBean
    private CanteenService canteenService;

    @MockBean
    private CartService cartService;

    @MockBean
    private RoutingService routingService;

    @MockBean
    private QrSecurityUtil qrSecurityUtil;

    @MockBean
    private SimpMessagingTemplate messagingTemplate;

    @BeforeEach
    void clearPersistedFixtures() {
        estimates.deleteAllInBatch();
        executions.deleteAllInBatch();
        orders.deleteAll();
        foods.deleteAllInBatch();
        users.deleteAllInBatch();
        clock.set(BASE);
    }

    @Test
    void noExecutionRefreshIsPublishedBeforeCommit() throws Exception {
        Fixture fixture = fixture(1);
        CountDownLatch published = publicationLatch(2);
        CountDownLatch transactionEntered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);

        TransactionTemplate transaction = new TransactionTemplate(transactions);
        ExecutorService runner = Executors.newSingleThreadExecutor();
        try {
            Future<?> transactionFuture = runner.submit(() ->
                    transaction.executeWithoutResult(status -> {
                        taskExecution.dispatch(
                                fixture.order().getId(),
                                fixture.items().get(0).getId(),
                                null
                        );
                        transactionEntered.countDown();
                        await(release);
                    })
            );

            assertTrue(transactionEntered.await(10, TimeUnit.SECONDS));
            assertEquals(2L, published.getCount());
            release.countDown();
            transactionFuture.get(10, TimeUnit.SECONDS);
            assertTrue(published.await(10, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            runner.shutdownNow();
        }
    }

    @Test
    void committedDispatchTriggersBothKitchenPayloads() throws Exception {
        Fixture fixture = fixture(1);
        CountDownLatch published = publicationLatch(2);

        TransactionTemplate transaction = new TransactionTemplate(transactions);
        transaction.executeWithoutResult(status -> taskExecution.dispatch(
                fixture.order().getId(),
                fixture.items().get(0).getId(),
                null
        ));

        assertTrue(published.await(10, TimeUnit.SECONDS));
        verify(messagingTemplate).convertAndSend(
                eq(KitchenSchedulePublicationCoordinator.KITCHEN_SCHEDULE_TOPIC),
                any(KitchenScheduleSnapshotResponseDTO.class)
        );
        verify(messagingTemplate).convertAndSend(
                eq(KitchenSchedulePublicationCoordinator.KITCHEN_ORDERS_TOPIC),
                any(List.class)
        );
    }

    @Test
    void rolledBackDispatchProducesNoRefresh() throws Exception {
        Fixture fixture = fixture(1);
        reset(coordinator);

        TransactionTemplate transaction = new TransactionTemplate(transactions);
        transaction.executeWithoutResult(status -> {
            taskExecution.dispatch(
                    fixture.order().getId(),
                    fixture.items().get(0).getId(),
                    null
            );
            status.setRollbackOnly();
        });

        verify(coordinator, never()).requestRefresh();
        assertTrue(
                executions
                        .findFirstByOrderItem_IdOrderByScheduleGenerationDesc(
                                fixture.items().get(0).getId()
                        )
                        .isEmpty()
        );
    }

    @Test
    void completionLearnsWithinCommitAndRefreshUsesUpdatedEstimate()
            throws Exception {
        Fixture fixture = fixture(2);
        Long firstItemId = fixture.items().get(0).getId();
        Long secondItemId = fixture.items().get(1).getId();

        clock.set(BASE);
        CountDownLatch dispatchPublication = publicationLatch(2);
        TaskExecutionService.DispatchResult firstDispatch = inTransaction(
                () -> taskExecution.dispatch(
                        fixture.order().getId(),
                        firstItemId,
                        null
                )
        );
        Long executionId = firstDispatch.execution().id();
        assertTrue(dispatchPublication.await(10, TimeUnit.SECONDS));
        assertTrue(firstDispatch.created());
        assertEquals(TaskExecutionStatus.DISPATCHED, firstDispatch.execution().status());
        assertEquals(300L, firstDispatch.execution().predictedDurationSeconds());
        assertEquals(1, firstDispatch.execution().quantity());
        assertEquals(fixture.food().getId(), firstDispatch.execution().foodItemId());
        assertEquals(GRILL, firstDispatch.execution().resource());

        KitchenTaskExecution dispatched = executions.findById(executionId)
                .orElseThrow();
        assertEquals(TaskExecutionStatus.DISPATCHED, dispatched.getStatus());
        assertEquals(300L, dispatched.getPredictedDurationSeconds());
        assertEquals(1, dispatched.getQuantity());

        reset(messagingTemplate, coordinator);
        CountDownLatch startPublication = publicationLatch(2);
        inTransaction(() -> {
            taskExecution.transition(
                    fixture.order().getId(),
                    firstItemId,
                    executionId,
                    TaskExecutionStatus.IN_PROGRESS
            );
            return null;
        });
        assertTrue(startPublication.await(10, TimeUnit.SECONDS));
        assertEquals(
                TaskExecutionStatus.IN_PROGRESS,
                executions.findById(executionId).orElseThrow().getStatus()
        );

        reset(messagingTemplate, coordinator);
        PublicationCapture completionPublication = capturePublications();
        clock.advanceSeconds(60);
        inTransaction(() -> {
            taskExecution.transition(
                    fixture.order().getId(),
                    firstItemId,
                    executionId,
                    TaskExecutionStatus.COMPLETED
            );
            return null;
        });
        assertTrue(completionPublication.published().await(10, TimeUnit.SECONDS));

        KitchenTaskExecution completed = executions.findById(executionId)
                .orElseThrow();
        assertEquals(TaskExecutionStatus.COMPLETED, completed.getStatus());
        assertEquals(60L, completed.getActualDurationSeconds());
        assertTrue(completed.isHistoricalSample());
        assertNotNull(completed.getAdaptiveEstimateAppliedAt());
        assertEquals(300L, completed.getPredictedDurationSeconds());
        assertEquals(1, completed.getQuantity());

        assertEquals(
                240L,
                estimates.findByFoodItem_IdAndResource(
                        fixture.food().getId(),
                        GRILL
                ).orElseThrow().getPreparationEstimateSeconds()
        );

        KitchenScheduleSnapshotResponseDTO snapshot =
                completionPublication.schedules().stream()
                        .findFirst()
                        .orElseThrow();
        assertNotNull(snapshot);
        KitchenResourceScheduleResponseDTO grill = snapshot.getResources().stream()
                .filter(resource -> resource.getResource() == GRILL)
                .findFirst()
                .orElseThrow();
        assertEquals(4L, grill.getWorkloadMinutes());
        assertEquals(4, grill.getTotalDurationMinutes());
        KitchenDispatchTaskResponseDTO remainingTask = grill.getDispatchQueue()
                .stream()
                .filter(task -> secondItemId.equals(task.getOrderItemId()))
                .findFirst()
                .orElseThrow();
        assertEquals(4, remainingTask.getDurationMinutes());
        assertTrue(grill.getDispatchQueue().stream()
                .noneMatch(task -> executionId.equals(task.getExecution() == null
                        ? null : task.getExecution().id())));
        assertNull(remainingTask.getExecution());

        assertFalse(grill.getTimeline().isEmpty());
        KitchenTimelineTaskResponseDTO timelineTask = grill.getTimeline().stream()
                .filter(task -> secondItemId.equals(task.getOrderItemId()))
                .findFirst()
                .orElseThrow();
        assertEquals(snapshot.getScheduledAt(), timelineTask.getStartTime());
        assertEquals(fixture.food().getId(), timelineTask.getFoodItemId());
        assertEquals(
                240L,
                Duration.between(
                        timelineTask.getStartTime(),
                        timelineTask.getEndTime()
                ).getSeconds()
        );
        assertEquals(
                timelineTask.getStartTime().plusSeconds(240),
                timelineTask.getEndTime()
        );
        assertEquals(timelineTask.getEndTime(), grill.getAvailableAt());
        KitchenOrderReadyTimeResponseDTO ready = snapshot.getOrderReadyTimes()
                .stream()
                .filter(value -> fixture.order().getId().equals(value.getOrderId()))
                .findFirst()
                .orElseThrow();
        assertEquals(timelineTask.getEndTime(), ready.getReadyAt());
        assertTrue(secondItemId > 0);
        assertTrue(completionPublication.queues().stream()
                .flatMap(List::stream)
                .anyMatch(order -> fixture.order().getId().equals(order.getId())
                        && timelineTask.getEndTime().equals(
                        order.getResourceAwareEstimatedReadyAt()
                )));

        reset(messagingTemplate, coordinator);
        PublicationCapture futureDispatchPublication = capturePublications();
        TaskExecutionService.DispatchResult secondDispatch = inTransaction(
                () -> taskExecution.dispatch(
                        fixture.order().getId(),
                        secondItemId,
                        null
                )
        );
        assertTrue(futureDispatchPublication.published().await(10, TimeUnit.SECONDS));
        assertTrue(secondDispatch.created());
        KitchenTaskExecution futureExecution = executions.findById(
                secondDispatch.execution().id()
        ).orElseThrow();
        assertEquals(240L, futureExecution.getPredictedDurationSeconds());
        assertEquals(fixture.food().getId(), secondDispatch.execution().foodItemId());
        assertEquals(GRILL, secondDispatch.execution().resource());
        assertEquals(300L, executions.findById(executionId).orElseThrow()
                .getPredictedDurationSeconds());
        assertTrue(futureDispatchPublication.schedules().stream()
                .flatMap(schedule -> schedule.getResources().stream())
                .flatMap(resource -> resource.getDispatchQueue().stream())
                .anyMatch(task -> secondItemId.equals(task.getOrderItemId())
                        && task.getExecution() != null
                        && secondDispatch.execution().id().equals(
                        task.getExecution().id()
                )));
    }
    @Test
    void rolledBackCompletionPreservesExecutionAndEstimate()
            throws Exception {
        Fixture fixture = fixture(1);
        Long itemId = fixture.items().get(0).getId();
        CountDownLatch initial = publicationLatch(2);
        clock.set(BASE);
        Long executionId = inTransaction(() -> taskExecution.dispatch(
                fixture.order().getId(), itemId, null
        ).execution().id());

        assertTrue(initial.await(10, TimeUnit.SECONDS));

        reset(coordinator);

        TransactionTemplate transaction = new TransactionTemplate(transactions);
        transaction.executeWithoutResult(status -> {
            taskExecution.transition(
                    fixture.order().getId(), itemId, executionId,
                    TaskExecutionStatus.IN_PROGRESS
            );
            clock.advanceSeconds(60);
            taskExecution.transition(
                    fixture.order().getId(), itemId, executionId,
                    TaskExecutionStatus.COMPLETED
            );
            status.setRollbackOnly();
        });

        verify(coordinator, never()).requestRefresh();
        assertEquals(
                TaskExecutionStatus.DISPATCHED,
                executions.findById(executionId).orElseThrow().getStatus()
        );
        assertTrue(
                estimates.findByFoodItem_IdAndResource(
                        fixture.food().getId(),
                        GRILL
                ).isEmpty()
        );
    }

    @Test
    void completionReplayDoesNotLearnOrPublishAgain() throws Exception {
        Fixture fixture = fixture(1);
        Long itemId = fixture.items().get(0).getId();
        Long executionId = inTransaction(() -> taskExecution.dispatch(
                fixture.order().getId(), itemId, null
        ).execution().id());

        CountDownLatch firstPublication = publicationLatch(2);

        inTransaction(() -> {
            taskExecution.transition(
                    fixture.order().getId(), itemId, executionId,
                    TaskExecutionStatus.IN_PROGRESS
            );
            clock.advanceSeconds(60);
            taskExecution.transition(
                    fixture.order().getId(), itemId, executionId,
                    TaskExecutionStatus.COMPLETED
            );
            return null;
        });

        assertTrue(firstPublication.await(10, TimeUnit.SECONDS));

        reset(messagingTemplate);
        reset(coordinator);

        inTransaction(() -> {
            taskExecution.transition(
                    fixture.order().getId(), itemId, executionId,
                    TaskExecutionStatus.COMPLETED
            );
            return null;
        });

        verify(coordinator, never()).requestRefresh();
        verify(messagingTemplate, never()).convertAndSend(
                anyString(),
                org.mockito.ArgumentMatchers.<Object>any()
        );
    }

    @Test
    void learningDisabledCompletionStillPublishesRefresh() throws Exception {
        Fixture fixture = fixture(1);
        Long itemId = fixture.items().get(0).getId();
        clock.set(BASE);
        CountDownLatch initial = publicationLatch(2);
        Long executionId = inTransaction(() -> taskExecution.dispatch(
                fixture.order().getId(), itemId, null
        ).execution().id());
        assertTrue(initial.await(10, TimeUnit.SECONDS));

        reset(messagingTemplate, coordinator);
        CountDownLatch completionPublication = publicationLatch(2);
        Boolean previous = (Boolean) ReflectionTestUtils.getField(
                adaptiveEstimator,
                "adaptiveEstimationEnabled"
        );
        ReflectionTestUtils.setField(
                adaptiveEstimator,
                "adaptiveEstimationEnabled",
                false
        );

        try {
            inTransaction(() -> {
                taskExecution.transition(
                        fixture.order().getId(), itemId, executionId,
                        TaskExecutionStatus.IN_PROGRESS
                );
                clock.advanceSeconds(60);
                taskExecution.transition(
                        fixture.order().getId(), itemId, executionId,
                        TaskExecutionStatus.COMPLETED
                );
                return null;
            });

            assertTrue(completionPublication.await(10, TimeUnit.SECONDS));
            verify(coordinator, times(2)).requestRefresh();
            assertTrue(
                    estimates.findByFoodItem_IdAndResource(
                            fixture.food().getId(),
                            GRILL
                    ).isEmpty()
            );
        } finally {
            ReflectionTestUtils.setField(
                    adaptiveEstimator,
                    "adaptiveEstimationEnabled",
                    previous
            );
        }
    }

    @Test
    void concurrentCompletionsProduceConsistentFinalSchedule()
            throws Exception {
        Fixture fixture = fixture(2);
        Long firstItemId = fixture.items().get(0).getId();
        Long secondItemId = fixture.items().get(1).getId();
        clock.set(BASE);

        Long firstExecutionId = inTransaction(() -> taskExecution.dispatch(
                fixture.order().getId(), firstItemId, null
        ).execution().id());
        Long secondExecutionId = inTransaction(() -> taskExecution.dispatch(
                fixture.order().getId(), secondItemId, null
        ).execution().id());

        CountDownLatch start = new CountDownLatch(1);
        ExecutorService runner = Executors.newFixedThreadPool(2);
        try {
            Future<?> first = runner.submit(() -> {
                await(start);
                inTransaction(() -> {
                    taskExecution.transition(
                            fixture.order().getId(), firstItemId,
                            firstExecutionId,
                            TaskExecutionStatus.IN_PROGRESS
                    );
                    clock.advanceSeconds(60);
                    taskExecution.transition(
                            fixture.order().getId(), firstItemId,
                            firstExecutionId,
                            TaskExecutionStatus.COMPLETED
                    );
                    return null;
                });
            });
            Future<?> second = runner.submit(() -> {
                await(start);
                inTransaction(() -> {
                    taskExecution.transition(
                            fixture.order().getId(), secondItemId,
                            secondExecutionId,
                            TaskExecutionStatus.IN_PROGRESS
                    );
                    clock.advanceSeconds(60);
                    taskExecution.transition(
                            fixture.order().getId(), secondItemId,
                            secondExecutionId,
                            TaskExecutionStatus.COMPLETED
                    );
                    return null;
                });
            });

            start.countDown();
            first.get(20, TimeUnit.SECONDS);
            second.get(20, TimeUnit.SECONDS);
        } finally {
            start.countDown();
            runner.shutdownNow();
        }

        assertEquals(
                TaskExecutionStatus.COMPLETED,
                executions.findById(firstExecutionId).orElseThrow()
                        .getStatus()
        );
        assertEquals(
                TaskExecutionStatus.COMPLETED,
                executions.findById(secondExecutionId).orElseThrow()
                        .getStatus()
        );
        assertEquals(
                180L,
                estimates.findByFoodItem_IdAndResource(
                        fixture.food().getId(),
                        GRILL
                ).orElseThrow().getPreparationEstimateSeconds()
        );
    }

    @Test
    void successiveCompletedObservationsUpdateEstimateAndNextDispatch()
            throws Exception {
        Fixture fixture = fixture(4);
        clock.set(BASE);

        CompletedObservation executionA = completeObservation(
                fixture, fixture.items().get(0).getId(), 60L
        );
        assertObservation(fixture, executionA, 300L, 60L, 240L);

        CompletedObservation executionB = completeObservation(
                fixture, fixture.items().get(1).getId(), 120L
        );
        assertObservation(fixture, executionB, 240L, 120L, 210L);

        CompletedObservation executionC = completeObservation(
                fixture, fixture.items().get(2).getId(), 250L
        );
        assertObservation(fixture, executionC, 210L, 250L, 220L);

        TaskExecutionService.DispatchResult executionDDispatch = inTransaction(
                () -> taskExecution.dispatch(
                        fixture.order().getId(),
                        fixture.items().get(3).getId(),
                        null
                )
        );
        Long executionDId = executionDDispatch.execution().id();
        KitchenTaskExecution executionD = executions.findById(executionDId)
                .orElseThrow();
        assertEquals(220L, executionD.getPredictedDurationSeconds());
        assertEquals(fixture.food().getId(), executionDDispatch.execution().foodItemId());
        assertEquals(GRILL, executionDDispatch.execution().resource());
        Long executionAId = executionA.id();
        LocalDateTime appliedAt = executions.findById(executionAId)
                .orElseThrow().getAdaptiveEstimateAppliedAt();
        inTransaction(() -> {
            taskExecution.transition(
                    fixture.order().getId(),
                    fixture.items().get(0).getId(),
                    executionAId,
                    TaskExecutionStatus.COMPLETED
            );
            return null;
        });
        KitchenTaskExecution replayed = executions.findById(executionAId)
                .orElseThrow();
        assertEquals(300L, replayed.getPredictedDurationSeconds());
        assertEquals(60L, replayed.getActualDurationSeconds());
        assertEquals(appliedAt, replayed.getAdaptiveEstimateAppliedAt());
        assertEquals(
                220L,
                estimates.findByFoodItem_IdAndResource(
                        fixture.food().getId(),
                        GRILL
                ).orElseThrow().getPreparationEstimateSeconds()
        );
    }
    @Test
    void orderAndExecutionEventsUseTheSameCoordinator() {
        Fixture fixture = fixture(1);
        reset(coordinator);

        orderWebSocketListener.handleOrderStatusUpdatedAfterCommit(
                new OrderStatusUpdatedEvent(
                        org.mockito.Mockito.mock(OrderResponseDTO.class)
                )
        );
        orderWebSocketListener.handleKitchenTaskExecutionChangedAfterCommit(
                new KitchenTaskExecutionChangedEvent(
                        fixture.order().getId(),
                        fixture.items().get(0).getId(),
                        1L,
                        1L,
                        TaskExecutionStatus.DISPATCHED
                )
        );

        verify(coordinator, org.mockito.Mockito.times(2))
                .requestRefresh();
    }

    @Test
    void repeatableReadSchedulingRunsAgainstPostgresIsolation() {
        AtomicInteger workloadCalls = new AtomicInteger();
        doAnswer(invocation -> {
            assertEquals(
                    "repeatable read",
                    jdbc.queryForObject(
                            "show transaction_isolation",
                            String.class
                    )
            );
            workloadCalls.incrementAndGet();
            return invocation.callRealMethod();
        }).when(workload).calculateWorkload(any());

        orderService.getKitchenScheduleSnapshot();
        assertEquals(1, workloadCalls.get());
    }

    @Test
    void automaticOrderExitAbandonmentDoesNotPublishItemEvents()
            throws Exception {
        Fixture fixture = fixture(1);
        Long itemId = fixture.items().get(0).getId();
        CountDownLatch initial = publicationLatch(2);
        inTransaction(() -> taskExecution.dispatch(
                fixture.order().getId(), itemId, null
        ));

        assertTrue(initial.await(10, TimeUnit.SECONDS));

        reset(messagingTemplate);
        reset(coordinator);

        inTransaction(() -> {
            taskExecution.abandonOnPreparationExit(
                    fixture.order(),
                    OrderStatus.CANCELLED
            );
            return null;
        });

        verify(coordinator, never()).requestRefresh();
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class ClockConfiguration {
        @Bean
        MutableClock phase13Clock() {
            return new MutableClock(BASE);
        }

        @Bean
        @Primary
        TaskExecutionService deterministicTaskExecutionService(
                OrderRepository orders,
                KitchenTaskExecutionRepository executions,
                KitchenTaskDecompositionServiceImpl decomposition,
                AdaptivePreparationTimeEstimatorService estimator,
                org.springframework.context.ApplicationEventPublisher publisher,
                MutableClock clock
        ) {
            TaskExecutionService service = new TaskExecutionService(
                    orders,
                    executions,
                    decomposition,
                    estimator,
                    true,
                    clock,
                    publisher
            );

            ReflectionTestUtils.setField(
                    service,
                    "adaptiveSchedulingEnabled",
                    true
            );

            return service;
        }
    }

    private CompletedObservation completeObservation(
            Fixture fixture,
            Long itemId,
            long actualDurationSeconds
    ) {
        TaskExecutionService.DispatchResult dispatch = inTransaction(
                () -> taskExecution.dispatch(
                        fixture.order().getId(),
                        itemId,
                        null
                )
        );
        Long executionId = dispatch.execution().id();
        long predictedDurationSeconds = dispatch.execution()
                .predictedDurationSeconds();
        inTransaction(() -> {
            taskExecution.transition(
                    fixture.order().getId(),
                    itemId,
                    executionId,
                    TaskExecutionStatus.IN_PROGRESS
            );
            return null;
        });
        clock.advanceSeconds(actualDurationSeconds);
        inTransaction(() -> {
            taskExecution.transition(
                    fixture.order().getId(),
                    itemId,
                    executionId,
                    TaskExecutionStatus.COMPLETED
            );
            return null;
        });
        return new CompletedObservation(
                executionId,
                predictedDurationSeconds,
                actualDurationSeconds,
                estimates.findByFoodItem_IdAndResource(
                        fixture.food().getId(),
                        GRILL
                ).orElseThrow().getPreparationEstimateSeconds()
        );
    }

    private void assertObservation(
            Fixture fixture,
            CompletedObservation observation,
            long predictedDurationSeconds,
            long actualDurationSeconds,
            long learnedEstimateSeconds
    ) {
        KitchenTaskExecution execution = executions.findById(observation.id())
                .orElseThrow();
        assertEquals(predictedDurationSeconds, observation.predicted());
        assertEquals(actualDurationSeconds, observation.actual());
        assertEquals(predictedDurationSeconds,
                execution.getPredictedDurationSeconds());
        assertEquals(actualDurationSeconds,
                execution.getActualDurationSeconds());
        assertEquals(TaskExecutionStatus.COMPLETED, execution.getStatus());
        assertTrue(execution.isHistoricalSample());
        assertNotNull(execution.getAdaptiveEstimateAppliedAt());
        assertEquals(
                fixture.food().getId(),
                jdbc.queryForObject(
                        "select food_item_id from kitchen_task_executions where id = ?",
                        Long.class,
                        observation.id()
                )
        );
        assertEquals(
                "GRILL",
                jdbc.queryForObject(
                        "select resource from kitchen_task_executions where id = ?",
                        String.class,
                        observation.id()
                )
        );
        assertEquals(learnedEstimateSeconds, observation.learnedEstimate());
    }

    private PublicationCapture capturePublications() {
        CountDownLatch published = new CountDownLatch(2);
        ConcurrentLinkedQueue<KitchenScheduleSnapshotResponseDTO> schedules =
                new ConcurrentLinkedQueue<>();
        ConcurrentLinkedQueue<List<OrderResponseDTO>> queues =
                new ConcurrentLinkedQueue<>();
        doAnswer(invocation -> {
            String destination = invocation.getArgument(0);
            Object payload = invocation.getArgument(1);
            if (KitchenSchedulePublicationCoordinator.KITCHEN_SCHEDULE_TOPIC
                    .equals(destination)) {
                schedules.add((KitchenScheduleSnapshotResponseDTO) payload);
            } else if (KitchenSchedulePublicationCoordinator.KITCHEN_ORDERS_TOPIC
                    .equals(destination)) {
                @SuppressWarnings("unchecked")
                List<OrderResponseDTO> queue = (List<OrderResponseDTO>) payload;
                queues.add(queue);
            }
            published.countDown();
            return null;
        }).when(messagingTemplate).convertAndSend(
                anyString(),
                org.mockito.ArgumentMatchers.<Object>any()
        );
        return new PublicationCapture(published, schedules, queues);
    }
    private CountDownLatch publicationLatch(int count) {
        CountDownLatch latch = new CountDownLatch(count);
        doAnswer(invocation -> {
            latch.countDown();
            return null;
        }).when(messagingTemplate).convertAndSend(
                anyString(),
                org.mockito.ArgumentMatchers.<Object>any()
        );
        return latch;
    }

    private <T> T inTransaction(java.util.function.Supplier<T> action) {
        TransactionTemplate transaction = new TransactionTemplate(transactions);
        return transaction.execute(status -> action.get());
    }

    private Fixture fixture(int itemCount) {
        User user = users.saveAndFlush(
                User.builder()
                        .email("phase13c-" + System.nanoTime()
                                + "@example.test")
                        .name("Phase 13C")
                        .role(Role.USER)
                        .active(true)
                        .build()
        );

        FoodItem food = new FoodItem();
        food.setName("Phase 13C item");
        food.setCategory(FoodCategory.MAIN);
        food.setPrice(BigDecimal.ONE);
        food.setItemType(ItemType.COOKED);
        food.setRequiredResource(GRILL);
        food.setPrepTimeMinutes(5);
        food = foods.saveAndFlush(food);

        Order order = new Order();
        order.setUser(user);
        order.setStatus(OrderStatus.PREPARING);
        order.setOrderType(OrderType.PREPARED);
        order.setFulfillmentType(FulfillmentType.DINE_IN);
        order.setTotalAmount(BigDecimal.ONE);
        order.setPaymentMethod(PaymentMethod.CASH);
        order.setPaymentStatus(PaymentStatus.SUCCESS);
        order.setHasCookedItems(true);
        order.setHasReadyMadeItems(false);
        order.setTotalPrepTime(5);

        List<OrderItem> items = new java.util.ArrayList<>();
        for (int index = 0; index < itemCount; index++) {
            OrderItem item = new OrderItem();
            item.setOrder(order);
            item.setFoodItem(food);
            item.setQuantity(1);
            items.add(item);
        }
        order.setOrderItems(items);

        order = orders.saveAndFlush(order);
        return new Fixture(
                order,
                order.getOrderItems(),
                food
        );
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Transaction coordination timed out");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        }
    }

    private record CompletedObservation(
            Long id,
            long predicted,
            long actual,
            long learnedEstimate
    ) {
    }

    private record PublicationCapture(
            CountDownLatch published,
            ConcurrentLinkedQueue<KitchenScheduleSnapshotResponseDTO> schedules,
            ConcurrentLinkedQueue<List<OrderResponseDTO>> queues
    ) {
    }
    private record Fixture(
            Order order,
            List<OrderItem> items,
            FoodItem food
    ) {
    }

    static final class MutableClock extends Clock {
        private Instant current;

        MutableClock(Instant current) {
            this.current = current;
        }

        void set(Instant instant) {
            current = instant;
        }

        void advanceSeconds(long seconds) {
            current = current.plusSeconds(seconds);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }
    }
}