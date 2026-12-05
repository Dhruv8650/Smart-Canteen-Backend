package com.smartcanteen.backend.service.scheduling;

import com.smartcanteen.backend.dto.response.scheduling.KitchenDispatchTaskResponseDTO;
import com.smartcanteen.backend.dto.response.scheduling.KitchenResourceScheduleResponseDTO;
import com.smartcanteen.backend.dto.response.scheduling.KitchenScheduleSnapshotResponseDTO;
import com.smartcanteen.backend.dto.scheduling.ResourceScheduleSnapshot;
import com.smartcanteen.backend.dto.scheduling.ResourceTimeline;
import com.smartcanteen.backend.dto.scheduling.ScheduledResourceTask;
import com.smartcanteen.backend.dto.scheduling.SchedulingTask;
import com.smartcanteen.backend.entity.FoodItem;
import com.smartcanteen.backend.entity.FoodItemResourceEstimate;
import com.smartcanteen.backend.entity.ItemType;
import com.smartcanteen.backend.entity.KitchenResourceType;
import com.smartcanteen.backend.entity.KitchenTaskExecution;
import com.smartcanteen.backend.entity.Order;
import com.smartcanteen.backend.entity.OrderItem;
import com.smartcanteen.backend.entity.OrderStatus;
import com.smartcanteen.backend.entity.TaskExecutionStatus;
import com.smartcanteen.backend.repository.FoodItemResourceEstimateRepository;
import com.smartcanteen.backend.repository.KitchenTaskExecutionRepository;
import com.smartcanteen.backend.repository.OrderRepository;
import com.smartcanteen.backend.service.PriorityService;
import com.smartcanteen.backend.service.scheduling.impl.KitchenTaskDecompositionServiceImpl;
import com.smartcanteen.backend.service.scheduling.impl.ResourceAwareSchedulingServiceImpl;
import com.smartcanteen.backend.service.scheduling.impl.ResourceTimelineSchedulingServiceImpl;
import com.smartcanteen.backend.service.scheduling.impl.ResourceWorkloadServiceImpl;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.smartcanteen.backend.entity.KitchenResourceType.FRYER;
import static com.smartcanteen.backend.entity.KitchenResourceType.GRILL;
import static com.smartcanteen.backend.entity.TaskExecutionStatus.ABANDONED;
import static com.smartcanteen.backend.entity.TaskExecutionStatus.COMPLETED;
import static com.smartcanteen.backend.entity.TaskExecutionStatus.DISPATCHED;
import static com.smartcanteen.backend.entity.TaskExecutionStatus.IN_PROGRESS;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.*;

class Phase13BExecutionAwareSchedulingTest {

    private static final LocalDateTime BASE =
            LocalDateTime.of(2026, 1, 1, 8, 0);

    @Test
    void disabledSchedulingUsesLegacyPathAndDoesNotQueryRepositories() {
        FoodItemResourceEstimateRepository estimateRepository =
                mock(FoodItemResourceEstimateRepository.class);
        KitchenTaskExecutionRepository executionRepository =
                mock(KitchenTaskExecutionRepository.class);
        FoodItem food = food(10L, 5, GRILL, ItemType.COOKED);
        OrderItem item = item(20L, 1, food);
        Order order = order(1L, item);

        KitchenTaskDecompositionServiceImpl service =
                new KitchenTaskDecompositionServiceImpl(
                        new PreparationTimeEstimateService(estimateRepository),
                        executionRepository,
                        false,
                        true
                );

        assertEquals(300L, service.decompose(order).get(0).durationSeconds());
        verifyNoInteractions(estimateRepository, executionRepository);
    }

    @Test
    void bothFlagsDisabledPreventExecutionAwareContextLoading() {
        KitchenTaskExecutionRepository executionRepository =
                mock(KitchenTaskExecutionRepository.class);
        KitchenTaskDecompositionServiceImpl service =
                new KitchenTaskDecompositionServiceImpl(
                        estimatesWithNoLearnedValues(),
                        executionRepository,
                        true,
                        false
                );

        FoodItem food = food(10L, 5, GRILL, ItemType.COOKED);
        OrderItem item = item(20L, 1, food);
        Order order = order(1L, item);

        assertNull(service.loadSchedulingContext(List.of(order), BASE));
        verifyNoInteractions(executionRepository);
    }

