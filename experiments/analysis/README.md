# E5 analysis pipeline

Run the formal analysis from the repository root with:

```powershell
python experiments/analysis/run_e5_analysis.py
```

The pipeline reads the audited main and stress summaries, uses measured order-
ETA observations only for equivalent M3/M4 common-availability matching, and
uses runtime measurements only from complete stress batches. It writes tables,
PNG/SVG figures, a report, and an analysis manifest under
`target/experiments/analysis/`.

The independent replication unit is the matched workload seed. Scenario-level
comparisons use paired seeds; cross-scenario comparisons average repeated
scenarios within seed blocks. Paired confidence intervals use 10,000 bootstrap
resamples with fixed seed `20261210`. Two-sided sign-flip randomization tests
use 20,000 iterations, with Holm adjustment applied within stage, track, and
scope. Exact ties and zero M3 baselines remain explicit in the paired table.

The numerical helper tests run with:

```powershell
python experiments/analysis/test_statistics.py
```
