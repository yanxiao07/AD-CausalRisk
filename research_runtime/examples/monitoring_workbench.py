"""Closed artificial batch catalog for the Java monitoring workbench."""
import argparse
from dataclasses import replace
import json

import numpy as np

from research_runtime import lifecycle_monitor as m

d, p = m.drift, m.performance
FIXTURE_VERSION = 'constructed-monitoring-v1'
REFERENCE = 'synthetic-reference-v1'
PROTOCOL = '181c218567aad7bc44d49eebe348cb8db9ee297849ff025839ba2b918197f9d7'
CURRENT = {
    'synthetic-current-v1': ((6, 6, 8, 8), 'e' * 64),
    'synthetic-small-cell-v1': ((1, 9, 9, 1), '9' * 64),
    'synthetic-mismatched-v1': ((5, 5, 5, 5), '8' * 64),
}


def fixture(counts=(5, 5, 5, 5), unknown=False, empty_group=False, *,
            current_counts=None, current_version='synthetic-current-v1', current_manifest='e' * 64):
    models = (p.ModelBinding('synthetic-model-A', 'a' * 64, 'raw_uncalibrated_24month_CIF'),
              p.ModelBinding('synthetic-model-B', 'b' * 64, 'saved_calibrated_24month_CIF'))
    group = p.SubgroupBinding('predefined', 'synthetic-rule-v1', 'f' * 64)
    pp = p.MonitoringProtocol('synthetic-reference-v1', 'd' * 64, 'synthetic-first-AD-24m',
                             'synthetic-fixed-anchor', 'SYNTHETIC-IDS', models, (group,))
    bins = d.ReferenceBinning(pp.reference_data_version, pp.reference_manifest_sha256, models[0].version,
                             'synthetic-ten-features-v1', pp.subject_namespace, ((0.,),) * 10)
    protocol = m.LifecycleProtocol(bins, pp, models[0].version)
    def batch(prefix, version, manifest, counts):
        ids, values, observations = [], [], []
        predictions = {model.version: {} for model in models}
        members = []
        for state, high, count in ((-1., False, counts[0]), (-1., True, counts[1]),
                                   (1., False, counts[2]), (1., True, counts[3])):
            for _ in range(count):
                sid = f'SYNTHETIC-PERSON-{prefix}-{len(ids):05}'
                ids.append(sid)
                values.append([state] * 10)
                observations.append(p.HorizonObservation(sid, 0, 12 if unknown else 24))
                predictions[models[0].version][sid] = .7 if high else .1
                predictions[models[1].version][sid] = .8 if high else .2
                if high and not empty_group: members.append(sid)
        features = d.FeatureSnapshot(version, manifest, models[0].version, bins.feature_schema_version,
                                    pp.subject_namespace, tuple(ids), np.array(values, dtype=float).reshape(-1, 10))
        performance = p.MonitoringBatch(version, manifest, pp.endpoint_id, pp.cohort_anchor_id,
            pp.subject_namespace, models, (group,), tuple(observations), predictions, {'predefined': tuple(members)})
        return features, performance
    rf, rb = batch('REFERENCE', pp.reference_data_version, pp.reference_manifest_sha256, counts)
    cf, cb = batch('CURRENT', current_version, current_manifest, current_counts or counts)
    return rf, cf, rb, cb, protocol

def run(reference, current):
    if reference != REFERENCE or current not in CURRENT:
        raise ValueError('MONITORING_BATCH_NOT_REGISTERED')
    counts, manifest = CURRENT[current]
    rf, cf, rb, cb, protocol = fixture(
        current_counts=counts, current_version=current, current_manifest=manifest)
    mismatch = current == 'synthetic-mismatched-v1'
    if mismatch:
        cb = replace(cb, manifest_sha256='7' * 64)
    receipt = dict(fixtureVersion=FIXTURE_VERSION, referenceBatchId=reference, currentBatchId=current)
    try:
        result = m.evaluate_lifecycle_monitor(rf, cf, rb, cb, protocol, expected_protocol_sha256=PROTOCOL)
    except m.LifecycleMonitorError as error:
        if mismatch and str(error) == 'LIFECYCLE_SNAPSHOT_BINDING':
            return dict(receipt, status='BLOCKED', reasonCode='BATCH_BINDING_MISMATCH', result=None)
        raise
    if mismatch:
        raise RuntimeError('EXPECTED_ARTIFICIAL_BINDING_REJECTION')
    return dict(receipt, status=result['status'], reasonCode=(
        'JOINT_SMALL_CELL' if result['status'] == 'SUPPRESSED' else None), result=result)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('reference', choices=[REFERENCE])
    parser.add_argument('current', choices=CURRENT)
    args = parser.parse_args()
    print(json.dumps(run(args.reference, args.current), allow_nan=False, separators=(',', ':')))


if __name__ == '__main__':
    main()