    @Test
    void emptyBatchDoesNotQueryExecutionRepository() {
        KitchenTaskExecutionRepository executionRepository =
                mock(KitchenTaskExecutionRepository.class);
        KitchenTaskDecompositionServiceImpl service =
                new KitchenTaskDecompositionServiceImpl(
                        estimatesWithNoLearnedValues(),
                        executionRepository,
                        true,
                        true
                );

        ExecutionAwareSchedulingContext context =
                service.loadSchedulingContext(List.of(), BASE);

        assertNotNull(context);
        assertTrue(context.latestExecutions().isEmpty());
        verifyNoInteractions(executionRepository);
    }

    @Test
    void duplicateOrderItemsAreDeduplicatedBeforeRepositoryLookup() {
        KitchenTaskExecutionRepository executionRepository =
                mock(KitchenTaskExecutionRepository.class);
        FoodItem food = food(10L, 5, GRILL, ItemType.COOKED);
        OrderItem item = item(20L, 1, food);
        Order order = orderWithItems(1L, item, item);

        KitchenTaskDecompositionServiceImpl service =
                new KitchenTaskDecompositionServiceImpl(
                        estimatesWithNoLearnedValues(),
                        executionRepository,
                        true,
                        true
                );

        service.loadSchedulingContext(List.of(order), BASE);

        verify(executionRepository).findLatestForItems(
                argThat(ids -> ids.size() == 1 && ids.contains(20L))
        );
    }

    @Test
    void crossOrderExecutionAssociationIsRejected() {
        KitchenTaskExecutionRepository executionRepository =
                mock(KitchenTaskExecutionRepository.class);
        FoodItem food = food(10L, 5, GRILL, ItemType.COOKED);
        OrderItem item = item(20L, 1, food);
        Order requested = order(1L, item);
        Order different = order(2L, item);

        KitchenTaskExecution mockedExecution = execution(
                        100L,
                        different,
                        item,
                        DISPATCHED,
                        GRILL,
                        300L,
                        BASE,
                        null
                );

        when(executionRepository.findLatestForItems(anyCollection()))
                .thenReturn(List.of(mockedExecution));

        KitchenTaskDecompositionServiceImpl service =
                new KitchenTaskDecompositionServiceImpl(
                        estimatesWithNoLearnedValues(),
                        executionRepository,
                        true,
                        true
                );

        assertThrows(
                IllegalStateException.class,
                () -> service.loadSchedulingContext(
                        List.of(requested),
                        BASE
                )
        );
    }

    @Test
    void learnedEstimateIsAppliedOncePerQuantity() {
        FoodItemResourceEstimateRepository repository =
                mock(FoodItemResourceEstimateRepository.class);
        FoodItem food = food(10L, 5, GRILL, ItemType.COOKED);
        when(repository.findByFoodItem_IdIn(anyCollection()))
                .thenReturn(List.of(
                        new FoodItemResourceEstimate(
                                food,
                                GRILL,
                                241L,
                                BASE
                        )
                ));
        PreparationTimeEstimateService estimates =
                new PreparationTimeEstimateService(repository);
        KitchenTaskDecompositionServiceImpl service =
                new KitchenTaskDecompositionServiceImpl(
                        estimates,
                        mock(KitchenTaskExecutionRepository.class),
                        true,
                        true
                );
        OrderItem item = item(20L, 2, food);
        Order order = order(1L, item);

        ExecutionAwareSchedulingContext context =
                service.loadSchedulingContext(List.of(order), BASE);

        assertEquals(
                482L,
                service.decompose(order, context).get(0).durationSeconds()
        );
    }

    @Test
    void missingEstimateUsesFallback() {
        FoodItem food = food(10L, 5, GRILL, ItemType.COOKED);
        OrderItem item = item(20L, 1, food);
        Order order = order(1L, item);
        KitchenTaskDecompositionServiceImpl service =
                new KitchenTaskDecompositionServiceImpl(
                        estimatesWithNoLearnedValues(),
                        mock(KitchenTaskExecutionRepository.class),
                        true,
                        true
                );

        assertEquals(
                300L,
                service.decompose(
                        order,
                        service.loadSchedulingContext(List.of(order), BASE)
                ).get(0).durationSeconds()
        );
    }

