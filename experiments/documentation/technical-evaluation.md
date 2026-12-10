# Technical Evaluation

## Scope and status

This document records the E5 statistical analysis of the completed formal experiment package for **Adaptive Resource-Aware Kitchen Scheduling and Dynamic Completion-Time Estimation for a Smart Canteen Management System**. It is a technical evidence summary, not a legal opinion and not a conclusion on patent novelty or inventive step.

The analysis uses the existing E5 outputs under `target/experiments/analysis/`. It does not reopen raw observations, rerun Java experiments, or regenerate figures. The analysis was exploratory because the descriptive outcomes were established before formal inference.

## Technical mechanism

The implemented scheduling path combines the following mechanisms:

1. **Preparation-time feedback.** At task completion, the adaptive estimator reads the prior food-item/resource estimate, the predicted duration, the actual duration, and the quantity. The update is applied inside the completion transaction after the parent order is locked. The estimate is persisted per food item and resource, including an update timestamp.
2. **Bounded adaptive estimation.** The production estimator applies a configured learning rate to a bounded prediction error. The formal configuration uses a learning rate of `0.25`, a maximum error contribution of `300` seconds per quantity unit, and estimate bounds of `1` to `7200` seconds. Invalid or unavailable observations do not update the estimate.
3. **Resource workload recalculation.** Scheduling tasks are aggregated by required kitchen resource. Finite task duration contributes to resource workload and congestion/pressure; unknown active work remains represented as a scheduling constraint rather than being silently treated as zero work.
4. **Priority adjustment.** Priority combines waiting time, remaining preparation work, order status, duration-weighted resource pressure, and a bottleneck contribution. The resource adjustment is capped, so the resource-aware component is bounded rather than unbounded priority amplification.
5. **Timeline generation.** The resource timeline service builds per-resource schedules, resource availability times, order-ready times, and a bottleneck resource. Finite work is placed on the resource timeline; overdue or unknown active work can block later scheduling instead of producing a falsely precise completion time.
6. **Dynamic order ETA.** The E4/E5 harness captures frozen order-level forecasts at supported checkpoints: order arrival, first dispatch, first start, and non-final completion. Actual completion is attached only after the order is complete. Forecast unavailability is retained with a reason and is not converted to zero error.

The implementation anchors are `src/main/java/com/smartcanteen/backend/service/scheduling/AdaptivePreparationTimeEstimatorService.java`, `src/main/java/com/smartcanteen/backend/service/scheduling/impl/ResourceWorkloadServiceImpl.java`, `src/main/java/com/smartcanteen/backend/service/PriorityService.java`, and `src/main/java/com/smartcanteen/backend/service/scheduling/impl/ResourceTimelineSchedulingServiceImpl.java`. ETA observation semantics are defined in `src/test/java/com/smartcanteen/backend/experiment/e3/OrderEtaObservation.java` and `src/test/java/com/smartcanteen/backend/experiment/e3/EtaMetrics.java`.

## Models and evaluation tracks

| Model | Technical configuration | Evaluation role |
| --- | --- | --- |
| M1 | Conventional static baseline adapter; no task execution or adaptive/resource-aware scheduling | Baseline for preparation and selected scheduling comparisons; ETA unsupported |
| M2 | Static resource-aware scheduling with resource workload, congestion, priority, bottleneck, and timeline logic | Separates resource-aware scheduling from execution feedback |
| M3 | M2 plus task execution, execution-aware remaining work, and adaptive scheduling without adaptive learning | Primary non-learning comparator |
| M4 | M3 plus adaptive preparation-time estimation and completion feedback | Primary adaptive comparator |

Track A measures task preparation-time estimation and does not produce operational order ETA forecasts by design. Track B executes tasks through the scheduling path and records waiting time, order completion time, operational checkpoints, ETA availability, ETA error, scheduling latency, observed heap, and runtime measurements. The primary statistical comparison is M4 versus M3, with differences defined as M4 minus M3; negative values are favorable for lower-is-better outcomes.

## Experimental methodology

The formal package contains `1736` completed runs: `1536` main-stage runs and `200` stress-stage runs. The main stage covers eight scenarios, 24 matched workload seeds per scenario, four models, and two tracks. The stress stage covers five scenarios, five matched seeds per scenario, four models, and two tracks. Workloads are synthetic. Warmup and measured workload sizes are defined by the existing formal harness; the stress stage measures 6500 orders after its configured warmup.

Matched workload seeds are the independent replication units. Tasks and ETA observations are not treated as independent replications. For cross-scenario inference, reused seeds remain in seed blocks and scenario summaries are averaged within those blocks before inference. The fixed E5 random seed is `20261210`; paired bootstrap intervals use 10,000 resamples and paired sign-flip tests use 20,000 draws. Holm correction is applied within the documented stage/track/scope comparison families.

