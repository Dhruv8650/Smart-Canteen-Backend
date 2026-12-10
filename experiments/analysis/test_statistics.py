"""Lightweight numerical checks for the E5 statistical helpers."""

from __future__ import annotations

import math
import unittest

from statistics import bootstrap_ci, holm_adjust, paired_result, paired_sign_flip_pvalue


class StatisticsTest(unittest.TestCase):
    def test_paired_statistics_handle_ties_and_zero_baselines(self) -> None:
        result = paired_result([0.0, 2.0, 4.0], [0.0, 1.0, 4.0], bootstrap_iterations=200, sign_flip_iterations=200)
        self.assertEqual(result.n, 3)
        self.assertEqual(result.tie_n, 2)
        self.assertEqual(result.baseline_zero_n, 1)
        self.assertEqual(result.percentage_defined_n, 2)
        self.assertAlmostEqual(result.delta_mean_m4_minus_m3, -1.0 / 3.0)

    def test_bootstrap_is_deterministic(self) -> None:
        values = [1.0, 2.0, 4.0, 8.0]
        first = bootstrap_ci(values, iterations=500, seed=123)
        second = bootstrap_ci(values, iterations=500, seed=123)
        self.assertEqual(first, second)
        self.assertLessEqual(first[0], first[1])

    def test_all_ties_return_neutral_p_value(self) -> None:
        self.assertEqual(paired_sign_flip_pvalue([0.0, 0.0, 0.0]), 1.0)
        result = paired_result([1.0, 2.0], [1.0, 2.0], bootstrap_iterations=100, sign_flip_iterations=100)
        self.assertEqual(result.cohen_dz, 0.0)
        self.assertEqual(result.p_value, 1.0)

    def test_missing_values_are_removed_as_pairs(self) -> None:
        result = paired_result([1.0, math.nan, 3.0], [2.0, 4.0, math.nan], bootstrap_iterations=100, sign_flip_iterations=100)
        self.assertEqual(result.n, 1)
        self.assertEqual(result.delta_mean_m4_minus_m3, 1.0)

    def test_holm_preserves_missing_values(self) -> None:
        adjusted = holm_adjust([0.01, 0.04, None, 0.2])
        self.assertEqual(adjusted[2], None)
        self.assertLessEqual(adjusted[0], adjusted[1])
        self.assertLessEqual(adjusted[1], adjusted[3])


if __name__ == "__main__":
    unittest.main()
