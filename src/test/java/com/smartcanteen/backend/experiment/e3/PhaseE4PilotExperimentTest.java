package com.smartcanteen.backend.experiment.e3;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartcanteen.backend.entity.KitchenResourceType;
import com.smartcanteen.backend.experiment.ExperimentWorkload;
import com.smartcanteen.backend.experiment.WorkloadGenerator;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Explicit opt-in database-free E4 execution for pilot or main stages. */
class PhaseE4PilotExperimentTest {

    private static final Path DEFAULT_OUTPUT_ROOT = Path.of(
            "target", "experiments", "results", "pilot"
    );
    @Test
    void preparationMetricsUseMeasuredObservationDenominator() {
        RunSummary summary = new RunSummary(
                "S8",
                1L,
                "trace",
                ExperimentalModel.M1_CONVENTIONAL_STATIC.name(),
                "TRACK_A",
                "checksum",
                2,
                List.of(
                        new ErrorValue(
                                BigDecimal.valueOf(2L),
                                BigDecimal.valueOf(2L)
                        ),
                        new ErrorValue(
                                BigDecimal.valueOf(-4L),
                                BigDecimal.valueOf(4L)
                        )
                ),
                null,
                null,
                null,
                null,
                null,
                Map.of()
        );

        assertEquals(3.0, summary.preparationMae(), 0.0000001);
        assertEquals(Math.sqrt(10.0), summary.preparationRmse(), 0.0000001);
        assertEquals(-1.0, summary.meanSignedError(), 0.0000001);
        assertEquals(2.0, summary.medianAbsoluteError(), 0.0000001);
        assertEquals(4.0, summary.p95AbsoluteError(), 0.0000001);
    }

    @Test
    void taskReadyErrorsAreNotReportedAsOrderEta() throws IOException {
        WorkloadGenerator.ScenarioConfiguration configuration =
                WorkloadGenerator.loadDefaultConfiguration();
        ExperimentWorkload workload = WorkloadGenerator.generate(
                configuration.scenario("S8"),
                9999L,
                1,
                2
        );
        ExperimentalModelAdapter adapter = new ConventionalSchedulingAdapter();
        PredictionReplayRunner.ReplayResult replay =
                new PredictionReplayRunner().run(workload, adapter);
        DiscreteEventKitchenSimulator.SimulationResult simulation =
                new DiscreteEventKitchenSimulator().run(
                        workload,
                        new ConventionalSchedulingAdapter()
                );

        RunSummary summary = trackBSummary(
                workload,
                ExperimentalModel.M1_CONVENTIONAL_STATIC,
                replay,
                simulation,
                "checksum",
                Map.of()
        );

        assertNull(summary.etaErrors());
        assertNull(summary.etaMae());
        assertNull(summary.etaCoverage());
    }

    @Test
    void orderEtaCapturesMultiTaskCompletionAndExactErrors() throws IOException {
        WorkloadGenerator.ScenarioConfiguration configuration =
                WorkloadGenerator.loadDefaultConfiguration();
        ExperimentWorkload workload = WorkloadGenerator.generate(
                configuration.scenario("S8"), 1001L, 0, 40
        );
        Map<String, List<ExperimentWorkload.WorkloadRow>> byOrder =
                new LinkedHashMap<>();
        for (ExperimentWorkload.WorkloadRow row : workload.rows()) {
            byOrder.computeIfAbsent(row.orderId(), ignored -> new ArrayList<>())
                    .add(row);
        }
        String multiTaskOrder = byOrder.entrySet().stream()
                .filter(entry -> entry.getValue().size() > 1)
                .filter(entry -> entry.getValue().stream()
                        .map(ExperimentWorkload.WorkloadRow::resource)
                        .distinct().count() > 1)
                .map(Map.Entry::getKey)
                .findFirst()
                .orElseThrow();
        DiscreteEventKitchenSimulator.SimulationResult simulation =
                new DiscreteEventKitchenSimulator().run(
                        workload,
                        new ProductionSchedulingAdapter(
                                ExperimentalModel.M2_STATIC_RESOURCE_AWARE,
                                new ExperimentalEstimateState(false)
                        )
                );
        List<OrderEtaObservation> observations = simulation
                .orderEtaObservations().stream()
                .filter(value -> value.orderId().equals(multiTaskOrder))
                .toList();
        assertTrue(observations.stream().anyMatch(value ->
                value.checkpoint() == OrderEtaObservation.Checkpoint.ORDER_ARRIVAL));
        assertTrue(observations.stream().anyMatch(value ->
                value.checkpoint() == OrderEtaObservation.Checkpoint.FIRST_DISPATCH));
        assertTrue(observations.stream().anyMatch(value ->
                value.checkpoint() == OrderEtaObservation.Checkpoint.FIRST_START));
        assertTrue(observations.stream().anyMatch(value ->
                value.checkpoint() == OrderEtaObservation.Checkpoint.NON_FINAL_COMPLETION));
        assertTrue(observations.stream().allMatch(value ->
                value.actualOrderCompletionSeconds() != null));
        assertTrue(observations.stream().allMatch(value ->
                value.signedErrorSeconds() == null
                        || value.signedErrorSeconds()
                        == value.actualOrderCompletionSeconds()
                        - value.predictedOrderReadySeconds()));
    }

