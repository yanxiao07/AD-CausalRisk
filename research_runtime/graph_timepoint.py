"""Read-only projection of frozen evidence onto the prior graph."""

from .dynamic_snapshot import admission_core
from .graph import protocol
from .input_admission import validate_snapshot
from .examples.graph_as_of_constructed import constructed_snapshot, evaluate


BINDING_FIELDS = ('runId', 'snapshotId', 'subjectId', 'requestSha256', 'inputSha256', 'contextSha256')
EXAMPLES = {'before-index': '2020-01-02', 'unknown-availability': None}


def _projection(request, issues, effective=None):
    spec, compound_sha = protocol()
    items = request['records'][0]['features']
    nodes = []
    eligible = set()
    global_blocked = any(issue['feature'] is None and issue['severity'] == 'BLOCK' for issue in issues)
    for name in spec['features']:
        item = items.get(name)
        reason = 'NOT_IN_SNAPSHOT'
        if item is not None:
            day = item['availableDate']
            feature_issues = [issue['code'] for issue in issues
                              if issue['feature'] == name and
                              (issue['severity'] == 'BLOCK' or issue['code'] == 'REGISTRY_DATE_PROXY')]
            if global_blocked or feature_issues:
                reason = feature_issues[0] if feature_issues else 'SNAPSHOT_EVIDENCE_BLOCKED'
            elif item['value'] is None:
                reason = item['missingReason']
            elif day is None:
                reason = 'AVAILABILITY_UNKNOWN'
            elif day == request['indexDate']:
                reason = 'SAME_DAY_ORDER_UNKNOWN'
            elif day > request['indexDate']:
                reason = 'POST_INDEX_AVAILABILITY'
            else:
                reason = 'AVAILABLE_BEFORE_INDEX'
                eligible.add(name)
        metadata = {key: item[key] if item else None for key in
                    ('measuredDate', 'availableDate', 'sourceRef', 'evidenceRef', 'qc', 'completion', 'dateBasis')}
        nodes.append(dict(feature=name, status=reason, **metadata))
    edges = []
    for source, target in spec['prior_edges']:
        if effective is not None:
            state = 'USED' if [source, target] in effective else 'INACTIVE'
        else:
            state = 'CANDIDATE_ONLY' if source in eligible and target in eligible else 'EVIDENCE_UNAVAILABLE'
        edges.append(dict(source=source, target=target, status=state))
    return dict(indexDate=request['indexDate'], snapshotAvailabilityPolicy=request['availabilityPolicy'],
                graphProtocolSha256=compound_sha, nodes=nodes, edges=edges, issues=issues)


def timepoint(body, resolve_snapshot):
    if type(body) is not dict:
        raise ValueError('GRAPH_REQUEST_INVALID')
    if set(body) == {'example'} and isinstance(body['example'], str) and body['example'] in EXAMPLES:
        request, context = constructed_snapshot(EXAMPLES[body['example']])
        result = evaluate(request, context)
        explanation = result['explanation']
        projection = _projection(request, result['admissionIssues'],
                                 None if explanation is None else explanation['effectiveCrossRoutes'])
        return dict(**projection, example=body['example'], dataScope='CONSTRUCTED_EXAMPLE',
                    status=result['status'], cif=result['cif'], explanation=explanation,
                    blockers=result['blockers'], snapshotSha256=result['snapshotSha256'])
    if (set(body) != set(BINDING_FIELDS) or type(body['runId']) is not str
            or any(type(body[key]) is not int or body[key] <= 0 for key in ('snapshotId', 'subjectId'))):
        raise ValueError('GRAPH_REQUEST_INVALID')
    snapshot = resolve_snapshot(body['runId'])
    if snapshot is None:
        raise ValueError('GRAPH_SNAPSHOT_UNAVAILABLE')
    expected = (snapshot.run_id, snapshot.snapshot_id, snapshot.subject_id, snapshot.request_sha256,
                snapshot.input_sha256, snapshot.context_sha256)
    if tuple(body[key] for key in BINDING_FIELDS) != expected:
        raise ValueError('GRAPH_SNAPSHOT_BINDING_MISMATCH')
    core = admission_core(snapshot.request, snapshot.model)
    admission = validate_snapshot(core, trusted_context=snapshot.context)
    projection = _projection(core, admission['issues'])
    return dict(**projection, binding=body, dataScope=snapshot.data_scope, status='EVIDENCE_ONLY',
                cif=None, explanation=None, blockers=['GRAPH_EXECUTION_NOT_ENABLED_FOR_SNAPSHOT'])
