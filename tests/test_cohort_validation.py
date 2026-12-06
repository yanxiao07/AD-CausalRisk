import unittest

from research_runtime.cohort_validation import evaluate


def cases(outcome, probability, count):
    return [{"outcome": outcome, "probability": probability} for _ in range(count)]


class CohortValidationTests(unittest.TestCase):
    def test_six_cases_in_one_cell_can_report_brier_but_have_no_auc(self):
        report = evaluate(cases("AD", 0.15, 6))
        self.assertEqual(report["status"], "COMPLETED")
        self.assertAlmostEqual(report["metrics"]["knownSubsetBrier"], (1 - 0.15) ** 2)
        self.assertIsNone(report["metrics"]["knownSubsetAuc"])

    def test_small_unknown_cell_suppresses_all_metrics(self):
        report = evaluate(cases("AD", 0.15, 5) + cases("UNKNOWN", 0.15, 1))
        self.assertEqual(report["status"], "SUPPRESSED")
        self.assertIsNone(report["metrics"])

    def test_auc_and_rate_bounds_use_the_declared_end_point(self):
        report = evaluate(cases("AD", 0.9, 5) + cases("OTHER_DEMENTIA", 0.1, 5)
                          + cases("UNKNOWN", 0.15, 5))
        metrics = report["metrics"]
        self.assertEqual(metrics["knownSubsetAuc"], 1)
        self.assertEqual(metrics["knownCases"], 10)
        self.assertEqual(metrics["unknownCases"], 5)
        self.assertAlmostEqual(metrics["observedRateBounds"]["lower"], 5 / 15)
        self.assertAlmostEqual(metrics["observedRateBounds"]["upper"], 10 / 15)

    def test_invalid_rows_are_rejected_before_aggregation(self):
        for probability in (True, float("nan"), -0.1, 1.1):
            with self.subTest(probability=probability):
                with self.assertRaisesRegex(ValueError, "INVALID_VALIDATION_ROW"):
                    evaluate(cases("AD", probability, 5))

    def test_extended_metrics_are_bounded_and_reproducible(self):
        rows = []
        for probability in (0.05, 0.25, 0.45, 0.65):
            for outcome in ("AD", "OTHER_DEMENTIA"):
                for index in range(5):
                    rows.append({
                        "outcome": outcome,
                        "probability": probability,
                        "ageYears": 60 + index,
                        "sex": "OTHER" if probability == 0.65 and outcome == "AD" and index < 2
                        else ("F" if index % 2 else "M"),
                        "mmse": 20 + index,
                    })
        first = evaluate(rows)
        second = evaluate(rows)
        self.assertEqual(first["status"], "COMPLETED")
        extensions = first["metrics"]["extensions"]
        self.assertEqual(extensions["schemaVersion"], "cohort-validation-extensions-v1")
        self.assertEqual(extensions["bootstrap"]["samples"], 1000)
        self.assertEqual(extensions["bootstrap"]["seed"], 20261203)
        self.assertEqual(first["metrics"]["extensions"]["bootstrap"],
                         second["metrics"]["extensions"]["bootstrap"])
        self.assertEqual(len(extensions["decisionCurve"]["model"]), 8)
        self.assertTrue(extensions["calibrationBins"][0]["suppressed"] is False)
        self.assertEqual(extensions["subgroups"]["sex"]["OTHER"]["message"], "样本量不足")
        self.assertTrue(extensions["subgroups"]["sex"]["OTHER"]["suppressed"])
        self.assertNotIn("ageYears", str(extensions))

    def test_dca_suppresses_whole_curve_when_one_threshold_cell_is_small(self):
        rows = (cases("AD", 0.35, 2) + cases("AD", 0.22, 3)
                + cases("AD", 0.1, 5) + cases("OTHER_DEMENTIA", 0.1, 5))
        dca = evaluate(rows)["metrics"]["extensions"]["decisionCurve"]
        self.assertTrue(dca["jointlySuppressed"])
        self.assertEqual(dca["suppressionRule"],
                         "SUPPRESS_ANY_SELECTED_CELL_BELOW_FIVE_OR_ADJACENT_DIFFERENCE_BELOW_FIVE_OR_OUTCOME_CELL_BELOW_FIVE_OR_ADJACENT_OUTCOME_DIFFERENCE_BELOW_FIVE")
        self.assertTrue(all(point["suppressed"] for point in dca["model"]))
        self.assertTrue(all(point["netBenefit"] is None for point in dca["model"]))

    def test_dca_suppresses_a_small_adjacent_difference_even_when_cells_are_large(self):
        rows = ([{"outcome": "AD", "probability": 0.15}] * 10
                + [{"outcome": "OTHER_DEMENTIA", "probability": 0.15}] * 10
                + [{"outcome": "AD", "probability": 0.07}] * 1
                + [{"outcome": "OTHER_DEMENTIA", "probability": 0.01}] * 9)
        dca = evaluate(rows)["metrics"]["extensions"]["decisionCurve"]
        self.assertTrue(dca["jointlySuppressed"])
        self.assertTrue(all(point["suppressed"] for point in dca["model"]))

    def test_dca_suppresses_an_outcome_cell_below_five_even_when_selected_total_is_five(self):
        rows = ([{"outcome": "AD", "probability": 0.15}] * 4
                + [{"outcome": "OTHER_DEMENTIA", "probability": 0.15}] * 1
                + [{"outcome": "AD", "probability": 0.01}] * 1
                + [{"outcome": "OTHER_DEMENTIA", "probability": 0.01}] * 5)
        dca = evaluate(rows)["metrics"]["extensions"]["decisionCurve"]
        self.assertTrue(dca["jointlySuppressed"])
        self.assertTrue(all(point["suppressed"] for point in dca["model"]))
        self.assertTrue(all(point["netBenefit"] is None for point in dca["model"]))

    def test_dca_suppresses_an_unknown_outcome_cell_even_when_selected_total_is_large(self):
        rows = ([{"outcome": "AD", "probability": 0.15}] * 6
                + [{"outcome": "OTHER_DEMENTIA", "probability": 0.15}] * 5
                + [{"outcome": "UNKNOWN", "probability": 0.15}] * 1
                + [{"outcome": "UNKNOWN", "probability": 0.01}] * 5)
        dca = evaluate(rows)["metrics"]["extensions"]["decisionCurve"]
        self.assertTrue(dca["jointlySuppressed"])
        self.assertTrue(all(point["suppressed"] for point in dca["model"]))
        self.assertTrue(all(point["netBenefit"] is None for point in dca["model"]))

    def test_dca_suppresses_an_adjacent_outcome_difference_below_five(self):
        # At 0.15 the selected cell is 5 AD / 5 non-AD; at 0.10 it is 6 AD / 9
        # non-AD. Both thresholds look safe alone, but their difference exposes
        # 1 AD / 4 non-AD.
        rows = ([{"outcome": "AD", "probability": 0.15}] * 5
                + [{"outcome": "OTHER_DEMENTIA", "probability": 0.15}] * 5
                + [{"outcome": "AD", "probability": 0.11}] * 1
                + [{"outcome": "OTHER_DEMENTIA", "probability": 0.11}] * 4
                + [{"outcome": "OTHER_DEMENTIA", "probability": 0.01}] * 10)
        dca = evaluate(rows)["metrics"]["extensions"]["decisionCurve"]
        self.assertTrue(dca["jointlySuppressed"])
        self.assertTrue(all(point["suppressed"] for point in dca["model"]))
        self.assertTrue(all(point["netBenefit"] is None for point in dca["model"]))

    def test_missing_outcome_sensitivity_uses_attainable_scenarios(self):
        rows = (cases("AD", 0.05, 5) + cases("OTHER_DEMENTIA", 0.05, 5)
                + cases("UNKNOWN", 0.05, 5))
        missing = evaluate(rows)["metrics"]["extensions"]["missingOutcomeSensitivity"]
        self.assertEqual(missing["unknownCases"], 5)
        self.assertEqual(missing["scenarios"]["unknownAsEvent"]["status"], "COMPLETED")
        self.assertEqual(missing["scenarios"]["unknownAsNonEvent"]["status"], "COMPLETED")
        self.assertGreater(missing["scenarios"]["unknownAsEvent"]["metrics"]["observedRate"], 0.5)

    def test_optional_covariates_are_validated(self):
        for patch in ({"ageYears": 121}, {"mmse": 31}, {"sex": "x" * 21}):
            with self.subTest(patch=patch):
                row = {"outcome": "AD", "probability": 0.05, **patch}
                with self.assertRaisesRegex(ValueError, "INVALID_VALIDATION_ROW"):
                    evaluate([row] * 5)
