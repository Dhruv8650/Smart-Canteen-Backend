package com.smartcanteen.backend.repository;

import com.smartcanteen.backend.entity.*;
import com.smartcanteen.backend.security.QrSecurityUtil;
import com.smartcanteen.backend.service.CanteenService;
import com.smartcanteen.backend.service.CartService;
import com.smartcanteen.backend.service.PriorityService;
import com.smartcanteen.backend.service.RoutingService;
import com.smartcanteen.backend.service.impl.OrderServiceImpl;
import com.smartcanteen.backend.service.scheduling.*;
import com.smartcanteen.backend.service.scheduling.impl.KitchenTaskDecompositionServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static com.smartcanteen.backend.entity.KitchenResourceType.GRILL;
import static com.smartcanteen.backend.entity.TaskExecutionStatus.*;
import static org.junit.jupiter.api.Assertions.*;

@DataJpaTest(properties = {
        "kitchen.task-execution.enabled=true",
        "kitchen.task-execution.adaptive-estimation.enabled=true",
        "kitchen.task-execution.adaptive-estimation.learning-rate=0.25",
        "kitchen.task-execution.adaptive-estimation.max-error-seconds=300",
        "kitchen.task-execution.adaptive-estimation.min-estimate-seconds=1",
        "kitchen.task-execution.adaptive-estimation.max-estimate-seconds=7200",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver",
        "spring.datasource.url=jdbc:tc:postgresql:16-alpine:///adaptive_estimation",
        "spring.datasource.username=test",
        "spring.datasource.password=test",
        "spring.jpa.hibernate.ddl-auto=update",
        "spring.jpa.properties.hibernate.jdbc.time_zone=UTC",
        "spring.jpa.show-sql=false",
        "spring.sql.init.mode=never"
})
@AutoConfigureTestDatabase(
        replace = AutoConfigureTestDatabase.Replace.NONE
)
@Import({
        TaskExecutionService.class,
        KitchenTaskDecompositionServiceImpl.class,
        OrderServiceImpl.class,
        AdaptivePreparationTimeEstimatorService.class,
        PreparationTimeEstimateService.class
})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class AdaptivePreparationTimeEstimatorPersistenceTest {

    private static final Instant BASE =
            Instant.parse("2026-01-01T08:00:00Z");

    @Autowired
    private OrderRepository orders;

    @Autowired
    private UserRepository users;

    @Autowired
    private FoodItemRepository foods;

    @Autowired
    private KitchenTaskExecutionRepository executions;

    @Autowired
    private FoodItemResourceEstimateRepository estimates;

    @Autowired
    private TaskExecutionService service;

    @Autowired
    private OrderServiceImpl orderService;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private PlatformTransactionManager transactions;

    private MutableClock clock;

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
    private ResourceWorkloadService resourceWorkloadService;

    @MockBean
    private ResourceBottleneckService resourceBottleneckService;

    @MockBean
    private ResourceAwareSchedulingService resourceAwareSchedulingService;

    @MockBean
    private ResourceTimelineSchedulingService resourceTimelineSchedulingService;

    @BeforeEach
    void setUp() {

        clock = new MutableClock(BASE);

        ReflectionTestUtils.setField(service, "clock", clock);
    }

    @AfterEach
    void clearSecurityContext() {

        SecurityContextHolder.clearContext();
    }

    @Test
    void genuineCompletionAppliesLearningExactlyOnce() {

        Fixture fixture = fixture(FulfillmentType.DINE_IN);

        long id = start(fixture);

        complete(fixture, id, 60);

        KitchenTaskExecution execution =
                executions.findById(id).orElseThrow();

        assertEquals(COMPLETED, execution.getStatus());

        assertEquals(300L, execution.getPredictedDurationSeconds());

        assertEquals(
                60L,
                execution.getActualDurationSeconds().longValue()
        );

        assertNotNull(execution.getAdaptiveEstimateAppliedAt());

        FoodItemResourceEstimate estimate =
                estimates.findByFoodItem_IdAndResource(
                        fixture.foodId(),
                        GRILL
                ).orElseThrow();

        assertEquals(240L, estimate.getPreparationEstimateSeconds());

        assertEquals(1L, estimateCount(fixture.foodId(), GRILL));
    }

    @Test
    void repeatedCompletionPreservesHistoricalValuesAndMarker() {

        Fixture fixture = fixture(FulfillmentType.DINE_IN);

        long id = start(fixture);

        complete(fixture, id, 60);

        KitchenTaskExecution before =
                executions.findById(id).orElseThrow();

        LocalDateTime marker =
                before.getAdaptiveEstimateAppliedAt();

        long predicted =
                before.getPredictedDurationSeconds();

        Long actual =
                before.getActualDurationSeconds();

        clock.set(BASE.plusSeconds(200));

        service.transition(
                fixture.orderId(),
                fixture.itemId(),
                id,
                COMPLETED
        );

        KitchenTaskExecution after =
                executions.findById(id).orElseThrow();

        assertEquals(predicted, after.getPredictedDurationSeconds());

        assertEquals(actual, after.getActualDurationSeconds());

        assertEquals(marker, after.getAdaptiveEstimateAppliedAt());

        assertEquals(before.getCompletedAt(), after.getCompletedAt());

        assertEquals(240L, estimateSeconds(fixture.foodId()));

        assertEquals(1L, estimateCount(fixture.foodId(), GRILL));
    }

    @Test
    void concurrentFirstEstimateCreationAcrossOrdersIsSerialized()
            throws Exception {

        FoodItem food = food();

        Fixture first = fixture(food, FulfillmentType.DINE_IN);

        Fixture second = fixture(food, FulfillmentType.DINE_IN);

        long firstId = start(first);

        long secondId = start(second);

        clock.set(BASE.plusSeconds(70));

        List<Boolean> results = race(
                () -> completeSuccessfully(first, firstId),
                () -> completeSuccessfully(second, secondId)
        );

        assertTrue(results.get(0));
        assertTrue(results.get(1));

        assertEquals(1L, estimateCount(food.getId(), GRILL));

        assertEquals(180L, estimateSeconds(food.getId()));

        assertEquals(1L, estimateCount(food.getId(), GRILL));

        assertNotNull(
                executions.findById(firstId)
                        .orElseThrow()
                        .getAdaptiveEstimateAppliedAt()
        );

        assertNotNull(
                executions.findById(secondId)
                        .orElseThrow()
                        .getAdaptiveEstimateAppliedAt()
        );
    }

    @Test
    void concurrentUpdatesDoNotLoseObservations() throws Exception {

        FoodItem food = food();

        Fixture first = fixture(food, FulfillmentType.DINE_IN);

        Fixture second = fixture(food, FulfillmentType.DINE_IN);

        estimates.saveAndFlush(
                new FoodItemResourceEstimate(
                        food,
                        GRILL,
                        300,
                        LocalDateTime.of(2026, 1, 1, 7, 0)
                )
        );

        long firstId = start(first);

        long secondId = start(second);

        clock.set(BASE.plusSeconds(370));

        List<Boolean> results = race(
                () -> completeSuccessfully(first, firstId),
                () -> completeSuccessfully(second, secondId)
        );

        assertTrue(results.get(0));
        assertTrue(results.get(1));

        assertEquals(330L, estimateSeconds(food.getId()));

        assertEquals(1L, estimateCount(food.getId(), GRILL));

        assertNotNull(
                executions.findById(firstId)
                        .orElseThrow()
                        .getAdaptiveEstimateAppliedAt()
        );

        assertNotNull(
                executions.findById(secondId)
                        .orElseThrow()
                        .getAdaptiveEstimateAppliedAt()
        );
    }

    @Test
    void concurrentDuplicateCompletionLearnsOnlyOnce()
            throws Exception {

        Fixture fixture = fixture(FulfillmentType.DINE_IN);

        long id = start(fixture);

        clock.set(BASE.plusSeconds(70));

        List<Boolean> results = race(
                () -> completeSuccessfully(fixture, id),
                () -> completeSuccessfully(fixture, id)
        );

        assertTrue(results.get(0));
        assertTrue(results.get(1));

        KitchenTaskExecution execution =
                executions.findById(id).orElseThrow();

        assertEquals(COMPLETED, execution.getStatus());

        assertNotNull(execution.getAdaptiveEstimateAppliedAt());

        assertEquals(240L, estimateSeconds(fixture.foodId()));

        assertEquals(1L, estimateCount(fixture.foodId(), GRILL));
    }

    @Test
    void rollbackRestoresCompletionEstimateAndMarker() {

        Fixture fixture = fixture(FulfillmentType.DINE_IN);

        long id = start(fixture);

        clock.set(BASE.plusSeconds(70));

        new TransactionTemplate(transactions)
                .executeWithoutResult(status -> {

                    service.transition(
                            fixture.orderId(),
                            fixture.itemId(),
                            id,
                            COMPLETED
                    );

                    executions.flush();

                    KitchenTaskExecution completed =
                            executions.findById(id).orElseThrow();

                    assertEquals(COMPLETED, completed.getStatus());

                    assertNotNull(
                            completed.getAdaptiveEstimateAppliedAt()
                    );

                    assertEquals(
                            240L,
                            estimateSeconds(fixture.foodId())
                    );

                    status.setRollbackOnly();
                });

        KitchenTaskExecution execution =
                executions.findById(id).orElseThrow();

        assertEquals(IN_PROGRESS, execution.getStatus());

        assertNull(execution.getCompletedAt());

        assertNull(execution.getActualDurationSeconds());

        assertNull(execution.getAdaptiveEstimateAppliedAt());

        assertEquals(0L, estimateCount(fixture.foodId(), GRILL));
    }

    @Test
    void rollbackRestoresExistingEstimateAndCompletion() {

        Fixture fixture = fixture(FulfillmentType.DINE_IN);

        estimates.saveAndFlush(
                new FoodItemResourceEstimate(
                        foods.findById(fixture.foodId()).orElseThrow(),
                        GRILL,
                        300,
                        LocalDateTime.of(2026, 1, 1, 7, 0)
                )
        );

        long id = start(fixture);

        clock.set(BASE.plusSeconds(70));

        new TransactionTemplate(transactions)
                .executeWithoutResult(status -> {

                    service.transition(
                            fixture.orderId(),
                            fixture.itemId(),
                            id,
                            COMPLETED
                    );

                    executions.flush();

                    KitchenTaskExecution completed =
                            executions.findById(id).orElseThrow();

                    assertEquals(COMPLETED, completed.getStatus());

                    assertNotNull(
                            completed.getAdaptiveEstimateAppliedAt()
                    );

                    assertEquals(
                            240L,
                            estimateSeconds(fixture.foodId())
                    );

                    status.setRollbackOnly();
                });

        KitchenTaskExecution execution =
                executions.findById(id).orElseThrow();

        assertEquals(IN_PROGRESS, execution.getStatus());

        assertNull(execution.getCompletedAt());

        assertNull(execution.getActualDurationSeconds());

        assertNull(execution.getAdaptiveEstimateAppliedAt());

        assertEquals(
                300L,
                estimates.findByFoodItem_IdAndResource(
                        fixture.foodId(),
                        GRILL
                ).orElseThrow().getPreparationEstimateSeconds()
        );
    }

    @Test
    void legacyCompletedExecutionReplayDoesNotApplyLearning() {

        Fixture fixture = fixture(FulfillmentType.DINE_IN);

        Long executionId = new TransactionTemplate(transactions)
                .execute(status -> {

                    KitchenTaskExecution execution =
                            new KitchenTaskExecution(
                                    orderItem(fixture),
                                    GRILL,
                                    1,
                                    300,
                                    LocalDateTime.ofInstant(
                                            BASE,
                                            ZoneOffset.UTC
                                    )
                            );

                    execution.start(
                            LocalDateTime.ofInstant(
                                    BASE.plusSeconds(10),
                                    ZoneOffset.UTC
                            )
                    );

                    execution.complete(
                            LocalDateTime.ofInstant(
                                    BASE.plusSeconds(70),
                                    ZoneOffset.UTC
                            )
                    );

                    return executions.saveAndFlush(execution).getId();
                });

        assertNotNull(executionId);

        KitchenTaskExecution before =
                executions.findById(executionId).orElseThrow();

        assertTrue(before.isHistoricalSample());

        assertNull(before.getAdaptiveEstimateAppliedAt());

        clock.set(BASE.plusSeconds(200));

        service.transition(
                fixture.orderId(),
                fixture.itemId(),
                executionId,
                COMPLETED
        );

        KitchenTaskExecution persisted =
                executions.findById(executionId).orElseThrow();

        assertEquals(COMPLETED, persisted.getStatus());

        assertNull(persisted.getAdaptiveEstimateAppliedAt());

        assertEquals(
                before.getPredictedDurationSeconds(),
                persisted.getPredictedDurationSeconds()
        );

        assertEquals(
                before.getActualDurationSeconds(),
                persisted.getActualDurationSeconds()
        );

        assertEquals(
                before.getCompletedAt(),
                persisted.getCompletedAt()
        );

        assertEquals(0L, estimateCount(fixture.foodId(), GRILL));
    }

    @ParameterizedTest
    @EnumSource(
            value = OrderStatus.class,
            names = {
                    "CANCELLED",
                    "PACKING",
                    "READY"
            }
    )
    void completionSerializesWithCancellationPackingAndReady(
            OrderStatus exit
    ) throws Exception {

        FulfillmentType fulfillment =
                exit == OrderStatus.PACKING
                        ? FulfillmentType.TAKEAWAY
                        : FulfillmentType.DINE_IN;

        Fixture fixture = fixture(fulfillment);

        long id = start(fixture);

        clock.set(BASE.plusSeconds(70));

        List<Boolean> results = race(
                () -> succeedsOrConflicts(
                        () -> service.transition(
                                fixture.orderId(),
                                fixture.itemId(),
                                id,
                                COMPLETED
                        )
                ),
                () -> {
                    exitOrder(fixture, exit);
                    return true;
                }
        );

        assertTrue(results.get(1));

        assertEquals(
                exit,
                orders.findById(fixture.orderId())
                        .orElseThrow()
                        .getStatus()
        );

        KitchenTaskExecution execution =
                executions.findById(id).orElseThrow();

        assertEquals(
                results.get(0) ? COMPLETED : ABANDONED,
                execution.getStatus()
        );

        if (results.get(0)) {

            assertNotNull(execution.getActualDurationSeconds());

            assertNotNull(execution.getAdaptiveEstimateAppliedAt());

            assertEquals(240L, estimateSeconds(fixture.foodId()));

            assertEquals(
                    1L,
                    estimateCount(fixture.foodId(), GRILL)
            );

        } else {

            assertNull(execution.getActualDurationSeconds());

            assertNull(execution.getCompletedAt());

            assertNull(execution.getAdaptiveEstimateAppliedAt());

            assertEquals(
                    0L,
                    estimateCount(fixture.foodId(), GRILL)
            );
        }
    }

    private FoodItem food() {

        FoodItem food = new FoodItem();

        food.setName("Adaptive test food");
        food.setCategory(FoodCategory.MAIN);
        food.setPrice(BigDecimal.ONE);
        food.setItemType(ItemType.COOKED);
        food.setRequiredResource(GRILL);
        food.setPrepTimeMinutes(5);

        return foods.saveAndFlush(food);
    }

    private Fixture fixture(FulfillmentType fulfillment) {

        return fixture(food(), fulfillment);
    }

    private Fixture fixture(
            FoodItem food,
            FulfillmentType fulfillment
    ) {

        User user = users.saveAndFlush(
                User.builder()
                        .email(UUID.randomUUID() + "@example.test")
                        .name("Adaptive test user")
                        .role(Role.USER)
                        .active(true)
                        .build()
        );

        Order order = new Order();

        order.setUser(user);
        order.setStatus(OrderStatus.PREPARING);
        order.setOrderType(OrderType.PREPARED);
        order.setFulfillmentType(fulfillment);
        order.setTotalAmount(BigDecimal.ONE);
        order.setPaymentMethod(PaymentMethod.CASH);
        order.setPaymentStatus(PaymentStatus.SUCCESS);
        order.setHasCookedItems(true);

        OrderItem item = new OrderItem();

        item.setOrder(order);
        item.setFoodItem(food);
        item.setQuantity(1);

        order.setOrderItems(List.of(item));

        orders.saveAndFlush(order);

        return new Fixture(
                order.getId(),
                item.getId(),
                food.getId()
        );
    }

    private long start(Fixture fixture) {

        clock.set(BASE);

        long id = service.dispatch(
                fixture.orderId(),
                fixture.itemId(),
                null
        ).execution().id();

        clock.set(BASE.plusSeconds(10));

        service.transition(
                fixture.orderId(),
                fixture.itemId(),
                id,
                IN_PROGRESS
        );

        return id;
    }

    private void complete(
            Fixture fixture,
            long id,
            long actualSeconds
    ) {

        clock.set(BASE.plusSeconds(10 + actualSeconds));

        service.transition(
                fixture.orderId(),
                fixture.itemId(),
                id,
                COMPLETED
        );
    }

    private boolean completeSuccessfully(
            Fixture fixture,
            long id
    ) {

        try {

            // The calling test fixes the clock before launching either worker.
            service.transition(
                    fixture.orderId(),
                    fixture.itemId(),
                    id,
                    COMPLETED
            );

            return true;

        } catch (ResponseStatusException ex) {

            assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());

            return false;
        }
    }

    private OrderItem orderItem(Fixture fixture) {

        return orders.findById(fixture.orderId())
                .orElseThrow()
                .getOrderItems()
                .stream()
                .filter(item -> item.getId().equals(fixture.itemId()))
                .findFirst()
                .orElseThrow();
    }

    private void exitOrder(
            Fixture fixture,
            OrderStatus exit
    ) {

        boolean cancellation =
                exit == OrderStatus.CANCELLED;

        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        "staff@example.test",
                        "unused",
                        List.of(
                                new SimpleGrantedAuthority(
                                        cancellation
                                                ? "ROLE_ADMIN"
                                                : "ROLE_KITCHEN"
                                )
                        )
                )
        );

        try {

            if (cancellation) {

                orderService.cancelOrder(fixture.orderId());

            } else {

                orderService.updateOrderStatus(
                        fixture.orderId(),
                        exit
                );
            }

        } finally {

            SecurityContextHolder.clearContext();
        }
    }

    private long estimateSeconds(long foodItemId) {

        return estimates.findByFoodItem_IdAndResource(foodItemId, GRILL)
                .orElseThrow()
                .getPreparationEstimateSeconds();
    }

    private long estimateCount(
            long foodItemId,
            KitchenResourceType resource
    ) {

        return jdbc.queryForObject(
                """
                select count(*)
                from food_item_resource_estimates
                where food_item_id = ?
                  and resource = ?
                """,
                Long.class,
                foodItemId,
                resource.name()
        );
    }

    private static boolean succeedsOrConflicts(Runnable action) {

        try {

            action.run();

            return true;

        } catch (ResponseStatusException ex) {

            assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());

            return false;
        }
    }

    private static <T> List<T> race(
            Callable<T> first,
            Callable<T> second
    ) throws Exception {

        ExecutorService workers =
                Executors.newFixedThreadPool(2);

        CyclicBarrier ready = new CyclicBarrier(2);

        try {

            Future<T> left = workers.submit(() -> {

                ready.await(10, TimeUnit.SECONDS);

                return first.call();
            });

            Future<T> right = workers.submit(() -> {

                ready.await(10, TimeUnit.SECONDS);

                return second.call();
            });

            return List.of(
                    left.get(30, TimeUnit.SECONDS),
                    right.get(30, TimeUnit.SECONDS)
            );

        } finally {

            workers.shutdownNow();
        }
    }

    private static final class MutableClock extends Clock {

        private volatile Instant current;

        private final ZoneId zone;

        private MutableClock(Instant current) {

            this(current, ZoneOffset.UTC);
        }

        private MutableClock(
                Instant current,
                ZoneId zone
        ) {

            this.current = current;
            this.zone = zone;
        }

        private void set(Instant current) {

            this.current = current;
        }

        @Override
        public ZoneId getZone() {

            return zone;
        }

        @Override
        public Clock withZone(ZoneId zone) {

            return new MutableClock(current, zone);
        }

        @Override
        public Instant instant() {

            return current;
        }
    }

    private record Fixture(
            long orderId,
            long itemId,
            long foodId
    ) {
    }
}