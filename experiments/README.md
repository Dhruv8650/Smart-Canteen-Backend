# Phase E2 deterministic workload generation

Phase E2 produces model-independent synthetic workload inputs for the future
Phase E3 scheduling harness. It does not run a scheduling model, adaptive
learning comparison, database transaction, simulator, benchmark, or
production application.

The generator uses Java 17, the existing Jackson dependency, and the domain
enums `FoodCategory`, `ItemType`, and `KitchenResourceType`. All catalog items
are synthetic cooked items with explicit resources. Preparation estimates are
whole minutes because `FoodItem.prepTimeMinutes` is an integer field.

## Configuration

- `config/model-matrix.json` documents M1 through M4. M1 requires a future
  test-only conventional adapter because production flags do not disable the
  resource-aware `OrderService` path.
- `config/scenarios.json` defines eight scenarios and pilot, main, and stress
  stage sizes.
- `config/experiment-metadata.schema.json` documents the manifest shape.

The workload generator retains its historical baseline identifier for E2
compatibility. E3 and later result writers record the full commit hash and
actual worktree state at runtime. A formal run requires a clean committed
worktree. An explicitly marked development run may record an uncommitted
worktree instead of inventing a clean state.

## Workload semantics

Timestamps are nonnegative elapsed virtual seconds from zero. Arrival and
eligibility timestamps are generated without `LocalDateTime.now()`. Orders
contain one to three items and are assigned wholly to either `WARMUP` or
`MEASURED`. Actual durations are positive total execution seconds. The
normalized per-item value is derived from the generated total and quantity.

Actual durations are included for the future simulator and evaluator, but the
future scheduling adapter must not expose them before the corresponding task
completion event. The generated trace is identical for all future models.

## Pilot generation

Normal focused tests do not write pilot files. After compilation and the
focused tests pass, run the explicit opt-in generation entry point:

```powershell
.\mvnw.cmd "-Dtest=PhaseE2WorkloadGeneratorTest" "-Dphase.e2.generatePilot=true" test
```

This writes 32 traces, eight scenarios multiplied by four seeds, beneath
`target/experiments/datasets/`. The directory is covered by the repository's
`target/` Git ignore rule. Each trace contains:

- `workload-input.csv`
- `food-catalog.csv`
- `manifest.json`

The ordinary focused command is:

```powershell
.\mvnw.cmd "-Dtest=PhaseE2WorkloadGeneratorTest" test
```

Phase E2 does not generate main or stress datasets. The separate test-only
Phase E3 harness is described below.

## Phase E3 experimental harness

The test-only E3 harness is under
`src/test/java/com/smartcanteen/backend/experiment/e3/`. It reuses the E2
workload records and invokes the production decomposition, estimate lookup,
resource workload, bottleneck, queue, timeline, and adaptive estimator
services. M1 uses a deterministic test-only legacy-priority adapter because
the production legacy priority methods read the wall clock.

Run the focused harness with:

```powershell
.\mvnw.cmd "-Dtest=PhaseE3ExperimentalHarnessTest" test
```

The fast harness uses isolated stateful repository doubles. They preserve
production estimate lookup, creation, bounded learning, historical eligibility,
and replay markers. They do not reproduce PostgreSQL locking, transaction
isolation, or database latency. The limited S2/S8 validation writes 16
deterministic model/track outputs under `target/experiments/validation/`, and
all generated output remains Git-ignored. The PostgreSQL fidelity test is
`PhaseE3PostgresEstimatorFidelityTest` and uses the isolated
`jdbc:tc:postgresql:16-alpine:///phasee3` database when Docker is available.
Each output directory contains task predictions, execution observations, ETA
observations, resource intervals, queue-length observations, a run summary,
and a provenance manifest with SHA-256 checksums.

## Phase E4 order-level ETA evaluation

Phase E4 Track B adds frozen order-level completion forecasts at `ORDER_ARRIVAL`,
`FIRST_DISPATCH`, `FIRST_START`, and `NON_FINAL_COMPLETION`. Forecasts use the
production resource timeline for M2, M3, and M4. A missing finite timeline is
retained as an unavailable observation with its reason. Actual order completion
is attached only after the final task completes, so forecast values remain
immutable. M1 is represented as an explicitly unsupported conventional model.
Track A writes no order-level ETA file.

Queue length retains the event-observation mean and also exposes a sample-and-
hold time-weighted mean over the virtual measurement window. ETA metrics are
written by checkpoint with null values preserved for unavailable forecasts.

The main stage is explicit opt-in and is not run by ordinary tests:

```powershell
.\mvnw.cmd "-Dtest=PhaseE4PilotExperimentTest" "-Dphase.e4.runMain=true" test
```

The runner supports `phase.e4.scenarios`, `phase.e4.seeds`,
`phase.e4.workloadLimit`, `phase.e4.modelLimit`, and
`phase.e4.outputRoot` for bounded batches. The configured main stage contains
192 workload traces, four models, and two tracks, for 1,536 logical runs.
Existing run directories are rejected unless the explicit
`-Dphase.e4.allowOverwrite=true` option is supplied.
Validation outputs can be isolated below
`target/experiments/validation/order-eta/` without replacing earlier pilot
artifacts.

## E4C stress preparation

The committed stress stage contains scenarios `S2,S4,S5,S6,S7`, seeds
`3001,3002,3003,3004,3005`, 500 warm-up orders and 6500 measured orders.
This produces 25 shared workload traces and 200 logical runs when all four
models and both tracks are selected. Resource capacity is one channel for
each supported resource. Stress execution is explicit opt-in and may be
batched with `phase.e4.scenarios`, `phase.e4.seeds`, `phase.e4.models`,
`phase.e4.workloadLimit`, and separate `phase.e4.outputRoot` values.

The runner writes `runtime-measurements.json` beside each semantic result.
Monotonic `System.nanoTime()` values record workload generation, replay or
simulation duration, scheduling-call count and latency, lifecycle-call
counts, serialization duration and observed JVM heap usage. These timing
records remain separate from deterministic semantic output checksums. ETA
instrumentation is recorded as unavailable until the simulator exposes a
dedicated hook.

A bounded development check can use one representative stress workload and
the execution-aware models without starting Docker:

```powershell
& $mvnPath "-Dtest=PhaseE4PilotExperimentTest" "-Dphase.e4.runStress=true" "-Dphase.e4.allowUncommitted=true" "-Dphase.e4.scenarios=S2" "-Dphase.e4.seeds=3001" "-Dphase.e4.models=M3,M4" "-Dphase.e4.workloadLimit=1" "-Dphase.e4.outputRoot=target/experiments/validation/stress-preparation/stress-s2-3001" "-DargLine=-Xmx4g" test
```

For a formal committed-source run, omit `phase.e4.allowUncommitted`, use
isolated JVM batches, and retain the configured 25 traces. Do not present
virtual kitchen seconds as computational runtime or extrapolate a bounded
development check into a formal four-model comparison.

After all stress batches finish, verify and aggregate them with:

```powershell
& $mvnPath "-Dtest=PhaseE4CScalabilityPreparationTest" "-Dphase.e4c.aggregateStress=true" "-Dphase.e4c.aggregateInputRoot=target/experiments/results/stress-batches" "-Dphase.e4c.aggregateOutputRoot=target/experiments/results/stress-aggregate" "-Dphase.e4c.expectedRunCount=200" test
```

Aggregation rejects duplicate model/track runs, inconsistent workload
checksums, incompatible headers and incomplete expected run counts.
