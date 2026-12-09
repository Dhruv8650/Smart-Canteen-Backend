package com.smartcanteen.backend.experiment;

import com.smartcanteen.backend.entity.FoodCategory;
import com.smartcanteen.backend.entity.ItemType;
import com.smartcanteen.backend.entity.KitchenResourceType;

import java.math.BigDecimal;
import java.util.List;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable model-independent workload data for one deterministic trace.
 *
 * <p>The actual duration is intentionally present on each row because the
 * future simulator needs it to advance virtual time. Model adapters must only
 * expose it after the corresponding task has completed.</p>
 */
public record ExperimentWorkload(
        String experimentId,
        String scenarioId,
        String traceId,
        long seed,
        String sourceCommit,
        String schemaVersion,
        int warmupOrders,
        int measuredOrders,
        ScenarioParameters scenarioParameters,
        List<FoodCatalogEntry> catalog,
        List<WorkloadRow> rows
) {

    public ExperimentWorkload {
        requireText(experimentId, "experimentId");
        requireText(scenarioId, "scenarioId");
        requireText(traceId, "traceId");
        requireText(sourceCommit, "sourceCommit");
        requireText(schemaVersion, "schemaVersion");
        if (warmupOrders < 0 || measuredOrders <= 0) {
            throw new IllegalArgumentException(
                    "Warm-up must be non-negative and measured orders must be positive"
            );
        }
        scenarioParameters = Objects.requireNonNull(
                scenarioParameters,
                "scenarioParameters"
        );
        catalog = List.copyOf(Objects.requireNonNull(catalog, "catalog"));
        rows = List.copyOf(Objects.requireNonNull(rows, "rows"));
    }

    public int totalOrders() {
        return warmupOrders + measuredOrders;
    }

    public int totalTasks() {
        return rows.size();
    }

    public long totalQuantity() {
        long total = 0L;
        for (WorkloadRow row : rows) {
            total = Math.addExact(total, row.quantity());
        }
        return total;
    }

    public List<WorkloadRow> measuredRows() {
        return rows.stream()
                .filter(row -> "MEASURED".equals(row.cohort()))
                .toList();
    }

    /**
     * Scheduling adapters consume this view. It deliberately excludes actual
     * duration observations that are only available to the future simulator
     * after a completion event.
     */
    public List<SchedulingInput> schedulingInputs() {
        return rows.stream()
                .map(row -> new SchedulingInput(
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
                ))
                .toList();
    }

    /** Evaluator and simulator access to actual durations is explicit. */
    public List<ActualObservation> evaluatorObservations() {
        return rows.stream()
                .map(row -> new ActualObservation(
                        row.traceId(),
                        row.orderItemId(),
                        row.actualTotalDurationSeconds(),
                        row.actualPerItemDurationSeconds()
                ))
                .toList();
    }

    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }

    public record ScenarioParameters(
            String name,
            double expectedMultiplier,
            Double postChangeMultiplier,
            double variationFraction,
            double changePointFraction,
            double arrivalBurstMultiplier,
            double arrivalBurstStartFraction,
            double arrivalBurstEndFraction,
            String quantityProfile,
            String arrivalProfile,
            String durationProfile,
            long baseArrivalIntervalSeconds,
            Map<String, Double> resourceWeights
    ) {
        public ScenarioParameters {
            requireText(name, "scenario name");
            requireText(quantityProfile, "quantityProfile");
            requireText(arrivalProfile, "arrivalProfile");
            requireText(durationProfile, "durationProfile");
            if (baseArrivalIntervalSeconds <= 0) {
                throw new IllegalArgumentException("baseArrivalIntervalSeconds must be positive");
            }
            resourceWeights = Collections.unmodifiableMap(
                    new LinkedHashMap<>(Objects.requireNonNull(resourceWeights, "resourceWeights"))
            );
        }
    }

    public record FoodCatalogEntry(
            String foodItemId,
            String name,
            FoodCategory foodCategory,
            ItemType itemType,
            KitchenResourceType resource,
            int initialPerItemEstimateSeconds,
            int preparationTimeMinutes
    ) {
        public FoodCatalogEntry {
            requireText(foodItemId, "foodItemId");
            requireText(name, "name");
            Objects.requireNonNull(foodCategory, "foodCategory");
            Objects.requireNonNull(itemType, "itemType");
            Objects.requireNonNull(resource, "resource");
            if (itemType != ItemType.COOKED) {
                throw new IllegalArgumentException(
                        "Experimental catalog entries must be cooked"
                );
            }
            if (initialPerItemEstimateSeconds <= 0
                    || preparationTimeMinutes <= 0
                    || initialPerItemEstimateSeconds
                    != preparationTimeMinutes * 60) {
                throw new IllegalArgumentException(
                        "Initial estimates must be positive whole preparation minutes"
                );
            }
        }
    }

    public record SchedulingInput(
            String experimentId,
            String scenarioId,
            String traceId,
            long seed,
            String cohort,
            String orderId,
            String orderItemId,
            String foodItemId,
            FoodCategory foodCategory,
            ItemType itemType,
            KitchenResourceType resource,
            int quantity,
            long arrivalSeconds,
            long eligibilitySeconds,
            int initialPerItemEstimateSeconds,
            long initialTotalPredictionSeconds,
            boolean scenarioChangePoint,
            boolean arrivalBurst,
            String priorityStatus,
            int priorityTotalPrepTimeMinutes,
            long priorityCreatedSeconds,
            int orderItemCount
    ) {
    }

    public record ActualObservation(
            String traceId,
            String orderItemId,
            long actualTotalDurationSeconds,
            BigDecimal actualPerItemDurationSeconds
    ) {
    }

    public record WorkloadRow(
            String experimentId,
            String scenarioId,
            String traceId,
            long seed,
            String cohort,
            String orderId,
            String orderItemId,
            String foodItemId,
            FoodCategory foodCategory,
            ItemType itemType,
            KitchenResourceType resource,
            int quantity,
            long arrivalSeconds,
            long eligibilitySeconds,
            int initialPerItemEstimateSeconds,
            long initialTotalPredictionSeconds,
            long actualTotalDurationSeconds,
            BigDecimal actualPerItemDurationSeconds,
            boolean scenarioChangePoint,
            boolean arrivalBurst,
            String priorityStatus,
            int priorityTotalPrepTimeMinutes,
            long priorityCreatedSeconds,
            int orderItemCount
    ) {
        public WorkloadRow {
            requireText(experimentId, "experimentId");
            requireText(scenarioId, "scenarioId");
            requireText(traceId, "traceId");
            requireText(cohort, "cohort");
            requireText(orderId, "orderId");
            requireText(orderItemId, "orderItemId");
            requireText(foodItemId, "foodItemId");
            Objects.requireNonNull(foodCategory, "foodCategory");
            Objects.requireNonNull(itemType, "itemType");
            Objects.requireNonNull(resource, "resource");
            Objects.requireNonNull(actualPerItemDurationSeconds,
                    "actualPerItemDurationSeconds");
            if (!"WARMUP".equals(cohort) && !"MEASURED".equals(cohort)) {
                throw new IllegalArgumentException("Unsupported cohort: " + cohort);
            }
            if (quantity <= 0
                    || arrivalSeconds < 0
                    || eligibilitySeconds < arrivalSeconds
                    || initialPerItemEstimateSeconds <= 0
                    || initialTotalPredictionSeconds <= 0
                    || actualTotalDurationSeconds <= 0
                    || actualPerItemDurationSeconds.signum() <= 0
                    || priorityTotalPrepTimeMinutes <= 0
                    || orderItemCount <= 0) {
                throw new IllegalArgumentException("Invalid workload row");
            }
            long expectedPrediction = Math.multiplyExact(
                    initialPerItemEstimateSeconds,
                    quantity
            );
            if (expectedPrediction != initialTotalPredictionSeconds) {
                throw new IllegalArgumentException(
                        "Initial total prediction must equal quantity-scaled estimate"
                );
            }
        }
    }
}
