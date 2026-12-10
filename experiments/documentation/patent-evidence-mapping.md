# Patent Evidence Mapping

## Purpose and evidentiary boundary

This map connects verified implementation mechanisms to the E5 experiment package for **Adaptive Resource-Aware Kitchen Scheduling and Dynamic Completion-Time Estimation for a Smart Canteen Management System**. It distinguishes:

- **Implementation evidence:** source and harness behavior showing that a mechanism exists and how it is applied.
- **Experimental evidence:** measured outcomes from the completed formal synthetic workloads.
- **Patent-safe technical effect:** an observed effect that can be described without converting the experiment into a novelty, inventive-step, production-performance, or legal conclusion.

The E5 results are exploratory. They support technical descriptions and evidence citations; they do not establish patent novelty, inventive step, non-obviousness, validity, or infringement.

## Mechanism-to-evidence map

| Mechanism | Implementation evidence | Experimental evidence | Supported technical effect | Patent-safe wording and caveat |
| --- | --- | --- | --- | --- |
| Preparation-time feedback | `src/main/java/com/smartcanteen/backend/service/scheduling/AdaptivePreparationTimeEstimatorService.java` applies a completion-time update using the prior estimate, predicted duration, actual duration, quantity, and a persisted food-item/resource estimate. The update is placed inside the task-completion transaction. | `tables/descriptive_statistics.csv`, `tables/paired_m3_m4.csv`; Figures `01_preparation_mae_by_scenario`, `02_preparation_rmse_by_scenario`, and `03_paired_adaptive_estimation_improvements`. | In the formal synthetic package, M4 reduces aggregate preparation MAE and RMSE relative to M3, with unfavorable scenarios retained. | The scheduler can update a resource-specific preparation estimate from completed execution feedback. The experiment demonstrates measured estimation behavior, not universal improvement in every workload. |
| Bounded adaptive estimation | The same estimator uses learning rate `0.25`, bounded error contribution, and minimum/maximum estimate clamps. Invalid, missing, or nonpositive observations do not update the estimate. | Main Track A/Track B preparation MAE and RMSE; M4 versus M3 paired CIs and Holm-adjusted p-values. Main prep MAE improves by about `15.16` seconds in seed-block averages, while S1 and S5-S7 are unfavorable and S8 ties. | Feedback changes future estimates while limiting the magnitude and range of an update. | The adaptive update is bounded by configured error and estimate limits. Do not describe the bounds as an optimal controller or a guarantee of robust performance outside the tested synthetic scenarios. |
| Resource workload recalculation | `ResourceWorkloadServiceImpl` aggregates finite task durations by required resource and derives congestion/pressure for scheduling. Unknown active work is represented as a constraint in timeline handling rather than as zero work. | Resource-aware model stages and Track B scheduling/ETA outputs; `tables/semantic_run_metrics.csv`, `tables/descriptive_statistics.csv`, and Figure `06_operational_performance_comparison`. | The scheduling path incorporates resource-specific workload state into decisions and forecasts. | The system recalculates workload and resource pressure before scheduling. The E5 package does not establish improved resource utilization or throughput; those claims are unsupported. |
| Priority adjustment | `src/main/java/com/smartcanteen/backend/service/PriorityService.java` combines waiting time, remaining work, order status, duration-weighted resource pressure, and bottleneck share, with a bounded resource adjustment. | M2-M4 model comparisons and Track B operational tables; Figure `06_operational_performance_comparison`. | Priority can be adjusted using current workload and bottleneck information rather than a static order-only score. | The implementation supports a workload-aware priority adjustment. Operational effects are mixed or tied, so do not claim universal waiting-time reduction or throughput gain. |
| Execution-aware remaining work | M3 and M4 use task execution state and remaining preparation work in scheduling. The formal model matrix separates execution-aware scheduling from adaptive learning. | M3 is the primary non-learning comparator; M4 adds learning. Track B waiting, completion, and ETA tables separate the effects. | The scheduler can use execution state and remaining work while tasks are in progress. | The experiment isolates adaptive estimation against an execution-aware baseline; it does not prove that every scheduling component independently improves an operational metric. |
| Priority and resource timeline generation | `ResourceTimelineSchedulingServiceImpl` builds per-resource timelines, availability times, order-ready times, and a bottleneck resource. Overdue or unknown work can block later timeline entries. | ETA available-case and common-available tables; Figures `04_order_eta_accuracy_by_scenario` and `05_forecast_accuracy_versus_coverage`. | Resource timeline state supplies a scheduling basis for order-level readiness forecasts. | The system can generate an order-ready forecast from resource timelines and remaining work. The result is a harness forecast and not a production service-level promise. |
| Dynamic order ETA | `OrderEtaObservation` freezes an order-level forecast at supported checkpoints and records availability, unavailability reason, signed error, and absolute error. Actual completion is attached after completion. | `tables/eta_available_case.csv`, `tables/eta_common_available.csv`, `tables/eta_matched_run_metrics.csv`; Figures `04` and `05`. Main common-available order-arrival ETA MAE improves by `38.7890` seconds in the seed-block summary, while scenario outcomes include favorable, unfavorable, and tied cases. | ETA accuracy and coverage can be evaluated separately while preserving unavailable forecasts. | The system can publish checkpoint-specific order-ready forecasts and later compare them with actual completion. Do not treat unavailable forecasts as zero error, and do not extend the claim to M1 or Track A. |
| Adaptive resource-aware scheduling loop | The production services connect preparation estimates, resource workload, priority, bottleneck, and resource timeline state. M4 activates adaptive estimation on the M3 execution-aware path. | Model-level E5 comparisons across main and stress stages; `analysis_manifest.json` records the audited included runs and exclusions. | The combined loop is technically exercised across matched synthetic workloads and produces a measurable adaptive-estimation signal. | The package supports describing an integrated feedback-and-scheduling mechanism. It does not prove improved throughput, resource utilization, waiting time, production latency, or computational complexity. |

