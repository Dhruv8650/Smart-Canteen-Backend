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
        Files.createDirectories(directory);
        Path prediction = directory.resolve("task-prediction.csv");
        Path execution = directory.resolve("execution-observation.csv");
        Path eta = directory.resolve("eta-observation.csv");
        Path resourceIntervals = directory.resolve("resource-interval.csv");
        Path queueLengths = directory.resolve("queue-length.csv");
        Path summary = directory.resolve("run-summary.json");
        Path manifest = directory.resolve("run-manifest.json");

        writePredictions(prediction, replay.observations());
        writeExecution(execution, simulation.taskIntervals());
        writeEta(eta, simulation.taskIntervals());
        writeResourceIntervals(resourceIntervals, simulation.taskIntervals());
        writeQueueLengths(queueLengths, simulation.queueObservations());

        Map<String, Object> summaryValue = new LinkedHashMap<>();
        summaryValue.put("schemaVersion", SCHEMA_VERSION);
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
        summaryValue.put("sourceCommit", workload.sourceCommit());
        summaryValue.put("experimentalBaselineCommit", "446cfd3");
        summaryValue.put("experimentalSourceState", "UNCOMMITTED_WORKTREE");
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
        summaryValue.put("checksums", sourceChecksums);
        new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(
                summary.toFile(),
                summaryValue
        );

        Map<String, Object> manifestValue = new LinkedHashMap<>();
        manifestValue.put("schemaVersion", "e3-run-manifest-v1");
        manifestValue.put("experimentId", workload.experimentId());
        manifestValue.put("scenarioId", workload.scenarioId());
        manifestValue.put("traceId", workload.traceId());
        manifestValue.put("seed", workload.seed());
        manifestValue.put("model", replay.model().name());
        manifestValue.put("sourceCommit", workload.sourceCommit());
        manifestValue.put("experimentalBaselineCommit", "446cfd3");
        manifestValue.put("experimentalSourceState", "UNCOMMITTED_WORKTREE");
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
                        manifest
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
            Path manifest
    ) throws IOException {
        Map<String, String> result = new LinkedHashMap<>();
        result.put("task-prediction.csv", sha256(prediction));
        result.put("execution-observation.csv", sha256(execution));
        result.put("eta-observation.csv", sha256(eta));
        result.put("resource-interval.csv", sha256(resourceIntervals));
        result.put("queue-length.csv", sha256(queueLengths));
        result.put("run-summary.json", sha256(summary));
        result.put("run-manifest.json", sha256(manifest));
        return Collections.unmodifiableMap(result);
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
