package com.smartcanteen.backend.experiment.e3;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartcanteen.backend.entity.KitchenResourceType;
import com.smartcanteen.backend.experiment.ExperimentWorkload;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Stable Track A and Track B result serialization. */
public final class ExperimentResultWriter {

    private static final String SCHEMA_VERSION = "e3-results-v1";

    public ResultOutput write(
            ExperimentWorkload workload,
            PredictionReplayRunner.ReplayResult replay,
            DiscreteEventKitchenSimulator.SimulationResult simulation,
            Path directory
    ) throws IOException {
        return write(workload, replay, simulation, directory, List.of());
    }

    public ResultOutput write(
            ExperimentWorkload workload,
            PredictionReplayRunner.ReplayResult replay,
            DiscreteEventKitchenSimulator.SimulationResult simulation,
            Path directory,
            List<OrderEtaObservation> orderEtaObservations
    ) throws IOException {
        return write(
                workload,
                replay,
                simulation,
                directory,
                orderEtaObservations,
                System.getProperty("phase.e4.stage", "unknown")
        );
    }

    public ResultOutput write(
            ExperimentWorkload workload,
            PredictionReplayRunner.ReplayResult replay,
            DiscreteEventKitchenSimulator.SimulationResult simulation,
            Path directory,
            List<OrderEtaObservation> orderEtaObservations,
            String stage
    ) throws IOException {
        Files.createDirectories(directory);
        RuntimeProvenance.Snapshot provenance = RuntimeProvenance.current();
        String workloadChecksum = workloadChecksum(workload);
        Path prediction = directory.resolve("task-prediction.csv");
        Path execution = directory.resolve("execution-observation.csv");
        Path eta = directory.resolve("eta-observation.csv");
        Path resourceIntervals = directory.resolve("resource-interval.csv");
        Path queueLengths = directory.resolve("queue-length.csv");
        Path summary = directory.resolve("run-summary.json");
        Path manifest = directory.resolve("run-manifest.json");
        Path orderEta = directory.resolve("order-eta-observation.csv");
        Path orderEtaMetrics = directory.resolve("order-eta-metrics.csv");

        writePredictions(prediction, replay.observations());
        writeExecution(execution, simulation.taskIntervals());
        writeEta(eta, simulation.taskIntervals());
        writeResourceIntervals(resourceIntervals, simulation.taskIntervals());
        writeQueueLengths(queueLengths, simulation.queueObservations());
        if (!orderEtaObservations.isEmpty()) {
            writeOrderEta(orderEta, orderEtaObservations);
            writeOrderEtaMetrics(orderEtaMetrics, orderEtaObservations);
        }

        Map<String, Object> summaryValue = new LinkedHashMap<>();
        summaryValue.put(
                "schemaVersion",
                orderEtaObservations.isEmpty() ? SCHEMA_VERSION : "e4-results-v2"
        );
        summaryValue.put("experimentId", workload.experimentId());
        summaryValue.put("scenarioId", workload.scenarioId());
        summaryValue.put("traceId", workload.traceId());
        summaryValue.put("seed", workload.seed());
        summaryValue.put("model", replay.model().name());
        summaryValue.put("predictionCount", replay.observations().size());
        summaryValue.put("completedTaskCount", simulation.completedTaskCount());
        summaryValue.put("taskIntervalCount", simulation.taskIntervals().size());
        summaryValue.put("makespanSeconds", simulation.makespanSeconds());
        summaryValue.put("orderCount", workload.totalOrders());
        summaryValue.put("warmupOrders", workload.warmupOrders());
        summaryValue.put("measuredOrders", workload.measuredOrders());
        summaryValue.put("sourceCommit", provenance.sourceCommit());
        summaryValue.put("experimentalBaselineCommit", "773ddf3");
        summaryValue.put("experimentalSourceState", provenance.sourceState());
        summaryValue.put("workloadChecksum", workloadChecksum);
        summaryValue.put("provenance", RuntimeProvenance.asMap(
                provenance,
                workload,
                workloadChecksum,
                stage,
                replay.model().name(),
                orderEtaObservations.isEmpty() ? "e3-results-v1" : "e4-results-v2"
        ));
        summaryValue.put("workloadSchemaVersion", workload.schemaVersion());
        Map<String, Object> resourceMetrics = new LinkedHashMap<>();
        long makespan = simulation.makespanSeconds();
        for (KitchenResourceType resource : KitchenResourceType.values()) {
            Map<String, Object> metrics = new LinkedHashMap<>();
            metrics.put("busySeconds", simulation.resourceBusySeconds(
                    resource, 0L, makespan
            ));
            metrics.put("idleSeconds", simulation.resourceIdleSeconds(
                    resource, 0L, makespan
            ));
            metrics.put("utilization", simulation.resourceUtilization(
                    resource, 0L, makespan
            ));
            resourceMetrics.put(resource.name(), metrics);
        }
        summaryValue.put("resourceMetrics", resourceMetrics);
        summaryValue.put("resourceCapacity", resourceCapacity());
        summaryValue.put("measurementWindow", Map.of(
                "startSeconds", 0L,
                "endSeconds", makespan
        ));
        Map<String, String> sourceChecksums = new LinkedHashMap<>();
        sourceChecksums.put("task-prediction.csv", sha256(prediction));
        sourceChecksums.put("execution-observation.csv", sha256(execution));
        sourceChecksums.put("eta-observation.csv", sha256(eta));
        sourceChecksums.put("resource-interval.csv", sha256(resourceIntervals));
        sourceChecksums.put("queue-length.csv", sha256(queueLengths));
        if (!orderEtaObservations.isEmpty()) {
            sourceChecksums.put("order-eta-observation.csv", sha256(orderEta));
            sourceChecksums.put("order-eta-metrics.csv", sha256(orderEtaMetrics));
        }
        summaryValue.put("checksums", sourceChecksums);
        summaryValue.put("orderEtaCheckpoints", orderEtaObservations.isEmpty()
                ? List.of()
                : List.of(
                "ORDER_ARRIVAL",
                "FIRST_DISPATCH",
                "FIRST_START",
                "NON_FINAL_COMPLETION"
        ));
        Map<String, EtaMetrics.CheckpointMetrics> etaMetrics = new LinkedHashMap<>();
        for (OrderEtaObservation.Checkpoint checkpoint
                : OrderEtaObservation.Checkpoint.values()) {
            etaMetrics.put(
                    checkpoint.name(),
                    EtaMetrics.forCheckpoint(
                            orderEtaObservations,
                            checkpoint,
                            "MEASURED"
                    )
            );
        }
        summaryValue.put("orderEtaMetrics", etaMetrics);
        Map<String, Map<String, Double>> queueMetrics = new LinkedHashMap<>();
        for (KitchenResourceType resource : KitchenResourceType.values()) {
            queueMetrics.put(resource.name(), Map.of(
                    "eventObservationMean", EtaMetrics.eventObservationMean(
                            simulation.queueObservations(),
                            resource,
                            0L,
                            makespan
                    ),
                    "timeWeightedMean", EtaMetrics.timeWeightedMean(
                            simulation.queueObservations(),
                            resource,
                            0L,
                            makespan
                    )
            ));
        }
        summaryValue.put("queueMetrics", queueMetrics);
        new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(
                summary.toFile(),
                summaryValue
        );

        Map<String, Object> manifestValue = new LinkedHashMap<>();
        manifestValue.put(
                "schemaVersion",
                orderEtaObservations.isEmpty()
                        ? "e3-run-manifest-v1"
                        : "e4-run-manifest-v2"
        );
        manifestValue.put("experimentId", workload.experimentId());
        manifestValue.put("scenarioId", workload.scenarioId());
        manifestValue.put("traceId", workload.traceId());
        manifestValue.put("seed", workload.seed());
        manifestValue.put("model", replay.model().name());
        manifestValue.put("sourceCommit", provenance.sourceCommit());
        manifestValue.put("experimentalBaselineCommit", "773ddf3");
        manifestValue.put("experimentalSourceState", provenance.sourceState());
        manifestValue.put("workloadChecksum", workloadChecksum);
        manifestValue.put("provenance", RuntimeProvenance.asMap(
                provenance,
                workload,
                workloadChecksum,
                stage,
                replay.model().name(),
                orderEtaObservations.isEmpty() ? "e3-run-manifest-v1" : "e4-run-manifest-v2"
        ));
        manifestValue.put("generatorSchemaVersion", workload.schemaVersion());
        manifestValue.put("warmupOrders", workload.warmupOrders());
        manifestValue.put("measuredOrders", workload.measuredOrders());
        manifestValue.put("totalOrders", workload.totalOrders());
        manifestValue.put("totalTasks", workload.totalTasks());
        manifestValue.put("totalQuantity", workload.totalQuantity());
        manifestValue.put("scenarioParameters", workload.scenarioParameters());
        manifestValue.put("catalog", workload.catalog());
        manifestValue.put("resourceCapacity", resourceCapacity());
        manifestValue.put("measurementWindow", Map.of(
                "startSeconds", 0L,
                "endSeconds", makespan
        ));
        manifestValue.put("checksums", sourceChecksums);
        new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(
                manifest.toFile(),
                manifestValue
        );

        return new ResultOutput(
                directory,
                checksums(
                        prediction,
                        execution,
                        eta,
                        resourceIntervals,
                        queueLengths,
                        summary,
                        manifest,
                        orderEtaObservations.isEmpty() ? null : orderEta,
                        orderEtaObservations.isEmpty() ? null : orderEtaMetrics
                )
        );
    }