    @Test
    void etaMetricsPreserveUnavailableForecastsAndCoverageDenominator() {
        OrderEtaObservation availableOne = new OrderEtaObservation(
                "S", 1L, ExperimentalModel.M2_STATIC_RESOURCE_AWARE, "T",
                "O1", "MEASURED", OrderEtaObservation.Checkpoint.ORDER_ARRIVAL,
                1, 0L, 100L, 110L, true, null, 10L, 10L
        );
        OrderEtaObservation availableTwo = new OrderEtaObservation(
                "S", 1L, ExperimentalModel.M2_STATIC_RESOURCE_AWARE, "T",
                "O2", "MEASURED", OrderEtaObservation.Checkpoint.ORDER_ARRIVAL,
                1, 0L, 200L, 180L, true, null, -20L, 20L
        );
        OrderEtaObservation unavailable = new OrderEtaObservation(
                "S", 1L, ExperimentalModel.M2_STATIC_RESOURCE_AWARE, "T",
                "O3", "MEASURED", OrderEtaObservation.Checkpoint.ORDER_ARRIVAL,
                1, 0L, null, 150L, false,
                "OVERDUE_RESOURCE_OCCUPANCY", null, null
        );
        EtaMetrics.CheckpointMetrics metrics = EtaMetrics.forCheckpoint(
                List.of(availableOne, availableTwo, unavailable),
                OrderEtaObservation.Checkpoint.ORDER_ARRIVAL,
                "MEASURED"
        );
        assertEquals(3, metrics.eligibleForecasts());
        assertEquals(2, metrics.availableForecasts());
        assertEquals(15.0, metrics.maeSeconds(), 0.0000001);
        assertEquals(Math.sqrt(250.0), metrics.rmseSeconds(), 0.0000001);
        assertEquals(-5.0, metrics.meanSignedErrorSeconds(), 0.0000001);
        assertEquals(10.0, metrics.medianAbsoluteErrorSeconds(), 0.0000001);
        assertEquals(20.0, metrics.p95AbsoluteErrorSeconds(), 0.0000001);
        assertEquals(2.0 / 3.0, metrics.coverage(), 0.0000001);
    }

    @Test
    void frozenForecastRemainsImmutableAndUnknownEtaHasNoError() {
        OrderEtaObservation frozen = new OrderEtaObservation(
                "S", 1L, ExperimentalModel.M3_STATIC_EXECUTION_AWARE, "T",
                "O1", "MEASURED", OrderEtaObservation.Checkpoint.FIRST_START,
                1, 20L, 100L, null, true, null, null, null
        );
        OrderEtaObservation completed = frozen.withActualCompletion(140L);
        assertEquals(100L, completed.predictedOrderReadySeconds());
        assertEquals(140L, completed.actualOrderCompletionSeconds());
        assertEquals(40L, completed.signedErrorSeconds());
        OrderEtaObservation unknown = new OrderEtaObservation(
                "S", 1L, ExperimentalModel.M3_STATIC_EXECUTION_AWARE, "T",
                "O2", "MEASURED", OrderEtaObservation.Checkpoint.FIRST_START,
                1, 20L, null, 140L, false,
                "OVERDUE_RESOURCE_OCCUPANCY", null, null
        );
        assertNull(unknown.signedErrorSeconds());
    }

    @Test
    void timeWeightedQueueMeanUsesVirtualTimeIntervals() {
        List<DiscreteEventKitchenSimulator.QueueObservation> values = List.of(
                new DiscreteEventKitchenSimulator.QueueObservation(
                        0L, KitchenResourceType.GRILL, 0
                ),
                new DiscreteEventKitchenSimulator.QueueObservation(
                        2L, KitchenResourceType.GRILL, 2
                ),
                new DiscreteEventKitchenSimulator.QueueObservation(
                        5L, KitchenResourceType.GRILL, 4
                )
        );
        assertEquals(
                2.0,
                EtaMetrics.eventObservationMean(
                        values, KitchenResourceType.GRILL, 0L, 10L
                ),
                0.0000001
        );
        assertEquals(
                2.6,
                EtaMetrics.timeWeightedMean(
                        values, KitchenResourceType.GRILL, 0L, 10L
                ),
                0.0000001
        );
    }

