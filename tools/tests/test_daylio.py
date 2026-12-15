import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from daylio_preprocess import merge_day, parse_activities, parse_mood
from real_data_report import benjamini_hochberg, default_report_path, link_tables, retune, retune_label, split_dates


class BenjaminiHochbergTest(unittest.TestCase):
    def test_known_vector_in_input_order(self):
        q = benjamini_hochberg([0.01, 0.04, 0.03, 0.5])
        for got, want in zip(q, [0.04, 0.16 / 3, 0.16 / 3, 0.5]):
            self.assertAlmostEqual(want, got)

    def test_step_up_minimum_and_empty(self):
        # 0.8 * 2 / 1 = 1.6, but the step-up minimum with the larger p (0.9 * 2 / 2) gives 0.9.
        self.assertEqual([0.9, 0.9], benjamini_hochberg([0.9, 0.8]))
        self.assertEqual([], benjamini_hochberg([]))


class SplitTest(unittest.TestCase):
    def test_split_has_no_overlap_and_right_cut(self):
        dates = [f"2020-01-{d:02d}" for d in range(1, 31)] * 3  # repeated per habit/predictor
        tune, evaluation = split_dates(dates, 0.3)
        self.assertEqual(9, len(tune))
        self.assertEqual(21, len(evaluation))
        self.assertFalse(set(tune) & set(evaluation))
        self.assertLess(tune[-1], evaluation[0])

    def test_retune_reports_same_auc_for_both_rows(self):
        rows = []
        for d in range(1, 21):
            for habit in (1, 2):
                label = (d + habit) % 3 != 0
                prob = 0.8 if label else 0.3
                rows.append({
                    "strategyName": "P", "targetDate": f"2020-01-{d:02d}", "habitId": habit,
                    "label": int(label), "probability": prob, "predicted": int(prob >= 0.5),
                })
        report = retune(rows, 0.3)
        entry = report["predictors"]["P"]
        self.assertEqual(entry["deployed"]["auc"], entry["retuned"]["auc"])
        self.assertEqual(entry["deployed"]["brier"], entry["retuned"]["brier"])
        self.assertEqual(28, entry["deployed"]["sampleCount"])
        self.assertEqual(40, entry["fullSample"]["sampleCount"])

    def test_dataset_sets_label_and_report_path(self):
        rows = [
            {"strategyName": "P", "targetDate": f"2020-01-{d:02d}", "habitId": 1,
             "label": d % 2, "probability": 0.6, "predicted": 1}
            for d in range(1, 11)
        ]
        self.assertEqual("re-tuned on Daylio (evaluation only)", retune(rows, 0.3)["label"])
        self.assertEqual("re-tuned on device data (evaluation only)", retune(rows, 0.3, "device")["label"])
        self.assertEqual("re-tuned on other (evaluation only)", retune_label("other"))
        self.assertEqual("daylio_threshold_report.json", default_report_path().name)
        self.assertEqual("device_threshold_report.json", default_report_path("device").name)


class MergeDayTest(unittest.TestCase):
    def test_round_half_up(self):
        self.assertEqual(4, merge_day([(3, set()), (4, set())])[0])
        self.assertEqual(5, merge_day([(4, set()), (5, set())])[0])
        self.assertEqual(4, merge_day([(4, set()), (4, set()), (5, set())])[0])

    def test_activity_union_and_trimming(self):
        a = parse_activities("reading | Meditation  | ")
        b = parse_activities(" prayer|reading ")
        self.assertEqual({"reading", "meditation"}, a)
        self.assertEqual({"reading", "meditation", "prayer"}, merge_day([(4, a), (4, b)])[1])

    def test_mood_mapping(self):
        self.assertEqual(1, parse_mood(" Awful "))
        self.assertEqual(5, parse_mood("amazing"))
        with self.assertRaises(ValueError):
            parse_mood("meh")


class LinkTablesTest(unittest.TestCase):
    def _row(self, window, method, a, b, rho="", p="", support="", conf="", lift=""):
        return {"window": window, "method": method, "variableA": a, "variableB": b, "rho": rho,
                "pValue": p, "sampleSize": "100", "support": support, "confidence": conf, "lift": lift}

    def test_stability_requires_significance_and_same_sign(self):
        rows = [
            self._row("full", "SpearmanRank", "mood", "prayer", "0.3", "0.0001"),
            self._row("half1", "SpearmanRank", "mood", "prayer", "0.3", "0.001"),
            self._row("half2", "SpearmanRank", "mood", "prayer", "0.25", "0.002"),
            self._row("full", "SpearmanRank", "mood", "reading", "0.2", "0.001"),
            self._row("half1", "SpearmanRank", "mood", "reading", "0.2", "0.01"),
            self._row("half2", "SpearmanRank", "mood", "reading", "-0.2", "0.01"),
            self._row("full", "AprioriRuleMining", "mood_high", "prayer_done", support="0.4", conf="0.7", lift="1.2"),
            self._row("half1", "AprioriRuleMining", "prayer_done", "mood_high", support="0.4", conf="0.7", lift="1.2"),
        ]
        tables = link_tables(rows)
        stable = {(x["a"], x["b"]): x["stable"] for x in tables["spearman"]}
        self.assertTrue(stable[("mood", "prayer")])
        self.assertFalse(stable[("mood", "reading")])
        self.assertFalse(tables["apriori"][0]["stable"])
        self.assertTrue(tables["apriori"][0]["inHalf1"])


if __name__ == "__main__":
    unittest.main()
