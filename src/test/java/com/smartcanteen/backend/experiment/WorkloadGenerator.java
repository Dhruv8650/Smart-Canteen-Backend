package com.smartcanteen.backend.experiment;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartcanteen.backend.entity.FoodCategory;
import com.smartcanteen.backend.entity.ItemType;
import com.smartcanteen.backend.entity.KitchenResourceType;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Generates model-independent, deterministic E2 workload traces. */
public final class WorkloadGenerator {

    public static final String SOURCE_COMMIT = "6c63dd1";
    public static final String SCHEMA_VERSION = "e2-v1";
    public static final String GENERATOR_VERSION = "e2-workload-generator-1";
    public static final List<Long> PILOT_SEEDS = List.of(1001L, 1002L, 1003L, 1004L);

    private static final double NOMINAL_OFFERED_LOAD = 0.65;

    private WorkloadGenerator() {
    }

    public record StageDefinition(
            List<Long> seeds,
            int warmupOrders,
            int measuredOrders,
            List<String> scenarios
    ) {
        public StageDefinition {
            seeds = List.copyOf(Objects.requireNonNull(seeds, "seeds"));
            scenarios = List.copyOf(Objects.requireNonNull(scenarios, "scenarios"));
            if (seeds.isEmpty() || warmupOrders < 0 || measuredOrders <= 0) {
                throw new IllegalArgumentException("Invalid stage definition");
            }
        }
    }

