"""Small, dependency-light statistical helpers for the E5 analysis."""

from __future__ import annotations

from dataclasses import dataclass
from typing import Iterable

import numpy as np


DEFAULT_RANDOM_SEED = 20261210


def finite_values(values: Iterable[float]) -> np.ndarray:
    """Return finite numeric values as a one-dimensional float array."""

    array = np.asarray(list(values), dtype=float).reshape(-1)
    return array[np.isfinite(array)]


def finite_pairs(left: Iterable[float], right: Iterable[float]) -> tuple[np.ndarray, np.ndarray]:
    """Return paired observations after removing incomplete pairs."""

    left_array = np.asarray(list(left), dtype=float).reshape(-1)
    right_array = np.asarray(list(right), dtype=float).reshape(-1)
    if left_array.shape != right_array.shape:
        raise ValueError("paired arrays must have the same shape")
    mask = np.isfinite(left_array) & np.isfinite(right_array)
    return left_array[mask], right_array[mask]


def sample_standard_deviation(values: Iterable[float]) -> float | None:
    array = finite_values(values)
    if array.size < 2:
        return None
    return float(np.std(array, ddof=1))


def bootstrap_ci(
    values: Iterable[float],
    statistic: str = "mean",
    iterations: int = 10000,
    seed: int = DEFAULT_RANDOM_SEED,
) -> tuple[float | None, float | None]:
    """Return a percentile paired-bootstrap interval for a one-sample statistic."""

    array = finite_values(values)
    if array.size == 0:
        return None, None
    observed = float(np.mean(array) if statistic == "mean" else np.median(array))
    if array.size == 1 or np.all(array == array[0]):
        return observed, observed
    if iterations <= 0:
        raise ValueError("iterations must be positive")
    rng = np.random.default_rng(seed)
    indices = rng.integers(0, array.size, size=(iterations, array.size))
    samples = array[indices]
    estimates = np.mean(samples, axis=1) if statistic == "mean" else np.median(samples, axis=1)
    low, high = np.percentile(estimates, [2.5, 97.5])
    return float(low), float(high)


def paired_sign_flip_pvalue(
    differences: Iterable[float],
    iterations: int = 20000,
    seed: int = DEFAULT_RANDOM_SEED,
) -> float | None:
    """Two-sided paired sign-flip randomization p-value for the mean difference.

    Zero differences are removed before randomization. This keeps exact ties from
    inflating the effective replication count and returns 1.0 when all pairs tie.
    """

    array = finite_values(differences)
    array = array[array != 0]
    if array.size == 0:
        return 1.0 if finite_values(differences).size else None
    observed = abs(float(np.mean(array)))
    if iterations <= 0:
        raise ValueError("iterations must be positive")
    rng = np.random.default_rng(seed)
    signs = rng.choice(np.array([-1.0, 1.0]), size=(iterations, array.size))
    randomized = np.abs(np.mean(signs * array, axis=1))
    exceedances = int(np.count_nonzero(randomized >= observed))
    return float((exceedances + 1) / (iterations + 1))


def holm_adjust(p_values: Iterable[float | None]) -> list[float | None]:
    """Apply Holm's step-down correction while preserving missing p-values."""

    values = list(p_values)
    finite = [(index, float(value)) for index, value in enumerate(values) if value is not None and np.isfinite(value)]
    ordered = sorted(finite, key=lambda item: item[1])
    adjusted = [None] * len(values)
    running_max = 0.0
    total = len(ordered)
    for rank, (index, value) in enumerate(ordered):
        corrected = min(1.0, (total - rank) * value)
        running_max = max(running_max, corrected)
        adjusted[index] = float(running_max)
    return adjusted


@dataclass(frozen=True)
class PairedResult:
    n: int
    m3_mean: float | None
    m4_mean: float | None
    m3_median: float | None
    m4_median: float | None
    m3_sd: float | None
    m4_sd: float | None
    delta_mean_m4_minus_m3: float | None
    delta_median_m4_minus_m3: float | None
    delta_sd: float | None
    absolute_difference_mean: float | None
    absolute_difference_median: float | None
    percentage_difference_mean: float | None
    percentage_defined_n: int
    baseline_zero_n: int
    ci_low_delta: float | None
    ci_high_delta: float | None
    p_value: float | None
    cohen_dz: float | None
    m4_favorable_n: int
    m4_unfavorable_n: int
    tie_n: int


def paired_result(
    m3: Iterable[float],
    m4: Iterable[float],
    lower_is_better: bool = True,
    bootstrap_iterations: int = 10000,
    sign_flip_iterations: int = 20000,
    seed: int = DEFAULT_RANDOM_SEED,
) -> PairedResult:
    """Calculate descriptive and inferential statistics for matched M3/M4 runs."""

    m3_array, m4_array = finite_pairs(m3, m4)
    if m3_array.size == 0:
        return PairedResult(0, None, None, None, None, None, None, None, None, None, None, None, None, 0, 0, None, None, None, None, 0, 0, 0)
    differences = m4_array - m3_array
    nonzero_baseline = m3_array != 0
    percentages = 100.0 * differences[nonzero_baseline] / np.abs(m3_array[nonzero_baseline])
    favorable = differences < 0 if lower_is_better else differences > 0
    unfavorable = differences > 0 if lower_is_better else differences < 0
    delta_sd = sample_standard_deviation(differences)
    if delta_sd is None or delta_sd == 0:
        cohen_dz = 0.0 if np.all(differences == 0) else None
    else:
        cohen_dz = float(np.mean(differences) / delta_sd)
    ci_low, ci_high = bootstrap_ci(differences, "mean", bootstrap_iterations, seed)
    return PairedResult(
        n=int(m3_array.size),
        m3_mean=float(np.mean(m3_array)),
        m4_mean=float(np.mean(m4_array)),
        m3_median=float(np.median(m3_array)),
        m4_median=float(np.median(m4_array)),
        m3_sd=sample_standard_deviation(m3_array),
        m4_sd=sample_standard_deviation(m4_array),
        delta_mean_m4_minus_m3=float(np.mean(differences)),
        delta_median_m4_minus_m3=float(np.median(differences)),
        delta_sd=delta_sd,
        absolute_difference_mean=float(np.mean(np.abs(differences))),
        absolute_difference_median=float(np.median(np.abs(differences))),
        percentage_difference_mean=float(np.mean(percentages)) if percentages.size else None,
        percentage_defined_n=int(percentages.size),
        baseline_zero_n=int(np.count_nonzero(~nonzero_baseline)),
        ci_low_delta=ci_low,
        ci_high_delta=ci_high,
        p_value=paired_sign_flip_pvalue(differences, sign_flip_iterations, seed + 1),
        cohen_dz=cohen_dz,
        m4_favorable_n=int(np.count_nonzero(favorable)),
        m4_unfavorable_n=int(np.count_nonzero(unfavorable)),
        tie_n=int(np.count_nonzero(differences == 0)),
    )
