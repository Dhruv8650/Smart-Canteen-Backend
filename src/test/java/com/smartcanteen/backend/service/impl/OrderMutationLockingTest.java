package com.smartcanteen.backend.service.impl;

import com.smartcanteen.backend.entity.FulfillmentType;
import com.smartcanteen.backend.entity.Order;
import com.smartcanteen.backend.entity.OrderStatus;
import com.smartcanteen.backend.entity.OrderType;
import com.smartcanteen.backend.entity.PaymentMethod;
import com.smartcanteen.backend.entity.Role;
import com.smartcanteen.backend.entity.User;
import com.smartcanteen.backend.repository.CartRepository;
import com.smartcanteen.backend.repository.FoodItemRepository;
import com.smartcanteen.backend.repository.OrderRepository;
import com.smartcanteen.backend.repository.UserRepository;
import com.smartcanteen.backend.security.QrSecurityUtil;
import com.smartcanteen.backend.service.CanteenService;
import com.smartcanteen.backend.service.CartService;
import com.smartcanteen.backend.service.PriorityService;
import com.smartcanteen.backend.service.RoutingService;
import com.smartcanteen.backend.service.scheduling.KitchenTaskDecompositionService;
import com.smartcanteen.backend.service.scheduling.ResourceAwareSchedulingService;
import com.smartcanteen.backend.service.scheduling.ResourceBottleneckService;
import com.smartcanteen.backend.service.scheduling.ResourceTimelineSchedulingService;
import com.smartcanteen.backend.service.scheduling.ResourceWorkloadService;
import com.smartcanteen.backend.service.scheduling.TaskExecutionService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OrderMutationLockingTest {

    private static final Long ORDER_ID = 41L;

    private OrderRepository orderRepository;
    private TaskExecutionService taskExecutionService;
    private OrderServiceImpl orderService;

    @BeforeEach
    void setUp() {
        orderRepository = mock(OrderRepository.class);
        taskExecutionService = mock(TaskExecutionService.class);
        orderService = new OrderServiceImpl(
                orderRepository,
                mock(UserRepository.class),
                mock(FoodItemRepository.class),
                mock(CartRepository.class),
                mock(ApplicationEventPublisher.class),
                mock(CanteenService.class),
                mock(QrSecurityUtil.class),
                mock(CartService.class),
                mock(RoutingService.class),
                mock(PriorityService.class),
                mock(KitchenTaskDecompositionService.class),
                mock(ResourceWorkloadService.class),
                mock(ResourceBottleneckService.class),
                mock(ResourceAwareSchedulingService.class),
                mock(ResourceTimelineSchedulingService.class),
                taskExecutionService
        );
    }

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void statusMutationUsesOrderLockRegardlessOfTaskExecution(boolean enabled) {
        Order order = order(OrderStatus.PENDING);
        when(taskExecutionService.isEnabled()).thenReturn(enabled);
        when(orderRepository.findByIdForUpdate(ORDER_ID))
                .thenReturn(Optional.of(order));
        when(orderRepository.save(order)).thenReturn(order);
        authenticate("KITCHEN", order.getUser().getEmail());

        orderService.updateOrderStatus(ORDER_ID, OrderStatus.PREPARING);

        verify(orderRepository).findByIdForUpdate(ORDER_ID);
        verify(orderRepository, never()).findById(ORDER_ID);
        verify(orderRepository).save(order);
        assertEquals(OrderStatus.PREPARING, order.getStatus());

        if (enabled) {
            verify(taskExecutionService).abandonOnPreparationExit(
                    order,
                    OrderStatus.PREPARING
            );
        } else {
            verify(taskExecutionService, never()).abandonOnPreparationExit(
                    any(),
                    any()
            );
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void cancellationUsesOrderLockRegardlessOfTaskExecution(boolean enabled) {
        Order order = order(OrderStatus.PENDING);
        when(taskExecutionService.isEnabled()).thenReturn(enabled);
        when(orderRepository.findByIdForUpdate(ORDER_ID))
                .thenReturn(Optional.of(order));
        when(orderRepository.save(order)).thenReturn(order);
        authenticate("USER", order.getUser().getEmail());

        orderService.cancelOrder(ORDER_ID);

        verify(orderRepository).findByIdForUpdate(ORDER_ID);
        verify(orderRepository, never()).findById(ORDER_ID);
        verify(orderRepository).save(order);
        assertEquals(OrderStatus.CANCELLED, order.getStatus());

        if (enabled) {
            verify(taskExecutionService).abandonOnPreparationExit(
                    order,
                    OrderStatus.CANCELLED
            );
        } else {
            verify(taskExecutionService, never()).abandonOnPreparationExit(
                    any(),
                    any()
            );
        }
    }

    private Order order(OrderStatus status) {
        User user = new User();
        user.setId(7L);
        user.setEmail("user7@example.test");
        user.setRole(Role.USER);

        Order order = new Order();
        setField(order, "id", ORDER_ID);
        setField(
                order,
                "createdAt",
                LocalDateTime.now(ZoneOffset.UTC).minusMinutes(1)
        );
        order.setUser(user);
        order.setStatus(status);
        order.setOrderType(OrderType.PREPARED);
        order.setFulfillmentType(FulfillmentType.DINE_IN);
        order.setPaymentMethod(PaymentMethod.CASH);
        order.setTotalAmount(BigDecimal.ONE);
        order.setOrderItems(new ArrayList<>());
        return order;
    }

    private void authenticate(String role, String email) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        email,
                        "ignored",
                        List.of(new SimpleGrantedAuthority("ROLE_" + role))
                )
        );
    }

    private void setField(Object target, String fieldName, Object value) {
        try {
            Field field = target.getClass().getDeclaredField(fieldName);
            field.setAccessible(true);
            field.set(target, value);
        } catch (ReflectiveOperationException exception) {
            throw new AssertionError("Unable to set field " + fieldName, exception);
        }
    }
}