    private Map<String, String> checksums(
            Path prediction,
            Path execution,
            Path eta,
            Path resourceIntervals,
            Path queueLengths,
            Path summary,
            Path manifest,
            Path orderEta,
            Path orderEtaMetrics
    ) throws IOException {
        Map<String, String> result = new LinkedHashMap<>();
        result.put("task-prediction.csv", sha256(prediction));
        result.put("execution-observation.csv", sha256(execution));
        result.put("eta-observation.csv", sha256(eta));
        result.put("resource-interval.csv", sha256(resourceIntervals));
        result.put("queue-length.csv", sha256(queueLengths));
        result.put("run-summary.json", sha256(summary));
        result.put("run-manifest.json", sha256(manifest));
        if (orderEta != null) {
            result.put("order-eta-observation.csv", sha256(orderEta));
            result.put("order-eta-metrics.csv", sha256(orderEtaMetrics));
        }
        return Collections.unmodifiableMap(result);
    }

    private void writeOrderEta(
            Path path,
            List<OrderEtaObservation> observations
    ) throws IOException {
        StringBuilder output = new StringBuilder();
        appendRow(output,
                "scenario_id", "seed", "model", "trace_id", "order_id",
                "cohort", "checkpoint", "checkpoint_sequence",
                "observed_at_seconds", "predicted_order_ready_seconds",
                "actual_order_completion_seconds", "forecast_available",
                "unavailability_reason", "signed_eta_error_seconds",
                "absolute_eta_error_seconds"
        );
        for (OrderEtaObservation observation : observations) {
            appendRow(output,
                    observation.scenarioId(),
                    Long.toString(observation.seed()),
                    observation.model().name(),
                    observation.traceId(),
                    observation.orderId(),
                    observation.cohort(),
                    observation.checkpoint().name(),
                    Integer.toString(observation.checkpointSequence()),
                    Long.toString(observation.observedAtSeconds()),
                    nullable(observation.predictedOrderReadySeconds()),
                    nullable(observation.actualOrderCompletionSeconds()),
                    Boolean.toString(observation.forecastAvailable()),
                    nullable(observation.unavailabilityReason()),
                    nullable(observation.signedErrorSeconds()),
                    nullable(observation.absoluteErrorSeconds())
            );
        }
        Files.writeString(path, output.toString(), StandardCharsets.UTF_8);
    }

