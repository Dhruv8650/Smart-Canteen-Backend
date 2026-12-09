package com.smartcanteen.backend.experiment.e3;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartcanteen.backend.entity.KitchenResourceType;
import com.smartcanteen.backend.experiment.ExperimentWorkload;
import com.smartcanteen.backend.experiment.WorkloadGenerator;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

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

/** Explicit opt-in database-free E4 pilot execution. */
class PhaseE4PilotExperimentTest {

    private static final Path DEFAULT_OUTPUT_ROOT = Path.of(
            "target", "experiments", "results", "pilot"
    );
    private static final String EXPERIMENTAL_BASELINE_COMMIT = "393a726";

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
    void executePilotWhenExplicitlyRequested() throws IOException {
        Assumptions.assumeTrue(
                Boolean.getBoolean("phase.e4.runPilot"),
                "Pass -Dphase.e4.runPilot=true to execute the E4 pilot"
        );

        WorkloadGenerator.ScenarioConfiguration configuration =
                WorkloadGenerator.loadDefaultConfiguration();
        List<ExperimentWorkload> workloads =
                WorkloadGenerator.generatePilot(configuration);
        assertEquals(32, workloads.size());
        int workloadLimit = Integer.getInteger(
                "phase.e4.workloadLimit", workloads.size()
        );
        int modelLimit = Integer.getInteger(
                "phase.e4.modelLimit", ExperimentalModel.values().length
        );
        assertTrue(workloadLimit > 0 && workloadLimit <= workloads.size());
        assertTrue(modelLimit > 0 && modelLimit <= ExperimentalModel.values().length);
        List<ExperimentWorkload> selectedWorkloads = workloads.subList(
                0, workloadLimit
        );
        List<ExperimentalModel> selectedModels = List.of(
                ExperimentalModel.values()
        ).subList(0, modelLimit);

        Path outputRoot = outputRoot();
        Files.createDirectories(outputRoot);
        List<RunSummary> summaries = new ArrayList<>();
        Map<String, String> workloadChecksums = new LinkedHashMap<>();
        ExperimentResultWriter writer = new ExperimentResultWriter();

        for (ExperimentWorkload workload : selectedWorkloads) {
            String workloadChecksum = workloadChecksum(workload);
            workloadChecksums.put(workload.traceId(), workloadChecksum);
            for (ExperimentalModel model : selectedModels) {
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
                verifySimulation(workload, simulation);

                Path output = outputRoot.resolve(workload.scenarioId())
                        .resolve(Long.toString(workload.seed()))
                        .resolve(model.name());
                ExperimentResultWriter.ResultOutput files = writer.write(
                        workload,
                        replay,
                        simulation,
                        output
                );
                summaries.add(trackASummary(
                        workload,
                        model,
                        replay,
                        simulation,
                        workloadChecksum,
                        files.checksums()
                ));
                summaries.add(trackBSummary(
                        workload,
                        model,
                        replay,
                        simulation,
                        workloadChecksum,
                        files.checksums()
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
                workloadLimit * modelLimit * 2,
                summaries.size()
        );
        writeSummaryFiles(outputRoot, summaries, workloadChecksums);
        assertEquals(
                summaries.size(),
                Files.readAllLines(outputRoot.resolve("pilot-summary.csv"))
                        .size() - 1
        );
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
            Map<String, String> workloadChecksums
    ) throws IOException {
        Path summaryPath = outputRoot.resolve("pilot-summary.csv");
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
        manifest.put("schemaVersion", "e4-pilot-v1");
        manifest.put("sourceCommit", EXPERIMENTAL_BASELINE_COMMIT);
        manifest.put("sourceState", "UNCOMMITTED_WORKTREE");
        manifest.put("scenarioCount", 8);
        manifest.put("seedCount", 4);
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
        manifest.put("warmupOrders", 50);
        manifest.put("measuredOrders", 150);
        manifest.put("etaMetric", Map.of(
                "status", "UNAVAILABLE",
                "scope", "ORDER_READY_CHECKPOINT",
                "reason", "The pilot records task-level predicted-ready observations but no order-level forecast snapshots",
                "rawObservationFile", "eta-observation.csv"
        ));
        manifest.put("workloadChecksums", workloadChecksums);
        manifest.put("summaryChecksum", sha256(summaryPath));
        new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(
                outputRoot.resolve("pilot-manifest.json").toFile(),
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