Means, medians, standard deviations, paired absolute differences, and percentage differences are calculated from the audited statistical tables. Exact ties are retained. Percentage differences are omitted when the M3 baseline is zero. Missing ETA forecasts are excluded from available-case error calculations and reported separately through coverage; they are never treated as zero error.

## Main-stage findings

### Cross-scenario M4 versus M3 results

The following values are seed-block summaries from the E5 paired table. Confidence intervals are 95% paired bootstrap intervals. `dz` is the paired standardized effect size.

| Outcome | Track | M3 | M4 | M4 − M3 | 95% CI | Holm-adjusted p | dz |
| --- | --- | ---: | ---: | ---: | --- | ---: | ---: |
| Preparation MAE (s) | A | 33.5821 | 18.4262 | -15.1559 | [-15.3005, -15.0111] | 0.00010 | -40.47 |
| Preparation MAE (s) | B | 33.5821 | 18.4235 | -15.1586 | [-15.3086, -15.0137] | 0.00090 | -40.26 |
| Preparation RMSE (s) | A | 45.8890 | 26.7264 | -19.1626 | [-19.4702, -18.8619] | 0.00010 | -24.75 |
| Preparation RMSE (s) | B | 45.8890 | 26.7232 | -19.1658 | [-19.4665, -18.8718] | 0.00090 | -24.81 |
| Task waiting (s) | B | 239.2463 | 239.2784 | +0.0321 | [0.0113, 0.0549] | 0.0154 | +0.57 |
| Order completion (s) | B | 560.6027 | 560.6608 | +0.0581 | [0.0285, 0.0928] | 0.00105 | +0.72 |
| Order-arrival ETA MAE, available cases (s) | B | 94.8915 | 57.4202 | -37.4713 | [-39.4346, -35.3732] | 0.00090 | -7.25 |
| Order-arrival ETA coverage | B | 0.948926 | 0.975505 | +0.026579 | [0.025817, 0.027388] | 0.00090 | +13.09 |
| Order-arrival ETA MAE, common available (s) | B | 94.5493 | 55.7603 | -38.7890 | [-40.4095, -37.2381] | 0.00090 | -9.72 |

The preparation results support a strong aggregate adaptive-estimation effect in this synthetic formal package. The operational results do not support a general waiting-time or completion-time improvement: the main seed-block estimates are very small increases for M4, despite being statistically distinguishable under the exploratory paired test.

### Scenario-specific preparation outcomes

Scenario-specific estimates show material heterogeneity rather than uniform improvement. Main-stage preparation MAE differences are:

| Scenario | M4 − M3 (s) | 95% CI (s) | Interpretation |
| --- | ---: | --- | --- |
| S1 | +0.85 | [0.75, 0.94] | Unfavorable |
| S2 | -42.95 | [-43.51, -42.43] | Favorable |
| S3 | -53.01 | [-53.53, -52.51] | Favorable |
| S4 | -29.76 | [-30.21, -29.29] | Favorable |
| S5 | +0.98 | [0.89, 1.06] | Unfavorable |
| S6 | +0.83 | [0.73, 0.93] | Unfavorable |
| S7 | +1.80 | [1.60, 1.99] | Unfavorable |
| S8 | 0.00 | [0.00, 0.00] | Exact static negative-control tie |

Track A and Track B show the same direction and nearly identical preparation estimates, which is consistent with the adaptive estimator being evaluated separately from operational sequencing. It does not remove the unfavorable scenarios: the formal evidence supports conditional improvement under workload/estimate mismatch, not universal improvement.

### ETA accuracy and coverage

Available-case accuracy and coverage are separate outcomes. In the main stage, M4 reduces order-arrival ETA MAE from `94.8915` seconds to `57.4202` seconds while increasing coverage from `0.948926` to `0.975505`. On the matched common-available order identities, MAE falls from `94.5493` to `55.7603` seconds. The common-available comparison is the primary like-for-like ETA accuracy check because it avoids comparing different available-order populations.

The direction is scenario-dependent. Main common-available order-arrival ETA differences are favorable in S2 (`-144.18` s, CI `[-154.08, -135.33]`), S3 (`-92.64` s, CI `[-94.82, -90.37]`), and S4 (`-85.99` s, CI `[-94.94, -72.63]`), unfavorable in S1 (`+1.87` s, CI `[1.42, 2.37]`), S5 (`+2.01` s, CI `[1.75, 2.25]`), S6 (`+5.62` s, CI `[4.31, 6.89]`), and S7 (`+3.00` s, CI `[2.40, 3.64]`), and tied in S8. Subsequent checkpoints are reported only where the order identity and checkpoint semantics permit matching.

M1 ETA remains unsupported. Track A does not produce operational ETA forecasts. These are design and data-availability conditions, not zero-error results.

