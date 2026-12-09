package com.smartcanteen.backend.experiment.e3;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartcanteen.backend.experiment.ExperimentWorkload;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/** Writes computational measurements separately from semantic result checksums. */
final class ScalabilityMeasurementWriter {

    private ScalabilityMeasurementWriter() {
    }

    static void write(
            Path directory,
            ExperimentWorkload workload,
            ExperimentalModel model,
            String track,
            String stage,
            RuntimeProvenance.Snapshot provenance,
            TimingRecorder.Snapshot timing,
            long workloadGenerationNanos,
            long serializationNanos
    ) throws IOException {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("schemaVersion", "e4c-measurements-v1");
        value.put("experimentId", workload.experimentId());
        value.put("scenarioId", workload.scenarioId());
        value.put("traceId", workload.traceId());
        value.put("seed", workload.seed());
        value.put("stage", stage);
        value.put("model", model.name());
        value.put("track", track);
        value.put("sourceCommit", provenance.sourceCommit());
        value.put("sourceState", provenance.sourceState());
        value.put("workloadChecksum", workloadChecksum(workload));
        value.put("workloadGeneratorVersion", "e2-workload-generator-1");
        value.put("observationSchemaVersion", "e4-results-v2");
        value.put("workloadGenerationNanos", workloadGenerationNanos);
        value.put("replayOrSimulationElapsedNanos", timing.elapsedNanos());
        value.put("schedulingCalculationCount", timing.schedulingCalls());
        value.put("schedulingCalculationNanos", timing.schedulingNanos());
        value.put("schedulingMeanMicros", timing.schedulingMeanMicros());
        value.put("schedulingMedianMicros", timing.schedulingMedianMicros());
        value.put("schedulingP95Micros", timing.schedulingP95Micros());
        value.put("schedulingP99Micros", timing.schedulingP99Micros());
        value.put("schedulingMaximumMicros", timing.schedulingMaxMicros());
        value.put("predictionCallCount", timing.predictionCalls());
        value.put("predictionNanos", timing.predictionNanos());
        value.put("dispatchCallCount", timing.dispatchCalls());
        value.put("startCallCount", timing.startCalls());
        value.put("completionCallCount", timing.completionCalls());
        value.put("etaInstrumentationNanos", null);
        value.put("serializationNanos", serializationNanos);
        value.put("heapUsedBytes", usedHeapBytes());
        value.put("heapPeakBytes", timing.peakHeapBytes());
        value.put("measurementUnits", Map.of(
                "duration", "nanoseconds",
                "latency", "microseconds",
                "heap", "bytes"
        ));
        Files.createDirectories(directory);
        new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(
                directory.resolve("runtime-measurements.json").toFile(),
                value
        );
    }

    private static long usedHeapBytes() {
        Runtime runtime = Runtime.getRuntime();
        return runtime.totalMemory() - runtime.freeMemory();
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
                    java.security.MessageDigest.getInstance("SHA-256")
                            .digest(value.toString().getBytes(
                                    java.nio.charset.StandardCharsets.UTF_8
                            ))
            );
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
