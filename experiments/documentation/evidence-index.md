# Evidence Index

## Evidence package identity

This index identifies the evidence used by the E6 patent-supporting documentation. The authoritative statistical package is the E5 output already present under `target/experiments/analysis/`. No raw observations were reread and no E5 calculations or figures were regenerated for E6.

| Package element | Path | Status | Use |
| --- | --- | --- | --- |
| Analysis manifest | `target/experiments/analysis/analysis_manifest.json` | Authoritative E5 metadata | Records included runs, exclusions, inputs, seed, bootstrap/sign-flip settings, provenance, limitations, and output inventory |
| E5 report | `target/experiments/analysis/e5_report.md` | Authoritative E5 narrative | Records the executed methodology, findings, and interpretation boundaries |
| Descriptive statistics | `target/experiments/analysis/tables/descriptive_statistics.csv` | Authoritative calculated table | Means, medians, standard deviations, and scenario/model summaries |
| Paired M3/M4 results | `target/experiments/analysis/tables/paired_m3_m4.csv` | Authoritative calculated table | Paired differences, bootstrap intervals, significance tests, effect sizes, percentage handling, and Holm adjustment |
| ETA available-case table | `target/experiments/analysis/tables/eta_available_case.csv` | Authoritative calculated table | Accuracy among forecasts with valid predictions, with coverage kept separate |
| ETA common-available table | `target/experiments/analysis/tables/eta_common_available.csv` | Authoritative calculated table | Matched order identities/checkpoints, with order arrival as the primary checkpoint |
| ETA matched run metrics | `target/experiments/analysis/tables/eta_matched_run_metrics.csv` | Authoritative calculated table | Matched ETA run-level comparisons |
| ETA run metrics | `target/experiments/analysis/tables/eta_run_metrics.csv` | Authoritative calculated table | Run-level ETA accuracy and availability summaries |
| Semantic run metrics | `target/experiments/analysis/tables/semantic_run_metrics.csv` | Authoritative calculated table | Run-level preparation and operational outcomes |
| Scalability summary | `target/experiments/analysis/tables/scalability_summary.csv` | Authoritative calculated table | Scheduling latency, observed heap, and runtime summaries |
| Runtime measurements | `target/experiments/analysis/tables/runtime_run_measurements.csv` | Authoritative calculated table | Run-level computational measurements |

The E5 output inventory contains 29 files: one manifest, one report, nine calculated tables, and nine figures in both PNG and SVG formats. The E5 analysis script remains reusable at `experiments/analysis/run_e5_analysis.py`.

## Figures

Every figure has a 300-DPI PNG and an SVG counterpart in `target/experiments/analysis/figures/`.

| Figure | Files | Evidence use |
| --- | --- | --- |
| 1 | `01_preparation_mae_by_scenario.png`, `.svg` | Preparation MAE by scenario and model |
| 2 | `02_preparation_rmse_by_scenario.png`, `.svg` | Preparation RMSE by scenario and model |
| 3 | `03_paired_adaptive_estimation_improvements.png`, `.svg` | Paired M4/M3 adaptive-estimation differences with intervals |
| 4 | `04_order_eta_accuracy_by_scenario.png`, `.svg` | Order-arrival ETA accuracy by scenario |
| 5 | `05_forecast_accuracy_versus_coverage.png`, `.svg` | Accuracy/coverage trade-off and available-case interpretation |
| 6 | `06_operational_performance_comparison.png`, `.svg` | Waiting and order completion comparison |
| 7 | `07_scheduling_latency_comparison.png`, `.svg` | Harness scheduling latency comparison |
| 8 | `08_observed_heap_usage_comparison.png`, `.svg` | Observed JVM heap comparison; not process peak memory |
| 9 | `09_cross_scale_computational_measurements.png`, `.svg` | Comparable computational measurements; not a complexity proof |

## Experimental artifact status

### Formal artifacts used by E5

| Artifact | Role | Status in E5 |
| --- | --- | --- |
| `target/experiments/results/main-formal-batched/` | Main formal batched results | Included after formal audit; 1536 completed main runs |
| `target/experiments/results/stress-formal/` | Stress formal aggregate/results | Included after formal audit; 200 completed stress runs |
| `target/experiments/results/stress-batches/` | Stress batch inputs and completed retry handling | Included only for audited complete formal batches; incomplete/failed attempts excluded |