    public record ScenarioDefinition(
            String id,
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
            Map<String, Double> resourceWeights
    ) {
        public ScenarioDefinition {
            if (id == null || id.isBlank() || name == null || name.isBlank()) {
                throw new IllegalArgumentException("Scenario identity must be present");
            }
            if (expectedMultiplier <= 0.0
                    || variationFraction < 0.0
                    || changePointFraction < 0.0
                    || changePointFraction > 1.0
                    || arrivalBurstMultiplier < 1.0
                    || arrivalBurstStartFraction < 0.0
                    || arrivalBurstEndFraction > 1.0
                    || arrivalBurstStartFraction > arrivalBurstEndFraction) {
                throw new IllegalArgumentException("Invalid scenario parameters for " + id);
            }
            if (postChangeMultiplier != null && postChangeMultiplier <= 0.0) {
                throw new IllegalArgumentException("Invalid post-change multiplier for " + id);
            }
            quantityProfile = requireText(quantityProfile, "quantityProfile");
            arrivalProfile = requireText(arrivalProfile, "arrivalProfile");
            durationProfile = requireText(durationProfile, "durationProfile");
            resourceWeights = Collections.unmodifiableMap(
                    new LinkedHashMap<>(Objects.requireNonNull(resourceWeights, "resourceWeights"))
            );
            for (KitchenResourceType resource : KitchenResourceType.values()) {
                Double weight = resourceWeights.get(resource.name());
                if (weight == null || weight <= 0.0) {
                    throw new IllegalArgumentException(
                            "Every resource requires a positive weight in " + id
                    );
                }
            }
        }

        private static String requireText(String value, String field) {
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException(field + " must not be blank");
            }
            return value;
        }
    }

    public record ScenarioConfiguration(
            String schemaVersion,
            String generatorVersion,
            StageDefinition pilot,
            StageDefinition main,
            StageDefinition stress,
            List<ScenarioDefinition> scenarios
    ) {
        public ScenarioConfiguration {
            schemaVersion = Objects.requireNonNull(schemaVersion, "schemaVersion");
            generatorVersion = Objects.requireNonNull(generatorVersion, "generatorVersion");
            pilot = Objects.requireNonNull(pilot, "pilot");
            main = Objects.requireNonNull(main, "main");
            stress = Objects.requireNonNull(stress, "stress");
            scenarios = List.copyOf(Objects.requireNonNull(scenarios, "scenarios"));
            if (scenarios.size() != 8) {
                throw new IllegalArgumentException("E2 requires exactly eight scenarios");
            }
        }

        public ScenarioDefinition scenario(String id) {
            return scenarios.stream()
                    .filter(scenario -> scenario.id().equals(id))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Unknown scenario " + id));
        }
    }

    public static ScenarioConfiguration loadConfiguration(Path path) throws IOException {
        ObjectMapper mapper = new ObjectMapper();
        ScenarioConfiguration configuration = mapper.readValue(
                Files.readString(path),
                ScenarioConfiguration.class
        );
        validateConfiguration(configuration);
        return configuration;
    }

    public static Path defaultScenarioPath() {
        return Path.of("experiments", "config", "scenarios.json");
    }

    public static ScenarioConfiguration loadDefaultConfiguration() throws IOException {
        return loadConfiguration(defaultScenarioPath());
    }

    public static ExperimentWorkload generate(
            ScenarioDefinition scenario,
            long seed,
            int warmupOrders,
            int measuredOrders
    ) {
        Objects.requireNonNull(scenario, "scenario");
        if (warmupOrders < 0 || measuredOrders <= 0) {
            throw new IllegalArgumentException("Invalid workload stage size");
        }

        List<ExperimentWorkload.FoodCatalogEntry> catalog = catalog();
        Map<String, ExperimentWorkload.FoodCatalogEntry> byId = new LinkedHashMap<>();
        for (ExperimentWorkload.FoodCatalogEntry entry : catalog) {
            byId.put(entry.foodItemId(), entry);
        }

        DeterministicTrace trace = new DeterministicTrace(seed);
        String traceId = trace.traceId(scenario.id());
        int totalOrders = Math.addExact(warmupOrders, measuredOrders);
        long arrivalSeconds = 0L;
        long baseInterval = calculateBaseArrivalInterval(scenario, catalog);
        List<ExperimentWorkload.WorkloadRow> rows = new ArrayList<>();

        for (int orderNumber = 0; orderNumber < totalOrders; orderNumber++) {
            boolean arrivalBurst = isArrivalBurst(scenario, orderNumber, warmupOrders, measuredOrders);
            if (orderNumber > 0) {
                double jitter = 0.85 + (trace.nextDouble() * 0.30);
                double intensity = arrivalBurst ? scenario.arrivalBurstMultiplier() : 1.0;
                long interval = Math.max(
                        1L,
                        Math.round((baseInterval * jitter) / intensity)
                );
                arrivalSeconds = Math.addExact(arrivalSeconds, interval);
            }

            String cohort = orderNumber < warmupOrders ? "WARMUP" : "MEASURED";
            String orderId = DeterministicTrace.stableId(
                    "E2-" + scenario.id() + "-ORDER",
                    seed,
                    orderNumber + 1
            );
            int itemCount = chooseItemCount(trace);
            Set<String> chosenFoodIds = new HashSet<>();
            List<ExperimentWorkload.FoodCatalogEntry> orderCatalog = new ArrayList<>();
            for (int itemNumber = 0; itemNumber < itemCount; itemNumber++) {
                ExperimentWorkload.FoodCatalogEntry selected = chooseFoodItem(
                        scenario,
                        catalog,
                        trace,
                        chosenFoodIds
                );
                chosenFoodIds.add(selected.foodItemId());
                orderCatalog.add(selected);
            }

            List<Integer> orderQuantities = orderCatalog.stream()
                    .map(entry -> chooseQuantity(trace, scenario.quantityProfile()))
                    .toList();
            int priorityTotalPrepMinutes = calculatePriorityPrepMinutes(
                    orderCatalog,
                    orderQuantities
            );
            boolean changePoint = isChangePoint(scenario, orderNumber, warmupOrders, measuredOrders);
            double multiplier = changePoint && scenario.postChangeMultiplier() != null
                    ? scenario.postChangeMultiplier()
                    : scenario.expectedMultiplier();

            for (int itemNumber = 0; itemNumber < orderCatalog.size(); itemNumber++) {
                ExperimentWorkload.FoodCatalogEntry selected = orderCatalog.get(itemNumber);
                int quantity = orderQuantities.get(itemNumber);
                long initialTotal = Math.multiplyExact(
                        selected.initialPerItemEstimateSeconds(),
                        quantity
                );
                long actualTotal = actualDuration(
                        selected.initialPerItemEstimateSeconds(),
                        quantity,
                        multiplier,
                        scenario.variationFraction(),
                        scenario.durationProfile(),
                        trace
                );
                BigDecimal actualPerItem = BigDecimal.valueOf(actualTotal)
                        .divide(BigDecimal.valueOf(quantity), 6, RoundingMode.HALF_UP);
                String orderItemId = orderId + "-ITEM-" + (itemNumber + 1);

                rows.add(new ExperimentWorkload.WorkloadRow(
                        "phase-e2",
                        scenario.id(),
                        traceId,
                        seed,
                        cohort,
                        orderId,
                        orderItemId,
                        selected.foodItemId(),
                        selected.foodCategory(),
                        selected.itemType(),
                        selected.resource(),
                        quantity,
                        arrivalSeconds,
                        arrivalSeconds,
                        selected.initialPerItemEstimateSeconds(),
                        initialTotal,
                        actualTotal,
                        actualPerItem,
                        changePoint,
                        arrivalBurst,
                        "PENDING",
                        priorityTotalPrepMinutes,
                        arrivalSeconds,
                        itemCount
                ));
            }
        }

        ExperimentWorkload.ScenarioParameters parameters = new ExperimentWorkload.ScenarioParameters(
                scenario.name(),
                scenario.expectedMultiplier(),
                scenario.postChangeMultiplier(),
                scenario.variationFraction(),
                scenario.changePointFraction(),
                scenario.arrivalBurstMultiplier(),
                scenario.arrivalBurstStartFraction(),
                scenario.arrivalBurstEndFraction(),
                scenario.quantityProfile(),
                scenario.arrivalProfile(),
                scenario.durationProfile(),
                baseInterval,
                scenario.resourceWeights()
        );
        return new ExperimentWorkload(
                "phase-e2",
                scenario.id(),
                traceId,
                seed,
                SOURCE_COMMIT,
                SCHEMA_VERSION,
                warmupOrders,
                measuredOrders,
                parameters,
                catalog,
                rows
        );
    }

    public static List<ExperimentWorkload> generatePilot(ScenarioConfiguration configuration) {
        List<ExperimentWorkload> workloads = new ArrayList<>();
        for (String scenarioId : configuration.pilot().scenarios()) {
            ScenarioDefinition scenario = configuration.scenario(scenarioId);
            for (Long seed : configuration.pilot().seeds()) {
                workloads.add(generate(
                        scenario,
                        seed,
                        configuration.pilot().warmupOrders(),
                        configuration.pilot().measuredOrders()
                ));
            }
        }
        return workloads;
    }

    public static List<ExperimentWorkload.FoodCatalogEntry> catalog() {
        return List.of(
                new ExperimentWorkload.FoodCatalogEntry(
                        "E2-GRILL-01", "Synthetic Grill One", FoodCategory.MAIN,
                        ItemType.COOKED, KitchenResourceType.GRILL, 180, 3
                ),
                new ExperimentWorkload.FoodCatalogEntry(
                        "E2-GRILL-02", "Synthetic Grill Two", FoodCategory.MAIN,
                        ItemType.COOKED, KitchenResourceType.GRILL, 240, 4
                ),
                new ExperimentWorkload.FoodCatalogEntry(
                        "E2-FRYER-01", "Synthetic Fryer One", FoodCategory.SNACK,
                        ItemType.COOKED, KitchenResourceType.FRYER, 120, 2
                ),
                new ExperimentWorkload.FoodCatalogEntry(
                        "E2-FRYER-02", "Synthetic Fryer Two", FoodCategory.SNACK,
                        ItemType.COOKED, KitchenResourceType.FRYER, 180, 3
                ),
                new ExperimentWorkload.FoodCatalogEntry(
                        "E2-BEVERAGE-01", "Synthetic Beverage One", FoodCategory.BEVERAGE,
                        ItemType.COOKED, KitchenResourceType.BEVERAGE, 60, 1
                ),
                new ExperimentWorkload.FoodCatalogEntry(
                        "E2-BEVERAGE-02", "Synthetic Beverage Two", FoodCategory.BEVERAGE,
                        ItemType.COOKED, KitchenResourceType.BEVERAGE, 120, 2
                ),
                new ExperimentWorkload.FoodCatalogEntry(
                        "E2-PREPARATION-01", "Synthetic Preparation One", FoodCategory.DESSERT,
                        ItemType.COOKED, KitchenResourceType.PREPARATION, 120, 2
                ),
                new ExperimentWorkload.FoodCatalogEntry(
                        "E2-PREPARATION-02", "Synthetic Preparation Two", FoodCategory.DESSERT,
                        ItemType.COOKED, KitchenResourceType.PREPARATION, 180, 3
                )
        );
    }

    private static void validateConfiguration(ScenarioConfiguration configuration) {
        Set<String> ids = new HashSet<>();
        for (ScenarioDefinition scenario : configuration.scenarios()) {
            if (!ids.add(scenario.id())) {
                throw new IllegalArgumentException("Duplicate scenario " + scenario.id());
            }
        }
        for (String scenarioId : configuration.pilot().scenarios()) {
            configuration.scenario(scenarioId);
        }
    }

    private static long calculateBaseArrivalInterval(
            ScenarioDefinition scenario,
            List<ExperimentWorkload.FoodCatalogEntry> catalog
    ) {
        double meanItems = scenario.quantityProfile().equals("mixed") ? 1.85 : 1.5;
        double meanQuantity = scenario.quantityProfile().equals("mixed") ? 1.95 : 1.45;
        double maximumResourceWork = 0.0;
        for (KitchenResourceType resource : KitchenResourceType.values()) {
            double averageEstimate = catalog.stream()
                    .filter(entry -> entry.resource() == resource)
                    .mapToInt(ExperimentWorkload.FoodCatalogEntry::initialPerItemEstimateSeconds)
                    .average()
                    .orElseThrow();
            double expectedWork = scenario.resourceWeights().get(resource.name())
                    * meanItems
                    * meanQuantity
                    * averageEstimate;
            maximumResourceWork = Math.max(maximumResourceWork, expectedWork);
        }
        return Math.max(1L, (long) Math.ceil(maximumResourceWork / NOMINAL_OFFERED_LOAD));
    }

    private static int chooseItemCount(DeterministicTrace trace) {
        double value = trace.nextDouble();
        if (value < 0.60) {
            return 1;
        }
        if (value < 0.90) {
            return 2;
        }
        return 3;
    }

    private static int chooseQuantity(DeterministicTrace trace, String profile) {
        double value = trace.nextDouble();
        if ("mixed".equals(profile)) {
            if (value < 0.55) return 1;
            if (value < 0.75) return 2;
            if (value < 0.90) return 3;
            if (value < 0.97) return 4;
            return 5;
        }
        if (value < 0.70) return 1;
        if (value < 0.90) return 2;
        if (value < 0.96) return 3;
        if (value < 0.99) return 4;
        return 5;
    }

    private static ExperimentWorkload.FoodCatalogEntry chooseFoodItem(
            ScenarioDefinition scenario,
            List<ExperimentWorkload.FoodCatalogEntry> catalog,
            DeterministicTrace trace,
            Set<String> chosenFoodIds
    ) {
        List<ExperimentWorkload.FoodCatalogEntry> eligible = catalog.stream()
                .filter(entry -> !chosenFoodIds.contains(entry.foodItemId()))
                .sorted(Comparator.comparing(ExperimentWorkload.FoodCatalogEntry::foodItemId))
                .toList();
        double target = trace.nextDouble();
        double cumulative = 0.0;
        for (KitchenResourceType resource : KitchenResourceType.values()) {
            cumulative += scenario.resourceWeights().get(resource.name());
            if (target <= cumulative) {
                List<ExperimentWorkload.FoodCatalogEntry> resourceEntries = eligible.stream()
                        .filter(entry -> entry.resource() == resource)
                        .toList();
                if (!resourceEntries.isEmpty()) {
                    return resourceEntries.get(trace.nextInt(resourceEntries.size()));
                }
            }
        }
        return eligible.get(trace.nextInt(eligible.size()));
    }

    private static int calculatePriorityPrepMinutes(
            List<ExperimentWorkload.FoodCatalogEntry> orderCatalog,
            List<Integer> quantities
    ) {
        long seconds = 0L;
        for (int index = 0; index < orderCatalog.size(); index++) {
            ExperimentWorkload.FoodCatalogEntry entry = orderCatalog.get(index);
            int quantity = quantities.get(index);
            seconds = Math.addExact(
                    seconds,
                    Math.multiplyExact(entry.initialPerItemEstimateSeconds(), quantity)
            );
        }
        return Math.max(1, (int) Math.ceil(seconds / 60.0));
    }

    private static long actualDuration(
            int initialPerItemEstimate,
            int quantity,
            double multiplier,
            double variationFraction,
            String durationProfile,
            DeterministicTrace trace
    ) {
        double variation = "exact".equals(durationProfile)
                ? 1.0
                : 1.0 + ((trace.nextDouble() * 2.0 - 1.0) * variationFraction);
        double total = initialPerItemEstimate * (double) quantity * multiplier * variation;
        long rounded = Math.round(total);
        return Math.max(1L, rounded);
    }

    private static boolean isChangePoint(
            ScenarioDefinition scenario,
            int orderNumber,
            int warmupOrders,
            int measuredOrders
    ) {
        if (scenario.postChangeMultiplier() == null || scenario.changePointFraction() <= 0.0) {
            return false;
        }
        int changePointOrder = warmupOrders
                + (int) Math.floor(measuredOrders * scenario.changePointFraction());
        return orderNumber >= changePointOrder;
    }

    private static boolean isArrivalBurst(
            ScenarioDefinition scenario,
            int orderNumber,
            int warmupOrders,
            int measuredOrders
    ) {
        if (scenario.arrivalBurstMultiplier() <= 1.0) {
            return false;
        }
        int start = warmupOrders
                + (int) Math.floor(measuredOrders * scenario.arrivalBurstStartFraction());
        int end = warmupOrders
                + (int) Math.ceil(measuredOrders * scenario.arrivalBurstEndFraction());
        return orderNumber >= start && orderNumber < end;
    }
}
