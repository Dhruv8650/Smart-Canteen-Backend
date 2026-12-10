"""Reproducible E5 statistical analysis and visualization pipeline.

The pipeline consumes audited formal summaries, reads ETA observations only for
matched common-availability comparisons, and reads complete stress runtime
measurements for scalability summaries. It never writes beneath the result
input directories.
"""

from __future__ import annotations

import argparse
import csv
import json
import math
import re
from collections import defaultdict
from pathlib import Path
from typing import Any, Iterable

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt
import numpy as np

from statistics import DEFAULT_RANDOM_SEED, PairedResult, holm_adjust, paired_result, sample_standard_deviation


MODELS = [
    "M1_CONVENTIONAL_STATIC",
    "M2_STATIC_RESOURCE_AWARE",
    "M3_STATIC_EXECUTION_AWARE",
    "M4_ADAPTIVE_EXECUTION_AWARE",
]
M3 = "M3_STATIC_EXECUTION_AWARE"
M4 = "M4_ADAPTIVE_EXECUTION_AWARE"
TRACK_A = "TRACK_A"
TRACK_B = "TRACK_B"
CHECKPOINTS = ["ORDER_ARRIVAL", "FIRST_DISPATCH", "FIRST_START", "NON_FINAL_COMPLETION"]
MODEL_LABELS = {"M1_CONVENTIONAL_STATIC": "M1", "M2_STATIC_RESOURCE_AWARE": "M2", M3: "M3", M4: "M4"}
MODEL_COLORS = {
    "M1_CONVENTIONAL_STATIC": "#6b7280",
    "M2_STATIC_RESOURCE_AWARE": "#009e73",
    M3: "#0072b2",
    M4: "#e69f00",
}
SEMANTIC_SPECS = {
    "preparation_mae_seconds": ("Preparation MAE", "seconds", True),
    "preparation_rmse_seconds": ("Preparation RMSE", "seconds", True),
    "average_task_waiting_seconds": ("Task waiting", "seconds", True),
    "average_order_completion_seconds": ("Order completion", "seconds", True),
    "makespan_seconds": ("Makespan", "seconds", True),
    "queue_length_mean": ("Mean queue length", "tasks", True),
}
RUNTIME_SPECS = {
    "schedulingMeanMicros": ("Scheduling mean latency", "microseconds", True),
    "schedulingP95Micros": ("Scheduling p95 latency", "microseconds", True),
    "heapUsedBytes": ("Observed heap used", "bytes", True),
    "heapPeakBytes": ("Observed heap peak", "bytes", True),
    "replayOrSimulationElapsedNanos": ("Replay/simulation runtime", "nanoseconds", True),
    "serializationNanos": ("Serialization runtime", "nanoseconds", True),
    "schedulingCalculationCount": ("Scheduling calculation count", "calls", True),
}


def parse_float(value: Any) -> float | None:
    if value is None or value == "":
        return None
    try:
        number = float(value)
    except (TypeError, ValueError):
        return None
    return number if math.isfinite(number) else None


def parse_int(value: Any) -> int | None:
    number = parse_float(value)
    return int(number) if number is not None else None


def csv_value(value: Any) -> Any:
    if value is None:
        return ""
    if isinstance(value, float) and not math.isfinite(value):
        return ""
    return value