    @Test
    void frozenActiveExecutionIgnoresChangedFoodConfiguration() {
        FoodItem food = food(10L, 5, FRYER, ItemType.COOKED);
        OrderItem item = item(20L, 9, food);
        Order order = order(1L, item);
        SchedulingTask.ExecutionMetadata metadata = metadata(
                100L,
                order,
                item,
                10L,
                IN_PROGRESS,
                GRILL,
                300L,
                1,
                BASE,
                BASE
        );

        food.setItemType(ItemType.READY_MADE);
        food.setRequiredResource(FRYER);
        item.setQuantity(99);

        ExecutionAwareSchedulingContext context =
                new ExecutionAwareSchedulingContext(
                        BASE,
                        estimatesWithNoLearnedValues().loadContext(List.of(food)),
                        Map.of(20L, metadata)
                );

        SchedulingTask task = new KitchenTaskDecompositionServiceImpl(
                estimatesWithNoLearnedValues(),
                mock(KitchenTaskExecutionRepository.class),
                true,
                true
        ).decompose(order, context).get(0);

        assertEquals(GRILL, task.requiredResource());
        assertEquals(1, task.quantity());
        assertEquals(300L, task.durationSeconds());
        assertTrue(task.isInProgress());
    }

    @Test
    void futureAndMissingStartUseZeroElapsed() {
        FoodItem food = food(10L, 5, GRILL, ItemType.COOKED);
        OrderItem item = item(20L, 1, food);
        Order order = order(1L, item);

        for (LocalDateTime startedAt : Arrays.asList(
                null,
                BASE.plusSeconds(5)
        )) {
            SchedulingTask.ExecutionMetadata metadata = metadata(
                    100L,
                    order,
                    item,
                    10L,
                    IN_PROGRESS,
                    GRILL,
                    300L,
                    1,
                    BASE,
                    startedAt
            );

            SchedulingTask task = new KitchenTaskDecompositionServiceImpl(
                    estimatesWithNoLearnedValues(),
                    mock(KitchenTaskExecutionRepository.class),
                    true,
                    true
            ).decompose(
                    order,
                    new ExecutionAwareSchedulingContext(
                            BASE,
                            estimatesWithNoLearnedValues()
                                    .loadContext(List.of(food)),
                            Map.of(20L, metadata)
                    )
            ).get(0);

            assertEquals(300L, task.durationSeconds());
        }
    }

    @Test
    void completedExecutionIsExcludedAndFullyCompletedOrderHasNoTask() {
        FoodItem food = food(10L, 5, GRILL, ItemType.COOKED);
        OrderItem item = item(20L, 1, food);
        Order order = order(1L, item);
        SchedulingTask.ExecutionMetadata metadata = metadata(
                100L,
                order,
                item,
                10L,
                COMPLETED,
                GRILL,
                300L,
                1,
                BASE,
                BASE
        );

        ExecutionAwareSchedulingContext context =
                new ExecutionAwareSchedulingContext(
                        BASE,
                        estimatesWithNoLearnedValues().loadContext(List.of(food)),
                        Map.of(20L, metadata)
                );

        assertTrue(new KitchenTaskDecompositionServiceImpl(
                estimatesWithNoLearnedValues(),
                mock(KitchenTaskExecutionRepository.class),
                true,
                true
        ).decompose(order, context).isEmpty());
    }

    @Test
    void abandonedReworkUsesCurrentEstimateAndResource() {
        FoodItemResourceEstimateRepository repository =
                mock(FoodItemResourceEstimateRepository.class);
        FoodItem food = food(10L, 5, FRYER, ItemType.COOKED);
        when(repository.findByFoodItem_IdIn(anyCollection()))
                .thenReturn(List.of(
                        new FoodItemResourceEstimate(
                                food,
                                FRYER,
                                241L,
                                BASE
                        )
                ));
        OrderItem item = item(20L, 1, food);
        Order order = order(1L, item);
        SchedulingTask.ExecutionMetadata metadata = metadata(
                100L,
                order,
                item,
                10L,
                ABANDONED,
                GRILL,
                300L,
                1,
                BASE,
                null
        );
        PreparationTimeEstimateService estimates =
                new PreparationTimeEstimateService(repository);
        KitchenTaskDecompositionServiceImpl service =
                new KitchenTaskDecompositionServiceImpl(
                        estimates,
                        mock(KitchenTaskExecutionRepository.class),
                        true,
                        true
                );

        SchedulingTask task = service.decompose(
                order,
                new ExecutionAwareSchedulingContext(
                        BASE,
                        estimates.loadContext(List.of(food)),
                        Map.of(20L, metadata)
                )
        ).get(0);

        assertEquals(FRYER, task.requiredResource());
        assertEquals(241L, task.durationSeconds());
    }

