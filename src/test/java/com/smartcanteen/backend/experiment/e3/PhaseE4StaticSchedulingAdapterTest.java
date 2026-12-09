package com.smartcanteen.backend.experiment.e3;

import com.smartcanteen.backend.dto.scheduling.SchedulingTask;
import com.smartcanteen.backend.entity.FoodCategory;
import com.smartcanteen.backend.entity.ItemType;
import com.smartcanteen.backend.entity.KitchenResourceType;
import com.smartcanteen.backend.experiment.ExperimentWorkload;
import com.smartcanteen.backend.experiment.WorkloadGenerator;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PhaseE4StaticSchedulingAdapterTest {

    @Test
    void fullyCompletedHistoricalOrdersLeaveStaticWorkload() {
        List<ExperimentWorkload.SchedulingInput> inputs = List.of(
                input("HISTORICAL", "HISTORICAL-ITEM"),
                input("CURRENT", "CURRENT-ITEM")
        );

        for (ExperimentalModelAdapter adapter : List.of(
                new ConventionalSchedulingAdapter(),
                new ProductionSchedulingAdapter(
                        ExperimentalModel.M2_STATIC_RESOURCE_AWARE,
                        new ExperimentalEstimateState(false)
                )
        )) {
            ExperimentalModelAdapter.SchedulingDecision decision = adapter
                    .schedule(
                            inputs,
                            0L,
                            Set.of("HISTORICAL-ITEM"),
                            Set.of()
                    );

            assertEquals(1, decision.resourceSchedule().totalTasks());
            assertEquals(
                    60L,
                    decision.resourceTimeline()
                            .timelinesByResource()
                            .get(KitchenResourceType.GRILL)
                            .totalDurationSeconds()
            );
            assertTrue(decision.resourceTimeline().orderReadyAt().containsKey(
                    ProductionSchedulingAdapter.stableId("order", "CURRENT")
            ));
            assertEquals(
                    ProductionSchedulingAdapter.toTime(60L),
                    decision.resourceTimeline().orderReadyAt().get(
                            ProductionSchedulingAdapter.stableId(
                                    "order", "CURRENT"
                            )
                    )
            );
            assertFalse(decision.resourceTimeline().orderReadyAt().containsKey(
                    ProductionSchedulingAdapter.stableId("order", "HISTORICAL")
            ));
        }
    }

    @Test
    void partiallyCompletedOrdersPreserveStaticProjectionButExecutionAwareModelsDoNot()
            {
        List<ExperimentWorkload.SchedulingInput> inputs = List.of(
                input("PARTIAL", "PARTIAL-1"),
                input("PARTIAL", "PARTIAL-2")
        );

        ExperimentalModelAdapter staticAdapter =
                new ProductionSchedulingAdapter(
                        ExperimentalModel.M2_STATIC_RESOURCE_AWARE,
                        new ExperimentalEstimateState(false)
                );
        ExperimentalModelAdapter.SchedulingDecision staticDecision =
                staticAdapter.schedule(inputs, 60L, Set.of("PARTIAL-1"), Set.of());
        assertEquals(2, staticDecision.resourceSchedule().totalTasks());
        assertEquals(
                120L,
                staticDecision.resourceTimeline()
                        .timelinesByResource()
                        .get(KitchenResourceType.GRILL)
                        .totalDurationSeconds()
        );

        ExperimentalModelAdapter executionAware =
                new ProductionSchedulingAdapter(
                        ExperimentalModel.M3_STATIC_EXECUTION_AWARE,
                        new ExperimentalEstimateState(false)
                );
        executionAware.dispatch(inputs.get(0), 0L, 60L);
        executionAware.start(inputs.get(0), 0L);
        executionAware.complete(inputs.get(0), 60L);
        ExperimentalModelAdapter.SchedulingDecision executionDecision =
                executionAware.schedule(inputs, 60L, Set.of("PARTIAL-1"), Set.of());

        assertEquals(1, executionDecision.resourceSchedule().totalTasks());
        assertEquals(
                List.of("PARTIAL-2"),
                executionDecision.queueItemIds().get(KitchenResourceType.GRILL)
        );
    }

    @Test
    void activeResourceOccupancyRemainsUntilActualCompletion() throws Exception {
        ExperimentWorkload workload = WorkloadGenerator.generate(
                WorkloadGenerator.loadDefaultConfiguration().scenario("S8"),
                1001L,
                0,
                18
        );
        DiscreteEventKitchenSimulator.SimulationResult simulation =
                new DiscreteEventKitchenSimulator().run(
                        workload,
                        new ProductionSchedulingAdapter(
                                ExperimentalModel.M3_STATIC_EXECUTION_AWARE,
                                new ExperimentalEstimateState(false)
                        )
                );

        Map<KitchenResourceType, List<DiscreteEventKitchenSimulator.TaskInterval>>
                byResource = new HashMap<>();
        for (DiscreteEventKitchenSimulator.TaskInterval interval
                : simulation.taskIntervals()) {
            byResource.computeIfAbsent(interval.resource(), ignored -> new ArrayList<>())
                    .add(interval);
        }
        for (List<DiscreteEventKitchenSimulator.TaskInterval> intervals
                : byResource.values()) {
            intervals.sort(java.util.Comparator.comparingLong(
                    DiscreteEventKitchenSimulator.TaskInterval::startSeconds
            ));
            for (int index = 1; index < intervals.size(); index++) {
                assertTrue(
                        intervals.get(index).startSeconds()
                                >= intervals.get(index - 1).completionSeconds()
                );
            }
        }
    }

    @Test
    void completedHistoryDoesNotAccumulateAcrossLongSequentialWorkload() {
        List<ExperimentWorkload.SchedulingInput> inputs = new ArrayList<>();
        Set<String> completed = new java.util.LinkedHashSet<>();
        for (int index = 0; index < 100; index++) {
            String orderId = "H-" + index;
            String itemId = orderId + "-ITEM";
            inputs.add(input(orderId, itemId));
            completed.add(itemId);
        }
        inputs.add(input("CURRENT", "CURRENT-ITEM"));

        ExperimentalModelAdapter.SchedulingDecision decision =
                new ProductionSchedulingAdapter(
                        ExperimentalModel.M2_STATIC_RESOURCE_AWARE,
                        new ExperimentalEstimateState(false)
                ).schedule(inputs, 1000L, completed, Set.of());

        assertEquals(1, decision.resourceSchedule().totalTasks());
        assertEquals(
                60L,
                decision.resourceTimeline()
                        .timelinesByResource()
                        .get(KitchenResourceType.GRILL)
                        .totalDurationSeconds()
        );
    }

    @Test
    void modelDefinitionsRemainDistinctAndM3M4ShareStaticEstimateState() {
        List<ExperimentWorkload.SchedulingInput> inputs = List.of(
                input("ORDER", "ORDER-1"),
                input("ORDER", "ORDER-2")
        );

        ExperimentalModelAdapter m2 = new ProductionSchedulingAdapter(
                ExperimentalModel.M2_STATIC_RESOURCE_AWARE,
                new ExperimentalEstimateState(false)
        );
        ExperimentalModelAdapter m3 = new ProductionSchedulingAdapter(
                ExperimentalModel.M3_STATIC_EXECUTION_AWARE,
                new ExperimentalEstimateState(false)
        );
        ExperimentalModelAdapter m4 = new ProductionSchedulingAdapter(
                ExperimentalModel.M4_ADAPTIVE_EXECUTION_AWARE,
                new ExperimentalEstimateState(true)
        );
        for (ExperimentalModelAdapter adapter : List.of(m3, m4)) {
            adapter.dispatch(inputs.get(0), 0L, 60L);
            adapter.start(inputs.get(0), 0L);
            adapter.complete(inputs.get(0), 60L);
        }

        assertEquals(
                2,
                m2.schedule(inputs, 60L, Set.of("ORDER-1"), Set.of())
                        .resourceSchedule().totalTasks()
        );
        ExperimentalModelAdapter.SchedulingDecision m3Decision = m3.schedule(
                inputs, 60L, Set.of("ORDER-1"), Set.of()
        );
        ExperimentalModelAdapter.SchedulingDecision m4Decision = m4.schedule(
                inputs, 60L, Set.of("ORDER-1"), Set.of()
        );
        assertEquals(1, m3Decision.resourceSchedule().totalTasks());
        assertEquals(1, m4Decision.resourceSchedule().totalTasks());
        assertEquals(
                m3Decision.tasksByOrderId(),
                m4Decision.tasksByOrderId()
        );
    }

    @Test
    void etaArithmeticUsesActualCompletionTimestamp() {
        OrderEtaObservation observation = new OrderEtaObservation(
                "S2", 2001L, ExperimentalModel.M2_STATIC_RESOURCE_AWARE,
                "TRACE", "ORDER", "MEASURED",
                OrderEtaObservation.Checkpoint.ORDER_ARRIVAL,
                1, 140612L, 230072L, 141538L, true, null,
                -88534L, 88534L
        );

        assertEquals(-88534L, observation.signedErrorSeconds());
        assertEquals(88534L, observation.absoluteErrorSeconds());
        assertEquals(89460L, observation.predictedOrderReadySeconds()
                - observation.observedAtSeconds());
        assertEquals(
                88534L,
                observation.predictedOrderReadySeconds()
                        - observation.actualOrderCompletionSeconds()
        );
    }

    @Test
    void exactStaticNegativeControlHasZeroPreparationErrorForAllModelsAndTracks()
            throws Exception {
        ExperimentWorkload workload = WorkloadGenerator.generate(
                WorkloadGenerator.loadDefaultConfiguration().scenario("S8"),
                1001L,
                0,
                12
        );
        for (ExperimentalModel model : ExperimentalModel.values()) {
            ExperimentalModelAdapter trackAAdapter = adapter(model);
            PredictionReplayRunner.ReplayResult replay =
                    new PredictionReplayRunner().run(workload, trackAAdapter);
            assertTrue(replay.measuredObservations().stream().allMatch(
                    value -> value.absoluteErrorSeconds()
                            .compareTo(BigDecimal.ZERO) == 0
            ));

            DiscreteEventKitchenSimulator.SimulationResult simulation =
                    new DiscreteEventKitchenSimulator().run(
                            workload,
                            adapter(model)
                    );
            assertTrue(simulation.taskIntervals().stream().allMatch(
                    value -> value.actualSeconds() == value.predictedSeconds()
            ));
        }
    }

    @Test
    void etaInstrumentationDoesNotChangeAdaptiveExecutionHistory()
            throws Exception {
        ExperimentWorkload workload = WorkloadGenerator.generate(
                WorkloadGenerator.loadDefaultConfiguration().scenario("S2"),
                1001L,
                0,
                16
        );
        ExperimentalModelAdapter first = adapter(
                ExperimentalModel.M4_ADAPTIVE_EXECUTION_AWARE
        );
        ExperimentalModelAdapter second = adapter(
                ExperimentalModel.M4_ADAPTIVE_EXECUTION_AWARE
        );
        DiscreteEventKitchenSimulator.SimulationResult firstResult =
                new DiscreteEventKitchenSimulator().run(workload, first);
        DiscreteEventKitchenSimulator.SimulationResult secondResult =
                new DiscreteEventKitchenSimulator().run(workload, second);

        assertEquals(firstResult.taskIntervals(), secondResult.taskIntervals());
        assertEquals(firstResult.dispatchSeconds(), secondResult.dispatchSeconds());
        assertEquals(
                firstResult.orderCompletionSeconds(),
                secondResult.orderCompletionSeconds()
        );
        for (ExperimentWorkload.WorkloadRow row : workload.rows()) {
            assertEquals(
                    first.learnedEstimate(toSchedulingInput(row)),
                    second.learnedEstimate(toSchedulingInput(row))
            );
        }
    }

    private ExperimentalModelAdapter adapter(ExperimentalModel model) {
        if (model == ExperimentalModel.M1_CONVENTIONAL_STATIC) {
            return new ConventionalSchedulingAdapter();
        }
        return new ProductionSchedulingAdapter(
                model,
                new ExperimentalEstimateState(
                        model == ExperimentalModel.M4_ADAPTIVE_EXECUTION_AWARE
                )
        );
    }

    private ExperimentWorkload.SchedulingInput input(
            String orderId,
            String orderItemId
    ) {
        return new ExperimentWorkload.SchedulingInput(
                "phase-e2", "S8", "trace", 1L, "MEASURED",
                orderId, orderItemId, "FOOD-" + orderItemId,
                FoodCategory.MAIN, ItemType.COOKED,
                KitchenResourceType.GRILL, 1, 0L, 0L,
                60, 60L, false, false, "PENDING", 1, 0L, 1
        );
    }

    private ExperimentWorkload.SchedulingInput toSchedulingInput(
            ExperimentWorkload.WorkloadRow row
    ) {
        return new ExperimentWorkload.SchedulingInput(
                row.experimentId(),
                row.scenarioId(),
                row.traceId(),
                row.seed(),
                row.cohort(),
                row.orderId(),
                row.orderItemId(),
                row.foodItemId(),
                row.foodCategory(),
                row.itemType(),
                row.resource(),
                row.quantity(),
                row.arrivalSeconds(),
                row.eligibilitySeconds(),
                row.initialPerItemEstimateSeconds(),
                row.initialTotalPredictionSeconds(),
                row.scenarioChangePoint(),
                row.arrivalBurst(),
                row.priorityStatus(),
                row.priorityTotalPrepTimeMinutes(),
                row.priorityCreatedSeconds(),
                row.orderItemCount()
        );
    }
}