    private void writeOrderEtaMetrics(
            Path path,
            List<OrderEtaObservation> observations
    ) throws IOException {
        StringBuilder output = new StringBuilder();
        appendRow(output,
                "checkpoint", "eligible_forecasts", "available_forecasts",
                "mae_seconds", "rmse_seconds", "mean_signed_error_seconds",
                "median_absolute_error_seconds", "p95_absolute_error_seconds",
                "coverage"
        );
        for (OrderEtaObservation.Checkpoint checkpoint
                : OrderEtaObservation.Checkpoint.values()) {
            EtaMetrics.CheckpointMetrics metrics = EtaMetrics.forCheckpoint(
                    observations,
                    checkpoint,
                    "MEASURED"
            );
            appendRow(output,
                    checkpoint.name(),
                    Integer.toString(metrics.eligibleForecasts()),
                    Integer.toString(metrics.availableForecasts()),
                    nullable(metrics.maeSeconds()),
                    nullable(metrics.rmseSeconds()),
                    nullable(metrics.meanSignedErrorSeconds()),
                    nullable(metrics.medianAbsoluteErrorSeconds()),
                    nullable(metrics.p95AbsoluteErrorSeconds()),
                    nullable(metrics.coverage())
            );
        }
        Files.writeString(path, output.toString(), StandardCharsets.UTF_8);
    }