def write_csv(path: Path, fieldnames: list[str], rows: Iterable[dict[str, Any]]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", newline="", encoding="utf-8") as handle:
        writer = csv.DictWriter(handle, fieldnames=fieldnames, extrasaction="ignore")
        writer.writeheader()
        for row in rows:
            writer.writerow({field: csv_value(row.get(field)) for field in fieldnames})


def read_csv(path: Path) -> list[dict[str, str]]:
    with path.open(newline="", encoding="utf-8") as handle:
        return list(csv.DictReader(handle))


def safe_mean(values: Iterable[float | None]) -> float | None:
    array = np.asarray([value for value in values if value is not None and math.isfinite(value)], dtype=float)
    return float(np.mean(array)) if array.size else None


def safe_median(values: Iterable[float | None]) -> float | None:
    array = np.asarray([value for value in values if value is not None and math.isfinite(value)], dtype=float)
    return float(np.median(array)) if array.size else None


def summary_row(values: Iterable[float | None]) -> dict[str, Any]:
    finite = [value for value in values if value is not None and math.isfinite(value)]
    return {
        "n": len(finite),
        "mean": safe_mean(finite),
        "median": safe_median(finite),
        "sd": sample_standard_deviation(finite),
        "min": min(finite) if finite else None,
        "max": max(finite) if finite else None,
    }


def context_from_path(path: Path, stage: str) -> dict[str, Any]:
    model = next((value for value in MODELS if value in path.parts), None)
    track = next((value for value in (TRACK_A, TRACK_B) if value in path.parts), None)
    scenario = next((value for value in path.parts if re.fullmatch(r"S[1-8]", value)), None)
    seed = next((int(value) for value in path.parts if re.fullmatch(r"\d{4}", value)), None)
    if model is None or track is None or scenario is None or seed is None:
        raise ValueError(f"could not derive run context from {path}")
    return {"stage": stage, "scenario": scenario, "seed": seed, "model": model, "track": track}


def is_complete_stress_path(path: Path) -> bool:
    batch_dir = path.parents[4]
    return (batch_dir / "stress-manifest.json").exists()


def load_semantic_rows(root: Path, stage: str) -> list[dict[str, Any]]:
    filename = "main-summary.csv" if stage == "main" else "stress-summary.csv"
    path = root / filename
    selected = [
        "scenario_id",
        "seed",
        "model",
        "track",
        "preparation_mae_seconds",
        "preparation_rmse_seconds",
        "average_task_waiting_seconds",
        "average_order_completion_seconds",
        "makespan_seconds",
        "queue_length_mean",
    ]
    rows = []
    with path.open(newline="", encoding="utf-8") as handle:
        for raw in csv.DictReader(handle):
            row = {
                "stage": stage,
                "scenario": raw.get("scenario_id"),
                "seed": parse_int(raw.get("seed")),
                "model": raw.get("model"),
                "track": raw.get("track"),
            }
            row.update({field: parse_float(raw.get(field)) for field in selected[4:]})
            rows.append(row)
    expected = 1536 if stage == "main" else 200
    if len(rows) != expected:
        raise ValueError(f"{stage} summary has {len(rows)} rows; expected {expected}")
    return rows


def eta_files(root: Path, stage: str) -> list[Path]:
    files = []
    for path in sorted(root.rglob("order-eta-observation.csv")):
        if stage == "stress" and not is_complete_stress_path(path):
            continue
        files.append(path)
    return files


def load_eta_metric_rows(root: Path, stage: str) -> list[dict[str, Any]]:
    rows = []
    for observation_path in eta_files(root, stage):
        metric_path = observation_path.with_name("order-eta-metrics.csv")
        context = context_from_path(observation_path, stage)
        with metric_path.open(newline="", encoding="utf-8") as handle:
            for raw in csv.DictReader(handle):
                rows.append(
                    {
                        **context,
                        "checkpoint": raw.get("checkpoint"),
                        "eligible_forecasts": parse_int(raw.get("eligible_forecasts")),
                        "available_forecasts": parse_int(raw.get("available_forecasts")),
                        "mae_seconds": parse_float(raw.get("mae_seconds")),
                        "rmse_seconds": parse_float(raw.get("rmse_seconds")),
                        "mean_signed_error_seconds": parse_float(raw.get("mean_signed_error_seconds")),
                        "median_absolute_error_seconds": parse_float(raw.get("median_absolute_error_seconds")),
                        "p95_absolute_error_seconds": parse_float(raw.get("p95_absolute_error_seconds")),
                        "coverage": parse_float(raw.get("coverage")),
                    }
                )
    return rows


def run_file_map(root: Path, stage: str) -> dict[tuple[str, str, int, str], dict[str, Path]]:
    mapping: dict[tuple[str, str, int, str], dict[str, Path]] = defaultdict(dict)
    for path in eta_files(root, stage):
        context = context_from_path(path, stage)
        if context["track"] != TRACK_B or context["model"] not in (M3, M4):
            continue
        key = (stage, context["scenario"], context["seed"], context["track"])
        mapping[key][context["model"]] = path
    return mapping


def load_matched_eta_rows(root: Path, stage: str) -> list[dict[str, Any]]:
    matched_rows = []
    for run_key, paths in run_file_map(root, stage).items():
        if M3 not in paths or M4 not in paths:
            continue
        observations: dict[str, dict[tuple[str, str], tuple[bool, float | None]]] = {M3: {}, M4: {}}
        for model in (M3, M4):
            with paths[model].open(newline="", encoding="utf-8") as handle:
                context = context_from_path(paths[model], stage)
                for raw in csv.DictReader(handle):
                    if raw.get("cohort") != "MEASURED":
                        continue
                    checkpoint = raw.get("checkpoint")
                    if checkpoint not in CHECKPOINTS:
                        continue
                    key = (raw.get("order_id", ""), checkpoint or "")
                    available = raw.get("forecast_available", "").lower() == "true"
                    observations[model][key] = (available, parse_float(raw.get("absolute_eta_error_seconds")))
        for checkpoint in CHECKPOINTS:
            keys = [key for key in observations[M3] if key[1] == checkpoint and key in observations[M4]]
            common = [
                key
                for key in keys
                if observations[M3][key][0] and observations[M4][key][0]
                and observations[M3][key][1] is not None
                and observations[M4][key][1] is not None
            ]
            m3_errors = [observations[M3][key][1] for key in common]
            m4_errors = [observations[M4][key][1] for key in common]
            eligible = len(keys)
            matched_rows.append(
                {
                    "stage": stage,
                    "scenario": run_key[1],
                    "seed": run_key[2],
                    "track": TRACK_B,
                    "checkpoint": checkpoint,
                    "eligible_common": eligible,
                    "common_available": len(common),
                    "m3_mae_seconds": safe_mean(m3_errors),
                    "m4_mae_seconds": safe_mean(m4_errors),
                    "m3_rmse_seconds": math.sqrt(safe_mean([value * value for value in m3_errors])) if m3_errors else None,
                    "m4_rmse_seconds": math.sqrt(safe_mean([value * value for value in m4_errors])) if m4_errors else None,
                    "m3_coverage_common": len(common) / eligible if eligible else None,
                    "m4_coverage_common": len(common) / eligible if eligible else None,
                }
            )
    return matched_rows


def load_runtime_rows(root: Path) -> list[dict[str, Any]]:
    rows = []
    for path in sorted(root.rglob("runtime-measurements.json")):
        if not is_complete_stress_path(path):
            continue
        context = context_from_path(path, "stress")
        with path.open(encoding="utf-8") as handle:
            raw = json.load(handle)
        row = {**context}
        for field in RUNTIME_SPECS:
            row[field] = parse_float(raw.get(field))
        rows.append(row)
    if len(rows) != 200:
        raise ValueError(f"complete stress runtime measurements has {len(rows)} rows; expected 200")
    return rows


def descriptive_rows(semantic_rows: list[dict[str, Any]]) -> list[dict[str, Any]]:
    output = []
    grouped: dict[tuple[str, str, str, str, str], list[float | None]] = defaultdict(list)
    for row in semantic_rows:
        for outcome in SEMANTIC_SPECS:
            if row["track"] == TRACK_A and outcome in {"average_task_waiting_seconds", "average_order_completion_seconds", "makespan_seconds", "queue_length_mean"}:
                continue
            grouped[(row["stage"], "scenario", row["scenario"], row["track"], row["model"], outcome)].append(row[outcome])
            grouped[(row["stage"], "all_runs", "ALL_SCENARIOS", row["track"], row["model"], outcome)].append(row[outcome])
    for key, values in sorted(grouped.items()):
        stage, scope, scenario, track, model, outcome = key
        label, unit, _ = SEMANTIC_SPECS[outcome]
        output.append({"stage": stage, "scope": scope, "scenario": scenario, "track": track, "model": model, "outcome": outcome, "label": label, "unit": unit, **summary_row(values)})
    return output


def eta_available_rows(eta_rows: list[dict[str, Any]]) -> list[dict[str, Any]]:
    grouped: dict[tuple[str, str, str, str, str], dict[str, list[Any]]] = defaultdict(lambda: defaultdict(list))
    for row in eta_rows:
        key = (row["stage"], row["scenario"], row["track"], row["model"], row["checkpoint"])
        for field in ("eligible_forecasts", "available_forecasts", "mae_seconds", "rmse_seconds", "mean_signed_error_seconds", "median_absolute_error_seconds", "p95_absolute_error_seconds", "coverage"):
            grouped[key][field].append(row[field])
    output = []
    for key, fields in sorted(grouped.items()):
        stage, scenario, track, model, checkpoint = key
        output.append(
            {
                "stage": stage,
                "scenario": scenario,
                "track": track,
                "model": model,
                "checkpoint": checkpoint,
                "n": len(fields["mae_seconds"]),
                "mean_eligible_forecasts": safe_mean(fields["eligible_forecasts"]),
                "mean_available_forecasts": safe_mean(fields["available_forecasts"]),
                "mean_mae_seconds": safe_mean(fields["mae_seconds"]),
                "median_mae_seconds": safe_median(fields["mae_seconds"]),
                "sd_mae_seconds": sample_standard_deviation(fields["mae_seconds"]),
                "mean_rmse_seconds": safe_mean(fields["rmse_seconds"]),
                "mean_coverage": safe_mean(fields["coverage"]),
                "median_coverage": safe_median(fields["coverage"]),
                "sd_coverage": sample_standard_deviation(fields["coverage"]),
            }
        )
    return output


def common_eta_rows(matched_rows: list[dict[str, Any]]) -> list[dict[str, Any]]:
    grouped: dict[tuple[str, str, str, str], dict[str, list[Any]]] = defaultdict(lambda: defaultdict(list))
    for row in matched_rows:
        key = (row["stage"], row["scenario"], row["track"], row["checkpoint"])
        for field in ("eligible_common", "common_available", "m3_mae_seconds", "m4_mae_seconds", "m3_rmse_seconds", "m4_rmse_seconds", "m3_coverage_common", "m4_coverage_common"):
            grouped[key][field].append(row[field])
    output = []
    for key, fields in sorted(grouped.items()):
        stage, scenario, track, checkpoint = key
        result = paired_result(fields["m3_mae_seconds"], fields["m4_mae_seconds"], True)
        output.append(
            {
                "stage": stage,
                "scenario": scenario,
                "track": track,
                "checkpoint": checkpoint,
                "n_runs": result.n,
                "mean_eligible_common": safe_mean(fields["eligible_common"]),
                "mean_common_available": safe_mean(fields["common_available"]),
                "mean_m3_mae_seconds": result.m3_mean,
                "mean_m4_mae_seconds": result.m4_mean,
                "mean_delta_m4_minus_m3": result.delta_mean_m4_minus_m3,
                "ci_low_delta": result.ci_low_delta,
                "ci_high_delta": result.ci_high_delta,
                "mean_m3_rmse_seconds": safe_mean(fields["m3_rmse_seconds"]),
                "mean_m4_rmse_seconds": safe_mean(fields["m4_rmse_seconds"]),
                "mean_m3_coverage_common": safe_mean(fields["m3_coverage_common"]),
                "mean_m4_coverage_common": safe_mean(fields["m4_coverage_common"]),
            }
        )
    return output


def scalability_rows(runtime_rows: list[dict[str, Any]]) -> list[dict[str, Any]]:
    grouped: dict[tuple[str, str, str, str], list[float | None]] = defaultdict(list)
    for row in runtime_rows:
        for metric in RUNTIME_SPECS:
            grouped[(row["scenario"], row["track"], row["model"], metric)].append(row[metric])
    output = []
    for key, values in sorted(grouped.items()):
        scenario, track, model, metric = key
        label, unit, _ = RUNTIME_SPECS[metric]
        output.append({"stage": "stress", "scope": "scenario", "scenario": scenario, "track": track, "model": model, "metric": metric, "label": label, "unit": unit, **summary_row(values)})
    return output


def pairs_from_rows(rows: list[dict[str, Any]], metric: str, stage: str, scenario: str | None = None, track: str | None = None) -> tuple[list[float | None], list[float | None]]:
    filtered = [row for row in rows if row["stage"] == stage and (scenario is None or row["scenario"] == scenario) and (track is None or row["track"] == track)]
    values: dict[int, dict[str, float | None]] = defaultdict(dict)
    for row in filtered:
        if row["model"] in (M3, M4):
            values[row["seed"]][row["model"]] = row.get(metric)
    seeds = sorted(values)
    return [values[seed].get(M3) for seed in seeds], [values[seed].get(M4) for seed in seeds]


def paired_row(stage: str, scope: str, scenario: str, track: str, outcome: str, unit: str, direction: str, left: list[float | None], right: list[float | None], seed: int) -> dict[str, Any]:
    result: PairedResult = paired_result(left, right, direction == "lower", seed=seed)
    return {
        "stage": stage,
        "scope": scope,
        "scenario": scenario,
        "track": track,
        "outcome": outcome,
        "unit": unit,
        "direction": direction,
        "n": result.n,
        "m3_mean": result.m3_mean,
        "m4_mean": result.m4_mean,
        "m3_median": result.m3_median,
        "m4_median": result.m4_median,
        "m3_sd": result.m3_sd,
        "m4_sd": result.m4_sd,
        "delta_mean_m4_minus_m3": result.delta_mean_m4_minus_m3,
        "delta_median_m4_minus_m3": result.delta_median_m4_minus_m3,
        "delta_sd": result.delta_sd,
        "absolute_difference_mean": result.absolute_difference_mean,
        "absolute_difference_median": result.absolute_difference_median,
        "percentage_difference_mean": result.percentage_difference_mean,
        "percentage_defined_n": result.percentage_defined_n,
        "baseline_zero_n": result.baseline_zero_n,
        "ci_low_delta": result.ci_low_delta,
        "ci_high_delta": result.ci_high_delta,
        "p_value": result.p_value,
        "p_adjusted_holm": None,
        "test": "paired sign-flip randomization of mean delta",
        "cohen_dz": result.cohen_dz,
        "m4_favorable_n": result.m4_favorable_n,
        "m4_unfavorable_n": result.m4_unfavorable_n,
        "tie_n": result.tie_n,
    }


def paired_analysis(semantic_rows: list[dict[str, Any]], eta_rows: list[dict[str, Any]], matched_rows: list[dict[str, Any]], runtime_rows: list[dict[str, Any]]) -> list[dict[str, Any]]:
    output = []
    for stage in ("main", "stress"):
        stage_rows = [row for row in semantic_rows if row["stage"] == stage]
        scenarios = sorted({row["scenario"] for row in stage_rows})
        for scenario in scenarios:
            for track in (TRACK_A, TRACK_B):
                for metric, (_, unit, lower) in SEMANTIC_SPECS.items():
                    if track == TRACK_A and metric in {"average_task_waiting_seconds", "average_order_completion_seconds", "makespan_seconds", "queue_length_mean"}:
                        continue
                    left, right = pairs_from_rows(semantic_rows, metric, stage, scenario, track)
                    output.append(paired_row(stage, "scenario", scenario, track, metric, unit, "lower" if lower else "higher", left, right, DEFAULT_RANDOM_SEED + len(output)))
        for track in (TRACK_A, TRACK_B):
            for metric, (_, unit, lower) in SEMANTIC_SPECS.items():
                if track == TRACK_A and metric in {"average_task_waiting_seconds", "average_order_completion_seconds", "makespan_seconds", "queue_length_mean"}:
                    continue
                grouped: dict[int, dict[str, list[float | None]]] = defaultdict(lambda: defaultdict(list))
                for row in stage_rows:
                    if row["track"] == track and row["model"] in (M3, M4):
                        grouped[row["seed"]][row["model"]].append(row.get(metric))
                seeds = sorted(grouped)
                left = [safe_mean(grouped[seed].get(M3, [])) for seed in seeds]
                right = [safe_mean(grouped[seed].get(M4, [])) for seed in seeds]
                output.append(paired_row(stage, "cross_scenario_seed_block", "ALL_SCENARIOS", track, metric, unit, "lower" if lower else "higher", left, right, DEFAULT_RANDOM_SEED + len(output)))
        for checkpoint in CHECKPOINTS:
            for scenario in scenarios:
                for metric, unit, direction in (("mae_seconds", "seconds", "lower"), ("coverage", "proportion", "higher")):
                    values = [row for row in eta_rows if row["stage"] == stage and row["scenario"] == scenario and row["checkpoint"] == checkpoint]
                    by_seed: dict[int, dict[str, float | None]] = defaultdict(dict)
                    for row in values:
                        if row["model"] in (M3, M4):
                            by_seed[row["seed"]][row["model"]] = row.get(metric)
                    seeds = sorted(by_seed)
                    left = [by_seed[seed].get(M3) for seed in seeds]
                    right = [by_seed[seed].get(M4) for seed in seeds]
                    output.append(paired_row(stage, "scenario", scenario, TRACK_B, f"eta_{metric}_available_case_{checkpoint}", unit, direction, left, right, DEFAULT_RANDOM_SEED + len(output)))
            grouped: dict[int, dict[str, list[float | None]]] = defaultdict(lambda: defaultdict(list))
            for row in eta_rows:
                if row["stage"] == stage and row["checkpoint"] == checkpoint and row["model"] in (M3, M4):
                    grouped[row["seed"]][row["model"]].append(row.get("mae_seconds"))
            seeds = sorted(grouped)
            output.append(paired_row(stage, "cross_scenario_seed_block", "ALL_SCENARIOS", TRACK_B, f"eta_mae_available_case_{checkpoint}", "seconds", "lower", [safe_mean(grouped[seed].get(M3, [])) for seed in seeds], [safe_mean(grouped[seed].get(M4, [])) for seed in seeds], DEFAULT_RANDOM_SEED + len(output)))
            grouped = defaultdict(lambda: defaultdict(list))
            for row in eta_rows:
                if row["stage"] == stage and row["checkpoint"] == checkpoint and row["model"] in (M3, M4):
                    grouped[row["seed"]][row["model"]].append(row.get("coverage"))
            seeds = sorted(grouped)
            output.append(paired_row(stage, "cross_scenario_seed_block", "ALL_SCENARIOS", TRACK_B, f"eta_coverage_available_case_{checkpoint}", "proportion", "higher", [safe_mean(grouped[seed].get(M3, [])) for seed in seeds], [safe_mean(grouped[seed].get(M4, [])) for seed in seeds], DEFAULT_RANDOM_SEED + len(output)))
        matched_stage = [row for row in matched_rows if row["stage"] == stage]
        for checkpoint in CHECKPOINTS:
            for scenario in scenarios:
                values = [row for row in matched_stage if row["scenario"] == scenario and row["checkpoint"] == checkpoint]
                by_seed = {row["seed"]: row for row in values}
                seeds = sorted(by_seed)
                output.append(paired_row(stage, "scenario", scenario, TRACK_B, f"eta_common_available_mae_{checkpoint}", "seconds", "lower", [by_seed[seed].get("m3_mae_seconds") for seed in seeds], [by_seed[seed].get("m4_mae_seconds") for seed in seeds], DEFAULT_RANDOM_SEED + len(output)))
            values = [row for row in matched_stage if row["checkpoint"] == checkpoint]
            by_seed: dict[int, dict[str, list[float | None]]] = defaultdict(lambda: defaultdict(list))
            for row in values:
                by_seed[row["seed"]][M3].append(row.get("m3_mae_seconds"))
                by_seed[row["seed"]][M4].append(row.get("m4_mae_seconds"))
            seeds = sorted(by_seed)
            output.append(paired_row(stage, "cross_scenario_seed_block", "ALL_SCENARIOS", TRACK_B, f"eta_common_available_mae_{checkpoint}", "seconds", "lower", [safe_mean(by_seed[seed][M3]) for seed in seeds], [safe_mean(by_seed[seed][M4]) for seed in seeds], DEFAULT_RANDOM_SEED + len(output)))
    for metric, (_, unit, lower) in RUNTIME_SPECS.items():
        for scenario in sorted({row["scenario"] for row in runtime_rows}):
            values = [row for row in runtime_rows if row["scenario"] == scenario and row["track"] == TRACK_B]
            by_seed: dict[int, dict[str, float | None]] = defaultdict(dict)
            for row in values:
                if row["model"] in (M3, M4):
                    by_seed[row["seed"]][row["model"]] = row.get(metric)
            seeds = sorted(by_seed)
            output.append(paired_row("stress", "scenario", scenario, TRACK_B, metric, unit, "lower" if lower else "higher", [by_seed[seed].get(M3) for seed in seeds], [by_seed[seed].get(M4) for seed in seeds], DEFAULT_RANDOM_SEED + len(output)))
    family_keys = defaultdict(list)
    for index, row in enumerate(output):
        family_keys[(row["stage"], row["track"], row["scope"])].append(index)
    for indices in family_keys.values():
        adjusted = holm_adjust([output[index]["p_value"] for index in indices])
        for index, value in zip(indices, adjusted):
            output[index]["p_adjusted_holm"] = value
    return output


def save_run_tables(output_root: Path, semantic_rows: list[dict[str, Any]], eta_rows: list[dict[str, Any]], matched_rows: list[dict[str, Any]], runtime_rows: list[dict[str, Any]], descriptive: list[dict[str, Any]], eta_available: list[dict[str, Any]], common_eta: list[dict[str, Any]], scalability: list[dict[str, Any]], paired: list[dict[str, Any]]) -> None:
    write_csv(output_root / "tables" / "semantic_run_metrics.csv", list(semantic_rows[0]), semantic_rows)
    write_csv(output_root / "tables" / "eta_run_metrics.csv", list(eta_rows[0]) if eta_rows else ["stage"], eta_rows)
    write_csv(output_root / "tables" / "eta_matched_run_metrics.csv", list(matched_rows[0]) if matched_rows else ["stage"], matched_rows)
    write_csv(output_root / "tables" / "runtime_run_measurements.csv", list(runtime_rows[0]) if runtime_rows else ["stage"], runtime_rows)
    write_csv(output_root / "tables" / "descriptive_statistics.csv", ["stage", "scope", "scenario", "track", "model", "outcome", "label", "unit", "n", "mean", "median", "sd", "min", "max"], descriptive)
    write_csv(output_root / "tables" / "eta_available_case.csv", ["stage", "scenario", "track", "model", "checkpoint", "n", "mean_eligible_forecasts", "mean_available_forecasts", "mean_mae_seconds", "median_mae_seconds", "sd_mae_seconds", "mean_rmse_seconds", "mean_coverage", "median_coverage", "sd_coverage"], eta_available)
    write_csv(output_root / "tables" / "eta_common_available.csv", ["stage", "scenario", "track", "checkpoint", "n_runs", "mean_eligible_common", "mean_common_available", "mean_m3_mae_seconds", "mean_m4_mae_seconds", "mean_delta_m4_minus_m3", "ci_low_delta", "ci_high_delta", "mean_m3_rmse_seconds", "mean_m4_rmse_seconds", "mean_m3_coverage_common", "mean_m4_coverage_common"], common_eta)
    write_csv(output_root / "tables" / "scalability_summary.csv", ["stage", "scope", "scenario", "track", "model", "metric", "label", "unit", "n", "mean", "median", "sd", "min", "max"], scalability)
    paired_fields = ["stage", "scope", "scenario", "track", "outcome", "unit", "direction", "n", "m3_mean", "m4_mean", "m3_median", "m4_median", "m3_sd", "m4_sd", "delta_mean_m4_minus_m3", "delta_median_m4_minus_m3", "delta_sd", "absolute_difference_mean", "absolute_difference_median", "percentage_difference_mean", "percentage_defined_n", "baseline_zero_n", "ci_low_delta", "ci_high_delta", "p_value", "p_adjusted_holm", "test", "cohen_dz", "m4_favorable_n", "m4_unfavorable_n", "tie_n"]
    write_csv(output_root / "tables" / "paired_m3_m4.csv", paired_fields, paired)


def read_table(path: Path) -> list[dict[str, str]]:
    return read_csv(path)


def finite_table_value(row: dict[str, str], field: str) -> float | None:
    return parse_float(row.get(field))


def setup_plot() -> None:
    plt.rcParams.update({"font.family": "DejaVu Sans", "font.size": 9, "axes.titlesize": 11, "axes.labelsize": 10, "legend.fontsize": 8, "figure.dpi": 120, "axes.spines.top": False, "axes.spines.right": False})


def save_figure(fig: plt.Figure, output_root: Path, name: str) -> None:
    figure_root = output_root / "figures"
    figure_root.mkdir(parents=True, exist_ok=True)
    fig.savefig(figure_root / f"{name}.png", dpi=300, bbox_inches="tight")
    fig.savefig(figure_root / f"{name}.svg", bbox_inches="tight")
    plt.close(fig)


def bar_by_scenario(descriptive: list[dict[str, str]], outcome: str, title: str, ylabel: str, name: str, output_root: Path, tracks: tuple[str, ...] = (TRACK_A, TRACK_B)) -> None:
    setup_plot()
    scenarios = sorted({row["scenario"] for row in descriptive if row["scope"] == "scenario" and row["outcome"] == outcome})
    fig, axes = plt.subplots(1, len(tracks), figsize=(max(8.0, 4.5 * len(tracks)), 4.3), squeeze=False)
    for axis, track in zip(axes[0], tracks):
        width = 0.18
        x = np.arange(len(scenarios))
        rows = [row for row in descriptive if row["scope"] == "scenario" and row["track"] == track and row["outcome"] == outcome]
        for offset, model in enumerate(MODELS):
            values = {row["scenario"]: row for row in rows if row["model"] == model}
            means = [finite_table_value(values.get(scenario, {}), "mean") or np.nan for scenario in scenarios]
            errors = [finite_table_value(values.get(scenario, {}), "sd") or 0.0 for scenario in scenarios]
            axis.bar(x + (offset - 1.5) * width, means, width, yerr=errors, capsize=2, color=MODEL_COLORS[model], label=MODEL_LABELS[model])
        axis.set_title(track.replace("TRACK_", "Track "))
        axis.set_xticks(x, scenarios)
        axis.set_xlabel("Scenario")
        axis.set_ylabel(ylabel)
        axis.grid(axis="y", alpha=0.25)
    axes[0, 0].legend(ncol=4, loc="upper center", bbox_to_anchor=(1.0, 1.18), frameon=False)
    fig.suptitle(title)
    fig.tight_layout()
    save_figure(fig, output_root, name)


def plot_paired_improvements(paired: list[dict[str, str]], output_root: Path) -> None:
    setup_plot()
    rows = [row for row in paired if row["scope"] == "scenario" and row["outcome"] == "preparation_mae_seconds"]
    stages = ["main", "stress"]
    fig, axes = plt.subplots(2, 2, figsize=(12, 7), sharey="row")
    for row_index, stage in enumerate(stages):
        scenarios = sorted({row["scenario"] for row in rows if row["stage"] == stage})
        for col, track in enumerate((TRACK_A, TRACK_B)):
            axis = axes[row_index, col]
            selected = {(row["scenario"]): row for row in rows if row["stage"] == stage and row["track"] == track}
            x = np.arange(len(scenarios))
            values = np.array([-(finite_table_value(selected.get(scenario, {}), "delta_mean_m4_minus_m3") or np.nan) for scenario in scenarios])
            low = np.array([-(finite_table_value(selected.get(scenario, {}), "ci_high_delta") or np.nan) for scenario in scenarios])
            high = np.array([-(finite_table_value(selected.get(scenario, {}), "ci_low_delta") or np.nan) for scenario in scenarios])
            axis.errorbar(x, values, yerr=[values - low, high - values], fmt="o", color=MODEL_COLORS[M4], ecolor="#333333", capsize=3)
            axis.axhline(0, color="#555555", linewidth=0.8)
            axis.set_title(f"{stage.title()} · {track.replace('TRACK_', 'Track ')}")
            axis.set_xticks(x, scenarios)
            axis.set_xlabel("Scenario")
            axis.set_ylabel("M4 improvement in MAE (s)")
            axis.grid(axis="y", alpha=0.25)
    fig.suptitle("Paired adaptive-estimation improvement (M3 − M4)")
    fig.tight_layout()
    save_figure(fig, output_root, "03_paired_adaptive_estimation_improvements")


def plot_eta_accuracy(eta_available: list[dict[str, str]], output_root: Path) -> None:
    setup_plot()
    rows = [row for row in eta_available if row["checkpoint"] == "ORDER_ARRIVAL" and row["track"] == TRACK_B]
    fig, axes = plt.subplots(1, 2, figsize=(12, 4.4))
    for axis, stage in zip(axes, ("main", "stress")):
        scenarios = sorted({row["scenario"] for row in rows if row["stage"] == stage})
        x = np.arange(len(scenarios))
        width = 0.24
        for offset, model in enumerate(("M2_STATIC_RESOURCE_AWARE", M3, M4)):
            selected = {row["scenario"]: row for row in rows if row["stage"] == stage and row["model"] == model}
            means = [finite_table_value(selected.get(scenario, {}), "mean_mae_seconds") or np.nan for scenario in scenarios]
            errors = [finite_table_value(selected.get(scenario, {}), "sd_mae_seconds") or 0.0 for scenario in scenarios]
            axis.bar(x + (offset - 1) * width, means, width, yerr=errors, capsize=2, color=MODEL_COLORS[model], label=MODEL_LABELS[model])
        axis.set_title(stage.title())
        axis.set_xticks(x, scenarios)
        axis.set_xlabel("Scenario")
        axis.set_ylabel("Available-case ETA MAE (s)")
        axis.grid(axis="y", alpha=0.25)
    axes[0].legend(ncol=3, loc="upper center", bbox_to_anchor=(1.05, 1.18), frameon=False)
    fig.suptitle("Order-arrival ETA accuracy; unavailable forecasts excluded from MAE")
    fig.tight_layout()
    save_figure(fig, output_root, "04_order_eta_accuracy_by_scenario")


def plot_eta_coverage(eta_available: list[dict[str, str]], output_root: Path) -> None:
    setup_plot()
    rows = [row for row in eta_available if row["checkpoint"] == "ORDER_ARRIVAL" and row["track"] == TRACK_B]
    fig, axis = plt.subplots(figsize=(7.2, 5.0))
    for model in ("M2_STATIC_RESOURCE_AWARE", M3, M4):
        selected = [row for row in rows if row["model"] == model]
        x = np.array([finite_table_value(row, "mean_coverage") * 100 if finite_table_value(row, "mean_coverage") is not None else np.nan for row in selected])
        y = np.array([finite_table_value(row, "mean_mae_seconds") or np.nan for row in selected])
        axis.scatter(x, y, s=42, color=MODEL_COLORS[model], label=MODEL_LABELS[model], alpha=0.9)
        for row, x_value, y_value in zip(selected, x, y):
            if np.isfinite(x_value) and np.isfinite(y_value):
                axis.annotate(f"{row['stage'][0]}-{row['scenario']}", (x_value, y_value), textcoords="offset points", xytext=(3, 3), fontsize=7)
    axis.set_xlabel("Forecast coverage (%)")
    axis.set_ylabel("Available-case ETA MAE (s)")
    axis.set_title("Order-arrival forecast accuracy versus coverage")
    axis.grid(alpha=0.25)
    axis.legend(frameon=False)
    fig.tight_layout()
    save_figure(fig, output_root, "05_forecast_accuracy_versus_coverage")


def plot_operational(descriptive: list[dict[str, str]], output_root: Path) -> None:
    setup_plot()
    outcomes = [("average_task_waiting_seconds", "Task waiting (s)"), ("average_order_completion_seconds", "Order completion (s)"), ("makespan_seconds", "Makespan (s)")]
    fig, axes = plt.subplots(1, 3, figsize=(14, 4.2), sharex=False)
    for axis, (outcome, label) in zip(axes, outcomes):
        rows = [row for row in descriptive if row["scope"] == "scenario" and row["track"] == TRACK_B and row["outcome"] == outcome]
        scenarios = sorted({row["scenario"] for row in rows})
        x = np.arange(len(scenarios))
        width = 0.16
        for offset, model in enumerate(MODELS):
            selected = {row["scenario"]: row for row in rows if row["model"] == model}
            means = [finite_table_value(selected.get(scenario, {}), "mean") or np.nan for scenario in scenarios]
            errors = [finite_table_value(selected.get(scenario, {}), "sd") or 0.0 for scenario in scenarios]
            axis.bar(x + (offset - 1.5) * width, means, width, yerr=errors, capsize=2, color=MODEL_COLORS[model], label=MODEL_LABELS[model])
        axis.set_title(label)
        axis.set_xticks(x, scenarios)
        axis.set_xlabel("Scenario")
        axis.grid(axis="y", alpha=0.25)
    axes[0].set_ylabel("Mean across matched seeds")
    axes[0].legend(ncol=4, loc="upper center", bbox_to_anchor=(1.6, 1.18), frameon=False)
    fig.suptitle("Operational performance comparison, Track B")
    fig.tight_layout()
    save_figure(fig, output_root, "06_operational_performance_comparison")


def plot_scalability(scalability: list[dict[str, str]], output_root: Path) -> None:
    setup_plot()
    rows = [row for row in scalability if row["track"] == TRACK_B]
    scenarios = sorted({row["scenario"] for row in rows})
    x = np.arange(len(scenarios))
    fig, axes = plt.subplots(1, 3, figsize=(14, 4.2))
    metrics = [("schedulingMeanMicros", "Scheduling mean (µs)"), ("schedulingP95Micros", "Scheduling p95 (µs)"), ("schedulingCalculationCount", "Scheduling calls")]
    for axis, (metric, label) in zip(axes, metrics):
        for model in (M3, M4):
            selected = {row["scenario"]: row for row in rows if row["model"] == model and row["metric"] == metric}
            values = [finite_table_value(selected.get(scenario, {}), "mean") or np.nan for scenario in scenarios]
            axis.plot(x, values, marker="o", linewidth=2, color=MODEL_COLORS[model], label=MODEL_LABELS[model])
        axis.set_title(label)
        axis.set_xticks(x, scenarios)
        axis.set_xlabel("Stress scenario")
        axis.grid(alpha=0.25)
    axes[0].set_ylabel("Mean across five seeds")
    axes[0].legend(frameon=False)
    fig.suptitle("Scheduling latency and call-count comparison")
    fig.tight_layout()
    save_figure(fig, output_root, "07_scheduling_latency_comparison")

    fig, axis = plt.subplots(figsize=(8.0, 4.5))
    width = 0.17
    for offset, model in enumerate(MODELS):
        selected = {row["scenario"]: row for row in rows if row["model"] == model and row["metric"] == "heapPeakBytes"}
        values = [finite_table_value(selected.get(scenario, {}), "mean") or np.nan for scenario in scenarios]
        axis.bar(x + (offset - 1.5) * width, np.array(values) / 1_000_000, width, color=MODEL_COLORS[model], label=MODEL_LABELS[model])
    axis.set_xticks(x, scenarios)
    axis.set_xlabel("Stress scenario")
    axis.set_ylabel("Observed heap peak (MB)")
    axis.set_title("Observed heap usage comparison")
    axis.grid(axis="y", alpha=0.25)
    axis.legend(ncol=4, frameon=False)
    fig.tight_layout()
    save_figure(fig, output_root, "08_observed_heap_usage_comparison")

    fig, axes = plt.subplots(1, 2, figsize=(10, 4.2))
    for axis, metric, label, divisor in ((axes[0], "replayOrSimulationElapsedNanos", "Replay/simulation runtime (s)", 1_000_000_000), (axes[1], "serializationNanos", "Serialization runtime (ms)", 1_000_000)):
        for model in (M3, M4):
            selected = {row["scenario"]: row for row in rows if row["model"] == model and row["metric"] == metric}
            values = [(finite_table_value(selected.get(scenario, {}), "mean") or np.nan) / divisor for scenario in scenarios]
            axis.plot(x, values, marker="o", linewidth=2, color=MODEL_COLORS[model], label=MODEL_LABELS[model])
        axis.set_xticks(x, scenarios)
        axis.set_xlabel("Stress scenario")
        axis.set_ylabel(label)
        axis.grid(alpha=0.25)
    axes[0].legend(frameon=False)
    fig.suptitle("Comparable computational measurements at one stress workload size")
    fig.tight_layout()
    save_figure(fig, output_root, "09_cross_scale_computational_measurements")


def format_number(value: Any, digits: int = 2) -> str:
    number = parse_float(value)
    if number is None:
        return "NA"
    return f"{number:.{digits}f}"


def report_text(output_root: Path, semantic_rows: list[dict[str, Any]], eta_available: list[dict[str, Any]], common_eta: list[dict[str, Any]], paired: list[dict[str, Any]], scalability: list[dict[str, Any]], provenance: dict[str, Any]) -> str:
    focus = [row for row in paired if row["scope"] == "scenario" and row["outcome"] in {"preparation_mae_seconds", "preparation_rmse_seconds", "average_task_waiting_seconds", "average_order_completion_seconds"}]
    favorable = [row for row in focus if row["n"] and row["m4_favorable_n"] > row["m4_unfavorable_n"]]
    unfavorable = [row for row in focus if row["n"] and row["m4_unfavorable_n"] > row["m4_favorable_n"]]
    neutral = [row for row in focus if row["n"] and row["tie_n"] == row["n"]]
    mixed = [row for row in focus if row["n"] and row not in favorable and row not in unfavorable and row not in neutral]
    eta_arrival = [row for row in paired if row["scope"] == "scenario" and row["outcome"] == "eta_common_available_mae_ORDER_ARRIVAL"]
    lines = [
        "# E5 statistical analysis and visualization",
        "",
        "This report is exploratory and uses matched workload seeds as the independent replication units.",
        "",
        "## Statistical method",
        "",
        f"- Fixed bootstrap random seed: `{DEFAULT_RANDOM_SEED}`; 10,000 paired bootstrap resamples.",
        "- Two-sided paired sign-flip randomization tests use 20,000 iterations; Holm correction is applied within stage, track, and analysis scope.",
        "- Paired differences are reported as M4 minus M3; lower-is-better outcomes mark negative differences as favorable.",
        "- Exact ties are retained and counted; percentage differences exclude zero M3 baselines and report the excluded count.",
        "",
        "## Findings",
        "",
        f"- Scenario-level M4 comparisons among primary semantic outcomes: favorable `{len(favorable)}`, unfavorable `{len(unfavorable)}`, neutral/all-tied `{len(neutral)}`, mixed win/loss `{len(mixed)}`.",
    ]
    for row in sorted(focus, key=lambda item: (item["stage"], item["scenario"], item["track"], item["outcome"])):
        if row["outcome"] not in {"preparation_mae_seconds", "average_task_waiting_seconds", "average_order_completion_seconds"}:
            continue
        lines.append(
            f"- `{row['stage']}/{row['scenario']}/{row['track']}/{row['outcome']}`: M3 {format_number(row['m3_mean'])}, M4 {format_number(row['m4_mean'])}, delta {format_number(row['delta_mean_m4_minus_m3'])}, 95% CI [{format_number(row['ci_low_delta'])}, {format_number(row['ci_high_delta'])}], Holm p {format_number(row['p_adjusted_holm'], 4)}, Cohen dz {format_number(row['cohen_dz'])}."
        )
    lines.extend(["", "## Matched common-available ETA", ""])
    for row in sorted(eta_arrival, key=lambda item: (item["stage"], item["scenario"])):
        lines.append(
            f"- `{row['stage']}/{row['scenario']}` order arrival: common-available runs n={row['n']}; M3 {format_number(row['m3_mean'])} s, M4 {format_number(row['m4_mean'])} s, delta {format_number(row['delta_mean_m4_minus_m3'])} s, 95% CI [{format_number(row['ci_low_delta'])}, {format_number(row['ci_high_delta'])}], Holm p {format_number(row['p_adjusted_holm'], 4)}."
        )
    lines.extend(
        [
            "",
            "## Operational and computational interpretation",
            "",
            "- Track A has no operational ETA forecasts by design; Track B operational metrics are reported separately.",
            "- Available-case ETA accuracy and coverage are separate quantities; unavailable forecasts are never treated as zero error, and M1 ETA remains unsupported.",
            "- Runtime and heap tables use complete stress batches only. Heap values are observed JVM samples, not true process peak memory; harness latency is not production latency.",
            "- All stress scenarios use the same formal measured-order count, so Figure 09 shows comparable computational measurements rather than a complexity or cross-scale claim.",
            "",
            "## Provenance and limitations",
            "",
            "- Pilot, validation, incomplete, and failed-attempt artifacts are excluded.",
            "- Main formal results retain the documented historical workload-baseline provenance limitation for E2 compatibility; this analysis does not resolve that historical limitation.",
            "- Statistical inference is exploratory because descriptive outcomes were established before this analysis; no causal or production-latency conclusion is claimed.",
            "- Three workload sizes are insufficient to infer computational complexity.",
            "",
            "## Output inventory",
            "",
            "See `analysis_manifest.json` for the exact input artifacts, parameters, counts, and generated files.",
        ]
    )
    return "\n".join(lines) + "\n"


def write_manifest(output_root: Path, main_root: Path, stress_root: Path, files: list[Path], semantic_rows: list[dict[str, Any]], eta_rows: list[dict[str, Any]], matched_rows: list[dict[str, Any]], runtime_rows: list[dict[str, Any]]) -> None:
    main_manifest = json.loads((main_root / "main-manifest.json").read_text(encoding="utf-8"))
    stress_audit = json.loads((stress_root.parent / "stress-formal" / "independent-metric-audit.json").read_text(encoding="utf-8"))
    manifest = {
        "schemaVersion": "e5-analysis-v1",
        "analysisDate": "2026-12-10",
        "randomSeed": DEFAULT_RANDOM_SEED,
        "bootstrapIterations": 10000,
        "signFlipIterations": 20000,
        "independentReplicationUnit": "matched workload seed; cross-scenario inference aggregates repeated scenarios within seed blocks",
        "inputArtifacts": {
            "mainSummary": str(main_root / "main-summary.csv"),
            "mainPreparationSummary": str(main_root / "scenario-preparation-summary.json"),
            "mainIndependentAudit": str(main_root / "independent-audit.json"),
            "stressSummary": str(stress_root / "stress-summary.csv"),
            "stressScenarioModelSummary": str(stress_root / "scenario-model-summary.csv"),
            "stressEtaSummary": str(stress_root / "eta-summary.csv"),
            "stressComputationalSummary": str(stress_root / "computational-summary.csv"),
            "stressIndependentAudit": str(stress_root.parent / "stress-formal" / "independent-metric-audit.json"),
        },
        "inputProvenance": {
            "mainSourceCommit": main_manifest.get("sourceCommit"),
            "mainExperimentalBaselineCommit": main_manifest.get("experimentalBaselineCommit"),
            "mainSourceState": main_manifest.get("sourceState"),
            "stressSourceCommit": stress_audit.get("sourceCommit"),
            "stressSourceState": stress_audit.get("sourceState"),
        },
        "includedCounts": {
            "semanticRuns": len(semantic_rows),
            "etaRunCheckpointRows": len(eta_rows),
            "matchedEtaRunCheckpointRows": len(matched_rows),
            "completeRuntimeRuns": len(runtime_rows),
        },
        "exclusions": ["pilot", "validation", "incomplete", "failed-attempt artifacts", "M1 ETA unsupported rows"],
        "limitations": [
            "Main formal results retain the historical E2 workload-baseline provenance limitation for compatibility.",
            "Track A has no operational ETA forecasts by design.",
            "Observed JVM heap is not true process peak memory and harness latency is not production latency.",
            "Three workload sizes are insufficient for computational complexity inference.",
            "Inference is exploratory and does not replace prior descriptive verification.",
        ],
        "outputs": [str(path.relative_to(output_root)) for path in sorted(files)],
    }
    (output_root / "analysis_manifest.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo-root", type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument("--output-root", type=Path, default=None)
    return parser.parse_args()


def main() -> None:
    args = parse_args()
    repo_root = args.repo_root.resolve()
    output_root = (args.output_root or repo_root / "target" / "experiments" / "analysis").resolve()
    main_root = repo_root / "target" / "experiments" / "results" / "main-formal-batched"
    stress_summary_root = repo_root / "target" / "experiments" / "results" / "stress-formal"
    stress_batches_root = repo_root / "target" / "experiments" / "results" / "stress-batches"
    output_root.mkdir(parents=True, exist_ok=True)
    semantic_rows = load_semantic_rows(main_root, "main") + load_semantic_rows(stress_summary_root, "stress")
    eta_rows = load_eta_metric_rows(main_root, "main") + load_eta_metric_rows(stress_batches_root, "stress")
    matched_rows = load_matched_eta_rows(main_root, "main") + load_matched_eta_rows(stress_batches_root, "stress")
    runtime_rows = load_runtime_rows(stress_batches_root)
    descriptive = descriptive_rows(semantic_rows)
    eta_available = eta_available_rows(eta_rows)
    common_eta = common_eta_rows(matched_rows)
    scalability = scalability_rows(runtime_rows)
    paired = paired_analysis(semantic_rows, eta_rows, matched_rows, runtime_rows)
    save_run_tables(output_root, semantic_rows, eta_rows, matched_rows, runtime_rows, descriptive, eta_available, common_eta, scalability, paired)
    descriptive_table = read_table(output_root / "tables" / "descriptive_statistics.csv")
    eta_table = read_table(output_root / "tables" / "eta_available_case.csv")
    scalability_table = read_table(output_root / "tables" / "scalability_summary.csv")
    paired_table = read_table(output_root / "tables" / "paired_m3_m4.csv")
    bar_by_scenario(descriptive_table, "preparation_mae_seconds", "Preparation-time MAE by scenario and model", "MAE (s)", "01_preparation_mae_by_scenario", output_root)
    bar_by_scenario(descriptive_table, "preparation_rmse_seconds", "Preparation-time RMSE by scenario and model", "RMSE (s)", "02_preparation_rmse_by_scenario", output_root)
    plot_paired_improvements(paired_table, output_root)
    plot_eta_accuracy(eta_table, output_root)
    plot_eta_coverage(eta_table, output_root)
    plot_operational(descriptive_table, output_root)
    plot_scalability(scalability_table, output_root)
    report_path = output_root / "e5_report.md"
    report_path.write_text(report_text(output_root, semantic_rows, eta_available, common_eta, paired, scalability, {}), encoding="utf-8")
    files = [path for path in output_root.rglob("*") if path.is_file() and path.name != "analysis_manifest.json"]
    write_manifest(output_root, main_root, stress_summary_root, files, semantic_rows, eta_rows, matched_rows, runtime_rows)
    files = [path for path in output_root.rglob("*") if path.is_file()]
    write_manifest(output_root, main_root, stress_summary_root, files, semantic_rows, eta_rows, matched_rows, runtime_rows)
    print(json.dumps({"output_root": str(output_root), "semantic_runs": len(semantic_rows), "eta_rows": len(eta_rows), "matched_eta_rows": len(matched_rows), "runtime_runs": len(runtime_rows), "output_files": len(files)}, indent=2))


if __name__ == "__main__":
    main()