    @Test
    void activeTasksPrecedeDispatchedAndOrdinaryTasks() {
        ResourceAwareSchedulingServiceImpl service =
                new ResourceAwareSchedulingServiceImpl();
        Order activeOrder = order(1L, itemWithId(11L));
        Order dispatchedOrder = order(2L, itemWithId(22L));
        Order ordinaryOrder = order(3L, itemWithId(33L));

        SchedulingTask active = SchedulingTask.fromSeconds(
                1L, 11L, 101L, 1, GRILL, 180L,
                metadata(
                        1L, activeOrder, itemWithId(11L), 101L, IN_PROGRESS,
                        GRILL, 300L, 1,
                        BASE.minusSeconds(120), BASE.minusSeconds(120)
                ),
                false
        );
        SchedulingTask dispatched = SchedulingTask.fromSeconds(
                2L, 22L, 102L, 1, GRILL, 300L,
                metadata(
                        2L, dispatchedOrder, itemWithId(22L), 102L, DISPATCHED,
                        GRILL, 300L, 1,
                        BASE.minusSeconds(10), null
                ),
                false
        );
        SchedulingTask ordinary = SchedulingTask.fromSeconds(
                3L, 33L, 103L, 1, GRILL, 241L
        );

        ResourceScheduleSnapshot snapshot = service.buildDispatchSnapshot(
                List.of(dispatchedOrder, ordinaryOrder, activeOrder),
                Map.of(
                        1L, List.of(active),
                        2L, List.of(dispatched),
                        3L, List.of(ordinary)
                ),
                Optional.empty()
        );

        assertEquals(
                List.of(11L, 22L, 33L),
                snapshot.tasksByResource().get(GRILL).stream()
                        .map(ScheduledResourceTask::orderItemId)
                        .toList()
        );
    }

    @Test
    void overdueResourceKeepsWaitingWorkQueuedAndBlocksTimeline() {
        Order activeOrder = order(1L, itemWithId(11L));
        Order waitingOrder = order(2L, itemWithId(22L));
        SchedulingTask active = SchedulingTask.fromSeconds(
                1L, 11L, 101L, 1, GRILL, 0L,
                metadata(
                        1L, activeOrder, itemWithId(11L), 101L, IN_PROGRESS,
                        GRILL, 300L, 1,
                        BASE.minusSeconds(360), BASE.minusSeconds(360)
                ),
                true
        );
        SchedulingTask waiting = SchedulingTask.fromSeconds(
                2L, 22L, 102L, 1, GRILL, 241L
        );
        ResourceScheduleSnapshot snapshot =
                new ResourceAwareSchedulingServiceImpl()
                        .buildDispatchSnapshot(
                                List.of(activeOrder, waitingOrder),
                                Map.of(1L, List.of(active), 2L, List.of(waiting)),
                                Optional.empty()
                        );

        assertEquals(2, snapshot.tasksByResource().get(GRILL).size());
        assertEquals(241L, new ResourceWorkloadServiceImpl(30)
                .calculateWorkload(List.of(active, waiting))
                .get(GRILL)
                .workloadSeconds());

        ResourceTimeline timeline = new ResourceTimelineSchedulingServiceImpl()
                .buildTimeline(snapshot, BASE)
                .timelinesByResource()
                .get(GRILL);

        assertNull(timeline.availableAt());
        assertTrue(timeline.tasks().stream()
                .noneMatch(task -> task.orderItemId().equals(22L)));
    }