    private static String nullable(Object value) {
        return value == null ? "" : value.toString();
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

    private void writePredictions(
            Path path,
            List<PredictionReplayRunner.PredictionObservation> observations
    ) throws IOException {
        StringBuilder output = new StringBuilder();
        appendRow(output,
                "scenario_id", "seed", "model", "order_id",
                "order_item_id", "food_item_id", "resource", "quantity",
                "cohort", "prediction_seconds", "predicted_total_seconds",
                "predicted_per_item_seconds", "estimate_source",
                "actual_total_seconds", "actual_per_item_seconds",
                "signed_error_seconds", "absolute_error_seconds",
                "squared_error_seconds"
        );
        for (PredictionReplayRunner.PredictionObservation observation
                : observations) {
            appendRow(output,
                    observation.scenarioId(),
                    Long.toString(observation.seed()),
                    observation.model().name(),
                    observation.orderId(),
                    observation.orderItemId(),
                    observation.foodItemId(),
                    observation.resource(),
                    Integer.toString(observation.quantity()),
                    observation.cohort(),
                    Long.toString(observation.predictionSeconds()),
                    Long.toString(observation.predictedTotalDurationSeconds()),
                    observation.predictedPerItemDurationSeconds().toPlainString(),
                    observation.estimateSource(),
                    Long.toString(observation.actualTotalDurationSeconds()),
                    observation.actualPerItemDurationSeconds().toPlainString(),
                    observation.signedErrorSeconds().toPlainString(),
                    observation.absoluteErrorSeconds().toPlainString(),
                    observation.squaredErrorSeconds().toPlainString()
            );
        }
        Files.writeString(path, output.toString(), StandardCharsets.UTF_8);
    }

    private void writeExecution(
            Path path,
            List<DiscreteEventKitchenSimulator.TaskInterval> intervals
    ) throws IOException {
        StringBuilder output = new StringBuilder();
        appendRow(output,
                "order_item_id", "order_id", "resource", "arrival_seconds",
                "start_seconds", "completion_seconds", "predicted_seconds",
                "actual_seconds", "waiting_seconds"
        );
        for (DiscreteEventKitchenSimulator.TaskInterval interval : intervals) {
            appendRow(output,
                    interval.orderItemId(),
                    interval.orderId(),
                    interval.resource().name(),
                    Long.toString(interval.arrivalSeconds()),
                    Long.toString(interval.startSeconds()),
                    Long.toString(interval.completionSeconds()),
                    Long.toString(interval.predictedSeconds()),
                    Long.toString(interval.actualSeconds()),
                    Long.toString(interval.waitingSeconds())
            );
        }
        Files.writeString(path, output.toString(), StandardCharsets.UTF_8);
    }

    private void writeEta(
            Path path,
            List<DiscreteEventKitchenSimulator.TaskInterval> intervals
    ) throws IOException {
        StringBuilder output = new StringBuilder();
        appendRow(output,
                "order_item_id", "order_id", "resource", "start_seconds",
                "predicted_ready_seconds", "actual_ready_seconds",
                "eta_error_seconds", "eta_valid"
        );
        for (DiscreteEventKitchenSimulator.TaskInterval interval : intervals) {
            long predictedReady = Math.addExact(
                    interval.startSeconds(), interval.predictedSeconds()
            );
            long etaError = Math.subtractExact(
                    interval.completionSeconds(), predictedReady
            );
            appendRow(output,
                    interval.orderItemId(),
                    interval.orderId(),
                    interval.resource().name(),
                    Long.toString(interval.startSeconds()),
                    Long.toString(predictedReady),
                    Long.toString(interval.completionSeconds()),
                    Long.toString(etaError),
                    Boolean.toString(interval.predictedSeconds() >= 0L)
            );
        }
        Files.writeString(path, output.toString(), StandardCharsets.UTF_8);
    }

    private void writeResourceIntervals(
            Path path,
            List<DiscreteEventKitchenSimulator.TaskInterval> intervals
    ) throws IOException {
        StringBuilder output = new StringBuilder();
        appendRow(output,
                "resource", "order_item_id", "start_seconds",
                "completion_seconds", "busy_seconds", "waiting_seconds"
        );
        for (DiscreteEventKitchenSimulator.TaskInterval interval : intervals) {
            appendRow(output,
                    interval.resource().name(),
                    interval.orderItemId(),
                    Long.toString(interval.startSeconds()),
                    Long.toString(interval.completionSeconds()),
                    Long.toString(interval.actualSeconds()),
                    Long.toString(interval.waitingSeconds())
            );
        }
        Files.writeString(path, output.toString(), StandardCharsets.UTF_8);
    }

    private void writeQueueLengths(
            Path path,
            List<DiscreteEventKitchenSimulator.QueueObservation> observations
    ) throws IOException {
        StringBuilder output = new StringBuilder();
        appendRow(output, "observed_at_seconds", "resource", "queue_length");
        for (DiscreteEventKitchenSimulator.QueueObservation observation
                : observations) {
            appendRow(output,
                    Long.toString(observation.observedAtSeconds()),
                    observation.resource().name(),
                    Integer.toString(observation.queueLength())
            );
        }
        Files.writeString(path, output.toString(), StandardCharsets.UTF_8);
    }

    private Map<String, Integer> resourceCapacity() {
        Map<String, Integer> capacity = new LinkedHashMap<>();
        for (KitchenResourceType resource : KitchenResourceType.values()) {
            capacity.put(resource.name(), 1);
        }
        return capacity;
    }

    private static void appendRow(StringBuilder output, String... values) {
        for (int index = 0; index < values.length; index++) {
            if (index > 0) {
                output.append(',');
            }
            output.append(escape(values[index]));
        }
        output.append('\n');
    }

    private static String escape(String value) {
        if (value.indexOf(',') < 0 && value.indexOf('"') < 0
                && value.indexOf('\n') < 0 && value.indexOf('\r') < 0) {
            return value;
        }
        return "\"" + value.replace("\"", "\"\"") + "\"";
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

    public record ResultOutput(
            Path directory,
            Map<String, String> checksums
    ) {
    }
}
