package com.smartcanteen.backend.experiment.e3;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartcanteen.backend.dto.scheduling.ResourceBottleneck;
import com.smartcanteen.backend.dto.scheduling.ResourceScheduleSnapshot;
import com.smartcanteen.backend.dto.scheduling.ResourceWorkload;
import com.smartcanteen.backend.dto.scheduling.SchedulingTask;
import com.smartcanteen.backend.dto.scheduling.ScheduledResourceTask;
import com.smartcanteen.backend.entity.FoodCategory;
import com.smartcanteen.backend.entity.FoodItem;
import com.smartcanteen.backend.entity.ItemType;
import com.smartcanteen.backend.entity.KitchenResourceType;
import com.smartcanteen.backend.entity.Order;
import com.smartcanteen.backend.entity.OrderStatus;
import com.smartcanteen.backend.entity.TaskExecutionStatus;
import com.smartcanteen.backend.experiment.ExperimentWorkload;
import com.smartcanteen.backend.experiment.WorkloadGenerator;
import com.smartcanteen.backend.service.PriorityService;
import com.smartcanteen.backend.service.scheduling.impl.ResourceTimelineSchedulingServiceImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PhaseE3ExperimentalHarnessTest {

    @Test
    void harnessConfigurationDefinesFourResourcesAndEventOrder()
            throws IOException {
        JsonNode root = new ObjectMapper().readTree(
                Files.readString(Path.of(
                        "experiments",
                        "config",
                        "phase-e3-harness.json"
                ))
        );
        assertEquals("e3-v1", root.get("schemaVersion").asText());
        assertEquals(4, root.get("resourceCapacity").size());
        assertEquals(8, root.get("eventPrecedence").size());
        assertEquals(0.25, root.at("/adaptiveEstimation/learningRate")
                .asDouble());
        assertEquals(300, root.at("/adaptiveEstimation/maxErrorSeconds")
                .asInt());
    }

    @Test
    void m1M2AndM3UseTheSameFixedPreparationPrediction() {
        ExperimentWorkload.WorkloadRow row =
                WorkloadGenerator.generate(
                        configuration().scenario("S8"),
                        1001L,
                        0,
                        1
                ).rows().get(0);
        ExperimentWorkload.SchedulingInput input = toInput(row);

        long m1 = new ConventionalSchedulingAdapter()
                .predictSeconds(input, 0L);
        long m2 = new ProductionSchedulingAdapter(
                ExperimentalModel.M2_STATIC_RESOURCE_AWARE,
                new ExperimentalEstimateState(false)
        ).predictSeconds(input, 0L);
        long m3 = new ProductionSchedulingAdapter(
                ExperimentalModel.M3_STATIC_EXECUTION_AWARE,
                new ExperimentalEstimateState(false)
        ).predictSeconds(input, 0L);

        assertEquals(m1, m2);
        assertEquals(m1, m3);
    }

    @Test
    void adaptiveReplayUsesProductionEstimatorAndPreservesFrozenPredictions() {
        ExperimentWorkload workload = twoObservationWorkload();
        ProductionSchedulingAdapter adapter = new ProductionSchedulingAdapter(
                ExperimentalModel.M4_ADAPTIVE_EXECUTION_AWARE,
                new ExperimentalEstimateState(true)
        );

        PredictionReplayRunner.ReplayResult result = new PredictionReplayRunner()
                .run(workload, adapter);

        assertEquals(2, result.observations().size());
        assertEquals(300L, result.observations().get(0)
                .predictedTotalDurationSeconds());
        assertEquals(240L, result.observations().get(1)
                .predictedTotalDurationSeconds());
        assertEquals(
                "LEARNED",
                result.observations().get(1).estimateSource()
        );
    }

    @Test
    void successiveLearningMatchesProductionEstimatorNumerics() {
        ExperimentalEstimateState state = new ExperimentalEstimateState(true);
        ProductionSchedulingAdapter adapter = new ProductionSchedulingAdapter(
                ExperimentalModel.M4_ADAPTIVE_EXECUTION_AWARE,
                state
        );

        PredictionReplayRunner.ReplayResult result =
                new PredictionReplayRunner().run(
                        fourObservationWorkload(),
                        adapter
                );

        assertEquals(
                List.of(300L, 240L, 210L, 220L),
                result.observations().stream()
                        .map(PredictionReplayRunner.PredictionObservation
                                ::predictedTotalDurationSeconds)
                        .toList()
        );
        assertEquals(
                220L,
                state.estimateSeconds(
                        ProductionSchedulingAdapter.stableId(
                                "food",
                                "E3-GRILL-01"
                        ),
                        KitchenResourceType.GRILL
                ).orElseThrow()
        );
        assertEquals(
                List.of(60L, 120L, 250L, 220L),
                result.observations().stream()
                        .map(PredictionReplayRunner.PredictionObservation
                                ::actualTotalDurationSeconds)
                        .toList()
        );
    }

    @Test
    void quantityNormalizationUsesPerItemProductionEstimate() {
        ExperimentWorkload.FoodCatalogEntry catalogEntry = catalog(
                "E3-QUANTITY-GRILL",
                "Quantity Grill",
                KitchenResourceType.GRILL,
                300,
                5
        );
        ExperimentWorkload workload = workload(
                List.of(catalogEntry),
                List.of(row(
                        "QUANTITY-ORDER-1",
                        "QUANTITY-ITEM-1",
                        "E3-QUANTITY-GRILL",
                        KitchenResourceType.GRILL,
                        0L,
                        240L,
                        300,
                        2
                )),
                0,
                1,
                "e3-quantity"
        );
        ExperimentalEstimateState state = new ExperimentalEstimateState(true);
        PredictionReplayRunner.ReplayResult result =
                new PredictionReplayRunner().run(
                        workload,
                        new ProductionSchedulingAdapter(
                                ExperimentalModel.M4_ADAPTIVE_EXECUTION_AWARE,
                                state
                        )
                );

        assertEquals(600L, result.observations().get(0)
                .predictedTotalDurationSeconds());
        assertEquals(255L, state.estimateSeconds(
                ProductionSchedulingAdapter.stableId(
                        "food", "E3-QUANTITY-GRILL"
                ),
                KitchenResourceType.GRILL
        ).orElseThrow());
    }

    @Test
    void adaptiveEstimatesStayWithinConfiguredBounds() {
        ExperimentWorkload.FoodCatalogEntry minimumCatalog = catalog(
                "E3-BOUND-MIN",
                "Bound Minimum",
                KitchenResourceType.GRILL,
                60,
                1
        );
        List<ExperimentWorkload.WorkloadRow> minimumRows =
                new java.util.ArrayList<>();
        for (int index = 0; index < 25; index++) {
            minimumRows.add(row(
                    "BOUND-MIN-ORDER-" + index,
                    "BOUND-MIN-ITEM-" + index,
                    "E3-BOUND-MIN",
                    KitchenResourceType.GRILL,
                    index,
                    1L,
                    60
            ));
        }
        ExperimentalEstimateState minimumState =
                new ExperimentalEstimateState(true);
        new PredictionReplayRunner().run(
                workload(
                        List.of(minimumCatalog), minimumRows, 0, 25,
                        "e3-bound-min"
                ),
                new ProductionSchedulingAdapter(
                        ExperimentalModel.M4_ADAPTIVE_EXECUTION_AWARE,
                        minimumState
                )
        );
        long minimumEstimate = minimumState.estimateSeconds(
                ProductionSchedulingAdapter.stableId(
                        "food", "E3-BOUND-MIN"
                ),
                KitchenResourceType.GRILL
        ).orElseThrow();
        assertTrue(minimumEstimate >= 1L && minimumEstimate <= 7200L);

        ExperimentWorkload maximumWorkload = workload(
                List.of(catalog(
                        "E3-BOUND-MAX",
                        "Bound Maximum",
                        KitchenResourceType.GRILL,
                        7200,
                        120
                )),
                List.of(row(
                        "BOUND-MAX-ORDER",
                        "BOUND-MAX-ITEM",
                        "E3-BOUND-MAX",
                        KitchenResourceType.GRILL,
                        0L,
                        7500L,
                        7200
                )),
                0,
                1,
                "e3-bound-max"
        );
        ExperimentalEstimateState maximumState =
                new ExperimentalEstimateState(true);
        new PredictionReplayRunner().run(
                maximumWorkload,
                new ProductionSchedulingAdapter(
                        ExperimentalModel.M4_ADAPTIVE_EXECUTION_AWARE,
                        maximumState
                )
        );
        assertEquals(7200L, maximumState.estimateSeconds(
                ProductionSchedulingAdapter.stableId(
                        "food", "E3-BOUND-MAX"
                ),
                KitchenResourceType.GRILL
        ).orElseThrow());
    }

    @Test
    void unrevealedFutureDurationsDoNotChangeEarlierPredictions() {
        PredictionReplayRunner.ReplayResult baseline =
                new PredictionReplayRunner().run(
                        twoObservationWorkload(120L),
                        new ProductionSchedulingAdapter(
                                ExperimentalModel.M4_ADAPTIVE_EXECUTION_AWARE,
                                new ExperimentalEstimateState(true)
                        )
                );
        PredictionReplayRunner.ReplayResult changedFuture =
                new PredictionReplayRunner().run(
                        twoObservationWorkload(3600L),
                        new ProductionSchedulingAdapter(
                                ExperimentalModel.M4_ADAPTIVE_EXECUTION_AWARE,
                                new ExperimentalEstimateState(true)
                        )
                );

        assertEquals(
                baseline.observations().get(0).predictedTotalDurationSeconds(),
                changedFuture.observations().get(0)
                        .predictedTotalDurationSeconds()
        );
    }

    @Test
    void adaptiveStateIsIsolatedBetweenModelRuns() {
        ExperimentWorkload workload = twoObservationWorkload();
        new PredictionReplayRunner().run(
                workload,
                new ProductionSchedulingAdapter(
                        ExperimentalModel.M4_ADAPTIVE_EXECUTION_AWARE,
                        new ExperimentalEstimateState(true)
                )
        );

        PredictionReplayRunner.ReplayResult staticRun =
                new PredictionReplayRunner().run(
                        workload,
                        new ProductionSchedulingAdapter(
                                ExperimentalModel.M3_STATIC_EXECUTION_AWARE,
                                new ExperimentalEstimateState(false)
                        )
                );

        assertEquals(
                300L,
                staticRun.observations().get(1)
                        .predictedTotalDurationSeconds()
        );
    }

    @Test
    void exactStaticNegativeControlHasZeroPredictionError() {
        ExperimentWorkload workload = WorkloadGenerator.generate(
                configuration().scenario("S8"),
                1001L,
                2,
                8
        );

        for (ExperimentalModel model : ExperimentalModel.values()) {
            PredictionReplayRunner.ReplayResult result =
                    new PredictionReplayRunner().run(
                            workload,
                            adapter(model)
                    );
            assertEquals(
                    0.0,
                    result.observations().stream()
                            .map(PredictionReplayRunner.PredictionObservation
                                    ::absoluteErrorSeconds)
                            .mapToDouble(BigDecimal::doubleValue)
                            .average()
                            .orElseThrow()
            );
            assertEquals(
                    0.0,
                    Math.sqrt(result.observations().stream()
                            .map(PredictionReplayRunner.PredictionObservation
                                    ::squaredErrorSeconds)
                            .mapToDouble(BigDecimal::doubleValue)
                            .average()
                            .orElseThrow())
            );
        }
    }

    @Test
    void simulationCompletesEveryTaskWithoutSameResourceOverlap() {
        ExperimentWorkload workload = WorkloadGenerator.generate(
                configuration().scenario("S8"),
                1001L,
                2,
                8
        );
        DiscreteEventKitchenSimulator.SimulationResult result =
                new DiscreteEventKitchenSimulator().run(
                        workload,
                        new ConventionalSchedulingAdapter()
                );

        assertEquals(workload.totalTasks(), result.completedTaskCount());
        for (KitchenResourceType resource : KitchenResourceType.values()) {
            List<DiscreteEventKitchenSimulator.TaskInterval> intervals =
                    result.taskIntervals().stream()
                            .filter(interval -> interval.resource() == resource)
                            .sorted(java.util.Comparator.comparingLong(
                                    DiscreteEventKitchenSimulator.TaskInterval
                                            ::startSeconds
                            ))
                            .toList();
            for (int index = 1; index < intervals.size(); index++) {
                assertTrue(
                        intervals.get(index - 1).completionSeconds()
                                <= intervals.get(index).startSeconds()
                );
            }
        }
    }

    @Test
    void simulationReportsExactMetricsAndIndependentResourceConcurrency() {
        ExperimentWorkload workload = metricWorkload();
        DiscreteEventKitchenSimulator.SimulationResult result =
                new DiscreteEventKitchenSimulator().run(
                        workload,
                        new ConventionalSchedulingAdapter()
                );

        assertEquals(3, result.completedTaskCount());
        assertEquals(90L, result.makespanSeconds());
        assertEquals(90L, result.resourceBusySeconds(
                KitchenResourceType.GRILL, 0L, 90L
        ));
        assertEquals(0L, result.resourceIdleSeconds(
                KitchenResourceType.GRILL, 0L, 90L
        ));
        assertEquals(50L, result.resourceBusySeconds(
                KitchenResourceType.GRILL, 20L, 70L
        ));
        assertEquals(20L, result.resourceBusySeconds(
                KitchenResourceType.FRYER, 20L, 70L
        ));
        assertEquals(30L, result.resourceIdleSeconds(
                KitchenResourceType.FRYER, 20L, 70L
        ));
        assertEquals(40L, result.resourceBusySeconds(
                KitchenResourceType.FRYER, 0L, 90L
        ));
        assertEquals(50L, result.resourceIdleSeconds(
                KitchenResourceType.FRYER, 0L, 90L
        ));
        assertEquals(
                40.0 / 90.0,
                result.resourceUtilization(
                        KitchenResourceType.FRYER,
                        0L,
                        90L
                ),
                0.0000001
        );

        DiscreteEventKitchenSimulator.TaskInterval fryer =
                result.taskIntervals().stream()
                        .filter(interval -> interval.resource()
                                == KitchenResourceType.FRYER)
                        .findFirst()
                        .orElseThrow();
        assertEquals(0L, fryer.startSeconds());
        assertEquals(40L, fryer.completionSeconds());

        List<DiscreteEventKitchenSimulator.TaskInterval> grill =
                result.taskIntervals().stream()
                        .filter(interval -> interval.resource()
                                == KitchenResourceType.GRILL)
                        .sorted(java.util.Comparator.comparingLong(
                                DiscreteEventKitchenSimulator.TaskInterval
                                        ::startSeconds
                        ))
                        .toList();
        assertEquals(0L, grill.get(0).waitingSeconds());
        assertEquals(60L, grill.get(1).waitingSeconds());
        assertEquals(90L, grill.get(1).completionSeconds());
        assertEquals(90L, result.orderCompletionSeconds()
                .get("METRIC-ORDER-1"));
    }

    @Test
    void overdueExecutionRetainsResourceUntilActualCompletion() {
        ExperimentWorkload workload = overdueWorkload();
        DiscreteEventKitchenSimulator.SimulationResult result =
                new DiscreteEventKitchenSimulator().run(
                        workload,
                        new ProductionSchedulingAdapter(
                                ExperimentalModel.M4_ADAPTIVE_EXECUTION_AWARE,
                                new ExperimentalEstimateState(true)
                        )
                );

        assertEquals(1, result.overdueObservations().size());
        DiscreteEventKitchenSimulator.OverdueObservation overdue =
                result.overdueObservations().get(0);
        assertEquals("OVERDUE-ITEM-1", overdue.orderItemId());
        assertEquals(60L, overdue.observedAtSeconds());
        assertTrue(overdue.resourceStillOccupied());
        assertEquals(120L, result.taskIntervals().get(0)
                .completionSeconds());
        assertEquals(120L, result.makespanSeconds());
    }

    @Test
    void overdueProductionTimelineKeepsResourceAndOrderEtaUnknown() {
        LocalDateTime start = ProductionSchedulingAdapter.toTime(0L);
        SchedulingTask.ExecutionMetadata metadata =
                new SchedulingTask.ExecutionMetadata(
                        1L,
                        1L,
                        2L,
                        3L,
                        1,
                        1L,
                        TaskExecutionStatus.IN_PROGRESS,
                        KitchenResourceType.GRILL,
                        60L,
                        start,
                        start
                );
        ScheduledResourceTask overdue = ScheduledResourceTask.fromSeconds(
                1L,
                2L,
                3L,
                KitchenResourceType.GRILL,
                0L,
                1,
                metadata,
                true
        );
        ResourceScheduleSnapshot snapshot = new ResourceScheduleSnapshot(
                Map.of(KitchenResourceType.GRILL, List.of(overdue)),
                KitchenResourceType.GRILL,
                1
        );

        var timeline = new ResourceTimelineSchedulingServiceImpl().buildTimeline(
                snapshot,
                ProductionSchedulingAdapter.toTime(60L)
        );
        assertTrue(timeline.orderReadyAt().isEmpty());
        assertTrue(timeline.timelinesByResource()
                .get(KitchenResourceType.GRILL)
                .tasks()
                .get(0)
                .endTime() == null);
        assertTrue(timeline.timelinesByResource()
                .get(KitchenResourceType.GRILL)
                .availableAt() == null);
    }

    @Test
    void unrevealedFutureDurationsDoNotChangeEarlierSimulationDecisions() {
        ExperimentWorkload baseline = twoObservationWorkload(120L);
        ExperimentWorkload changed = twoObservationWorkload(3600L);
        DiscreteEventKitchenSimulator simulator =
                new DiscreteEventKitchenSimulator();
        DiscreteEventKitchenSimulator.SimulationResult first = simulator.run(
                baseline,
                new ProductionSchedulingAdapter(
                        ExperimentalModel.M4_ADAPTIVE_EXECUTION_AWARE,
                        new ExperimentalEstimateState(true)
                )
        );
        DiscreteEventKitchenSimulator.SimulationResult second = simulator.run(
                changed,
                new ProductionSchedulingAdapter(
                        ExperimentalModel.M4_ADAPTIVE_EXECUTION_AWARE,
                        new ExperimentalEstimateState(true)
                )
        );

        DiscreteEventKitchenSimulator.TaskInterval firstItem = first
                .taskIntervals().stream()
                .filter(interval -> interval.orderItemId().equals("ITEM-1"))
                .findFirst()
                .orElseThrow();
        DiscreteEventKitchenSimulator.TaskInterval secondItem = second
                .taskIntervals().stream()
                .filter(interval -> interval.orderItemId().equals("ITEM-1"))
                .findFirst()
                .orElseThrow();
        assertEquals(firstItem, secondItem);
        assertEquals(first.dispatchSeconds().get("ITEM-1"),
                second.dispatchSeconds().get("ITEM-1"));
    }

    @Test
    void simultaneousEventsHaveStableOrdering() {
        ExperimentWorkload workload = metricWorkload();
        DiscreteEventKitchenSimulator simulator =
                new DiscreteEventKitchenSimulator();
        DiscreteEventKitchenSimulator.SimulationResult first = simulator.run(
                workload,
                new ConventionalSchedulingAdapter()
        );
        DiscreteEventKitchenSimulator.SimulationResult second = simulator.run(
                workload,
                new ConventionalSchedulingAdapter()
        );

        assertEquals(first.taskIntervals(), second.taskIntervals());
        assertEquals(
                first.orderCompletionSeconds(),
                second.orderCompletionSeconds()
        );
        assertEquals(first.orderStatuses(), second.orderStatuses());
    }

    @Test
    void trackASeparatesWarmupFromMeasuredObservations() {
        ExperimentWorkload workload = WorkloadGenerator.generate(
                configuration().scenario("S8"),
                1001L,
                1,
                2
        );
        PredictionReplayRunner.ReplayResult result =
                new PredictionReplayRunner().run(
                        workload,
                        new ConventionalSchedulingAdapter()
                );

        assertEquals(workload.totalTasks(), result.observations().size());
        assertEquals(
                workload.measuredRows().size(),
                result.measuredObservations().size()
        );
        assertTrue(result.measuredObservations().stream()
                .allMatch(observation -> "MEASURED".equals(
                        observation.cohort()
                )));
    }

    @Test
    void allProductionAdaptersRunASmallDeterministicSimulation() {
        ExperimentWorkload workload = WorkloadGenerator.generate(
                configuration().scenario("S8"),
                1002L,
                1,
                4
        );
        for (ExperimentalModel model : List.of(
                ExperimentalModel.M2_STATIC_RESOURCE_AWARE,
                ExperimentalModel.M3_STATIC_EXECUTION_AWARE,
                ExperimentalModel.M4_ADAPTIVE_EXECUTION_AWARE
        )) {
            ExperimentalEstimateState state = new ExperimentalEstimateState(
                    model == ExperimentalModel.M4_ADAPTIVE_EXECUTION_AWARE
            );
            DiscreteEventKitchenSimulator.SimulationResult result =
                    new DiscreteEventKitchenSimulator().run(
                            workload,
                            new ProductionSchedulingAdapter(model, state)
                    );
            assertEquals(workload.totalTasks(), result.completedTaskCount());
        }
    }

    @Test
    void deterministicPriorityMatchesProductionForZeroWaiting() {
        Order order = new Order();
        order.setStatus(OrderStatus.PENDING);
        order.setTotalPrepTime(10);
        DeterministicPriorityAdapter adapter =
                new DeterministicPriorityAdapter();
        PriorityService production = new PriorityService();

        assertEquals(
                production.calculatePriority(order, 5),
                adapter.calculatePriority(
                        order,
                        5,
                        ProductionSchedulingAdapter.toTime(0L)
                ),
                0.0000001
        );
    }

    @Test
    void deterministicPriorityMatchesProductionAcrossQueueAndResourceInputs()
            throws ReflectiveOperationException {
        Order order = new Order();
        order.setStatus(OrderStatus.PREPARING);
        order.setTotalPrepTime(8);
        setCreatedAt(order, LocalDateTime.of(2026, 1, 1, 0, 0));
        LocalDateTime reference = LocalDateTime.of(2026, 1, 1, 1, 0);
        List<SchedulingTask> tasks = List.of(
                SchedulingTask.fromSeconds(
                        1L, 2L, 3L, 1,
                        KitchenResourceType.GRILL,
                        120L
                ),
                SchedulingTask.fromSeconds(
                        1L, 4L, 5L, 1,
                        KitchenResourceType.FRYER,
                        60L
                )
        );
        Map<KitchenResourceType, ResourceWorkload> workloads = Map.of(
                KitchenResourceType.GRILL,
                ResourceWorkload.fromSeconds(
                        KitchenResourceType.GRILL, 600L, 0.8, 0.9
                ),
                KitchenResourceType.FRYER,
                ResourceWorkload.fromSeconds(
                        KitchenResourceType.FRYER, 120L, 0.2, 0.3
                )
        );
        Optional<ResourceBottleneck> bottleneck = Optional.of(
                ResourceBottleneck.fromSeconds(
                        KitchenResourceType.GRILL, 600L, 0.8, 0.9
                )
        );
        PriorityService production = new PriorityService();
        DeterministicPriorityAdapter deterministic =
                new DeterministicPriorityAdapter();
        for (int queueLoad : List.of(0, 9, 10, 11)) {
            assertEquals(
                    production.calculateExecutionAwarePriority(
                            order, queueLoad, tasks, workloads,
                            bottleneck, reference
                    ),
                    deterministic.calculateExecutionAwarePriority(
                            order, queueLoad, tasks, workloads,
                            bottleneck, reference
                    ),
                    0.0000001
            );
        }

        assertEquals(
                production.calculateExecutionAwarePriority(
                        order, 10, List.of(), Map.of(), Optional.empty(),
                        reference
                ),
                deterministic.calculateExecutionAwarePriority(
                        order, 10, List.of(), Map.of(), Optional.empty(),
                        reference
                ),
                0.0000001
        );
    }

    private static void setCreatedAt(Order order, LocalDateTime createdAt)
            throws ReflectiveOperationException {
        Field field = Order.class.getDeclaredField("createdAt");
        field.setAccessible(true);
        field.set(order, createdAt);
    }

    @Test
    void resultWriterProducesStableFiles(@TempDir Path first,
                                         @TempDir Path second)
            throws IOException {
        ExperimentWorkload workload = twoObservationWorkload();
        PredictionReplayRunner.ReplayResult replay =
                new PredictionReplayRunner().run(
                        workload,
                        new ConventionalSchedulingAdapter()
                );
        DiscreteEventKitchenSimulator.SimulationResult simulation =
                new DiscreteEventKitchenSimulator().run(
                        workload,
                        new ConventionalSchedulingAdapter()
                );
        ExperimentResultWriter writer = new ExperimentResultWriter();
        ExperimentResultWriter.ResultOutput firstOutput = writer.write(
                workload,
                replay,
                simulation,
                first
        );
        ExperimentResultWriter.ResultOutput secondOutput = writer.write(
                workload,
                replay,
                simulation,
                second
        );

        assertEquals(firstOutput.checksums(), secondOutput.checksums());
        assertArrayEquals(
                Files.readAllBytes(first.resolve("task-prediction.csv")),
                Files.readAllBytes(second.resolve("task-prediction.csv"))
        );
        for (String file : List.of(
                "execution-observation.csv",
                "eta-observation.csv",
                "resource-interval.csv",
                "queue-length.csv",
                "run-summary.json",
                "run-manifest.json"
        )) {
            assertTrue(Files.exists(first.resolve(file)));
            assertTrue(firstOutput.checksums().containsKey(file));
        }
        assertFalse(firstOutput.checksums().isEmpty());
    }

    @Test
    void limitedValidationProducesSixteenDeterministicRuns()
            throws IOException {
        WorkloadGenerator.ScenarioConfiguration configuration =
                configuration();
        ExperimentResultWriter writer = new ExperimentResultWriter();
        Path root = Path.of("target", "experiments", "validation");
        Map<String, Map<String, String>> checksums = new java.util.LinkedHashMap<>();
        int runs = 0;

        for (String scenarioId : List.of("S2", "S8")) {
            ExperimentWorkload workload = WorkloadGenerator.generate(
                    configuration.scenario(scenarioId),
                    1001L,
                    0,
                    4
            );
            for (ExperimentalModel model : ExperimentalModel.values()) {
                for (String track : List.of("track-a", "track-b")) {
                    PredictionReplayRunner.ReplayResult replay =
                            new PredictionReplayRunner().run(
                                    workload,
                                    adapter(model)
                            );
                    DiscreteEventKitchenSimulator.SimulationResult simulation =
                            new DiscreteEventKitchenSimulator().run(
                                    workload,
                                    adapter(model)
                            );
                    Path output = root.resolve(scenarioId)
                            .resolve(model.name())
                            .resolve(track);
                    ExperimentResultWriter.ResultOutput result = writer.write(
                            workload,
                            replay,
                            simulation,
                            output
                    );
                    String key = scenarioId + "/" + model.name() + "/" + track;
                    checksums.put(key, result.checksums());
                    assertEquals(workload.totalTasks(), replay.observations().size());
                    assertEquals(workload.totalTasks(), simulation.completedTaskCount());
                    if ("S8".equals(scenarioId)) {
                        assertTrue(replay.observations().stream().allMatch(
                                observation -> observation.absoluteErrorSeconds()
                                        .signum() == 0
                        ));
                    }
                    runs++;
                }
            }
        }

        assertEquals(16, runs);
        assertEquals(16, checksums.size());

        ExperimentWorkload repeatWorkload = WorkloadGenerator.generate(
                configuration.scenario("S2"), 1001L, 0, 4
        );
        ExperimentResultWriter.ResultOutput repeat = writer.write(
                repeatWorkload,
                new PredictionReplayRunner().run(
                        repeatWorkload,
                        adapter(ExperimentalModel.M1_CONVENTIONAL_STATIC)
                ),
                new DiscreteEventKitchenSimulator().run(
                        repeatWorkload,
                        adapter(ExperimentalModel.M1_CONVENTIONAL_STATIC)
                ),
                root.resolve("S2").resolve(
                        ExperimentalModel.M1_CONVENTIONAL_STATIC.name()
                ).resolve("track-a")
        );
        assertEquals(
                checksums.get("S2/M1_CONVENTIONAL_STATIC/track-a"),
                repeat.checksums()
        );
    }

    private ExperimentWorkload twoObservationWorkload() {
        return twoObservationWorkload(120L);
    }

    private ExperimentWorkload twoObservationWorkload(long secondActual) {
        ExperimentWorkload.FoodCatalogEntry catalogEntry =
                new ExperimentWorkload.FoodCatalogEntry(
                        "E3-GRILL-01",
                        "E3 Grill",
                        FoodCategory.MAIN,
                        ItemType.COOKED,
                        KitchenResourceType.GRILL,
                        300,
                        5
                );
        List<ExperimentWorkload.WorkloadRow> rows = List.of(
                row("ORDER-1", "ITEM-1", 0L, 60L),
                row("ORDER-2", "ITEM-2", 1L, secondActual)
        );
        return workload(
                List.of(catalogEntry),
                rows,
                0,
                2,
                "e3-test-1"
        );
    }

    private ExperimentWorkload fourObservationWorkload() {
        ExperimentWorkload.FoodCatalogEntry catalogEntry =
                new ExperimentWorkload.FoodCatalogEntry(
                        "E3-GRILL-01",
                        "E3 Grill",
                        FoodCategory.MAIN,
                        ItemType.COOKED,
                        KitchenResourceType.GRILL,
                        300,
                        5
                );
        List<ExperimentWorkload.WorkloadRow> rows = List.of(
                row("ORDER-1", "ITEM-1", 0L, 60L),
                row("ORDER-2", "ITEM-2", 1L, 120L),
                row("ORDER-3", "ITEM-3", 2L, 250L),
                row("ORDER-4", "ITEM-4", 3L, 220L)
        );
        return workload(
                List.of(catalogEntry),
                rows,
                0,
                4,
                "e3-test-four"
        );
    }

    private ExperimentWorkload metricWorkload() {
        List<ExperimentWorkload.FoodCatalogEntry> catalog = List.of(
                catalog("METRIC-GRILL-60", "Metric Grill 60",
                        KitchenResourceType.GRILL, 60, 1),
                catalog("METRIC-GRILL-30", "Metric Grill 30",
                        KitchenResourceType.GRILL, 60, 1),
                catalog("METRIC-FRYER-40", "Metric Fryer 40",
                        KitchenResourceType.FRYER, 60, 1)
        );
        List<ExperimentWorkload.WorkloadRow> rows = List.of(
                row("METRIC-ORDER-1", "METRIC-ITEM-1", "METRIC-GRILL-60",
                        KitchenResourceType.GRILL, 0L, 60L, 60),
                row("METRIC-ORDER-1", "METRIC-ITEM-2", "METRIC-GRILL-30",
                        KitchenResourceType.GRILL, 0L, 30L, 60),
                row("METRIC-ORDER-2", "METRIC-ITEM-3", "METRIC-FRYER-40",
                        KitchenResourceType.FRYER, 0L, 40L, 60)
        );
        return workload(catalog, rows, 0, 2, "e3-metric");
    }

    private ExperimentWorkload overdueWorkload() {
        ExperimentWorkload.FoodCatalogEntry catalogEntry = catalog(
                "OVERDUE-GRILL-01",
                "Overdue Grill",
                KitchenResourceType.GRILL,
                60,
                1
        );
        List<ExperimentWorkload.WorkloadRow> rows = List.of(
                row("OVERDUE-ORDER-1", "OVERDUE-ITEM-1",
                        "OVERDUE-GRILL-01", KitchenResourceType.GRILL,
                        0L, 120L, 60)
        );
        return workload(
                List.of(catalogEntry),
                rows,
                0,
                1,
                "e3-overdue"
        );
    }

    private ExperimentWorkload workload(
            List<ExperimentWorkload.FoodCatalogEntry> catalog,
            List<ExperimentWorkload.WorkloadRow> rows,
            int warmupOrders,
            int measuredOrders,
            String traceId
    ) {
        return new ExperimentWorkload(
                "phase-e3",
                "E3",
                traceId,
                1L,
                "446cfd3",
                "e2-v1",
                warmupOrders,
                measuredOrders,
                parameters(),
                catalog,
                rows
        );
    }

    private ExperimentWorkload.FoodCatalogEntry catalog(
            String foodItemId,
            String name,
            KitchenResourceType resource,
            int initialEstimateSeconds,
            int preparationMinutes
    ) {
        return new ExperimentWorkload.FoodCatalogEntry(
                foodItemId,
                name,
                FoodCategory.MAIN,
                ItemType.COOKED,
                resource,
                initialEstimateSeconds,
                preparationMinutes
        );
    }

    private ExperimentWorkload.ScenarioParameters parameters() {
        return new ExperimentWorkload.ScenarioParameters(
                "E3 test",
                1.0,
                null,
                0.0,
                0.0,
                1.0,
                0.0,
                0.0,
                "default",
                "balanced",
                "exact",
                100,
                Map.of(
                        "GRILL", 0.25,
                        "FRYER", 0.25,
                        "BEVERAGE", 0.25,
                        "PREPARATION", 0.25
                )
        );
    }

    private WorkloadGenerator.ScenarioConfiguration configuration() {
        try {
            return WorkloadGenerator.loadDefaultConfiguration();
        } catch (IOException exception) {
            throw new AssertionError("Unable to load E2 configuration", exception);
        }
    }

    private ExperimentWorkload.WorkloadRow row(
            String orderId,
            String itemId,
            long arrival,
            long actual
    ) {
        return new ExperimentWorkload.WorkloadRow(
                "phase-e3",
                "E3",
                "e3-test-1",
                1L,
                "MEASURED",
                orderId,
                itemId,
                "E3-GRILL-01",
                FoodCategory.MAIN,
                ItemType.COOKED,
                KitchenResourceType.GRILL,
                1,
                arrival,
                arrival,
                300,
                300,
                actual,
                BigDecimal.valueOf(actual),
                false,
                false,
                "PENDING",
                5,
                arrival,
                1
        );
    }

    private ExperimentWorkload.WorkloadRow row(
            String orderId,
            String itemId,
            String foodItemId,
            KitchenResourceType resource,
            long arrival,
            long actual,
            int initialEstimateSeconds
    ) {
        return row(
                orderId,
                itemId,
                foodItemId,
                resource,
                arrival,
                actual,
                initialEstimateSeconds,
                1
        );
    }

    private ExperimentWorkload.WorkloadRow row(
            String orderId,
            String itemId,
            String foodItemId,
            KitchenResourceType resource,
            long arrival,
            long actual,
            int initialEstimateSeconds,
            int quantity
    ) {
        return new ExperimentWorkload.WorkloadRow(
                "phase-e3",
                "E3",
                "e3-custom",
                1L,
                "MEASURED",
                orderId,
                itemId,
                foodItemId,
                FoodCategory.MAIN,
                ItemType.COOKED,
                resource,
                quantity,
                arrival,
                arrival,
                initialEstimateSeconds,
                Math.multiplyExact(
                        (long) initialEstimateSeconds,
                        quantity
                ),
                actual,
                BigDecimal.valueOf(actual)
                        .divide(BigDecimal.valueOf(quantity), 6,
                                java.math.RoundingMode.HALF_UP),
                false,
                false,
                "PENDING",
                Math.max(1, (initialEstimateSeconds / 60) * quantity),
                arrival,
                1
        );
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

    private ExperimentWorkload.SchedulingInput toInput(
            ExperimentWorkload.WorkloadRow row
    ) {
        return new ExperimentWorkload.SchedulingInput(
                row.experimentId(), row.scenarioId(), row.traceId(), row.seed(),
                row.cohort(), row.orderId(), row.orderItemId(), row.foodItemId(),
                row.foodCategory(), row.itemType(), row.resource(), row.quantity(),
                row.arrivalSeconds(), row.eligibilitySeconds(),
                row.initialPerItemEstimateSeconds(),
                row.initialTotalPredictionSeconds(), row.scenarioChangePoint(),
                row.arrivalBurst(), row.priorityStatus(),
                row.priorityTotalPrepTimeMinutes(), row.priorityCreatedSeconds(),
                row.orderItemCount()
        );
    }
}
