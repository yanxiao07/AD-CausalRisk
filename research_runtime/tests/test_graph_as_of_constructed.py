"""Regression checks for the reference graph's time-gated constructed execution."""

from copy import deepcopy
import json
import unittest
from unittest.mock import patch

from research_runtime.examples import graph_as_of_constructed as example


class GraphAsOfConstructedTests(unittest.TestCase):
    def test_route_is_active_and_removal_changes_constructed_cif(self):
        result = example.evaluate(*example.constructed_snapshot('2020-01-02'))
        trace = result['explanation']
        self.assertEqual(result['status'], 'COMPUTED_CONSTRUCTED')
        self.assertTrue(trace['active'])
        self.assertTrue(all(alpha > 0 for alpha in trace['attention']))
        self.assertGreater(abs(trace['adAndOtherCifDeltaWithoutRoute'][0]), 1e-4)
        self.assertAlmostEqual(sum(result['cif']), 1)

    def test_unavailable_versions_have_distinct_reasons_and_the_same_masked_calculation(self):
        scenarios = example.run()
        complete = scenarios['beforeIndex']
        for name, reason in [('afterIndex', 'POST_INDEX_AVAILABILITY'),
                             ('sameDay', 'SAME_DAY_ORDER_UNKNOWN'), ('unknown', 'AVAILABILITY_UNKNOWN')]:
            with self.subTest(name=name):
                report = scenarios[name]
                trace = report['explanation']
                self.assertEqual(report['cif'], scenarios['unknown']['cif'])
                self.assertEqual(trace['calculationSha256'], complete['explanation']['calculationSha256'])
                self.assertNotEqual(report['snapshotSha256'], complete['snapshotSha256'])
                self.assertFalse(trace['active'])
                self.assertEqual(trace['attention'], [0, 0])
                self.assertIsNone(trace['adAndOtherCifDeltaWithoutRoute'])
                for field in example.MRI:
                    self.assertEqual(report['availability'][field], reason)
                    self.assertFalse(trace['inputObserved'][field])
                    self.assertFalse(any(field in edge for edge in trace['effectiveCrossRoutes']))
        json.dumps(scenarios, allow_nan=False)

    def test_masked_raw_mri_cannot_leak_into_self_or_cross_routes(self):
        request, context = example.constructed_snapshot('2020-01-04')
        original = example.evaluate(request, context, allow_missing_mri=True)
        for name in example.MRI:
            item = request['records'][0]['features'][name]
            item['value'] *= 100
            context['evidence'][item['evidenceRef']]['observation'] = deepcopy(item)
        modified = example.evaluate(request, context, allow_missing_mri=True)
        self.assertEqual(modified['cif'], original['cif'])
        self.assertEqual(modified['explanation'], original['explanation'])
        self.assertNotEqual(modified['snapshotSha256'], original['snapshotSha256'])

    def test_unpermitted_missing_pattern_blocks_before_model_construction(self):
        with patch.object(example, '_constructed_model', side_effect=AssertionError):
            report = example.evaluate(*example.constructed_snapshot(None))
        self.assertEqual(report['status'], 'BLOCKED')
        self.assertIn('MISSING_MRI_PATTERN_NOT_PERMITTED', report['blockers'])
        self.assertIsNone(report['cif'])
        self.assertIsNone(report['explanation'])

    def test_availability_permission_cannot_override_evidence_qc_or_pairing(self):
        for failure, code in [('evidence', 'RECORD_EVIDENCE_MISMATCH'),
                              ('qc', 'QC_UNKNOWN'), ('scan', 'SAME_SCAN_AND_PROCESSING_REQUIRED')]:
            with self.subTest(failure=failure):
                request, context = example.constructed_snapshot('2020-01-04')
                item = request['records'][0]['features'][example.MRI[0]]
                ref = item['evidenceRef']
                if failure == 'evidence':
                    context['evidence'][ref]['subjectCode'] = 'CONSTRUCTED-OTHER'
                else:
                    key, value = ('qc', 'UNKNOWN') if failure == 'qc' else ('scanId', 'WRONG-SCAN')
                    item[key] = value
                    context['evidence'][ref]['observation'] = deepcopy(item)
                with patch.object(example, '_constructed_model', side_effect=AssertionError):
                    report = example.evaluate(request, context, allow_missing_mri=True)
                self.assertIn(code, report['blockers'])
                self.assertIsNone(report['cif'])

    def test_same_day_core_value_is_blocked_and_inputs_are_immutable(self):
        request, context = example.constructed_snapshot('2020-01-02')
        item = request['records'][0]['features']['mmse']
        item['availableDate'] = request['indexDate']
        context['evidence'][item['evidenceRef']]['observation'] = deepcopy(item)
        original = deepcopy((request, context))
        with patch.object(example, '_constructed_model', side_effect=AssertionError):
            result = example.evaluate(request, context, allow_missing_mri=True)
        self.assertEqual(result['blockers'], ['SAME_DAY_ORDER_UNKNOWN'])
        self.assertEqual((request, context), original)

    def test_other_snapshot_types_cannot_enter_constructed_path(self):
        for field, value in [('availabilityPolicy', 'RETROSPECTIVE_SNAPSHOT'),
                             ('dataVersion', 'real-snapshot')]:
            request, context = example.constructed_snapshot('2020-01-02')
            request[field] = context[field] = value
            with self.assertRaisesRegex(ValueError, 'CONSTRUCTED_AS_OF_GRAPH_ONLY'):
                example.evaluate(request, context)
