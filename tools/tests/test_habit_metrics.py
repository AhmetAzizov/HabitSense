import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from habit_metrics import (
    choose_threshold,
    moving_average_probability,
    prediction_metrics,
    rank_auc,
    time_based_split,
)

import numpy as np


class HabitMetricsTest(unittest.TestCase):
    def test_perfect_ranking_auc_one(self):
        labels = np.array([1, 1, 0, 0])
        probs = np.array([0.9, 0.8, 0.2, 0.1])
        pred = probs >= 0.5
        m = prediction_metrics(labels, probs, pred)
        self.assertAlmostEqual(1.0, m["accuracy"])
        self.assertAlmostEqual(1.0, rank_auc(labels, probs))

    def test_all_tied_scores_auc_half(self):
        labels = np.array([1, 1, 0, 0])
        probs = np.array([0.5, 0.5, 0.5, 0.5])
        self.assertAlmostEqual(0.5, rank_auc(labels, probs))

    def test_mixed_ties_auc(self):
        labels = np.array([1, 1, 0, 0])
        probs = np.array([0.7, 0.7, 0.3, 0.7])
        self.assertAlmostEqual(0.75, rank_auc(labels, probs))

    def test_constant_complete_classifier(self):
        labels = np.array([1, 1, 0])
        probs = np.array([0.99, 0.99, 0.99])
        pred = np.array([True, True, True])
        m = prediction_metrics(labels, probs, pred)
        self.assertAlmostEqual(0.5, m["balancedAccuracy"])
        self.assertAlmostEqual(1.0, m["predictedCompleteShare"])
        self.assertAlmostEqual(2 / 3, m["accuracy"])

    def test_single_class_auc_none(self):
        labels = np.array([1, 1])
        probs = np.array([0.2, 0.9])
        self.assertIsNone(rank_auc(labels, probs))

    def test_brier(self):
        labels = np.array([1, 0])
        probs = np.array([0.8, 0.6])
        pred = probs >= 0.5
        m = prediction_metrics(labels, probs, pred)
        self.assertAlmostEqual(0.2, m["brier"])

    def test_choose_threshold(self):
        self.assertAlmostEqual(0.5, choose_threshold(np.array([1, 0]), np.array([0.9, 0.1])))
        self.assertAlmostEqual(0.30, choose_threshold(np.array([1, 0]), np.array([0.3, 0.2])))

    def test_moving_average_probability(self):
        row = np.zeros(49, dtype=np.float32)
        for i, v in enumerate([1, 0, 1, 1, 1, 1, 1]):
            row[i * 6] = float(v)
        row[48] = 1.0
        self.assertAlmostEqual(6 / 7, float(moving_average_probability(row.reshape(1, -1))[0]))

        inactive_row = np.ones(49, dtype=np.float32)
        inactive_row[1::6] = 1.0
        self.assertAlmostEqual(0.5, float(moving_average_probability(inactive_row.reshape(1, -1))[0]))

    def test_time_based_split(self):
        dates = np.array([f"2026-01-{d:02d}" for d in range(1, 21)])
        split = time_based_split(dates, 0.2, 0.2)
        self.assertEqual(12, split["dates"]["train"][2])
        self.assertEqual(4, split["dates"]["validation"][2])
        self.assertEqual(4, split["dates"]["test"][2])
        train = split["train"]
        val = split["validation"]
        test = split["test"]
        self.assertFalse(np.any(train & val))
        self.assertFalse(np.any(train & test))
        self.assertFalse(np.any(val & test))
        train_idx = np.where(train)[0]
        val_idx = np.where(val)[0]
        test_idx = np.where(test)[0]
        self.assertTrue(train_idx.max() < val_idx.min())
        self.assertTrue(val_idx.max() < test_idx.min())

    def test_time_based_split_too_few_dates(self):
        dates = np.array([f"2026-01-0{d}" for d in range(1, 6)])
        with self.assertRaises(ValueError):
            time_based_split(dates, 0.2, 0.2)


if __name__ == "__main__":
    unittest.main()
