package com.smartcanteen.backend.repository;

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
import com.smartcanteen.backend.security.QrSecurityUtil;
import com.smartcanteen.backend.service.CanteenService;
import com.smartcanteen.backend.service.CartService;
import com.smartcanteen.backend.service.PriorityService;
import com.smartcanteen.backend.service.RoutingService;
import com.smartcanteen.backend.service.impl.OrderServiceImpl;
import com.smartcanteen.backend.service.scheduling.ResourceAwareSchedulingService;
import com.smartcanteen.backend.service.scheduling.ResourceBottleneckService;
import com.smartcanteen.backend.service.scheduling.ResourceTimelineSchedulingService;
import com.smartcanteen.backend.service.scheduling.ResourceWorkloadService;
import com.smartcanteen.backend.service.scheduling.TaskExecutionService;
import com.smartcanteen.backend.service.scheduling.AdaptivePreparationTimeEstimatorService;
import com.smartcanteen.backend.service.scheduling.PreparationTimeEstimateService;
import com.smartcanteen.backend.service.scheduling.impl.KitchenTaskDecompositionServiceImpl;
import com.smartcanteen.backend.service.scheduling.impl.ResourceAwareSchedulingServiceImpl;
import com.smartcanteen.backend.service.scheduling.impl.ResourceBottleneckServiceImpl;
import com.smartcanteen.backend.service.scheduling.impl.ResourceTimelineSchedulingServiceImpl;
import com.smartcanteen.backend.service.scheduling.impl.ResourceWorkloadServiceImpl;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static com.smartcanteen.backend.entity.KitchenResourceType.GRILL;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@DataJpaTest(properties = {
        "kitchen.task-execution.enabled=true",
        "kitchen.task-execution.adaptive-estimation.enabled=true",
        "kitchen.task-execution.adaptive-scheduling.enabled=true",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver",
        "spring.datasource.url=jdbc:tc:postgresql:16-alpine:///phase13b",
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
        KitchenTaskDecompositionServiceImpl.class,
        ResourceAwareSchedulingServiceImpl.class,
        ResourceBottleneckServiceImpl.class,
        ResourceTimelineSchedulingServiceImpl.class,
        ResourceWorkloadServiceImpl.class,
        PreparationTimeEstimateService.class,
        AdaptivePreparationTimeEstimatorService.class,
        TaskExecutionService.class
})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class Phase13BExecutionAwareSchedulingPersistenceTest {

    private static final LocalDateTime BASE =
            LocalDateTime.of(2026, 1, 1, 8, 0);

    @Autowired
    private UserRepository users;

    @Autowired
    private FoodItemRepository foods;

    @Autowired
    private OrderRepository orders;

    @Autowired
    private KitchenTaskExecutionRepository executions;

    @Autowired
    private OrderServiceImpl orderService;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private PlatformTransactionManager transactions;

    @MockBean
    private CanteenService canteenService;

    @MockBean
    private QrSecurityUtil qrSecurityUtil;

    @MockBean
    private CartService cartService;

    @MockBean
    private RoutingService routingService;

    @MockBean
    private PriorityService priorityService;

    @MockBean
    private ResourceWorkloadService workload;

    @MockBean
    private ResourceBottleneckService bottleneck;

    @MockBean
    private ResourceAwareSchedulingService resourceAware;

    @MockBean
    private ResourceTimelineSchedulingService resourceTimeline;

    @Autowired
    private TaskExecutionService taskExecution;

    @Test
    void latestGenerationQueryReturnsOnlyNewestExecution() {
        Fixture fixture = fixture();

        executions.saveAndFlush(new KitchenTaskExecution(
                fixture.item(), GRILL, 1L, 300L, BASE
        ));
        executions.saveAndFlush(new KitchenTaskExecution(
                fixture.item(), GRILL, 2L, 420L, BASE.plusMinutes(1)
        ));

        List<KitchenTaskExecution> result =
                executions.findLatestForItems(List.of(
                        fixture.item().getId(),
                        fixture.item().getId()
                ));

        assertEquals(1, result.size());
        assertEquals(2L, result.get(0).getScheduleGeneration());
        assertEquals(420L, result.get(0).getPredictedDurationSeconds());
        assertEquals(
                fixture.order().getId(),
                result.get(0).getOrderItem().getOrder().getId()
        );
        assertEquals(
                2L,
                executions.findByOrderItem_Order_IdAndStatusIn(
                        fixture.order().getId(),
                        List.of(TaskExecutionStatus.DISPATCHED)
                ).size()
        );
    }

    @Test
    void batchQueryIsolatedAcrossOrdersAndStrictSubsets() {
        Fixture first = fixture();
        Fixture second = fixture();

        executions.saveAndFlush(new KitchenTaskExecution(
                first.item(), GRILL, 1L, 300L, BASE
        ));
        executions.saveAndFlush(new KitchenTaskExecution(
                second.item(), GRILL, 1L, 600L, BASE
        ));

        List<KitchenTaskExecution> subset =
                executions.findLatestForItems(
                        List.of(first.item().getId())
                );

        assertEquals(1, subset.size());
        assertEquals(
                first.item().getId(),
                subset.get(0).getOrderItem().getId()
        );

        Map<Long, Long> predictions = executions.findLatestForItems(
                        List.of(
                                first.item().getId(),
                                second.item().getId()
                        )
                )
                .stream()
                .collect(java.util.stream.Collectors.toMap(
                        execution -> execution.getOrderItem().getId(),
                        KitchenTaskExecution::getPredictedDurationSeconds
                ));

        assertEquals(300L, predictions.get(first.item().getId()));
        assertEquals(600L, predictions.get(second.item().getId()));
    }

    @Test
    void publicSchedulingInvocationRunsAtRepeatableRead() {
        AtomicReference<String> isolation = new AtomicReference<>();

        when(workload.calculateWorkload(any()))
                .thenAnswer(invocation -> {
                    isolation.set(
                            jdbc.queryForObject(
                                    "show transaction_isolation",
                                    String.class
                            )
                    );
                    return Map.of();
                });

        when(bottleneck.detectBottleneck(any()))
                .thenReturn(Optional.empty());

        when(resourceAware.buildDispatchSnapshot(
                any(),
                any(),
                any()
        )).thenReturn(new com.smartcanteen.backend.dto.scheduling
                .ResourceScheduleSnapshot(Map.of(), null, 0));

        when(resourceTimeline.buildTimeline(any(), any()))
                .thenAnswer(invocation ->
                        new com.smartcanteen.backend.dto.scheduling
                                .ResourceTimelineSnapshot(
                                Map.of(),
                                Map.of(),
                                null,
                                invocation.getArgument(1)
                        ));

        orderService.getKitchenScheduleSnapshot();

        assertNotNull(isolation.get());
        assertEquals("repeatable read", isolation.get());
    }

    @Test
    void repeatableReadSnapshotDoesNotMixCompletionState() throws Exception {
        Fixture fixture = fixture();
        KitchenTaskExecution execution = executions.saveAndFlush(
                new KitchenTaskExecution(
                        fixture.item(),
                        GRILL,
                        1L,
                        300L,
                        BASE
                )
        );

        CountDownLatch snapshotEstablished = new CountDownLatch(1);
        CountDownLatch writerCommitted = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);

        try {
            Future<List<com.smartcanteen.backend.entity.TaskExecutionStatus>>
                    reader = executor.submit(() -> {
                TransactionTemplate template =
                        new TransactionTemplate(transactions);
                template.setIsolationLevel(
                        TransactionDefinition.ISOLATION_REPEATABLE_READ
                );

                return template.execute(status -> {
                    List<KitchenTaskExecution> first =
                            executions.findLatestForItems(
                                    List.of(fixture.item().getId())
                            );
                    snapshotEstablished.countDown();
                    await(writerCommitted);
                    List<KitchenTaskExecution> second =
                            executions.findLatestForItems(
                                    List.of(fixture.item().getId())
                            );
                    return List.of(
                            first.get(0).getStatus(),
                            second.get(0).getStatus()
                    );
                });
            });

            assertTrue(snapshotEstablished.await(10, TimeUnit.SECONDS));

            TransactionTemplate writer =
                    new TransactionTemplate(transactions);
            writer.executeWithoutResult(status -> {
                taskExecution.transition(
                        fixture.order().getId(),
                        fixture.item().getId(),
                        execution.getId(),
                        com.smartcanteen.backend.entity.TaskExecutionStatus.IN_PROGRESS
                );
                taskExecution.transition(
                        fixture.order().getId(),
                        fixture.item().getId(),
                        execution.getId(),
                        com.smartcanteen.backend.entity.TaskExecutionStatus.COMPLETED
                );
            });
            writerCommitted.countDown();

            assertEquals(
                    List.of(
                            com.smartcanteen.backend.entity.TaskExecutionStatus.DISPATCHED,
                            com.smartcanteen.backend.entity.TaskExecutionStatus.DISPATCHED
                    ),
                    reader.get(10, TimeUnit.SECONDS)
            );

            assertEquals(
                    com.smartcanteen.backend.entity.TaskExecutionStatus.COMPLETED,
                    executions.findById(execution.getId())
                            .orElseThrow()
                            .getStatus()
            );
        } finally {
            writerCommitted.countDown();
            executor.shutdownNow();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Transaction coordination timed out");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Transaction coordination interrupted", exception);
        }
    }

    private Fixture fixture() {
        User user = users.saveAndFlush(
                User.builder()
                        .email("phase13b-" + System.nanoTime()
                                + "@example.test")
                        .name("Phase 13B")
                        .role(Role.USER)
                        .active(true)
                        .build()
        );

        FoodItem food = new FoodItem();
        food.setName("Phase 13B item");
        food.setCategory(FoodCategory.MAIN);
        food.setPrice(BigDecimal.ONE);
        food.setItemType(ItemType.COOKED);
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

        OrderItem item = new OrderItem();
        item.setOrder(order);
        item.setFoodItem(food);
        item.setQuantity(1);
        order.setOrderItems(List.of(item));

        order = orders.saveAndFlush(order);
        return new Fixture(order, order.getOrderItems().get(0));
    }

    private record Fixture(Order order, OrderItem item) {
    }
}
