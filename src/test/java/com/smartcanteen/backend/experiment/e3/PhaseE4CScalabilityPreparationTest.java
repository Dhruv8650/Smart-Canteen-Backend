package com.smartcanteen.backend.experiment.e3;

import com.smartcanteen.backend.experiment.ExperimentWorkload;
import com.smartcanteen.backend.experiment.WorkloadGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Focused database-free checks for E4C stress preparation and instrumentation. */
class PhaseE4CScalabilityPreparationTest {

    @Test
    void runtimeProvenanceRecordsActualRepositoryState() {
        RuntimeProvenance.Snapshot provenance = RuntimeProvenance.capture();
        assertTrue(provenance.sourceCommit().matches("[0-9a-f]{40}"));
        assertTrue(
                provenance.sourceState().equals("CLEAN_COMMITTED_WORKTREE")
                        || provenance.sourceState().equals("UNCOMMITTED_WORKTREE")
        );
    }

    @Test
    void missingRepositoryProvenanceIsExplicitlyUnknown(@TempDir Path directory) {
        RuntimeProvenance.Snapshot provenance = RuntimeProvenance.capture(directory);
        assertEquals("UNKNOWN", provenance.sourceCommit());
        assertEquals("UNKNOWN", provenance.sourceState());
        assertThrows(
                IllegalStateException.class,
                () -> RuntimeProvenance.requireCommitted(provenance)
        );
    }

    @Test
    void stressConfigurationDefinesTheEstablishedInventory() throws IOException {
        WorkloadGenerator.ScenarioConfiguration configuration =
                WorkloadGenerator.loadDefaultConfiguration();
        assertEquals(List.of("S2", "S4", "S5", "S6", "S7"),
                configuration.stress().scenarios());
        assertEquals(List.of(3001L, 3002L, 3003L, 3004L, 3005L),
                configuration.stress().seeds());
        assertEquals(500, configuration.stress().warmupOrders());
        assertEquals(6500, configuration.stress().measuredOrders());
        assertEquals(25, configuration.stress().scenarios().size()
                * configuration.stress().seeds().size());
        assertEquals(200, 25 * ExperimentalModel.values().length * 2);
    }

    @Test
    void timingUsesMonotonicNanosecondsAndExactUnitConversion() {
        TimingRecorder.Snapshot snapshot = new TimingRecorder.Snapshot(
                10_000_000L,
                3L,
                7_000L,
                4L,
                1_234_567L,
                List.of(100_000L, 200_000L, 300_000L, 400_000L),
                2L,
                200L,
                2L,
                300L,
                2L,
                400L,
                1234L
        );
        assertEquals(250.0, snapshot.schedulingMeanMicros(), 0.0000001);
        assertEquals(200.0, snapshot.schedulingMedianMicros(), 0.0000001);
        assertEquals(400.0, snapshot.schedulingP95Micros(), 0.0000001);
        assertEquals(1234.567, TimingRecorder.Snapshot.nanosToMicros(1_234_567L),
                0.0000001);
        assertEquals(4L, snapshot.schedulingCalls());
        assertEquals(1234L, snapshot.peakHeapBytes());
    }

    @Test
    void instrumentationDoesNotChangeSemanticSimulation() throws IOException {
        ExperimentWorkload workload = WorkloadGenerator.generate(
                WorkloadGenerator.loadDefaultConfiguration().scenario("S8"),
                1001L,
                0,
                12
        );
        DiscreteEventKitchenSimulator.SimulationResult plain =
                new DiscreteEventKitchenSimulator().run(
                        workload,
                        new ProductionSchedulingAdapter(
                                ExperimentalModel.M3_STATIC_EXECUTION_AWARE,
                                new ExperimentalEstimateState(false)
                        )
                );
        TimingRecorder timing = new TimingRecorder();
        DiscreteEventKitchenSimulator.SimulationResult measured =
                new DiscreteEventKitchenSimulator().run(
                        workload,
                        new MeasuredExperimentalModelAdapter(
                                new ProductionSchedulingAdapter(
                                        ExperimentalModel.M3_STATIC_EXECUTION_AWARE,
                                        new ExperimentalEstimateState(false)
                                ),
                                timing
                        )
                );
        assertEquals(plain.taskIntervals(), measured.taskIntervals());
        assertEquals(plain.orderCompletionSeconds(), measured.orderCompletionSeconds());
        assertTrue(timing.snapshot().schedulingCalls() > 0L);
    }