The manifest records 1736 included semantic runs, 3472 ETA run-checkpoint rows, 868 matched ETA run-checkpoint rows, and 200 complete runtime runs. These counts are the E5 analysis population, not a claim that every file under the results tree is valid evidence.

### Preliminary, validation, or development artifacts

The following existing locations are not E5 formal inputs and should not be cited as primary formal evidence:

- `target/experiments/results/pilot/`
- `target/experiments/results/pilot-corrected/`
- `target/experiments/results/main-preflight/`
- `target/experiments/results/main-formal-s6-test/`
- Any validation, preflight, preparation, or development-only output referenced by the experiment reports.

These artifacts can document development history if needed, but they are not interchangeable with the audited formal package.

### Superseded, retried, or excluded artifacts

- `target/experiments/results/main-formal/` and `target/experiments/results/main-formal-retry/` are historical/non-authoritative main result trees relative to the batched E5 input. Use the audited batched package for E5 claims.
- The incomplete `S5-3005` stress attempt is excluded. The completed `S5-3005-retry` result is the eligible replacement where recorded by the stress audit.
- Failed attempts, incomplete runs, pilot artifacts, and validation artifacts remain preserved for provenance but must not be pooled with the 1736 E5 completed formal runs.

Do not delete or overwrite these historical trees solely to make the evidence directory look uniform. Preserve their status labels when archiving.

## Source and implementation provenance

| Commit | Date | Role |
| --- | --- | --- |
| `e24f2a4144cac817cacb2c0f882520383f2c5e59` (`e24f2a4`) | 2026-12-09 | Main source state; excludes completed historical orders from static scheduling workloads |
| `773ddf3351c6103cd2b404da28ddade6fe0bd826` (`773ddf3`) | 2026-12-09 | Main experimental baseline; order-level ETA instrumentation and main runner |
| `7551af2383290f5dc324a431db52316fb849adec` (`7551af2`) | 2026-12-10 | Stress source state; scalability measurement and reproducible stress evaluation framework |

The E5 manifest records the main source commit as `e24f2a4`, the main experimental baseline commit as `773ddf3`, and the stress source commit as `7551af2`. It also records clean committed worktrees for the formal source states. The main formal results retain the historical E2 workload-baseline provenance limitation for compatibility; the separate E3/E4 source provenance does not remove that limitation.

## Preservation and reproduction instructions

1. Preserve `target/experiments/analysis/` as an immutable E5 snapshot, including the manifest, report, all nine tables, and both formats of all nine figures.
2. Preserve the three formal result locations and their audit/retry context without renaming or pooling preliminary, incomplete, or superseded artifacts.
3. Preserve the source commit identifiers above with the evidence package. If the repository is archived, record the repository revision and Python environment used for E5.
4. To reproduce the E5 analysis in a new workspace, run `python experiments/analysis/run_e5_analysis.py` from the repository root against the existing audited inputs. The manifest settings must remain fixed: random seed `20261210`, 10,000 paired bootstrap resamples, and 20,000 sign-flip draws.
5. Compare a reproduction against the existing tables and manifest before using it in a patent appendix. Do not overwrite the original output snapshot; write any comparison run to a separate directory.
6. Do not run Java, Maven, simulations, database checks, or figure generation as part of preserving this documentation-only package. PostgreSQL fidelity verification remains deferred.

## Citation guidance for the patent draft

- Cite the implementation source files for mechanism descriptions.
- Cite `analysis_manifest.json` and `e5_report.md` for population, exclusions, methods, provenance, and limitations.
- Cite `paired_m3_m4.csv` and `descriptive_statistics.csv` for preparation and operational statistics.
- Cite `eta_available_case.csv` and `eta_common_available.csv` for ETA accuracy/coverage and matched common-available results.
- Cite `scalability_summary.csv` and `runtime_run_measurements.csv` for computational measurements, using the required harness/observed-heap labels.
- Use the PNG figures for ordinary patent-document insertion and the SVG figures when vector artwork is accepted.
- Preserve unfavorable and neutral scenario rows alongside favorable rows; do not cite only the aggregate favorable results.

