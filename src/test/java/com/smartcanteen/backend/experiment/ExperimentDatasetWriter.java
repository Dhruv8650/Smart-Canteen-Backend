package com.smartcanteen.backend.experiment;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Writes deterministic CSV inputs and a reproducibility manifest. */
public final class ExperimentDatasetWriter {

    public record DatasetOutput(
            Path directory,
            Map<String, String> checksums
    ) {
        public DatasetOutput {
            checksums = Map.copyOf(checksums);
        }
    }

    private final ObjectMapper mapper = new ObjectMapper();

    public DatasetOutput write(ExperimentWorkload workload, Path outputRoot) throws IOException {
        Path directory = outputRoot.resolve(workload.traceId());
        Files.createDirectories(directory);

        Path workloadPath = directory.resolve("workload-input.csv");
        Path catalogPath = directory.resolve("food-catalog.csv");
        writeWorkload(workloadPath, workload.rows());
        writeCatalog(catalogPath, workload.catalog());

        Map<String, String> checksums = new LinkedHashMap<>();
        checksums.put("workload-input.csv", sha256(workloadPath));
        checksums.put("food-catalog.csv", sha256(catalogPath));

        Map<String, Object> manifest = manifest(workload, checksums);
        Path manifestPath = directory.resolve("manifest.json");
        Files.writeString(
                manifestPath,
                mapper.writerWithDefaultPrettyPrinter().writeValueAsString(manifest) + "\n",
                StandardCharsets.UTF_8
        );
        return new DatasetOutput(directory, checksums);
    }

    public List<DatasetOutput> writePilot(
            List<ExperimentWorkload> workloads,
            Path outputRoot
    ) throws IOException {
        return workloads.stream()
                .map(workload -> {
                    try {
                        return write(workload, outputRoot);
                    } catch (IOException exception) {
                        throw new IllegalStateException(
                                "Unable to write " + workload.traceId(),
                                exception
                        );
                    }
                })
                .toList();
    }

    private void writeWorkload(
            Path path,
            List<ExperimentWorkload.WorkloadRow> rows
    ) throws IOException {
        StringBuilder output = new StringBuilder();
        output.append(String.join(",",
                "experiment_id",
                "scenario_id",
                "trace_id",
                "seed",
                "cohort",
                "order_id",
                "order_item_id",
                "food_item_id",
                "food_category",
                "item_type",
                "resource",
                "quantity",
                "arrival_seconds",
                "eligibility_seconds",
                "initial_per_item_estimate_seconds",
                "initial_total_prediction_seconds",
                "actual_total_duration_seconds",
                "actual_per_item_duration_seconds",
                "scenario_change_point_indicator",
                "arrival_burst_indicator",
                "priority_status",
                "priority_total_prep_time_minutes",
                "priority_created_seconds",
                "order_item_count"
        )).append('\n');

        for (ExperimentWorkload.WorkloadRow row : rows) {
            appendRow(output,
                    row.experimentId(),
                    row.scenarioId(),
                    row.traceId(),
                    Long.toString(row.seed()),
                    row.cohort(),
                    row.orderId(),
                    row.orderItemId(),
                    row.foodItemId(),
                    row.foodCategory().name(),
                    row.itemType().name(),
                    row.resource().name(),
                    Integer.toString(row.quantity()),
                    Long.toString(row.arrivalSeconds()),
                    Long.toString(row.eligibilitySeconds()),
                    Integer.toString(row.initialPerItemEstimateSeconds()),
                    Long.toString(row.initialTotalPredictionSeconds()),
                    Long.toString(row.actualTotalDurationSeconds()),
                    row.actualPerItemDurationSeconds().toPlainString(),
                    Boolean.toString(row.scenarioChangePoint()),
                    Boolean.toString(row.arrivalBurst()),
                    row.priorityStatus(),
                    Integer.toString(row.priorityTotalPrepTimeMinutes()),
                    Long.toString(row.priorityCreatedSeconds()),
                    Integer.toString(row.orderItemCount())
            );
        }
        Files.writeString(path, output, StandardCharsets.UTF_8);
    }

    private void writeCatalog(
            Path path,
            List<ExperimentWorkload.FoodCatalogEntry> catalog
    ) throws IOException {
        StringBuilder output = new StringBuilder();
        output.append(String.join(",",
                "food_item_id",
                "name",
                "food_category",
                "item_type",
                "resource",
                "initial_per_item_estimate_seconds",
                "preparation_time_minutes"
        )).append('\n');
        for (ExperimentWorkload.FoodCatalogEntry entry : catalog) {
            appendRow(output,
                    entry.foodItemId(),
                    entry.name(),
                    entry.foodCategory().name(),
                    entry.itemType().name(),
                    entry.resource().name(),
                    Integer.toString(entry.initialPerItemEstimateSeconds()),
                    Integer.toString(entry.preparationTimeMinutes())
            );
        }
        Files.writeString(path, output, StandardCharsets.UTF_8);
    }