    @Test
    void multipleFiniteActiveExecutionsAreSerializedDeterministically() {
        ResourceAwareSchedulingServiceImpl queues =
                new ResourceAwareSchedulingServiceImpl();
        ResourceTimelineSchedulingServiceImpl timelines =
                new ResourceTimelineSchedulingServiceImpl();
        Order first = order(1L, itemWithId(11L));
        Order second = order(2L, itemWithId(22L));
        SchedulingTask firstTask = SchedulingTask.fromSeconds(
                1L, 11L, 101L, 1, GRILL, 120L,
                metadata(
                        1L, first, itemWithId(11L), 101L, IN_PROGRESS,
                        GRILL, 300L, 1,
                        BASE.minusSeconds(60), BASE.minusSeconds(60)
                ),
                false
        );
        SchedulingTask secondTask = SchedulingTask.fromSeconds(
                2L, 22L, 102L, 1, GRILL, 180L,
                metadata(
                        2L, second, itemWithId(22L), 102L, IN_PROGRESS,
                        GRILL, 300L, 1,
                        BASE.minusSeconds(30), BASE.minusSeconds(30)
                ),
                false
        );

        ResourceScheduleSnapshot snapshot = queues.buildDispatchSnapshot(
                List.of(second, first),
                Map.of(1L, List.of(firstTask), 2L, List.of(secondTask)),
                Optional.empty()
        );

        assertEquals(
                List.of(BASE.plusSeconds(120), BASE.plusSeconds(300)),
                timelines.buildTimeline(snapshot, BASE)
                        .timelinesByResource().get(GRILL)
                        .tasks().stream()
                        .map(task -> task.endTime())
                        .toList()
        );
    }

    @Test
    void overdueActiveExecutionPreventsFiniteReleaseForOtherActiveTask() {
        ResourceScheduleSnapshot snapshot = new ResourceScheduleSnapshot(
                Map.of(
                        GRILL,
                        List.of(
                                ScheduledResourceTask.fromSeconds(
                                        1L, 11L, 101L, GRILL, 180L, 1,
                                        metadata(
                                                1L,
                                                order(1L, itemWithId(11L)),
                                                itemWithId(11L),
                                                101L,
                                                IN_PROGRESS,
                                                GRILL,
                                                300L,
                                                1,
                                                BASE.minusSeconds(10),
                                                BASE.minusSeconds(10)
                                        ),
                                        false
                                ),
                                ScheduledResourceTask.fromSeconds(
                                        2L, 22L, 102L, GRILL, 0L, 2,
                                        metadata(
                                                2L,
                                                order(2L, itemWithId(22L)),
                                                itemWithId(22L),
                                                102L,
                                                IN_PROGRESS,
                                                GRILL,
                                                300L,
                                                1,
                                                BASE.minusSeconds(360),
                                                BASE.minusSeconds(360)
                                        ),
                                        true
                                )
                        )
                ),
                null,
                2
        );

        ResourceTimeline timeline = new ResourceTimelineSchedulingServiceImpl()
                .buildTimeline(snapshot, BASE)
                .timelinesByResource().get(GRILL);

        assertNull(timeline.availableAt());
        assertTrue(timeline.tasks().stream()
                .allMatch(task -> task.endTime() == null));
    }

    @Test
    void multiResourceUnknownEtaIsSuppressed() {
        SchedulingTask.ExecutionMetadata overdue =
                new SchedulingTask.ExecutionMetadata(
                        1L, 1L, 11L, 101L, 1,
                        1L, IN_PROGRESS, GRILL, 300L,
                        BASE.minusSeconds(360), BASE.minusSeconds(360)
                );
        ResourceScheduleSnapshot snapshot = new ResourceScheduleSnapshot(
                Map.of(
                        GRILL,
                        List.of(ScheduledResourceTask.fromSeconds(
                                1L, 11L, 101L, GRILL, 0L, 1, overdue, true
                        )),
                        FRYER,
                        List.of(ScheduledResourceTask.fromSeconds(
                                1L, 12L, 102L, FRYER, 241L, 1
                        ))
                ),
                null,
                2
        );

        var result = new ResourceTimelineSchedulingServiceImpl()
                .buildTimeline(snapshot, BASE);

        assertFalse(result.orderReadyAt().containsKey(1L));
        assertNull(result.timelinesByResource().get(GRILL).availableAt());
        assertEquals(
                BASE.plusSeconds(241),
                result.timelinesByResource().get(FRYER).availableAt()
        );
    }

