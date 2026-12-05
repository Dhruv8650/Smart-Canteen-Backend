package com.smartcanteen.backend.service.scheduling;

import com.smartcanteen.backend.dto.response.scheduling.KitchenTaskExecutionResponseDTO;
import com.smartcanteen.backend.dto.scheduling.ResourceScheduleSnapshot;
import com.smartcanteen.backend.dto.scheduling.ResourceTimeline;
import com.smartcanteen.backend.dto.scheduling.ResourceWorkload;
import com.smartcanteen.backend.dto.scheduling.ScheduledResourceTask;
import com.smartcanteen.backend.dto.scheduling.SchedulingTask;
import com.smartcanteen.backend.entity.FoodCategory;
import com.smartcanteen.backend.entity.FoodItem;
import com.smartcanteen.backend.entity.FoodItemResourceEstimate;
import com.smartcanteen.backend.entity.ItemType;
import com.smartcanteen.backend.entity.KitchenResourceType;
import com.smartcanteen.backend.entity.Order;
import com.smartcanteen.backend.entity.OrderItem;
import com.smartcanteen.backend.entity.OrderStatus;
import com.smartcanteen.backend.repository.FoodItemResourceEstimateRepository;
import com.smartcanteen.backend.repository.KitchenTaskExecutionRepository;
import com.smartcanteen.backend.repository.OrderRepository;
import com.smartcanteen.backend.service.PriorityService;
import com.smartcanteen.backend.service.scheduling.impl.KitchenTaskDecompositionServiceImpl;
import com.smartcanteen.backend.service.scheduling.impl.ResourceAwareSchedulingServiceImpl;
import com.smartcanteen.backend.service.scheduling.impl.ResourceBottleneckServiceImpl;
import com.smartcanteen.backend.service.scheduling.impl.ResourceTimelineSchedulingServiceImpl;
import com.smartcanteen.backend.service.scheduling.impl.ResourceWorkloadServiceImpl;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.smartcanteen.backend.entity.KitchenResourceType.FRYER;
import static com.smartcanteen.backend.entity.KitchenResourceType.GRILL;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class Phase13AAdaptiveSchedulingTest {

    private static final LocalDateTime BASE =
            LocalDateTime.of(2026, 1, 1, 8, 0);

    @Test
    void learnedEstimateIsPreservedExactlyThroughDecomposition() {
        FoodItemResourceEstimateRepository repository =
                mock(FoodItemResourceEstimateRepository.class);

        FoodItem food = food(11L, 5, GRILL);
        Order order = order(1L, item(21L, food, 1));

        when(repository.findByFoodItem_IdIn(anyCollection()))
                .thenReturn(List.of(estimate(food, GRILL, 241L)));

        KitchenTaskDecompositionServiceImpl decomposition =
                adaptiveDecomposition(repository, true, true);

        PreparationTimeEstimateService.EstimateContext context =
                decomposition.loadEstimateContext(List.of(order));

        List<SchedulingTask> tasks =
                decomposition.decompose(order, context);

        assertEquals(1, tasks.size());
        assertEquals(241L, tasks.get(0).durationSeconds());
        assertEquals(5, tasks.get(0).durationMinutes());
    }

    @Test
    void missingEstimateUsesStaticFallback() {
        FoodItemResourceEstimateRepository repository =
                mock(FoodItemResourceEstimateRepository.class);

        FoodItem food = food(11L, 5, GRILL);
        Order order = order(1L, item(21L, food, 1));

        when(repository.findByFoodItem_IdIn(anyCollection()))
                .thenReturn(List.of());

        KitchenTaskDecompositionServiceImpl decomposition =
                adaptiveDecomposition(repository, true, true);

        List<SchedulingTask> tasks = decomposition.decompose(
                order,
                decomposition.loadEstimateContext(List.of(order))
        );

        assertEquals(300L, tasks.get(0).durationSeconds());
    }

    @Test
    void resourceSpecificEstimatesRemainIndependent() {
        FoodItemResourceEstimateRepository repository =
                mock(FoodItemResourceEstimateRepository.class);

        FoodItem food = food(11L, 5, GRILL);
        Order order = order(1L, item(21L, food, 1));

        when(repository.findByFoodItem_IdIn(anyCollection()))
                .thenReturn(List.of(estimate(food, GRILL, 241L)));

        KitchenTaskDecompositionServiceImpl decomposition =
                adaptiveDecomposition(repository, true, true);

        PreparationTimeEstimateService.EstimateContext context =
                decomposition.loadEstimateContext(List.of(order));

        assertEquals(
                241L,
                decomposition.decompose(order, context)
                        .get(0)
                        .durationSeconds()
        );

        food.setRequiredResource(FRYER);

        assertEquals(
                300L,
                decomposition.decompose(order, context)
                        .get(0)
                        .durationSeconds()
        );
    }

    @Test
    void batchLoadingDeduplicatesFoodItemIds() {
        FoodItemResourceEstimateRepository repository =
                mock(FoodItemResourceEstimateRepository.class);

        FoodItem food = food(11L, 5, GRILL);
        Order first = order(1L, item(21L, food, 1));
        Order second = order(2L, item(22L, food, 2));

        when(repository.findByFoodItem_IdIn(anyCollection()))
                .thenReturn(List.of());

        PreparationTimeEstimateService estimates =
                new PreparationTimeEstimateService(repository);

        estimates.loadContext(List.of(
                first.getOrderItems().get(0).getFoodItem(),
                second.getOrderItems().get(0).getFoodItem()
        ));

        verify(repository).findByFoodItem_IdIn(
                argThat(ids -> ids.size() == 1 && ids.contains(11L))
        );
    }

    @Test
    void emptyBatchDoesNotQueryRepository() {
        FoodItemResourceEstimateRepository repository =
                mock(FoodItemResourceEstimateRepository.class);

        new PreparationTimeEstimateService(repository)
                .loadContext(List.of());

        verifyNoInteractions(repository);
    }

    @Test
    void ineligibleItemsAreIgnoredDuringBatchLoading() {
        FoodItemResourceEstimateRepository repository =
                mock(FoodItemResourceEstimateRepository.class);

        KitchenTaskDecompositionServiceImpl decomposition =
                adaptiveDecomposition(repository, true, true);

        Order order = new Order();
        OrderItem invalid = new OrderItem();
        invalid.setQuantity(0);
        order.setOrderItems(List.of(invalid));

        decomposition.loadEstimateContext(List.of(order));

        verifyNoInteractions(repository);
    }

    @Test
    void taskExecutionDisabledPreventsLearnedQueries() {
        FoodItemResourceEstimateRepository repository =
                mock(FoodItemResourceEstimateRepository.class);

        FoodItem food = food(11L, 5, GRILL);
        Order order = order(1L, item(21L, food, 1));

        KitchenTaskDecompositionServiceImpl decomposition =
                adaptiveDecomposition(repository, false, true);

        List<SchedulingTask> tasks = decomposition.decompose(order);

        assertEquals(300L, tasks.get(0).durationSeconds());
        verifyNoInteractions(repository);
    }

    @Test
    void quantityMultiplicationPreservesExactSeconds() {
        FoodItemResourceEstimateRepository repository =
                mock(FoodItemResourceEstimateRepository.class);

        FoodItem food = food(11L, 5, GRILL);
        Order order = order(1L, item(21L, food, 2));

        when(repository.findByFoodItem_IdIn(anyCollection()))
                .thenReturn(List.of(estimate(food, GRILL, 241L)));

        KitchenTaskDecompositionServiceImpl decomposition =
                adaptiveDecomposition(repository, true, true);

        List<SchedulingTask> tasks = decomposition.decompose(
                order,
                decomposition.loadEstimateContext(List.of(order))
        );

        assertEquals(482L, tasks.get(0).durationSeconds());
        assertEquals(9, tasks.get(0).durationMinutes());
    }

    @Test
    void legacyZeroDurationRemainsZero() {
        FoodItem food = food(11L, 0, GRILL);
        Order order = order(1L, item(21L, food, 1));

        List<SchedulingTask> tasks =
                new KitchenTaskDecompositionServiceImpl()
                        .decompose(order);

        assertEquals(0L, tasks.get(0).durationSeconds());
    }

    @Test
    void durationOverflowIsRejected() {
        FoodItemResourceEstimateRepository repository =
                mock(FoodItemResourceEstimateRepository.class);

        FoodItem food = food(11L, 5, GRILL);
        Order order = order(1L, item(21L, food, 2));

        when(repository.findByFoodItem_IdIn(anyCollection()))
                .thenReturn(List.of(estimate(
                        food,
                        GRILL,
                        Long.MAX_VALUE
                )));

        KitchenTaskDecompositionServiceImpl decomposition =
                adaptiveDecomposition(repository, true, true);

        assertThrows(
                IllegalArgumentException.class,
                () -> decomposition.decompose(
                        order,
                        decomposition.loadEstimateContext(List.of(order))
                )
        );
    }

    @Test
    void longMaxCeilingConversionIsOverflowSafe() {
        assertEquals(
                153722867280912931L,
                com.smartcanteen.backend.dto.scheduling.SchedulingDuration
                        .secondsToMinutesCeiling(Long.MAX_VALUE)
        );
    }

    @Test
    void workloadAggregatesExactSecondsBeforePresentationRounding() {
        SchedulingTask first = SchedulingTask.fromSeconds(
                1L, 1L, 11L, 1, GRILL, 241L
        );
        SchedulingTask second = SchedulingTask.fromSeconds(
                1L, 2L, 11L, 1, GRILL, 241L
        );
        SchedulingTask third = SchedulingTask.fromSeconds(
                1L, 3L, 11L, 1, GRILL, 241L
        );

        ResourceWorkload workload =
                new ResourceWorkloadServiceImpl(30)
                        .calculateWorkload(List.of(first, second, third))
                        .get(GRILL);

        assertEquals(723L, workload.workloadSeconds());
        assertEquals(13L, workload.workloadMinutes());
        assertEquals(723.0 / 1800.0, workload.congestion(), 0.0000001);
    }

    @Test
    void workloadAggregationOverflowIsChecked() {
        SchedulingTask first = SchedulingTask.fromSeconds(
                1L, 1L, 11L, 1, GRILL, Long.MAX_VALUE
        );
        SchedulingTask second = SchedulingTask.fromSeconds(
                1L, 2L, 11L, 1, GRILL, 1L
        );

        assertThrows(
                ArithmeticException.class,
                () -> new ResourceWorkloadServiceImpl(30)
                        .calculateWorkload(List.of(first, second))
        );
    }

    @Test
    void exactSecondsRemainDistinguishableInBottleneckSelection() {
        Map<KitchenResourceType, ResourceWorkload> workloads = Map.of(
                GRILL, ResourceWorkload.fromSeconds(
                        GRILL, 241L, 241.0 / 1800.0, 241.0 / 1800.0
                ),
                FRYER, ResourceWorkload.fromSeconds(
                        FRYER, 299L, 299.0 / 1800.0, 299.0 / 1800.0
                )
        );

        assertEquals(
                FRYER,
                new ResourceBottleneckServiceImpl()
                        .detectBottleneck(workloads)
                        .orElseThrow()
                        .resource()
        );
    }

    @Test
    void resourceQueuesPreserveExactSeconds() {
        SchedulingTask task = SchedulingTask.fromSeconds(
                1L, 1L, 11L, 1, GRILL, 241L
        );

        var snapshot = new ResourceAwareSchedulingServiceImpl()
                .buildDispatchSnapshot(
                        List.of(order(1L, item(
                                1L,
                                food(11L, 5, GRILL),
                                1
                        ))),
                        Map.of(1L, List.of(task)),
                        Optional.empty()
                );

        assertEquals(
                241L,
                snapshot.tasksByResource()
                        .get(GRILL)
                        .get(0)
                        .durationSeconds()
        );
    }

    @Test
    void priorityResourceAdjustmentUsesOneDurationUnit() {
        Order order = new Order();
        order.setTotalPrepTime(10);

        SchedulingTask task = SchedulingTask.fromSeconds(
                1L, 1L, 11L, 1, GRILL, 241L
        );

        double pressure = 0.5;
        Map<KitchenResourceType, ResourceWorkload> workloads = Map.of(
                GRILL,
                ResourceWorkload.fromSeconds(
                        GRILL,
                        900L,
                        pressure,
                        pressure
                )
        );

        double base = new PriorityService()
                .calculatePriority(order, 5);

        double adjusted = new PriorityService()
                .calculatePriority(
                        order,
                        5,
                        List.of(task),
                        workloads,
                        Optional.of(
                                com.smartcanteen.backend.dto.scheduling.ResourceBottleneck
                                        .fromSeconds(
                                                GRILL,
                                                900L,
                                                pressure,
                                                pressure
                                        )
                        )
                );

        assertEquals(base + 0.75, adjusted, 0.000001);
    }

    @Test
    void timelineUsesExactSecondsAndCeilingPresentation() {
        ScheduledResourceTask task =
                ScheduledResourceTask.fromSeconds(
                        1L, 2L, 11L, GRILL, 241L, 1
                );

        ResourceScheduleSnapshot snapshot =
                new ResourceScheduleSnapshot(
                        Map.of(GRILL, List.of(task)),
                        GRILL,
                        1
                );

        ResourceTimeline timeline =
                new ResourceTimelineSchedulingServiceImpl()
                        .buildTimeline(snapshot, BASE)
                        .timelinesByResource()
                        .get(GRILL);

        assertEquals(BASE.plusSeconds(241L), timeline.availableAt());
        assertEquals(241L, timeline.totalDurationSeconds());
        assertEquals(5, timeline.totalDurationMinutes());
    }

    @Test
    void sequentialExactDurationsAreRoundedOnlyAfterAggregation() {
        ScheduledResourceTask first =
                ScheduledResourceTask.fromSeconds(
                        1L, 1L, 11L, GRILL, 241L, 1
                );
        ScheduledResourceTask second =
                ScheduledResourceTask.fromSeconds(
                        1L, 2L, 11L, GRILL, 241L, 2
                );
        ScheduledResourceTask third =
                ScheduledResourceTask.fromSeconds(
                        1L, 3L, 11L, GRILL, 241L, 3
                );

        ResourceTimeline timeline =
                new ResourceTimelineSchedulingServiceImpl()
                        .buildTimeline(
                                new ResourceScheduleSnapshot(
                                        Map.of(
                                                GRILL,
                                                List.of(first, second, third)
                                        ),
                                        GRILL,
                                        3
                                ),
                                BASE
                        )
                        .timelinesByResource()
                        .get(GRILL);

        assertEquals(723L, timeline.totalDurationSeconds());
        assertEquals(13, timeline.totalDurationMinutes());
        assertEquals(BASE.plusSeconds(723L), timeline.availableAt());
    }

    @Test
    void learnedSecondsReachDispatchWithoutMinuteRoundTrip() {
        FoodItemResourceEstimateRepository estimateRepository =
                mock(FoodItemResourceEstimateRepository.class);

        FoodItem food = food(11L, 5, GRILL);
        OrderItem item = item(21L, food, 1);
        Order order = order(1L, item);
        order.setStatus(OrderStatus.PENDING);

        when(estimateRepository.findByFoodItem_IdIn(anyCollection()))
                .thenReturn(List.of(estimate(food, GRILL, 241L)));

        KitchenTaskDecompositionServiceImpl decomposition =
                adaptiveDecomposition(estimateRepository, true, true);
        OrderRepository orders = mock(OrderRepository.class);
        KitchenTaskExecutionRepository executions =
                mock(KitchenTaskExecutionRepository.class);

        when(orders.findByIdForUpdate(1L))
                .thenReturn(Optional.of(order));
        when(executions
                .findFirstByOrderItem_IdOrderByScheduleGenerationDesc(21L))
                .thenReturn(Optional.empty());
        when(executions.save(any()))
                .thenAnswer(invocation -> invocation.getArgument(0));

        TaskExecutionService service = new TaskExecutionService(
                orders,
                executions,
                decomposition,
                mock(AdaptivePreparationTimeEstimatorService.class),
                true,
                Clock.fixed(
                        Instant.parse("2026-01-01T08:00:00Z"),
                        ZoneOffset.UTC
                )
        );

        TaskExecutionService.DispatchResult result =
                service.dispatch(1L, 21L, null);

        KitchenTaskExecutionResponseDTO response =
                result.execution();

        assertEquals(241L, response.predictedDurationSeconds());
    }

    private KitchenTaskDecompositionServiceImpl adaptiveDecomposition(
            FoodItemResourceEstimateRepository repository,
            boolean taskExecutionEnabled,
            boolean adaptiveSchedulingEnabled
    ) {
        return new KitchenTaskDecompositionServiceImpl(
                new PreparationTimeEstimateService(repository),
                taskExecutionEnabled,
                adaptiveSchedulingEnabled
        );
    }

    private FoodItemResourceEstimate estimate(
            FoodItem food,
            KitchenResourceType resource,
            long seconds
    ) {
        return new FoodItemResourceEstimate(
                food,
                resource,
                seconds,
                BASE
        );
    }

    private FoodItem food(
            Long id,
            int preparationMinutes,
            KitchenResourceType resource
    ) {
        FoodItem food = new FoodItem();
        ReflectionTestUtils.setField(food, "id", id);
        food.setName("Test food");
        food.setCategory(FoodCategory.MAIN);
        food.setItemType(ItemType.COOKED);
        food.setPrepTimeMinutes(preparationMinutes);
        food.setRequiredResource(resource);
        return food;
    }

    private OrderItem item(
            Long id,
            FoodItem food,
            int quantity
    ) {
        OrderItem item = new OrderItem();
        ReflectionTestUtils.setField(item, "id", id);
        item.setFoodItem(food);
        item.setQuantity(quantity);
        return item;
    }

    private Order order(
            Long id,
            OrderItem item
    ) {
        Order order = new Order();
        ReflectionTestUtils.setField(order, "id", id);
        item.setOrder(order);
        order.setOrderItems(List.of(item));
        return order;
    }
}