### Operational performance

Most scenario-level operational sequences are tied because the compared configurations execute the same event sequence. The main aggregate Track B estimates show a small unfavorable M4 difference for task waiting (`+0.0321` seconds) and order completion (`+0.0581` seconds). The stress aggregate shows a small favorable waiting difference (`-0.7563` seconds, CI `[-1.2724, -0.2402]`) but an uncertain completion difference (`+0.2976` seconds, CI `[-0.3112, 1.0073]`); both stress Holm-adjusted p-values are `1.0` under the small stress seed family. No throughput, resource-utilization, or general latency improvement is claimed.

## Stress-stage findings

The stress stage uses five matched seeds per scenario, so its confidence intervals and effect sizes describe a small replication set and its Holm-adjusted inference is conservative. Track B seed-block summaries are:

| Outcome | M4 − M3 | 95% CI | Holm-adjusted p | dz |
| --- | ---: | --- | ---: | ---: |
| Preparation MAE (s) | -14.1519 | [-14.3062, -13.9790] | 1.0 | -68.63 |
| Preparation RMSE (s) | -19.3220 | [-19.4905, -19.0888] | 1.0 | -72.62 |
| Task waiting (s) | -0.7563 | [-1.2724, -0.2402] | 1.0 | -1.13 |
| Order completion (s) | +0.2976 | [-0.3112, 1.0073] | 1.0 | +0.35 |
| Order-arrival ETA MAE, available cases (s) | -29.783 | [-44.9358, -13.4790] | 1.0 | -1.42 |
| Order-arrival ETA coverage | +0.048185 | [0.047557, 0.048763] | 1.0 | +62.00 |
| Order-arrival ETA MAE, common available (s) | -33.921 | [-42.5539, -22.8372] | 1.0 | -2.66 |

Stress scenario outcomes remain mixed: common-available ETA improves in S2 and S4, while S5, S6, and S7 are unfavorable. This supports reporting workload-specific behavior rather than presenting the adaptive mechanism as uniformly beneficial.

## Operational and computational measurements

The stress computational measurements are harness measurements, not production performance claims. Mean M4 minus M3 scheduling-call latency is mixed: approximately `+396` microseconds in S2, `-6.5` in S4, `-23.1` in S5, `-36.0` in S6, and `+29.3` in S7. Observed JVM heap is higher for M4 in every measured stress scenario, by approximately `77.1` to `914.1` MB. Replay/simulation runtime is mixed: M4 is slower in S2 and S7 and faster in S4-S6.

The figures and scalability table show these measurements without interpreting sampled JVM heap as true process peak memory or harness timing as production latency. Only one stress workload scale is comparable in this package; three workload sizes are insufficient to infer computational complexity.

## Reproducibility and provenance

The authoritative analysis package is:

- Manifest: `target/experiments/analysis/analysis_manifest.json`
- Report: `target/experiments/analysis/e5_report.md`
- Tables: `target/experiments/analysis/tables/`
- Figures: `target/experiments/analysis/figures/`
- Reusable script: `experiments/analysis/run_e5_analysis.py`

From the repository root, a future analyst can reproduce the E5 tables and figures with `python experiments/analysis/run_e5_analysis.py`, using the existing audited summaries and the recorded manifest settings. The documented execution used fixed seed `20261210`, 10,000 bootstrap resamples, and 20,000 sign-flip draws. Reproduction should preserve the output directory as an immutable evidence snapshot rather than overwrite a prior package.

The main formal results retain the historical E2 workload-baseline provenance limitation for compatibility. The manifest separately records the main source commit `e24f2a4`, the main experimental baseline commit `773ddf3`, and the stress source commit `7551af2`; both formal worktrees were recorded clean at analysis time. The historical limitation is not silently corrected by the E5 statistics.

## Limitations

- Workloads are synthetic and do not establish production behavior across real menus, demand distributions, staffing, equipment, or database contention.
- Stress inference uses five matched seeds per scenario; large standardized effects can coexist with limited external generalization.
- Inference is exploratory and does not establish a confirmatory clinical-style or production-level guarantee.
- Seed-block aggregation protects against treating reused scenario seeds as independent observations, but it reduces effective cross-scenario replication.
- Track A has no operational ETA forecasts, M1 ETA is unsupported, and unavailable forecasts are not errors.
- Waiting-time and completion-time results are mixed or tied; the package does not support claims of improved throughput, resource utilization, or universal queue reduction.
- Sampled JVM heap is not true process peak memory, harness latency is not production latency, and the available measurements do not support complexity claims.
- PostgreSQL fidelity/verification remains deferred and is not represented as completed formal evidence in this package.
- The evidence demonstrates observed technical behavior in the stated harness; it does not establish patent novelty, inventive step, non-obviousness, or infringement.