    @Test
    void completePipelineProduces421SecondsAndCorrectEta() {
        SchedulingTask active = SchedulingTask.fromSeconds(
                1L, 12L, 102L, 1, GRILL, 180L,
                new SchedulingTask.ExecutionMetadata(
                        2L, 1L, 12L, 102L, 1,
                        1L, IN_PROGRESS, GRILL, 300L,
                        BASE.minusSeconds(120), BASE.minusSeconds(120)
                ),
                false
        );
        SchedulingTask waiting = SchedulingTask.fromSeconds(
                1L, 13L, 103L, 1, GRILL, 241L
        );
        assertEquals(421L, new ResourceWorkloadServiceImpl(30)
                .calculateWorkload(List.of(active, waiting))
                .get(GRILL)
                .workloadSeconds());

        ResourceScheduleSnapshot snapshot =
                new ResourceAwareSchedulingServiceImpl()
                        .buildDispatchSnapshot(
                                List.of(order(1L, itemWithId(12L))),
                                Map.of(1L, List.of(active, waiting)),
                                Optional.empty()
                        );
        var timeline = new ResourceTimelineSchedulingServiceImpl()
                .buildTimeline(snapshot, BASE);

        assertEquals(List.of(12L, 13L), snapshot.tasksByResource().get(GRILL)
                .stream().map(ScheduledResourceTask::orderItemId).toList());
        assertEquals(BASE.plusSeconds(180), timeline.timelinesByResource()
                .get(GRILL).tasks().get(0).endTime());
        assertEquals(BASE.plusSeconds(421), timeline.orderReadyAt().get(1L));
    }

    @Test
    void priorityUsesFractionalRemainingMinutesAndZeroForCompletedWork() {
        PriorityService priority = new PriorityService();
        Order order = mock(Order.class);
        when(order.getCreatedAt()).thenReturn(BASE.minusMinutes(10));
        when(order.getStatus()).thenReturn(OrderStatus.PREPARING);

        assertEquals(
                10.0 * 0.7 + 0.5 + (1.0 / 1.5),
                priority.calculateExecutionAwarePriority(
                        order,
                        1,
                        List.of(SchedulingTask.fromSeconds(
                                1L, 11L, 101L, 1, GRILL, 90L
                        )),
                        Map.of(),
                        Optional.empty(),
                        BASE
                ),
                0.0000001
        );

        assertEquals(
                7.5,
                priority.calculateExecutionAwarePriority(
                        order,
                        1,
                        List.of(),
                        Map.of(),
                        Optional.empty(),
                        BASE
                ),
                0.0000001
        );
    }

    @Test
    void timestampOverflowProducesUnknownAvailability() {
        ResourceScheduleSnapshot snapshot = new ResourceScheduleSnapshot(
                Map.of(
                        GRILL,
                        List.of(ScheduledResourceTask.fromSeconds(
                                1L, 11L, 101L, GRILL, Long.MAX_VALUE, 1
                        ))
                ),
                null,
                1
        );
        ResourceTimeline timeline = new ResourceTimelineSchedulingServiceImpl()
                .buildTimeline(snapshot, BASE)
                .timelinesByResource().get(GRILL);

        assertNull(timeline.availableAt());
        assertNull(timeline.tasks().get(0).endTime());
    }

    @Test
    void dispatchDecompositionStillUsesFullPrediction() {
        FoodItemResourceEstimateRepository repository =
                mock(FoodItemResourceEstimateRepository.class);
        FoodItem food = food(10L, 5, GRILL, ItemType.COOKED);
        when(repository.findByFoodItem_IdIn(anyCollection()))
                .thenReturn(List.of(new FoodItemResourceEstimate(
                        food, GRILL, 241L, BASE
                )));
        OrderItem item = item(20L, 2, food);
        Order order = order(1L, item);

        KitchenTaskDecompositionServiceImpl service =
                new KitchenTaskDecompositionServiceImpl(
                        new PreparationTimeEstimateService(repository),
                        mock(KitchenTaskExecutionRepository.class),
                        true,
                        true
                );

        assertEquals(482L, service.decomposeItem(order, item)
                .orElseThrow().durationSeconds());
    }

