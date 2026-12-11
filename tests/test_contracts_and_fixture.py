import csv
import hashlib
import json
from pathlib import Path
import unittest
from openapi_spec_validator import validate
from jsonschema import Draft202012Validator,FormatChecker

ROOT=Path(__file__).resolve().parents[1]


class ContractTests(unittest.TestCase):
    def test_both_openapi_documents_are_valid_and_operations_unique(self):
        for name,count in [('python-agent.openapi.json',3),('java-business.target.openapi.json',185)]:
            spec=json.loads((ROOT/'contracts'/name).read_text(encoding='utf-8'));validate(spec)
            operations=[value for path in spec['paths'].values() for method,value in path.items() if method in ('get','post','put','patch','delete')]
            self.assertEqual(len(operations),count)
            self.assertEqual(len({operation['operationId'] for operation in operations}),count)
    def test_java_target_has_explicit_implementation_status(self):
        spec=json.loads((ROOT/'contracts/java-business.target.openapi.json').read_text(encoding='utf-8'))
        self.assertIn(spec['x-implementation-state'],['PLANNED_NOT_IMPLEMENTED_IN_BASELINE','IMPLEMENTED_BY_TEAM','IMPLEMENTED_SYNTHETIC_LOCAL_VALIDATION'])
        for path in spec['paths'].values():
            for method, operation in path.items():
                if method not in ('get','post','put','patch','delete'):
                    continue
                self.assertIn(operation['x-implementation-state'], [
                    'TO_IMPLEMENT_BY_BACKEND_OWNER', 'IMPLEMENTED_BY_BACKEND_OWNER',
                    'IMPLEMENTED_SYNTHETIC_LOCAL_VALIDATION', 'IMPLEMENTED_TRAINED_MODEL_DEMO',
                    'RETIRED_FOR_NEW_ASSESSMENTS',
                ])
    def test_fixture_has_100_unique_synthetic_subjects_and_shared_version(self):
        fixture=json.loads((ROOT/'fixtures/synthetic_subjects_100.json').read_text(encoding='utf-8'))
        self.assertEqual(fixture['dataSource'],'SYNTHETIC_DEMO')
        subjects=fixture['subjects'];self.assertEqual(len(subjects),100)
        self.assertEqual(len({r['subjectCode'] for r in subjects}),100)
        schema=json.loads((ROOT/'contracts/python-agent.openapi.json').read_text(encoding='utf-8'))['components']['schemas']['AgentRequest']
        validator=Draft202012Validator(schema,format_checker=FormatChecker())
        for row in subjects:
            self.assertTrue(row['subjectCode'].startswith('DEMO-'));self.assertEqual(row['dataVersion'],fixture['dataVersion'])
            validator.validate(row)

    def test_validation_report_examples_match_openapi(self):
        spec = json.loads((ROOT / 'contracts/java-business.target.openapi.json').read_text(encoding='utf-8'))
        schemas = spec['components']['schemas']
        examples = ROOT / 'contracts/examples'
        request = json.loads((examples / 'validation-report.request.example.json').read_text(encoding='utf-8'))
        response = json.loads((examples / 'validation-report.response.example.json').read_text(encoding='utf-8'))
        for shape, value in [('ValidationReportScope', request), ('Envelope', response), ('ValidationReport', response['data'])]:
            Draft202012Validator(schemas[shape], format_checker=FormatChecker()).validate(value)

    def test_public_graph_replay_matches_saved_protocol_and_receipt_states(self):
        protocol_bytes = (ROOT / 'research_runtime/graph_protocol.json').read_bytes()
        protocol = json.loads(protocol_bytes)
        expected_sha = hashlib.sha256(protocol_bytes).hexdigest()
        fixtures = ROOT / 'frontend/src/data/constructedTimepointReplay.json'
        examples = json.loads(fixtures.read_text(encoding='utf-8'))
        computed = examples['before-index']
        blocked = examples['unknown-availability']
        self.assertEqual({computed['indexDate'], blocked['indexDate']}, {'2020-01-03'})
        self.assertNotEqual(computed['snapshotSha256'], blocked['snapshotSha256'])

        for result in (computed, blocked):
            with self.subTest(example=result['example']):
                self.assertEqual(result['graphProtocolSha256'], expected_sha)
                self.assertEqual(result['dataScope'], 'CONSTRUCTED_EXAMPLE')
                self.assertEqual([node['feature'] for node in result['nodes']], protocol['features'])
                self.assertEqual([[edge['source'], edge['target']] for edge in result['edges']], protocol['prior_edges'])

        self.assertEqual(computed['status'], 'COMPUTED_CONSTRUCTED')
        trace = computed['explanation']
        self.assertEqual(trace['semantics'], protocol['edge_semantics'])
        self.assertEqual(trace['effectiveCrossRoutes'], protocol['prior_edges'])
        self.assertEqual(trace['inputObserved'], dict.fromkeys(protocol['features'], True))
        self.assertTrue(all(edge['status'] == 'USED' for edge in computed['edges']))
        self.assertEqual(blocked['status'], 'BLOCKED')
        self.assertIsNone(blocked['cif'])
        self.assertIsNone(blocked['explanation'])
        self.assertIn('MISSING_MRI_PATTERN_NOT_PERMITTED', blocked['blockers'])
        available = {node['feature'] for node in blocked['nodes'] if node['status'] == 'AVAILABLE_BEFORE_INDEX'}
        unknown = {node['feature'] for node in blocked['nodes'] if node['status'] == 'AVAILABILITY_UNKNOWN'}
        self.assertEqual(unknown, {'mri_left_hippocampus_volume', 'mri_right_hippocampus_volume'})
        self.assertEqual(available, set(protocol['features']) - unknown)
        for edge in blocked['edges']:
            allowed = {edge['source'], edge['target']} <= available
            self.assertEqual(edge['status'], 'CANDIDATE_ONLY' if allowed else 'EVIDENCE_UNAVAILABLE')
    def test_synthetic_csv_row_counts_and_keys(self):
        for name,expected in [('subjects.synthetic.csv',100),('visits.synthetic.csv',200),('features.synthetic.csv',300)]:
            with (ROOT/'fixtures'/name).open(encoding='utf-8',newline='') as stream:rows=list(csv.DictReader(stream))
            self.assertEqual(len(rows),expected)
            self.assertTrue(all(row['subjectCode'].startswith('DEMO-') for row in rows))
    def test_patient_result_schema_cannot_include_raw_agent_score(self):
        spec=json.loads((ROOT/'contracts/java-business.target.openapi.json').read_text(encoding='utf-8'))
        schema=spec['components']['schemas']['PatientAssessmentSummary'];validator=Draft202012Validator(schema)
        value={'assessmentId':1,'summary':'合成摘要','followUpSummary':'待复核','limitations':['课程演示']}
        validator.validate(value)
        with self.assertRaises(Exception):validator.validate({**value,'riskScore':.5})


if __name__=='__main__':unittest.main()
