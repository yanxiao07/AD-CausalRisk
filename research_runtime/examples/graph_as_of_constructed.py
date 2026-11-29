"""Exercise date-only evidence through the prediction graph reference using fabricated inputs."""

from copy import deepcopy
import json

import numpy as np

from research_runtime.examples.input_admission_constructed import constructed_pair
from research_runtime.graph import arm_edges, hazard_cif, message_pass, protocol, reference_forward
from research_runtime.input_admission import FEATURES, mapping_digest, validate_snapshot


MRI = FEATURES[8:]
ROUTE = (FEATURES.index(MRI[0]), FEATURES.index('mmse'))
AVAILABILITY_ISSUES = {'POST_INDEX_AVAILABILITY', 'AVAILABILITY_UNKNOWN'}


def constructed_snapshot(mri_available_date):
    request, context = constructed_pair()
    request['availabilityPolicy'] = context['availabilityPolicy'] = 'AS_OF_INDEX'
    request['indexDate'] = context['indexDate'] = '2020-01-03'
    digest = protocol()[1]
    request['model']['graphProtocolSha256'] = context['model']['graphProtocolSha256'] = digest
    for name in MRI:
        item = request['records'][0]['features'][name]
        item['availableDate'] = mri_available_date
        context['evidence'][item['evidenceRef']]['observation'] = deepcopy(item)
    return request, context


def _constructed_model():
    # Keep the readout sensitive to both the MMSE target and the MRI self route.
    projection = np.zeros((2, 8))
    projection[0, 0] = 1
    head = np.zeros((104, 3))
    head[ROUTE[1] * 8, 1] = .8
    head[ROUTE[0] * 8, 1] = .4
    head[FEATURES.index(MRI[1]) * 8, 2] = .4
    return dict(input_projection=projection, node_embeddings=np.full((10, 8), .1),
                layers=[dict(weight=np.eye(8), attention=np.zeros(16)) for _ in range(2)],
                head=head)


def evaluate(request, context, *, allow_missing_mri=False):
    """Evaluate one constructed snapshot with one fixed, unfitted graph.

    The optional missing-MRI branch is specific to this example. Metadata
    concordance never grants a real model or a real record execution permission.
    """
    request, context = deepcopy((request, context))
    admission = validate_snapshot(request, trusted_context=context)
    spec, digest = protocol()
    if (len(request['records']) != 1 or request['availabilityPolicy'] != 'AS_OF_INDEX'
            or request['model']['family'] != 'prior_graph'
            or request['model']['graphProtocolSha256'] != digest
            or not request['dataVersion'].startswith('constructed-')
            or not request['records'][0]['subjectCode'].startswith('CONSTRUCTED-')
            or any(source['dataset'] != 'CONSTRUCTED' for source in context['sourceMappings'].values())
            or type(allow_missing_mri) is not bool):
        raise ValueError('CONSTRUCTED_AS_OF_GRAPH_ONLY')
    items = request['records'][0]['features']
    availability = {}
    blockers = [issue['code'] for issue in admission['issues'] if issue['severity'] == 'BLOCK'
                and not (issue['feature'] in MRI and issue['code'] in AVAILABILITY_ISSUES)]
    for name in FEATURES:
        item = items[name]
        day = item['availableDate']
        if item['value'] is None:
            status = item['missingReason']
        elif day is None:
            status = 'AVAILABILITY_UNKNOWN'
        elif day == request['indexDate']:
            status = 'SAME_DAY_ORDER_UNKNOWN'
        elif day > request['indexDate']:
            status = 'POST_INDEX_AVAILABILITY'
        else:
            status = 'AVAILABLE_BEFORE_INDEX'
        availability[name] = status
        if name not in MRI and status != 'AVAILABLE_BEFORE_INDEX':
            blockers.append(status)

    mri_available = all(availability[name] == 'AVAILABLE_BEFORE_INDEX' for name in MRI)
    if not mri_available and not allow_missing_mri:
        blockers.append('MISSING_MRI_PATTERN_NOT_PERMITTED')
    report = dict(constructed=True, asOfPolicy='DATE_ONLY_STRICT_BEFORE_INDEX',
                  snapshotSha256=mapping_digest({'request': request, 'context': context}),
                  graphProtocolSha256=digest, predictionPolicy='raw_uncalibrated_24month_CIF',
                  constructedMissingMriPermitted=allow_missing_mri,
                  availability=availability, admissionIssues=admission['issues'],
                  blockers=sorted(set(blockers)), status='BLOCKED', cif=None, explanation=None)
    if blockers:
        return report

    parameters = _constructed_model()
    scale = np.array([100, 20, 30, 18, 3, 85, 30, 2, 4000, 4000])
    inputs = np.array([[items[name]['value'] if name not in MRI or mri_available else np.nan
                        for name in FEATURES]], dtype=float)
    observed = ~np.isnan(inputs)
    forward = reference_forward(inputs / scale, observed, 'prior', parameters)
    edges = arm_edges('prior')
    source, target = ROUTE
    active = bool(forward['allowed_routes'][0, source, target])
    delta = None
    if active:
        states, _, _ = message_pass(forward['encoded'], observed,
                                    [edge for edge in edges if edge != ROUTE], parameters['layers'])
        _, ablated = hazard_cif(states, parameters['head'])
        delta = (forward['cif'][0, :2] - ablated[0, :2]).tolist()
    report.update(
        status='COMPUTED_CONSTRUCTED',
        cif=forward['cif'][0].tolist(),
        explanation=dict(source=MRI[0], target='mmse', semantics=spec['edge_semantics'],
                         active=active, inputObserved=dict(zip(FEATURES, observed[0].tolist())),
                         effectiveCrossRoutes=[[FEATURES[left], FEATURES[right]]
                                               for left, right in edges
                                               if forward['allowed_routes'][0, left, right]],
                         attention=[float(layer[0, source, target]) for layer in forward['attention']],
                         adAndOtherCifDeltaWithoutRoute=delta,
                         calculationSha256=mapping_digest({
                             'projection': parameters['input_projection'].tolist(),
                             'embeddings': parameters['node_embeddings'].tolist(),
                             'layers': [{key: value.tolist() for key, value in layer.items()}
                                        for layer in parameters['layers']],
                             'head': parameters['head'].tolist(),
                             'scale': scale.tolist(), 'arm': 'prior',
                             'protocolSha256': digest,
                         })),
    )
    return report


def run():
    scenarios = {}
    for name, day, permission in (
        ('beforeIndex', '2020-01-02', False),
        ('afterIndex', '2020-01-04', True),
        ('sameDay', '2020-01-03', True),
        ('unknown', None, True),
        ('unknownUnpermitted', None, False),
    ):
        request, context = constructed_snapshot(day)
        scenarios[name] = evaluate(request, context, allow_missing_mri=permission)
    return scenarios


if __name__ == '__main__':
    print(json.dumps(run(), allow_nan=False, indent=2))
