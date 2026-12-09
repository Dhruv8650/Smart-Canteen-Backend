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

Phase E2 does not generate main or stress datasets. It also does not implement
the Phase E3 simulator or model runners.
