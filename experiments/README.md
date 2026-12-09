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

The verified source baseline is `6c63dd1`. The generator records this commit,
the schema version, generator version, scenario parameters, seed, catalog,
counts, distributions, and checksums in every manifest.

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