    @Test
    void instrumentationLeavesOperationalSimulationDeterministic()
            throws IOException {
        ExperimentWorkload workload = WorkloadGenerator.generate(
                WorkloadGenerator.loadDefaultConfiguration().scenario("S2"),
                1001L,
                0,
                12
        );
        DiscreteEventKitchenSimulator.SimulationResult first =
                new DiscreteEventKitchenSimulator().run(
                        workload,
                        new ProductionSchedulingAdapter(
                                ExperimentalModel.M3_STATIC_EXECUTION_AWARE,
                                new ExperimentalEstimateState(false)
                        )
                );
        DiscreteEventKitchenSimulator.SimulationResult second =
                new DiscreteEventKitchenSimulator().run(
                        workload,
                        new ProductionSchedulingAdapter(
                                ExperimentalModel.M3_STATIC_EXECUTION_AWARE,
                                new ExperimentalEstimateState(false)
                        )
                );
        assertEquals(first.taskIntervals(), second.taskIntervals());
        assertEquals(first.orderCompletionSeconds(), second.orderCompletionSeconds());
        assertEquals(first.dispatchSeconds(), second.dispatchSeconds());
        assertEquals(first.orderEtaObservations(), second.orderEtaObservations());
    }

    @Test
    void trackAWriterDoesNotCreateOrderEtaObservations(@TempDir Path directory)
            throws IOException {
        ExperimentWorkload workload = WorkloadGenerator.generate(
                WorkloadGenerator.loadDefaultConfiguration().scenario("S8"),
                1001L,
                0,
                2
        );
        PredictionReplayRunner.ReplayResult replay = new PredictionReplayRunner()
                .run(workload, new ConventionalSchedulingAdapter());
        DiscreteEventKitchenSimulator.SimulationResult simulation =
                new DiscreteEventKitchenSimulator().run(
                        workload,
                        new ConventionalSchedulingAdapter()
                );
        new ExperimentResultWriter().write(workload, replay, simulation, directory);
        assertTrue(Files.notExists(directory.resolve("order-eta-observation.csv")));
        assertTrue(Files.notExists(directory.resolve("order-eta-metrics.csv")));
    }