    private static Map<String, Object> manifest(
            ExperimentWorkload workload,
            Map<String, String> checksums
    ) {
        Map<String, Object> counts = new LinkedHashMap<>();
        counts.put("totalOrders", workload.totalOrders());
        counts.put("warmupOrders", workload.warmupOrders());
        counts.put("measuredOrders", workload.measuredOrders());
        counts.put("totalTasks", workload.totalTasks());
        counts.put("measuredTasks", workload.measuredRows().size());
        counts.put("totalQuantity", workload.totalQuantity());

        Map<String, Object> duration = new LinkedHashMap<>();
        duration.put("meanActualSeconds", meanActual(workload.rows()));
        duration.put("minimumActualSeconds", workload.rows().stream()
                .mapToLong(ExperimentWorkload.WorkloadRow::actualTotalDurationSeconds)
                .min().orElse(0L));
        duration.put("maximumActualSeconds", workload.rows().stream()
                .mapToLong(ExperimentWorkload.WorkloadRow::actualTotalDurationSeconds)
                .max().orElse(0L));

        Map<String, Long> resourceCounts = new TreeMap<>();
        workload.rows().forEach(row -> resourceCounts.merge(
                row.resource().name(), 1L, Long::sum
        ));
        Map<String, Long> quantityCounts = new TreeMap<>();
        workload.rows().forEach(row -> quantityCounts.merge(
                Integer.toString(row.quantity()), 1L, Long::sum
        ));

        long firstArrival = workload.rows().stream()
                .mapToLong(ExperimentWorkload.WorkloadRow::arrivalSeconds)
                .min().orElse(0L);
        long lastArrival = workload.rows().stream()
                .mapToLong(ExperimentWorkload.WorkloadRow::arrivalSeconds)
                .max().orElse(0L);

        Map<String, Object> arrival = new LinkedHashMap<>();
        arrival.put("timestampUnit", "elapsed virtual seconds from zero");
        arrival.put("nominalOfferedLoadTarget", 0.65);
        arrival.put("baseIntervalSeconds", workload.scenarioParameters().baseArrivalIntervalSeconds());
        arrival.put("burstMultiplier", workload.scenarioParameters().arrivalBurstMultiplier());
        arrival.put("burstStartFraction", workload.scenarioParameters().arrivalBurstStartFraction());
        arrival.put("burstEndFraction", workload.scenarioParameters().arrivalBurstEndFraction());
        arrival.put("firstArrivalSeconds", firstArrival);
        arrival.put("lastArrivalSeconds", lastArrival);
        arrival.put("arrivalSpanSeconds", lastArrival - firstArrival);

        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("experimentId", workload.experimentId());
        manifest.put("scenarioId", workload.scenarioId());
        manifest.put("traceId", workload.traceId());
        manifest.put("seed", workload.seed());
        manifest.put("sourceCommit", workload.sourceCommit());
        manifest.put("schemaVersion", workload.schemaVersion());
        manifest.put("generatorVersion", WorkloadGenerator.GENERATOR_VERSION);
        manifest.put("scenarioParameters", workload.scenarioParameters());
        Map<String, Double> orderItemDistribution = new LinkedHashMap<>();
        orderItemDistribution.put("one", 0.60);
        orderItemDistribution.put("two", 0.30);
        orderItemDistribution.put("three", 0.10);
        manifest.put("orderItemCountDistribution", orderItemDistribution);
        manifest.put("quantityDistribution", "default=70%,20%,6%,3%,1%; mixed=55%,20%,15%,7%,3%");
        manifest.put("catalog", workload.catalog());
        manifest.put("counts", counts);
        manifest.put("durationSummary", duration);
        manifest.put("resourceCounts", resourceCounts);
        manifest.put("quantityCounts", quantityCounts);
        manifest.put("arrivalConfiguration", arrival);
        manifest.put("checksums", new LinkedHashMap<>(checksums));
        manifest.put("actualDurationAccess", "Evaluator-only until simulated completion");
        return manifest;
    }

    private static double meanActual(List<ExperimentWorkload.WorkloadRow> rows) {
        return rows.stream()
                .mapToLong(ExperimentWorkload.WorkloadRow::actualTotalDurationSeconds)
                .average()
                .orElse(0.0);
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
        if (value.indexOf(',') < 0
                && value.indexOf('"') < 0
                && value.indexOf('\n') < 0
                && value.indexOf('\r') < 0) {
            return value;
        }
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    private static String sha256(Path path) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return java.util.HexFormat.of().formatHex(
                    digest.digest(Files.readAllBytes(path))
            );
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