    @Test
    void deterministicSemanticChecksumIsStable() throws IOException {
        WorkloadGenerator.ScenarioDefinition scenario =
                WorkloadGenerator.loadDefaultConfiguration().scenario("S2");
        ExperimentWorkload first = WorkloadGenerator.generate(scenario, 3001L, 2, 6);
        ExperimentWorkload second = WorkloadGenerator.generate(scenario, 3001L, 2, 6);
        ExperimentWorkload different = WorkloadGenerator.generate(scenario, 3002L, 2, 6);
        assertEquals(checksum(first), checksum(second));
        assertNotEquals(checksum(first), checksum(different));
    }

    @Test
    void exactNegativeControlPreservesStaticPrediction() throws IOException {
        ExperimentWorkload workload = WorkloadGenerator.generate(
                WorkloadGenerator.loadDefaultConfiguration().scenario("S8"),
                1001L,
                2,
                6
        );
        assertTrue(workload.rows().stream().allMatch(row ->
                row.initialTotalPredictionSeconds()
                        == row.actualTotalDurationSeconds()
        ));
    }

    @Test
    void formalExecutionRejectsUnverifiedSource() {
        assertThrows(
                IllegalStateException.class,
                () -> RuntimeProvenance.requireCommitted(
                        new RuntimeProvenance.Snapshot(
                                "e24f2a4144cac817cacb2c0f882520383f2c5e59",
                                "UNCOMMITTED_WORKTREE",
                                " M test"
                        )
                )
        );
    }

    @Test
    void writeHistoricalProvenanceAuditWhenExplicitlyRequested() throws IOException {
        Assumptions.assumeTrue(
                Boolean.getBoolean("phase.e4c.writeProvenanceAudit"),
                "Explicit audit generation only"
        );
        Path formalRoot = Path.of(
                "target", "experiments", "results", "main-formal-batched"
        );
        Path output = Path.of(
                "target", "experiments", "validation",
                "stress-preparation", "provenance-audit.json"
        );
        ProvenanceAuditWriter.write(formalRoot, output);
        assertTrue(Files.exists(output));
    }

    @Test
    void stressBatchAggregationVerifiesUniqueRunsAndWorkloads(@TempDir Path directory)
            throws IOException {
        String header = "scenario_id,seed,trace_id,model,track,workload_checksum";
        Path first = Files.createDirectories(directory.resolve("batch-a"));
        Path second = Files.createDirectories(directory.resolve("batch-b"));
        Files.writeString(
                first.resolve("stress-summary.csv"),
                header + "\nS2,3001,t1,M3,TRACK_A,c1\n",
                java.nio.charset.StandardCharsets.UTF_8
        );
        Files.writeString(
                second.resolve("stress-summary.csv"),
                header + "\nS2,3001,t1,M4,TRACK_B,c1\n",
                java.nio.charset.StandardCharsets.UTF_8
        );
        StressResultAggregator.AggregateResult result =
                StressResultAggregator.aggregate(
                        directory,
                        directory.resolve("aggregate"),
                        2,
                        false
                );
        assertEquals(2, result.runCount());
        assertEquals(1, result.workloadCount());
        assertTrue(Files.exists(result.manifestPath()));
    }

    @Test
    void aggregateConfiguredStressBatchesWhenExplicitlyRequested() throws IOException {
        Assumptions.assumeTrue(
                Boolean.getBoolean("phase.e4c.aggregateStress"),
                "Explicit stress aggregation only"
        );
        Path input = Path.of(System.getProperty(
                "phase.e4c.aggregateInputRoot",
                "target/experiments/results/stress-batches"
        ));
        Path output = Path.of(System.getProperty(
                "phase.e4c.aggregateOutputRoot",
                "target/experiments/results/stress-aggregate"
        ));
        int expected = Integer.getInteger("phase.e4c.expectedRunCount", 200);
        StressResultAggregator.aggregate(
                input,
                output,
                expected,
                Boolean.getBoolean("phase.e4c.allowAggregateOverwrite")
        );
    }

    private String checksum(ExperimentWorkload workload) {
        StringBuilder value = new StringBuilder();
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
                            value.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)
                    )
            );
        } catch (Exception exception) {
            throw new AssertionError(exception);
        }
    }
}