    @Test
    void executeConfiguredStageWhenExplicitlyRequested() throws IOException {
        Assumptions.assumeTrue(
                Boolean.getBoolean("phase.e4.runPilot")
                        || Boolean.getBoolean("phase.e4.runMain")
                        || Boolean.getBoolean("phase.e4.runStress"),
                "Pass an explicit phase.e4.runPilot, runMain or runStress flag"
        );

        WorkloadGenerator.ScenarioConfiguration configuration =
                WorkloadGenerator.loadDefaultConfiguration();
        boolean main = Boolean.getBoolean("phase.e4.runMain");
        boolean stress = Boolean.getBoolean("phase.e4.runStress");
        if (main && stress) {
            throw new IllegalArgumentException(
                    "Select exactly one formal stage"
            );
        }
        WorkloadGenerator.StageDefinition stage = main
                ? configuration.main()
                : stress ? configuration.stress() : configuration.pilot();
        String stageName = main ? "main" : stress ? "stress" : "pilot";
        RuntimeProvenance.Snapshot provenance = RuntimeProvenance.capture();
        if ((main || stress)
                && !Boolean.getBoolean("phase.e4.allowUncommitted")) {
            RuntimeProvenance.requireCommitted(provenance);
        }
        List<String> selectedScenarios = selectedScenarios(configuration);
        List<Long> selectedSeeds = selectedSeeds(stage);
        int availableWorkloads = selectedScenarios.size() * selectedSeeds.size();
        int workloadLimit = Integer.getInteger(
                "phase.e4.workloadLimit", availableWorkloads
        );
        assertTrue(workloadLimit > 0 && workloadLimit <= availableWorkloads);
        long generationStarted = System.nanoTime();
        List<ExperimentWorkload> workloads = generateStage(
                configuration,
                stage,
                selectedScenarios,
                selectedSeeds,
                workloadLimit
        );
        long workloadGenerationNanos = System.nanoTime() - generationStarted;
        int expectedStageWorkloads = stage.scenarios().size()
                * stage.seeds().size();
        assertTrue(workloads.size() <= expectedStageWorkloads);
        if (selectedScenarios.size() == stage.scenarios().size()
                && selectedSeeds.size() == stage.seeds().size()
                && workloadLimit == expectedStageWorkloads) {
            assertEquals(expectedStageWorkloads, workloads.size());
        }
        int modelLimit = Integer.getInteger(
                "phase.e4.modelLimit", ExperimentalModel.values().length
        );
        assertTrue(modelLimit > 0 && modelLimit <= ExperimentalModel.values().length);
        List<ExperimentWorkload> selectedWorkloads = workloads;
        List<ExperimentalModel> selectedModels = selectedModels(modelLimit);

        Path outputRoot = outputRoot();
        Files.createDirectories(outputRoot);
        List<RunSummary> summaries = new ArrayList<>();
        Map<String, String> workloadChecksums = new LinkedHashMap<>();
        ExperimentResultWriter writer = new ExperimentResultWriter();

        for (ExperimentWorkload workload : selectedWorkloads) {
            String workloadChecksum = workloadChecksum(workload);
            workloadChecksums.put(workload.traceId(), workloadChecksum);
            for (ExperimentalModel model : selectedModels) {
                TimingRecorder replayTiming = new TimingRecorder();
                long serializationStarted = System.nanoTime();
                PredictionReplayRunner.ReplayResult replay =
                        new PredictionReplayRunner().run(
                                workload,
                                new MeasuredExperimentalModelAdapter(
                                        adapter(model), replayTiming
                                )
                        );
                long replaySerializationNanos = System.nanoTime()
                        - serializationStarted;
                TimingRecorder simulationTiming = new TimingRecorder();
                DiscreteEventKitchenSimulator.SimulationResult simulation =
                        new DiscreteEventKitchenSimulator().run(
                                workload,
                                new MeasuredExperimentalModelAdapter(
                                        adapter(model), simulationTiming
                                )
                        );
                verifySimulation(workload, simulation);

                Path output = outputRoot.resolve(workload.scenarioId())
                        .resolve(Long.toString(workload.seed()))
                        .resolve(model.name()).resolve("TRACK_A");
                refuseSilentOverwrite(output);
                long trackAWriteStarted = System.nanoTime();
                ExperimentResultWriter.ResultOutput trackAFiles = writer.write(
                        workload,
                        replay,
                        simulation,
                        output,
                        List.of(),
                        stageName
                );
                ScalabilityMeasurementWriter.write(
                        output,
                        workload,
                        model,
                        "TRACK_A",
                        stageName,
                        provenance,
                        replayTiming.snapshot(),
                        workloadGenerationNanos,
                        replaySerializationNanos
                                + (System.nanoTime() - trackAWriteStarted)
                );
                summaries.add(trackASummary(
                        workload,
                        model,
                        replay,
                        simulation,
                        workloadChecksum,
                        trackAFiles.checksums()
                ));
                Path trackBOutput = output.getParent().resolve("TRACK_B");
                refuseSilentOverwrite(trackBOutput);
                long trackBWriteStarted = System.nanoTime();
                ExperimentResultWriter.ResultOutput trackBFiles = writer.write(
                        workload,
                        replay,
                        simulation,
                        trackBOutput,
                        simulation.orderEtaObservations(),
                        stageName
                );
                ScalabilityMeasurementWriter.write(
                        trackBOutput,
                        workload,
                        model,
                        "TRACK_B",
                        stageName,
                        provenance,
                        simulationTiming.snapshot(),
                        workloadGenerationNanos,
                        System.nanoTime() - trackBWriteStarted
                );
                summaries.add(trackBSummary(
                        workload,
                        model,
                        replay,
                        simulation,
                        workloadChecksum,
                        trackBFiles.checksums()
                ));

                if ("S8".equals(workload.scenarioId())) {
                    assertEquals(0.0, summaries.get(summaries.size() - 2)
                            .preparationMae(), 0.0000001);
                    assertEquals(0.0, summaries.get(summaries.size() - 2)
                            .preparationRmse(), 0.0000001);
                    assertEquals(0.0, summaries.get(summaries.size() - 1)
                            .preparationMae(), 0.0000001);
                    assertEquals(0.0, summaries.get(summaries.size() - 1)
                            .preparationRmse(), 0.0000001);
                }
            }
        }

        assertEquals(
                workloadLimit * selectedModels.size() * 2,
                summaries.size()
        );
        writeSummaryFiles(
                outputRoot,
                summaries,
                workloadChecksums,
                stageName,
                stage
        );
        String summaryName = stageName + "-summary.csv";
        assertEquals(
                summaries.size(),
                Files.readAllLines(outputRoot.resolve(summaryName))
                        .size() - 1
        );
    }

