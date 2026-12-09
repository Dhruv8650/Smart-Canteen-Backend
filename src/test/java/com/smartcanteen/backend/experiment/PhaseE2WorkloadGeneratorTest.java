package com.smartcanteen.backend.experiment;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartcanteen.backend.entity.FoodCategory;
import com.smartcanteen.backend.entity.ItemType;
import com.smartcanteen.backend.entity.KitchenResourceType;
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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PhaseE2WorkloadGeneratorTest {

    private final WorkloadGenerator.ScenarioConfiguration configuration;

    PhaseE2WorkloadGeneratorTest() {
        try {
            configuration = WorkloadGenerator.loadDefaultConfiguration();
        } catch (IOException exception) {
            throw new AssertionError("Unable to load E2 scenario configuration", exception);
        }
    }

    @Test
    void sameSeedAndConfigurationProduceIdenticalTraces(@TempDir Path first,
                                                         @TempDir Path second)
            throws IOException {
        WorkloadGenerator.ScenarioDefinition scenario = configuration.scenario("S1");
        ExperimentWorkload firstWorkload = WorkloadGenerator.generate(scenario, 1001L, 5, 15);
        ExperimentWorkload secondWorkload = WorkloadGenerator.generate(scenario, 1001L, 5, 15);

        assertEquals(firstWorkload, secondWorkload);
        ExperimentDatasetWriter writer = new ExperimentDatasetWriter();
        writer.write(firstWorkload, first);
        writer.write(secondWorkload, second);

        assertArrayEquals(
                Files.readAllBytes(first.resolve(firstWorkload.traceId()).resolve("workload-input.csv")),
                Files.readAllBytes(second.resolve(secondWorkload.traceId()).resolve("workload-input.csv"))
        );
        assertArrayEquals(
                Files.readAllBytes(first.resolve(firstWorkload.traceId()).resolve("manifest.json")),
                Files.readAllBytes(second.resolve(secondWorkload.traceId()).resolve("manifest.json"))
        );
    }

    @Test
    void differentSeedsProduceDifferentTraces() {
        WorkloadGenerator.ScenarioDefinition scenario = configuration.scenario("S1");
        ExperimentWorkload first = WorkloadGenerator.generate(scenario, 1001L, 5, 15);
        ExperimentWorkload second = WorkloadGenerator.generate(scenario, 1002L, 5, 15);

        assertNotEquals(first.rows(), second.rows());
        assertNotEquals(first.traceId(), second.traceId());
    }

    @Test
    void allEightScenariosGenerateWithPilotShape() {
        assertEquals(8, configuration.scenarios().size());
        for (WorkloadGenerator.ScenarioDefinition scenario : configuration.scenarios()) {
            ExperimentWorkload workload = WorkloadGenerator.generate(
                    scenario,
                    1001L,
                    configuration.pilot().warmupOrders(),
                    configuration.pilot().measuredOrders()
            );
            assertEquals(200, workload.totalOrders());
            assertEquals(50, workload.warmupOrders());
            assertEquals(150, workload.measuredOrders());
            assertFalse(workload.rows().isEmpty());
        }
    }

    @Test
    void catalogUsesOnlySupportedCookedDomainValues() {
        List<ExperimentWorkload.FoodCatalogEntry> catalog = WorkloadGenerator.catalog();
        assertEquals(8, catalog.size());
        for (KitchenResourceType resource : KitchenResourceType.values()) {
            assertEquals(2, catalog.stream()
                    .filter(entry -> entry.resource() == resource)
                    .count());
        }
        for (ExperimentWorkload.FoodCatalogEntry entry : catalog) {
            assertEquals(ItemType.COOKED, entry.itemType());
            assertTrue(entry.initialPerItemEstimateSeconds() % 60 == 0);
            assertEquals(
                    entry.initialPerItemEstimateSeconds() / 60,
                    entry.preparationTimeMinutes()
            );
            assertTrue(entry.foodCategory() == FoodCategory.MAIN
                    || entry.foodCategory() == FoodCategory.SNACK
                    || entry.foodCategory() == FoodCategory.BEVERAGE
                    || entry.foodCategory() == FoodCategory.DESSERT);
        }
    }

    @Test
    void rowsHaveValidReferencesQuantitiesDurationsAndPredictions() {
        ExperimentWorkload workload = WorkloadGenerator.generate(
                configuration.scenario("S7"),
                1001L,
                50,
                150
        );
        Set<String> catalogIds = workload.catalog().stream()
                .map(ExperimentWorkload.FoodCatalogEntry::foodItemId)
                .collect(Collectors.toSet());
        Set<String> orderItemIds = new HashSet<>();
        Map<String, Integer> orderCounts = new HashMap<>();
        for (ExperimentWorkload.WorkloadRow row : workload.rows()) {
            assertTrue(catalogIds.contains(row.foodItemId()));
            assertTrue(orderItemIds.add(row.orderItemId()));
            assertTrue(row.quantity() >= 1 && row.quantity() <= 5);
            assertTrue(row.actualTotalDurationSeconds() >= 1);
            assertEquals(
                    Math.multiplyExact(row.quantity(), row.initialPerItemEstimateSeconds()),
                    row.initialTotalPredictionSeconds()
            );
            assertEquals(
                    BigDecimal.valueOf(row.actualTotalDurationSeconds())
                            .divide(BigDecimal.valueOf(row.quantity()), 6, RoundingMode.HALF_UP),
                    row.actualPerItemDurationSeconds()
            );
            assertEquals("PENDING", row.priorityStatus());
            assertTrue(row.priorityTotalPrepTimeMinutes() >= 1);
            assertEquals(row.arrivalSeconds(), row.eligibilitySeconds());
            orderCounts.merge(row.orderId(), 1, Integer::sum);
        }
        assertTrue(orderCounts.values().stream().allMatch(count -> count >= 1 && count <= 3));
    }

    @Test
    void schedulingViewIsSeparateFromEvaluatorDurationObservations() {
        ExperimentWorkload workload = WorkloadGenerator.generate(
                configuration.scenario("S1"),
                1001L,
                5,
                15
        );
        assertEquals(workload.rows().size(), workload.schedulingInputs().size());
        assertEquals(workload.rows().size(), workload.evaluatorObservations().size());
        assertEquals(
                workload.rows().get(0).orderItemId(),
                workload.schedulingInputs().get(0).orderItemId()
        );
        assertEquals(
                workload.rows().get(0).actualTotalDurationSeconds(),
                workload.evaluatorObservations().get(0).actualTotalDurationSeconds()
        );
    }

    @Test
    void warmupAndMeasuredMembershipIsAssignedByCompleteOrder() {
        ExperimentWorkload workload = WorkloadGenerator.generate(
                configuration.scenario("S1"),
                1001L,
                50,
                150
        );
        Map<String, Set<String>> cohortsByOrder = new HashMap<>();
        workload.rows().forEach(row -> cohortsByOrder
                .computeIfAbsent(row.orderId(), ignored -> new HashSet<>())
                .add(row.cohort()));
        assertTrue(cohortsByOrder.values().stream().allMatch(cohorts -> cohorts.size() == 1));
        assertEquals(50, cohortsByOrder.values().stream()
                .filter(cohorts -> cohorts.contains("WARMUP"))
                .count());
        assertEquals(150, cohortsByOrder.values().stream()
                .filter(cohorts -> cohorts.contains("MEASURED"))
                .count());
    }

    @Test
    void arrivalsAreNonnegativeAndMonotonic() {
        for (WorkloadGenerator.ScenarioDefinition scenario : configuration.scenarios()) {
            ExperimentWorkload workload = WorkloadGenerator.generate(scenario, 1001L, 50, 150);
            long previous = -1L;
            String previousOrder = null;
            for (ExperimentWorkload.WorkloadRow row : workload.rows()) {
                if (!row.orderId().equals(previousOrder)) {
                    assertTrue(row.arrivalSeconds() >= 0);
                    assertTrue(row.arrivalSeconds() >= previous);
                    previous = row.arrivalSeconds();
                    previousOrder = row.orderId();
                }
            }
        }
    }

    @Test
    void underAndOverEstimationScenariosHaveExpectedDirection() {
        double underRatio = meanActualToInitial(
                WorkloadGenerator.generate(configuration.scenario("S2"), 1001L, 50, 150)
        );
        double overRatio = meanActualToInitial(
                WorkloadGenerator.generate(configuration.scenario("S3"), 1001L, 50, 150)
        );
        assertTrue(underRatio > 1.15, "S2 ratio was " + underRatio);
        assertTrue(overRatio < 0.85, "S3 ratio was " + overRatio);
    }

    @Test
    void distributionChangeUsesMeasuredCohortMidpoint() {
        ExperimentWorkload workload = WorkloadGenerator.generate(
                configuration.scenario("S4"),
                1001L,
                50,
                150
        );
        List<ExperimentWorkload.WorkloadRow> measured = workload.measuredRows();
        assertTrue(measured.stream().anyMatch(ExperimentWorkload.WorkloadRow::scenarioChangePoint));
        assertTrue(measured.stream().anyMatch(row -> !row.scenarioChangePoint()));
        double before = meanRatio(measured.stream()
                .filter(row -> !row.scenarioChangePoint())
                .toList());
        double after = meanRatio(measured.stream()
                .filter(ExperimentWorkload.WorkloadRow::scenarioChangePoint)
                .toList());
        assertTrue(before < 1.2, "before ratio was " + before);
        assertTrue(after > 1.2, "after ratio was " + after);
    }

    @Test
    void unevenDemandAndBurstScenariosEncodeTheirConfiguredWorkloadShape() {
        ExperimentWorkload uneven = WorkloadGenerator.generate(
                configuration.scenario("S5"),
                1001L,
                50,
                150
        );
        Map<KitchenResourceType, Long> resourceCounts = uneven.rows().stream()
                .collect(Collectors.groupingBy(
                        ExperimentWorkload.WorkloadRow::resource,
                        Collectors.counting()
                ));
        double grillShare = resourceCounts.get(KitchenResourceType.GRILL)
                / (double) uneven.rows().size();
        assertTrue(grillShare > 0.45 && grillShare < 0.75, "GRILL share was " + grillShare);
        assertTrue(resourceCounts.values().stream().allMatch(count -> count > 0));

        ExperimentWorkload burst = WorkloadGenerator.generate(
                configuration.scenario("S6"),
                1001L,
                50,
                150
        );
        List<Long> burstIntervals = intervals(burst, true);
        List<Long> normalIntervals = intervals(burst, false);
        assertFalse(burstIntervals.isEmpty());
        assertFalse(normalIntervals.isEmpty());
        assertTrue(mean(burstIntervals) < mean(normalIntervals) * 0.60);
    }

    @Test
    void mixedWorkloadIncludesHeterogeneousResourcesItemsAndQuantities() {
        ExperimentWorkload workload = WorkloadGenerator.generate(
                configuration.scenario("S7"),
                1001L,
                50,
                150
        );
        assertEquals(
                Set.of(KitchenResourceType.values()),
                workload.rows().stream()
                        .map(ExperimentWorkload.WorkloadRow::resource)
                        .collect(Collectors.toSet())
        );
        assertTrue(workload.rows().stream()
                .map(ExperimentWorkload.WorkloadRow::foodItemId)
                .distinct().count() >= 6);
        assertTrue(workload.rows().stream()
                .mapToInt(ExperimentWorkload.WorkloadRow::quantity)
                .max().orElse(0) >= 4);
    }

    @Test
    void exactStaticControlMatchesInitialPrediction() {
        ExperimentWorkload workload = WorkloadGenerator.generate(
                configuration.scenario("S8"),
                1001L,
                50,
                150
        );
        assertTrue(workload.rows().stream().allMatch(row ->
                row.actualTotalDurationSeconds() == row.initialTotalPredictionSeconds()
                        && !row.scenarioChangePoint()
                        && !row.arrivalBurst()
        ));
    }

    @Test
    void pilotConfigurationContainsFourSeedsAndEightScenarios() {
        assertEquals(List.of(1001L, 1002L, 1003L, 1004L), configuration.pilot().seeds());
        assertEquals(50, configuration.pilot().warmupOrders());
        assertEquals(150, configuration.pilot().measuredOrders());
        assertEquals(8, configuration.pilot().scenarios().size());
        assertEquals(24, configuration.main().seeds().size());
        assertEquals(5, configuration.stress().seeds().size());
    }

    @Test
    void writerProducesStableCsvAndManifestChecksums(@TempDir Path first,
                                                     @TempDir Path second)
            throws IOException {
        ExperimentWorkload workload = WorkloadGenerator.generate(
                configuration.scenario("S8"),
                1001L,
                5,
                15
        );
        ExperimentDatasetWriter writer = new ExperimentDatasetWriter();
        ExperimentDatasetWriter.DatasetOutput firstOutput = writer.write(workload, first);
        ExperimentDatasetWriter.DatasetOutput secondOutput = writer.write(workload, second);
        assertEquals(firstOutput.checksums(), secondOutput.checksums());

        Path firstManifest = firstOutput.directory().resolve("manifest.json");
        JsonNode manifest = new ObjectMapper().readTree(Files.readString(firstManifest));
        assertEquals(workload.traceId(), manifest.get("traceId").asText());
        assertEquals(64, manifest.get("checksums").get("workload-input.csv").asText().length());
        assertEquals(
                sha256(firstOutput.directory().resolve("workload-input.csv")),
                manifest.get("checksums").get("workload-input.csv").asText()
        );
        assertArrayEquals(
                Files.readAllBytes(firstOutput.directory().resolve("workload-input.csv")),
                Files.readAllBytes(secondOutput.directory().resolve("workload-input.csv"))
        );
    }

    @Test
    void generatesPilotDatasetsOnlyWhenExplicitlyRequested() throws IOException {
        Assumptions.assumeTrue(
                Boolean.getBoolean("phase.e2.generatePilot"),
                "Pass -Dphase.e2.generatePilot=true to generate pilot files"
        );
        List<ExperimentWorkload> workloads = WorkloadGenerator.generatePilot(configuration);
        assertEquals(32, workloads.size());
        new ExperimentDatasetWriter().writePilot(
                workloads,
                Path.of("target", "experiments", "datasets")
        );
    }

    private static double meanActualToInitial(ExperimentWorkload workload) {
        return meanRatio(workload.rows());
    }

    private static double meanRatio(List<ExperimentWorkload.WorkloadRow> rows) {
        return rows.stream()
                .mapToDouble(row -> row.actualTotalDurationSeconds()
                        / (double) row.initialTotalPredictionSeconds())
                .average()
                .orElseThrow();
    }

    private static List<Long> intervals(
            ExperimentWorkload workload,
            boolean burst
    ) {
        List<Long> result = new ArrayList<>();
        long previousArrival = 0L;
        boolean first = true;
        for (ExperimentWorkload.WorkloadRow row : workload.rows()) {
            if (row.arrivalBurst() != burst) {
                continue;
            }
            if (!first) {
                result.add(row.arrivalSeconds() - previousArrival);
            }
            previousArrival = row.arrivalSeconds();
            first = false;
        }
        return result;
    }

    private static double mean(List<Long> values) {
        return values.stream().mapToLong(Long::longValue).average().orElseThrow();
    }

    private static String sha256(Path path) throws IOException {
        try {
            return java.util.HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256")
                            .digest(Files.readAllBytes(path))
            );
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
