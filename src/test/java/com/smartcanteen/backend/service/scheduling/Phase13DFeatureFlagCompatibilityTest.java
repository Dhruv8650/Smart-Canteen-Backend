package com.smartcanteen.backend.service.scheduling;

import com.smartcanteen.backend.dto.response.OrderResponseDTO;
import com.smartcanteen.backend.dto.response.UserResponseDTO;
import com.smartcanteen.backend.dto.response.scheduling.KitchenScheduleSnapshotResponseDTO;
import com.smartcanteen.backend.dto.websocket.OrderCreatedEvent;
import com.smartcanteen.backend.entity.FoodItem;
import com.smartcanteen.backend.entity.FoodItemResourceEstimate;
import com.smartcanteen.backend.entity.KitchenResourceType;
import com.smartcanteen.backend.events.OrderWebSocketListener;
import com.smartcanteen.backend.repository.FoodItemRepository;
import com.smartcanteen.backend.repository.FoodItemResourceEstimateRepository;
import com.smartcanteen.backend.repository.KitchenTaskExecutionRepository;
import com.smartcanteen.backend.repository.OrderRepository;
import com.smartcanteen.backend.service.OrderService;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static com.smartcanteen.backend.entity.KitchenResourceType.GRILL;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class Phase13DFeatureFlagCompatibilityTest {

    private static final String KITCHEN_ORDERS_TOPIC =
            "/topic/kitchen/orders";
    private static final String KITCHEN_SCHEDULE_TOPIC =
            "/topic/kitchen/schedule";
    private static final String ADMIN_ORDERS_TOPIC =
            "/topic/admin/orders";
    private static final String USER_TOPIC =
            "/topic/user/17";

    @ParameterizedTest(name = "E={0}, L={1}, S={2}")
    @CsvSource({
            "false, false, false",
            "false, false, true",
            "false, true, false",
            "false, true, true",
            "true, false, false",
            "true, false, true",
            "true, true, false",
            "true, true, true"
    })
    void featureFlagMatrixUsesActualServiceBehaviour(
            boolean executionEnabled,
            boolean learningEnabled,
            boolean schedulingEnabled
    ) {
        AdaptivePreparationTimeEstimatorService estimator =
                estimator(executionEnabled, learningEnabled);
        TaskExecutionService taskExecution =
                taskExecution(
                        executionEnabled,
                        schedulingEnabled,
                        estimator
                );

        assertEquals(executionEnabled, taskExecution.isEnabled());
        assertEquals(
                executionEnabled && learningEnabled,
                estimator.isEnabled()
        );
        assertEquals(
                executionEnabled && schedulingEnabled,
                taskExecution.isExecutionAwareSchedulingEnabled()
        );

        if (!executionEnabled) {
            assertThrows(
                    ResponseStatusException.class,
                    () -> taskExecution.dispatch(1L, 1L, null)
            );
        }

        verifyOrderBroadcastCompatibility(
                taskExecution,
                executionEnabled && schedulingEnabled
        );
    }

    @Test
    void previouslyStoredEstimateRemainsUsableWhenLearningIsDisabled() {
        FoodItemResourceEstimateRepository estimates =
                mock(FoodItemResourceEstimateRepository.class);
        PreparationTimeEstimateService preparationTimes =
                new PreparationTimeEstimateService(estimates);
        FoodItem food = new FoodItem();
        ReflectionTestUtils.setField(food, "id", 42L);
        FoodItemResourceEstimate stored =
                new FoodItemResourceEstimate(
                        food,
                        GRILL,
                        240L,
                        LocalDateTime.ofInstant(
                                Instant.parse("2026-01-01T08:00:00Z"),
                                ZoneOffset.UTC
                        )
                );
        when(estimates.findByFoodItem_IdAndResource(42L, GRILL))
                .thenReturn(Optional.of(stored));

        AdaptivePreparationTimeEstimatorService estimator =
                estimator(true, false);

        assertFalse(estimator.isEnabled());
        assertEquals(
                240L,
                preparationTimes.estimateSeconds(food, GRILL)
        );
    }

    private void verifyOrderBroadcastCompatibility(
            TaskExecutionService taskExecution,
            boolean executionAwareScheduling
    ) {
        SimpMessagingTemplate messaging = mock(SimpMessagingTemplate.class);
        OrderService orderService = mock(OrderService.class);
        KitchenSchedulePublicationCoordinator coordinator =
                mock(KitchenSchedulePublicationCoordinator.class);

        OrderResponseDTO order = mock(OrderResponseDTO.class);
        UserResponseDTO user = mock(UserResponseDTO.class);
        KitchenScheduleSnapshotResponseDTO schedule =
                mock(KitchenScheduleSnapshotResponseDTO.class);
        when(user.getId()).thenReturn(17L);
        when(order.getUser()).thenReturn(user);
        when(orderService.buildKitchenQueueWithETA())
                .thenReturn(List.of(order));
        when(orderService.getKitchenScheduleSnapshot())
                .thenReturn(schedule);

        OrderWebSocketListener listener = new OrderWebSocketListener(
                messaging,
                orderService,
                taskExecution,
                coordinator
        );

        listener.handleOrderCreatedEvent(new OrderCreatedEvent(order));

        if (executionAwareScheduling) {
            verify(messaging, never()).convertAndSend(
                    KITCHEN_ORDERS_TOPIC,
                    List.of(order)
            );
            verify(messaging, never()).convertAndSend(
                    KITCHEN_SCHEDULE_TOPIC,
                    schedule
            );
        } else {
            verify(messaging).convertAndSend(
                    KITCHEN_ORDERS_TOPIC,
                    List.of(order)
            );
            verify(messaging).convertAndSend(
                    KITCHEN_SCHEDULE_TOPIC,
                    schedule
            );
        }

        verify(messaging).convertAndSend(ADMIN_ORDERS_TOPIC, order);
        verify(messaging).convertAndSend(USER_TOPIC, order);
    }

    private static AdaptivePreparationTimeEstimatorService estimator(
            boolean executionEnabled,
            boolean learningEnabled
    ) {
        return new AdaptivePreparationTimeEstimatorService(
                mock(FoodItemRepository.class),
                mock(FoodItemResourceEstimateRepository.class),
                mock(PreparationTimeEstimateService.class),
                executionEnabled,
                learningEnabled,
                java.math.BigDecimal.valueOf(0.25),
                300L,
                1L,
                7200L
        );
    }

    private static TaskExecutionService taskExecution(
            boolean executionEnabled,
            boolean schedulingEnabled,
            AdaptivePreparationTimeEstimatorService estimator
    ) {
        TaskExecutionService service = new TaskExecutionService(
                mock(OrderRepository.class),
                mock(KitchenTaskExecutionRepository.class),
                mock(KitchenTaskDecompositionService.class),
                estimator,
                executionEnabled,
                Clock.systemUTC(),
                event -> {
                }
        );
        ReflectionTestUtils.setField(
                service,
                "adaptiveSchedulingEnabled",
                schedulingEnabled
        );
        return service;
    }
}