    private List<ExperimentWorkload> generateStage(
            WorkloadGenerator.ScenarioConfiguration configuration,
            WorkloadGenerator.StageDefinition stage,
            List<String> selectedScenarios,
            List<Long> selectedSeeds,
            int workloadLimit
    ) {
        List<ExperimentWorkload> result = new ArrayList<>();
        for (String scenarioId : stage.scenarios()) {
            if (!selectedScenarios.contains(scenarioId)) {
                continue;
            }
            for (Long seed : stage.seeds()) {
                if (!selectedSeeds.contains(seed)) {
                    continue;
                }
                result.add(WorkloadGenerator.generate(
                        configuration.scenario(scenarioId),
                        seed,
                        stage.warmupOrders(),
                        stage.measuredOrders()
                ));
                if (result.size() == workloadLimit) {
                    return List.copyOf(result);
                }
            }
        }
        return List.copyOf(result);
    }

    private List<String> selectedScenarios(
            WorkloadGenerator.ScenarioConfiguration configuration
    ) {
        String value = System.getProperty("phase.e4.scenarios", "");
        return value.isBlank()
                ? configuration.scenarios().stream()
                .map(WorkloadGenerator.ScenarioDefinition::id)
                .toList()
                : java.util.Arrays.stream(value.split(","))
                .map(String::trim)
                .filter(candidate -> !candidate.isBlank())
                .toList();
    }

    private List<Long> selectedSeeds(WorkloadGenerator.StageDefinition stage) {
        String value = System.getProperty("phase.e4.seeds", "");
        return value.isBlank()
                ? stage.seeds()
                : java.util.Arrays.stream(value.split(","))
                .map(String::trim)
                .map(Long::parseLong)
                .toList();
    }

    private List<ExperimentalModel> selectedModels(int modelLimit) {
        String value = System.getProperty("phase.e4.models", "");
        List<ExperimentalModel> models = value.isBlank()
                ? List.of(ExperimentalModel.values())
                : java.util.Arrays.stream(value.split(","))
                .map(String::trim)
                .filter(candidate -> !candidate.isBlank())
                .map(this::parseModel)
                .toList();
        assertTrue(!models.isEmpty());
        assertTrue(models.size() <= modelLimit);
        return models;
    }

    private ExperimentalModel parseModel(String value) {
        return switch (value.toUpperCase(java.util.Locale.ROOT)) {
            case "M1", "M1_CONVENTIONAL_STATIC" ->
                    ExperimentalModel.M1_CONVENTIONAL_STATIC;
            case "M2", "M2_STATIC_RESOURCE_AWARE" ->
                    ExperimentalModel.M2_STATIC_RESOURCE_AWARE;
            case "M3", "M3_STATIC_EXECUTION_AWARE" ->
                    ExperimentalModel.M3_STATIC_EXECUTION_AWARE;
            case "M4", "M4_ADAPTIVE_EXECUTION_AWARE" ->
                    ExperimentalModel.M4_ADAPTIVE_EXECUTION_AWARE;
            default -> throw new IllegalArgumentException(
                    "Unknown experimental model " + value
            );
        };
    }

    private void refuseSilentOverwrite(Path output) {
        if (Files.exists(output.resolve("run-manifest.json"))
                && !Boolean.getBoolean("phase.e4.allowOverwrite")) {
            throw new IllegalStateException(
                    "Output already exists. Set -Dphase.e4.allowOverwrite=true "
                            + "to replace " + output
            );
        }
    }

