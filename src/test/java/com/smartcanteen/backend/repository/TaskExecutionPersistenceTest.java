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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDateTime;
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

        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver",

        "spring.datasource.url=jdbc:tc:postgresql:16-alpine:///task_execution",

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
        OrderServiceImpl.class
})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class TaskExecutionPersistenceTest {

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


    @Test
    void enforcesGenerationUniquenessAcrossResourcesAndExecutionForeignKeys() {

        Fixture fixture = fixture(FulfillmentType.DINE_IN);


        var first = dispatch(
                fixture,
                null
        ).execution();


        transition(
                fixture,
                first.id(),
                ABANDONED
        );


        var second = dispatch(
                fixture,
                first.id()
        ).execution();


        // Generation uniqueness must apply across resources.

        assertThrows(
                DataIntegrityViolationException.class,

                () -> jdbc.update("""
                        update kitchen_task_executions
                        set schedule_generation = 1,
                            resource = 'FRYER'
                        where id = ?
                        """, second.id())
        );


        // Invalid order item foreign key.

        assertThrows(
                DataIntegrityViolationException.class,

                () -> jdbc.update("""
                        update kitchen_task_executions
                        set order_item_id = -1
                        where id = ?
                        """, second.id())
        );


        // Invalid food item foreign key.

        assertThrows(
                DataIntegrityViolationException.class,

                () -> jdbc.update("""
                        update kitchen_task_executions
                        set food_item_id = -1
                        where id = ?
                        """, second.id())
        );


        assertEquals(
                2L,
                counter(fixture)
        );
    }


    @Test
    void enforcesEstimateUniquenessAndForeignKey() {

        Fixture fixture =
                fixture(FulfillmentType.DINE_IN);


        FoodItem food = foods
                .findById(fixture.foodId())
                .orElseThrow();


        LocalDateTime now =
                LocalDateTime.now(ZoneOffset.UTC);


        var saved = estimates.saveAndFlush(

                new FoodItemResourceEstimate(

                        food,

                        GRILL,

                        200,

                        now
                )
        );


        // Duplicate estimate for same food item and resource.

        assertThrows(

                DataIntegrityViolationException.class,

                () -> estimates.saveAndFlush(

                        new FoodItemResourceEstimate(

                                food,

                                GRILL,

                                300,

                                now
                        )
                )
        );


        // Invalid food-item foreign key.

        assertThrows(

                DataIntegrityViolationException.class,

                () -> jdbc.update("""
                        update food_item_resource_estimates
                        set food_item_id = -1
                        where id = ?
                        """, saved.getId())
        );
    }


    @Test
    void rollsBackDispatchWithItsEnclosingTransaction() {

        Fixture fixture =
                fixture(FulfillmentType.DINE_IN);


        new TransactionTemplate(transactions)

                .executeWithoutResult(status -> {

                    assertTrue(
                            dispatch(fixture, null).created()
                    );

                    status.setRollbackOnly();
                });


        assertEquals(
                0L,
                counter(fixture)
        );


        assertEquals(

                1L,

                dispatch(fixture, null)

                        .execution()

                        .scheduleGeneration()
        );
    }


    @Test
    void concurrentInitialDispatchCreatesOneAttempt()
            throws Exception {

        Fixture fixture =
                fixture(FulfillmentType.DINE_IN);


        List<TaskExecutionService.DispatchResult> results =
                race(

                        () -> dispatch(fixture, null),

                        () -> dispatch(fixture, null)
                );


        assertEquals(

                1L,

                results.stream()

                        .filter(
                                TaskExecutionService.DispatchResult::created
                        )

                        .count()
        );


        assertEquals(

                results.get(0).execution().id(),

                results.get(1).execution().id()
        );


        assertEquals(
                1L,
                counter(fixture)
        );
    }


    @Test
    void concurrentRedispatchCreatesOneSuccessor()
            throws Exception {

        Fixture fixture =
                fixture(FulfillmentType.DINE_IN);


        long initial = dispatch(
                fixture,
                null
        ).execution().id();


        transition(
                fixture,
                initial,
                ABANDONED
        );


        List<TaskExecutionService.DispatchResult> results =
                race(

                        () -> dispatch(fixture, initial),

                        () -> dispatch(fixture, initial)
                );


        assertEquals(

                1L,

                results.stream()

                        .filter(
                                TaskExecutionService.DispatchResult::created
                        )

                        .count()
        );


        assertEquals(

                results.get(0).execution().id(),

                results.get(1).execution().id()
        );


        assertEquals(

                2L,

                results.get(0)

                        .execution()

                        .scheduleGeneration()
        );


        assertEquals(
                2L,
                counter(fixture)
        );
    }


    @Test
    void completionAndExplicitAbandonmentHaveOneWinner()
            throws Exception {

        Fixture fixture =
                fixture(FulfillmentType.DINE_IN);


        long id = start(fixture);


        List<Boolean> results = race(

                () -> succeedsOrConflicts(
                        () -> transition(
                                fixture,
                                id,
                                COMPLETED
                        )
                ),

                () -> succeedsOrConflicts(
                        () -> transition(
                                fixture,
                                id,
                                ABANDONED
                        )
                )
        );


        assertEquals(

                1L,

                results.stream()

                        .filter(Boolean::booleanValue)

                        .count()
        );


        assertFinalExecution(

                id,

                results.get(0)
                        ? COMPLETED
                        : ABANDONED
        );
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
    void completionSerializesWithOrderExit(OrderStatus exit)
            throws Exception {

        Fixture fixture = fixture(

                exit == OrderStatus.PACKING

                        ? FulfillmentType.TAKEAWAY

                        : FulfillmentType.DINE_IN
        );


        long id = start(fixture);


        List<Boolean> results = race(

                () -> succeedsOrConflicts(
                        () -> transition(
                                fixture,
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


        assertFinalExecution(

                id,

                results.get(0)
                        ? COMPLETED
                        : ABANDONED
        );
    }


    private Fixture fixture(FulfillmentType fulfillment) {

        User user = users.saveAndFlush(

                User.builder()

                        .email(
                                UUID.randomUUID()
                                        + "@example.test"
                        )

                        .name("Test customer")

                        .role(Role.USER)

                        .active(true)

                        .build()
        );


        FoodItem food = new FoodItem();

        food.setName("Cooked item");

        food.setCategory(FoodCategory.MAIN);

        food.setPrice(BigDecimal.ONE);

        food.setItemType(ItemType.COOKED);

        food.setPrepTimeMinutes(5);

        food = foods.saveAndFlush(food);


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

        long id = dispatch(

                fixture,

                null

        ).execution().id();


        transition(

                fixture,

                id,

                IN_PROGRESS
        );


        return id;
    }


    private TaskExecutionService.DispatchResult dispatch(

            Fixture fixture,

            Long previousId
    ) {

        return service.dispatch(

                fixture.orderId(),

                fixture.itemId(),

                previousId
        );
    }


    private void transition(

            Fixture fixture,

            long id,

            TaskExecutionStatus target
    ) {

        service.transition(

                fixture.orderId(),

                fixture.itemId(),

                id,

                target
        );
    }


    private void exitOrder(

            Fixture fixture,

            OrderStatus exit
    ) {

        boolean cancel =
                exit == OrderStatus.CANCELLED;


        String role = cancel

                ? "ROLE_ADMIN"

                : "ROLE_KITCHEN";


        SecurityContextHolder.getContext()

                .setAuthentication(

                        new UsernamePasswordAuthenticationToken(

                                "staff@example.test",

                                "unused",

                                List.of(
                                        new SimpleGrantedAuthority(role)
                                )
                        )
                );


        try {

            if (cancel) {

                orderService.cancelOrder(
                        fixture.orderId()
                );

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


    private long counter(Fixture fixture) {

        return jdbc.queryForObject("""
                        select count(*)
                        from kitchen_task_executions
                        where order_item_id = ?
                        """,

                Long.class,

                fixture.itemId()
        );
    }


    private void assertFinalExecution(

            long id,

            TaskExecutionStatus expected
    ) {

        KitchenTaskExecution execution = executions

                .findById(id)

                .orElseThrow();


        assertEquals(

                expected,

                execution.getStatus()
        );


        assertNotNull(execution.getStartedAt());


        if (expected == COMPLETED) {

            assertNotNull(execution.getCompletedAt());

            assertNotNull(execution.getActualDurationSeconds());

            assertNull(execution.getAbandonedAt());

        } else {

            assertNotNull(execution.getAbandonedAt());

            assertNull(execution.getCompletedAt());

            assertNull(execution.getActualDurationSeconds());
        }
    }


    private static boolean succeedsOrConflicts(
            Runnable action
    ) {

        try {

            action.run();

            return true;

        } catch (ResponseStatusException ex) {

            assertEquals(

                    HttpStatus.CONFLICT,

                    ex.getStatusCode()
            );

            return false;
        }
    }


    private static <T> List<T> race(

            Callable<T> first,

            Callable<T> second

    ) throws Exception {

        ExecutorService workers =
                Executors.newFixedThreadPool(2);


        CyclicBarrier ready =
                new CyclicBarrier(2);


        try {

            Future<T> left = workers.submit(() -> {

                ready.await(
                        10,
                        TimeUnit.SECONDS
                );

                return first.call();
            });


            Future<T> right = workers.submit(() -> {

                ready.await(
                        10,
                        TimeUnit.SECONDS
                );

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


    private record Fixture(

            long orderId,

            long itemId,

            long foodId

    ) {
    }
}