package com.smartcanteen.backend.repository;

import com.smartcanteen.backend.dto.response.scheduling.KitchenScheduleSnapshotResponseDTO;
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
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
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
        Long executionId = inTransaction(() -> taskExecution.dispatch(
                fixture.order().getId(),
                firstItemId,
                null
        ).execution().id());

        CountDownLatch published = publicationLatch(2);

        inTransaction(() -> {
            taskExecution.transition(
                    fixture.order().getId(),
                    firstItemId,
                    executionId,
                    TaskExecutionStatus.IN_PROGRESS
            );
            clock.advanceSeconds(60);
            taskExecution.transition(
                    fixture.order().getId(),
                    firstItemId,
                    executionId,
                    TaskExecutionStatus.COMPLETED
            );
            return null;
        });

        assertTrue(published.await(10, TimeUnit.SECONDS));

        KitchenTaskExecution completed = executions.findById(executionId)
                .orElseThrow();
        assertEquals(TaskExecutionStatus.COMPLETED, completed.getStatus());
        assertEquals(60L, completed.getActualDurationSeconds());

        assertEquals(
                240L,
                estimates.findByFoodItem_IdAndResource(
                        fixture.food().getId(),
                        GRILL
                ).orElseThrow().getPreparationEstimateSeconds()
        );

        KitchenScheduleSnapshotResponseDTO snapshot =
                orderService.getKitchenScheduleSnapshot();
        assertNotNull(snapshot);
        assertTrue(
                snapshot.getResources().stream()
                        .flatMap(resource -> resource.getDispatchQueue().stream())
                        .noneMatch(task -> executionId.equals(
                                task.getExecution() == null
                                        ? null
                                        : task.getExecution().id()
                        ))
        );
        var grill = snapshot.getResources().stream()
                .filter(resource -> resource.getResource() == GRILL)
                .findFirst()
                .orElseThrow();
        assertEquals(4L, grill.getWorkloadMinutes());
        assertEquals(4, grill.getTotalDurationMinutes());
        assertEquals(
                4,
                grill.getDispatchQueue().stream()
                        .filter(task -> secondItemId.equals(
                                task.getOrderItemId()
                        ))
                        .findFirst()
                        .orElseThrow()
                        .getDurationMinutes()
        );
        assertFalse(grill.getTimeline().isEmpty());
        assertTrue(
                snapshot.getOrderReadyTimes().stream()
                        .anyMatch(ready -> fixture.order().getId().equals(
                                ready.getOrderId()
                        ))
        );
        assertTrue(secondItemId > 0);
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