    private Path outputRoot() {
        return Path.of(System.getProperty(
                "phase.e4.outputRoot",
                DEFAULT_OUTPUT_ROOT.toString()
        ));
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

    private void verifySimulation(
            ExperimentWorkload workload,
            DiscreteEventKitchenSimulator.SimulationResult simulation
    ) {
        assertEquals(workload.totalTasks(), simulation.completedTaskCount());
        assertEquals(workload.totalTasks(), simulation.taskIntervals().size());
        Map<KitchenResourceType, List<DiscreteEventKitchenSimulator.TaskInterval>>
                byResource = new EnumMap<>(KitchenResourceType.class);
        for (DiscreteEventKitchenSimulator.TaskInterval interval
                : simulation.taskIntervals()) {
            byResource.computeIfAbsent(
                    interval.resource(),
                    ignored -> new ArrayList<>()
            ).add(interval);
        }
        for (List<DiscreteEventKitchenSimulator.TaskInterval> intervals
                : byResource.values()) {
            intervals.sort(Comparator.comparingLong(
                    DiscreteEventKitchenSimulator.TaskInterval::startSeconds
            ));
            for (int index = 1; index < intervals.size(); index++) {
                assertTrue(
                        intervals.get(index - 1).completionSeconds()
                                <= intervals.get(index).startSeconds()
                );
            }
        }
    }

    private RunSummary trackASummary(
            ExperimentWorkload workload,
            ExperimentalModel model,
            PredictionReplayRunner.ReplayResult replay,
            DiscreteEventKitchenSimulator.SimulationResult simulation,
            String workloadChecksum,
            Map<String, String> checksums
    ) {
        List<ErrorValue> errors = replay.measuredObservations().stream()
                .map(observation -> new ErrorValue(
                        observation.signedErrorSeconds(),
                        observation.absoluteErrorSeconds()
                ))
                .toList();
        return new RunSummary(
                workload.scenarioId(),
                workload.seed(),
                workload.traceId(),
                model.name(),
                "TRACK_A",
                workloadChecksum,
                errors.size(),
                errors,
                null,
                null,
                null,
                null,
                null,
                checksums
        );
    }

    private RunSummary trackBSummary(
            ExperimentWorkload workload,
            ExperimentalModel model,
            PredictionReplayRunner.ReplayResult replay,
            DiscreteEventKitchenSimulator.SimulationResult simulation,
            String workloadChecksum,
            Map<String, String> checksums
    ) {
        Map<String, ExperimentWorkload.WorkloadRow> rows = new LinkedHashMap<>();
        for (ExperimentWorkload.WorkloadRow row : workload.rows()) {
            rows.put(row.orderItemId(), row);
        }
        List<ErrorValue> errors = simulation.taskIntervals().stream()
                .filter(interval -> "MEASURED".equals(
                        rows.get(interval.orderItemId()).cohort()
                ))
                .map(interval -> {
                    BigDecimal signed = BigDecimal.valueOf(
                            interval.actualSeconds()
                    ).subtract(BigDecimal.valueOf(interval.predictedSeconds()));
                    return new ErrorValue(signed, signed.abs());
                })
                .toList();
        double averageWaiting = errors.isEmpty()
                ? 0.0
                : simulation.taskIntervals().stream()
                .filter(interval -> "MEASURED".equals(
                        rows.get(interval.orderItemId()).cohort()
                ))
                .mapToLong(DiscreteEventKitchenSimulator.TaskInterval
                        ::waitingSeconds)
                .average()
                .orElse(0.0);
        double averageOrderCompletion = measuredOrderCompletionAverage(
                workload,
                simulation
        );
        Map<String, Double> utilization = new LinkedHashMap<>();
        Map<String, Double> resourceWaiting = new LinkedHashMap<>();
        long makespan = simulation.makespanSeconds();
        for (KitchenResourceType resource : KitchenResourceType.values()) {
            utilization.put(
                    resource.name(),
                    simulation.resourceUtilization(resource, 0L, makespan)
            );
            resourceWaiting.put(
                    resource.name(),
                    simulation.taskIntervals().stream()
                            .filter(interval -> interval.resource() == resource)
                            .filter(interval -> "MEASURED".equals(
                                    rows.get(interval.orderItemId()).cohort()
                            ))
                            .mapToLong(DiscreteEventKitchenSimulator.TaskInterval
                                    ::waitingSeconds)
                            .average()
                            .orElse(0.0)
            );
        }
        double queueMean = simulation.queueObservations().stream()
                .mapToInt(DiscreteEventKitchenSimulator.QueueObservation
                        ::queueLength)
                .average()
                .orElse(0.0);
        return new RunSummary(
                workload.scenarioId(),
                workload.seed(),
                workload.traceId(),
                model.name(),
                "TRACK_B",
                workloadChecksum,
                errors.size(),
                errors,
                null,
                averageWaiting,
                averageOrderCompletion,
                utilization,
                resourceWaiting,
                checksums,
                (double) simulation.makespanSeconds(),
                queueMean
        );
    }

    private double measuredOrderCompletionAverage(
            ExperimentWorkload workload,
            DiscreteEventKitchenSimulator.SimulationResult simulation
    ) {
        Map<String, Long> arrival = new LinkedHashMap<>();
        Map<String, String> cohort = new LinkedHashMap<>();
        for (ExperimentWorkload.WorkloadRow row : workload.rows()) {
            arrival.merge(row.orderId(), row.arrivalSeconds(), Math::min);
            cohort.put(row.orderId(), row.cohort());
        }
        return simulation.orderCompletionSeconds().entrySet().stream()
                .filter(entry -> "MEASURED".equals(cohort.get(entry.getKey())))
                .mapToLong(entry -> entry.getValue() - arrival.get(entry.getKey()))
                .average()
                .orElse(0.0);
    }

    private void writeSummaryFiles(
            Path outputRoot,
            List<RunSummary> summaries,
            Map<String, String> workloadChecksums,
            String stageName,
            WorkloadGenerator.StageDefinition stage
    ) throws IOException {
        Path summaryPath = outputRoot.resolve(stageName + "-summary.csv");
        StringBuilder csv = new StringBuilder();
        appendRow(csv,
                "scenario_id", "seed", "trace_id", "model", "track",
                "workload_checksum", "measured_observations",
                "preparation_mae_seconds", "preparation_rmse_seconds",
                "preparation_mean_signed_error_seconds",
                "preparation_median_absolute_error_seconds",
                "preparation_p95_absolute_error_seconds",
                "eta_mae_seconds", "eta_coverage",
                "average_task_waiting_seconds",
                "average_order_completion_seconds", "makespan_seconds",
                "resource_utilization", "resource_waiting_seconds",
                "queue_length_mean", "output_checksums"
        );
        for (RunSummary summary : summaries) {
            appendRow(csv,
                    summary.scenarioId(),
                    Long.toString(summary.seed()),
                    summary.traceId(),
                    summary.model(),
                    summary.track(),
                    summary.workloadChecksum(),
                    Integer.toString(summary.measuredObservations()),
                    format(summary.preparationMae()),
                    format(summary.preparationRmse()),
                    format(summary.meanSignedError()),
                    format(summary.medianAbsoluteError()),
                    format(summary.p95AbsoluteError()),
                    format(summary.etaMae()),
                    format(summary.etaCoverage()),
                    format(summary.averageTaskWaitingSeconds()),
                    format(summary.averageOrderCompletionSeconds()),
                    format(summary.makespanSeconds()),
                    json(summary.resourceUtilization()),
                    json(summary.resourceWaitingSeconds()),
                    format(summary.queueLengthMean()),
                    json(summary.checksums())
            );
        }
        Files.writeString(summaryPath, csv.toString(), StandardCharsets.UTF_8);

        Map<String, Object> manifest = new LinkedHashMap<>();
        RuntimeProvenance.Snapshot provenance = RuntimeProvenance.current();
        manifest.put("schemaVersion", "e4-v2");
        manifest.put("stage", stageName);
        manifest.put("sourceCommit", provenance.sourceCommit());
        manifest.put("sourceState", provenance.sourceState());
        manifest.put("sourceStatus", provenance.statusOutput());
        manifest.put("workloadGeneratorVersion", "e2-workload-generator-1");
        manifest.put("observationSchemaVersion", "e4-results-v2");
        manifest.put("scenarioCount", stage.scenarios().size());
        manifest.put("seedCount", stage.seeds().size());
        manifest.put("modelCount", 4);
        manifest.put("trackCount", 2);
        manifest.put("runCount", summaries.size());
        manifest.put("workloadLimit", summaries.stream()
                .map(RunSummary::traceId)
                .distinct()
                .count());
        manifest.put("modelLimit", summaries.stream()
                .map(RunSummary::model)
                .distinct()
                .count());
        manifest.put("warmupOrders", stage.warmupOrders());
        manifest.put("measuredOrders", stage.measuredOrders());
        manifest.put("orderEtaObservationFile", "order-eta-observation.csv");
        manifest.put("orderEtaMetricFile", "order-eta-metrics.csv");
        manifest.put("workloadChecksums", workloadChecksums);
        manifest.put("summaryChecksum", sha256(summaryPath));
        new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(
                outputRoot.resolve(stageName + "-manifest.json").toFile(),
                manifest
        );
    }

    private static String workloadChecksum(ExperimentWorkload workload) {
        StringBuilder value = new StringBuilder();
        value.append(workload.traceId()).append('|');
        for (ExperimentWorkload.WorkloadRow row : workload.rows()) {
            value.append(row.orderItemId()).append('|')
                    .append(row.foodItemId()).append('|')
                    .append(row.quantity()).append('|')
                    .append(row.arrivalSeconds()).append('|')
                    .append(row.actualTotalDurationSeconds()).append('\n');
        }
        try {
            return java.util.HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(
                            value.toString().getBytes(StandardCharsets.UTF_8)
                    )
            );
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static String sha256(Path path) throws IOException {
        try {
            return java.util.HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256")
                            .digest(Files.readAllBytes(path))
            );
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static String format(Double value) {
        return value == null
                ? ""
                : BigDecimal.valueOf(value)
                .setScale(6, RoundingMode.HALF_UP)
                .stripTrailingZeros()
                .toPlainString();
    }

    private static String json(Object value) {
        if (value == null) {
            return "";
        }
        try {
            return new ObjectMapper().writeValueAsString(value);
        } catch (IOException exception) {
            throw new IllegalStateException("Unable to serialize summary", exception);
        }
    }

    private static void appendRow(StringBuilder output, String... values) {
        for (int index = 0; index < values.length; index++) {
            if (index > 0) {
                output.append(',');
            }
            String value = values[index] == null ? "" : values[index];
            if (value.indexOf(',') >= 0 || value.indexOf('"') >= 0) {
                output.append('"').append(value.replace("\"", "\"\""))
                        .append('"');
            } else {
                output.append(value);
            }
        }
        output.append('\n');
    }

    private record ErrorValue(BigDecimal signed, BigDecimal absolute) {
    }

    private record RunSummary(
            String scenarioId,
            long seed,
            String traceId,
            String model,
            String track,
            String workloadChecksum,
            int measuredObservations,
            List<ErrorValue> errors,
            List<BigDecimal> etaErrors,
            Double averageTaskWaitingSeconds,
            Double averageOrderCompletionSeconds,
            Map<String, Double> resourceUtilization,
            Map<String, Double> resourceWaitingSeconds,
            Map<String, String> checksums,
            Double makespanSeconds,
            Double queueLengthMean
    ) {
        private RunSummary(
                String scenarioId,
                long seed,
                String traceId,
                String model,
                String track,
                String workloadChecksum,
                int measuredObservations,
                List<ErrorValue> errors,
                List<BigDecimal> etaErrors,
                Double averageTaskWaitingSeconds,
                Double averageOrderCompletionSeconds,
                Map<String, Double> resourceUtilization,
                Map<String, Double> resourceWaitingSeconds,
                Map<String, String> checksums
        ) {
            this(
                    scenarioId,
                    seed,
                    traceId,
                    model,
                    track,
                    workloadChecksum,
                    measuredObservations,
                    errors,
                    etaErrors,
                    averageTaskWaitingSeconds,
                    averageOrderCompletionSeconds,
                    resourceUtilization,
                    resourceWaitingSeconds,
                    checksums,
                    null,
                    null
            );
        }

        private Double preparationMae() {
            return averageAbsoluteError();
        }

        private Double preparationRmse() {
            if (errors.isEmpty()) {
                return null;
            }
            return Math.sqrt(errors.stream()
                    .map(error -> error.signed().multiply(error.signed()))
                    .mapToDouble(BigDecimal::doubleValue)
                    .average()
                    .orElse(0.0));
        }

        private Double meanSignedError() {
            return errors.isEmpty()
                    ? null
                    : errors.stream()
                    .map(ErrorValue::signed)
                    .mapToDouble(BigDecimal::doubleValue)
                    .average()
                    .orElse(0.0);
        }

        private Double medianAbsoluteError() {
            if (errors.isEmpty()) {
                return null;
            }
            List<Double> values = errors.stream()
                    .map(ErrorValue::absolute)
                    .mapToDouble(BigDecimal::doubleValue)
                    .sorted()
                    .boxed()
                    .toList();
            return percentile(values, 0.50);
        }

        private Double p95AbsoluteError() {
            if (errors.isEmpty()) {
                return null;
            }
            List<Double> values = errors.stream()
                    .map(ErrorValue::absolute)
                    .mapToDouble(BigDecimal::doubleValue)
                    .sorted()
                    .boxed()
                    .toList();
            return percentile(values, 0.95);
        }

        private Double averageAbsoluteError() {
            return errors.isEmpty()
                    ? null
                    : errors.stream()
                    .map(ErrorValue::absolute)
                    .mapToDouble(BigDecimal::doubleValue)
                    .average()
                    .orElse(0.0);
        }

        private Double etaMae() {
            return etaErrors == null || etaErrors.isEmpty()
                    ? null
                    : etaErrors.stream()
                    .map(BigDecimal::abs)
                    .mapToDouble(BigDecimal::doubleValue)
                    .average()
                    .orElse(0.0);
        }

        private Double etaCoverage() {
            return etaErrors == null
                    ? null
                    : measuredObservations == 0
                    ? 0.0
                    : etaErrors.size() / (double) measuredObservations;
        }

        private static double percentile(List<Double> values, double quantile) {
            int index = (int) Math.ceil(quantile * values.size()) - 1;
            return values.get(Math.max(0, Math.min(index, values.size() - 1)));
        }
    }
}