    @Test
    void executionAwareHttpScheduleDoesNotRepeatExecutionQuery() {
        KitchenTaskExecutionRepository executions =
                mock(KitchenTaskExecutionRepository.class);
        TaskExecutionService service = new TaskExecutionService(
                mock(OrderRepository.class),
                executions,
                mock(KitchenTaskDecompositionService.class),
                mock(AdaptivePreparationTimeEstimatorService.class),
                true,
                Clock.fixed(
                        Instant.parse("2026-01-01T08:00:00Z"),
                        ZoneOffset.UTC
                )
        );
        ReflectionTestUtils.setField(service, "adaptiveSchedulingEnabled", true);

        KitchenScheduleSnapshotResponseDTO snapshot =
                new KitchenScheduleSnapshotResponseDTO(
                        BASE,
                        1,
                        1,
                        null,
                        List.of(new KitchenResourceScheduleResponseDTO(
                                GRILL,
                                0L,
                                0.0,
                                0.0,
                                BASE,
                                0,
                                List.of(new KitchenDispatchTaskResponseDTO(
                                        1L, 11L, 101L, 5, 1
                                )),
                                List.of()
                        )),
                        List.of()
                );

        service.enrichHttpSchedule(snapshot);
        verifyNoInteractions(executions);
    }

    private PreparationTimeEstimateService estimatesWithNoLearnedValues() {
        FoodItemResourceEstimateRepository repository =
                mock(FoodItemResourceEstimateRepository.class);
        when(repository.findByFoodItem_IdIn(anyCollection()))
                .thenReturn(List.of());
        return new PreparationTimeEstimateService(repository);
    }

    private FoodItem food(
            long id,
            int prepMinutes,
            KitchenResourceType resource,
            ItemType itemType
    ) {
        FoodItem food = mock(FoodItem.class);
        when(food.getId()).thenReturn(id);
        when(food.getPrepTimeMinutes()).thenReturn(prepMinutes);
        when(food.getRequiredResource()).thenReturn(resource);
        when(food.getItemType()).thenReturn(itemType);
        return food;
    }

    private OrderItem item(long id, int quantity, FoodItem food) {
        OrderItem item = mock(OrderItem.class);
        when(item.getId()).thenReturn(id);
        when(item.getQuantity()).thenReturn(quantity);
        when(item.getFoodItem()).thenReturn(food);
        return item;
    }

    private OrderItem itemWithId(long id) {
        OrderItem item = mock(OrderItem.class);
        when(item.getId()).thenReturn(id);
        return item;
    }

    private Order order(long id, OrderItem item) {
        return orderWithItems(id, item);
    }

    private Order orderWithItems(long id, OrderItem... items) {
        Order order = mock(Order.class);
        when(order.getId()).thenReturn(id);
        when(order.getOrderItems()).thenReturn(List.of(items));
        for (OrderItem item : items) {
            when(item.getOrder()).thenReturn(order);
        }
        return order;
    }

    private KitchenTaskExecution execution(
            long executionId,
            Order order,
            OrderItem item,
            TaskExecutionStatus status,
            KitchenResourceType resource,
            long prediction,
            LocalDateTime dispatchedAt,
            LocalDateTime startedAt
    ) {
        KitchenTaskExecution execution = mock(KitchenTaskExecution.class);
        FoodItem foodItem = item.getFoodItem();
        Integer quantity = item.getQuantity();
        when(execution.getId()).thenReturn(executionId);
        when(execution.getOrderItem()).thenReturn(item);
        when(execution.getFoodItem()).thenReturn(foodItem);
        when(execution.getQuantity()).thenReturn(quantity);
        when(execution.getScheduleGeneration()).thenReturn(1L);
        when(execution.getStatus()).thenReturn(status);
        when(execution.getResource()).thenReturn(resource);
        when(execution.getPredictedDurationSeconds()).thenReturn(prediction);
        when(execution.getDispatchedAt()).thenReturn(dispatchedAt);
        when(execution.getStartedAt()).thenReturn(startedAt);
        when(item.getOrder()).thenReturn(order);
        return execution;
    }

    private SchedulingTask.ExecutionMetadata metadata(
            long executionId,
            Order order,
            OrderItem item,
            long foodItemId,
            TaskExecutionStatus status,
            KitchenResourceType resource,
            long prediction,
            int quantity,
            LocalDateTime dispatchedAt,
            LocalDateTime startedAt
    ) {
        return new SchedulingTask.ExecutionMetadata(
                executionId,
                order.getId(),
                item.getId(),
                foodItemId,
                quantity,
                1L,
                status,
                resource,
                prediction,
                dispatchedAt,
                startedAt
        );
    }
}