## Evidence hierarchy

The strongest evidence for the mechanism is the combination of source implementation and the formal harness contracts:

1. Production source shows the update, workload, priority, and timeline rules.
2. E3/E4 harness code shows model configuration, task execution, checkpoint semantics, and the separation of unavailable from available ETA forecasts.
3. E5 tables show matched-seed descriptive and paired statistical results.
4. E5 figures provide reviewable visual summaries generated from those tables.

Source evidence proves that the described operations are implemented. Statistical evidence shows the observed behavior under the specified synthetic formal workloads. Neither evidence layer alone establishes that the mechanism is novel, inventive, production-ready, or superior in every operating condition.

## Patent-documentation evidence selections

### Preparation feedback and bounded adaptation

Use `target/experiments/analysis/tables/paired_m3_m4.csv` for matched differences, bootstrap intervals, effect sizes, and Holm-adjusted p-values. Use `target/experiments/analysis/tables/descriptive_statistics.csv` for means, medians, and standard deviations. Figures `01_preparation_mae_by_scenario.png`, `01_preparation_mae_by_scenario.svg`, `02_preparation_rmse_by_scenario.png`, `02_preparation_rmse_by_scenario.svg`, and `03_paired_adaptive_estimation_improvements.*` are suitable for a technical appendix. The scenario table in `technical-evaluation.md` should accompany the figures so unfavorable S1, S5, S6, and S7 results are not hidden.

### Resource-aware scheduling and priority

Use the implementation anchors and `target/experiments/analysis/tables/semantic_run_metrics.csv` to explain resource workload and execution-aware scheduling. Use `06_operational_performance_comparison.*` for the operational comparison. The evidence should state that many operational sequences are tied and that aggregate waiting/completion outcomes are mixed; it should not translate the mechanism into a throughput or utilization claim.

### Timeline and dynamic ETA

Use `target/experiments/analysis/tables/eta_available_case.csv` to report available-case accuracy and coverage separately. Use `target/experiments/analysis/tables/eta_common_available.csv` for the matched common-available order-identity comparison, with order arrival as the primary checkpoint. Use `eta_matched_run_metrics.csv` when a run-level matched comparison is needed. Figures `04_order_eta_accuracy_by_scenario.*` and `05_forecast_accuracy_versus_coverage.*` are the preferred visual evidence. State explicitly that M1 ETA is unsupported, Track A has no operational ETA, and subsequent checkpoints are matched only when identities and semantics support comparison.

### Computational overhead

Use `target/experiments/analysis/tables/scalability_summary.csv` and `runtime_run_measurements.csv`, with Figures `07_scheduling_latency_comparison.*`, `08_observed_heap_usage_comparison.*`, and `09_cross_scale_computational_measurements.*`. Label these as harness scheduling latency, observed JVM heap, and replay/simulation runtime. Do not call observed heap process peak memory, do not call harness latency production latency, and do not infer algorithmic complexity from the available scales.

## Unsupported or legally inappropriate claims

The evidence package does **not** support the following statements:

- that the method improves throughput in general;
- that the method increases resource utilization or reduces resource consumption;
- that the method universally reduces waiting time or order completion time;
- that the method has lower computational complexity or production latency;
- that sampled JVM heap is process peak memory;
- that the method is validated against PostgreSQL production fidelity;
- that the E5 result establishes novelty, inventive step, non-obviousness, patent validity, or infringement.

The main formal package also retains the historical E2 workload-baseline provenance limitation. The E5 manifest records the separate source and experimental-baseline commits so that the limitation remains visible in any patent appendix.

