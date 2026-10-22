"""Recompute retained Photon/curvature rows; engineering intervals are not confidence intervals."""
import argparse
import gzip
import json
from pathlib import Path


def quantiles(rows, columns):
    result = {}
    for scope, column in columns.items():
        values = sorted((sum(row[c] for c in column) if isinstance(column, tuple) else row[column]) / 1e6 for row in rows)
        result[scope] = {str(q): values[int((len(values) - 1) * q)] for q in [.5, .95, .99]}
    return result


def pair_metric(windows, scope, q, bracket, calibration, global_pairs, limit, absolute_limit=None, use_global=False):
    left, b1, b2, right = bracket
    base = (windows[left][scope][q] + windows[right][scope][q]) / 2
    sources = []
    local_pairs = [(left, right), *calibration]
    for a, b in dict.fromkeys([*local_pairs, *global_pairs]):
        av, bv = windows[a][scope][q], windows[b][scope][q]
        threshold = (max(.03 * (av + bv) / 2, .05 if q == '0.95' else .10)
                     if scope in ['fullCpu', 'fullGpu', 'cpuWallMillis', 'gpuMillis']
                     else {'0.5': .01, '0.95': .02, '0.99': .04}[q] if 'Gpu' in scope
                     else {'0.5': None, '0.95': .03, '0.99': .05}[q])
        # The plan only defines full-renderer noise thresholds at P95/P99.
        if q == '0.5' and scope in ['fullCpu', 'fullGpu', 'cpuWallMillis', 'gpuMillis']:
            threshold = None
        difference = abs(av - bv)
        sources.append(dict(A=[a, b], difference=difference, noiseThreshold=threshold,
                            noise=threshold is not None and difference > threshold))
    local_sources = [s for s in sources if tuple(s['A']) in local_pairs]
    global_sources = [s for s in sources if tuple(s['A']) in global_pairs]
    local_drift = max(s['difference'] for s in local_sources)
    global_drift = max(s['difference'] for s in global_sources)
    drift = global_drift if use_global else local_drift
    primary_sources = global_sources if use_global else local_sources
    bs = []
    for label in [b1, b2]:
        value = windows[label][scope][q]
        delta = value - base
        interval = [delta - drift, delta + drift]
        verdict = ('PASS' if interval[1] <= limit else 'FAIL' if interval[0] > limit else 'UNCERTAIN') if limit is not None else None
        item = dict(label=label, value=value, delta=delta, interval=interval, verdict=verdict,
                    legacyGlobalInterval=[delta - global_drift, delta + global_drift],
                    localDiagnosticInterval=[delta - local_drift, delta + local_drift])
        if absolute_limit is not None:
            item.update(absoluteInterval=[value - drift, value + drift], absoluteLimit=absolute_limit,
                        absoluteVerdict='PASS' if value + drift <= absolute_limit else 'FAIL' if value - drift > absolute_limit else 'UNCERTAIN')
        bs.append(item)
    return dict(A=[left, right], baseline=base, drift=drift, driftSources=primary_sources,
                noise=any(s['noise'] for s in primary_sources), limit=limit, B=bs,
                driftPolicy='original global A drift' if use_global else 'original Photon calibration plus bracket',
                localDiagnosticDrift=local_drift, localDiagnosticSources=local_sources,
                legacyGlobalDrift=global_drift, legacyGlobalSources=global_pairs)


def summarize(kind, rows_path, summary_path):
    original = json.loads(summary_path.read_text(encoding='utf8'))
    windows = {}
    counts = {}
    if kind == 'photon':
        with gzip.open(rows_path, 'rt', encoding='utf8') as stream:
            records = json.load(stream)
        columns = dict(fullCpu=1, fullGpu=2, localCpu=7, localGpu=8, featureCpu=10, cpuUpper=(7, 10))
        expected = {str(w['index']): w['quantilesMs'] for w in original['windows']}
        metadata = {str(w['index']): w for w in original['windows']}
        for record in records:
            label = str(record['index'])
            windows[label] = quantiles(record['rows'], columns)
            counts[label] = len(record['rows'])
            assert counts[label] == metadata[label]['frames'], label
            assert record['enabled'] == metadata[label]['enabled'], label
        brackets = [('2', '3', '4', '5'), ('6', '7', '8', '9'), ('10', '11', '12', '13')]
        # Preserve the original Photon calibration/drift scope while fixing only its A baseline.
        calibrations = [[('0', '1'), ('1', '2')]] * 3
        calibration_reason = 'Original Photon AA0/AA1 and adjacent A1/A2 calibration retained for every group; no drift reduction.'
        limits = dict(fullCpu={'0.95': .10, '0.99': .20}, fullGpu={'0.5': .10, '0.95': .20, '0.99': .35},
                      localCpu={'0.95': .10, '0.99': .20}, localGpu={'0.5': .10, '0.95': .20, '0.99': .35},
                      featureCpu={'0.95': .10, '0.99': .20}, cpuUpper={})
    else:
        with gzip.open(rows_path, 'rt', encoding='utf8') as stream:
            records = [json.loads(line) for line in stream]
        assert len(records) == len(original['windows']) + 1, 'Expected preflight plus formal windows'
        expected = {w['label']: {s: w[s] for s in ['cpuWallMillis', 'gpuMillis']} for w in original['windows']}
        metadata = {w['label']: w for w in original['windows']}
        for record, window in zip(records[1:], original['windows']):
            label = window['label']
            assert record['pending'] == record['drops'] == 0, label
            windows[label] = quantiles(record['rows'], dict(cpuWallMillis=1, gpuMillis=2))
            counts[label] = len(record['rows'])
            assert counts[label] == window['samples'], label
            assert record['tickEnd'] - record['tickStart'] >= 600, label
        brackets = [('A2', 'B1', 'B2', 'A3'), ('A4', 'B3', 'B4', 'A5'), ('A6', 'B5', 'B6', 'A7')]
        calibrations = [[('A0', 'A1'), ('A1', 'A2')], [('A3', 'A4')], [('A5', 'A6')]]
        calibration_reason = 'Original global drift remains the primary interval. Each group additionally reports its bracket and immediately preceding A calibration as local diagnostics; these do not exclude startup AA from the primary result or assert stage equivalence.'
        limits = dict(cpuWallMillis={'0.95': .10, '0.99': .20}, gpuMillis={'0.95': .50, '0.99': .80})
    assert windows.keys() == expected.keys(), 'Window identity mismatch'
    checked = 0
    for label, scopes in windows.items():
        assert metadata[label]['pending'] == metadata[label]['drops'] == 0, label
        for scope, values in scopes.items():
            for q, value in values.items():
                assert abs(value - expected[label][scope][q]) < 1e-9, (label, scope, q)
                checked += 1
    a_labels = [label for label in windows if label not in {b for _, b1, b2, _ in brackets for b in [b1, b2]}]
    global_pairs = list(zip(a_labels, a_labels[1:]))
    groups = []
    for index, (bracket, calibration) in enumerate(zip(brackets, calibrations), 1):
        scopes = {}
        for scope in windows[bracket[0]]:
            scopes[scope] = {}
            for q in windows[bracket[0]][scope]:
                absolute_limit = {'0.95': .30, '0.99': .50}.get(q) if scope in ['featureCpu', 'cpuUpper'] else None
                scopes[scope][q] = pair_metric(windows, scope, q, bracket, calibration, global_pairs, limits[scope].get(q), absolute_limit, kind == 'curvature')
        groups.append(dict(group=index, bracket=bracket, scopes=scopes))
    return dict(kind=kind, rows=str(rows_path.resolve()), sourceSummary=str(summary_path.resolve()),
                formula='delta = B - (A_before + A_after)/2; engineering interval = delta +/- drift',
                qualification='Per-metric engineering evidence only; noise is diagnostic. No automatic product admission or pairing-validity assertion.',
                calibrationReason=calibration_reason, quantilesVerified=checked, samples=counts,
                windows=windows, groups=groups)


def summarize_preparation(rows_path):
    source = json.loads(rows_path.read_text(encoding='utf8'))
    assert source['dropped'] == 0 and not source['recording']
    columns = {name: i for i, name in enumerate(source['columns'])}
    rows = source['rows']
    assert rows, 'No preparation frames recorded'
    values = {name: [row[columns[name]] / 1e6 for row in rows]
              for name in ['objectNs', 'terrainNs', 'modelNs', 'modelItemMaxNs', 'modelDriverMaxNs']}
    total = [sum(items) for items in zip(values['objectNs'], values['terrainNs'], values['modelNs'])]
    largest = [max(items) for items in zip(values['objectNs'], values['terrainNs'], values['modelNs'])]
    def report(items):
        ordered = sorted(items)
        return dict(quantilesMs={str(q): ordered[int((len(ordered)-1)*q)] for q in [.5, .95, .99]},
                    maxMs=max(items), over4ms=sum(value > 4 for value in items))
    return dict(qualification='Diagnostic of actual cross-category overlap only; optimistic removal of other categories is not a schedule or performance qualification.',
                frames=len(rows), activeFrames={name: sum(value > 0 for value in items) for name, items in values.items()},
                simultaneousCategoryFrames={str(n): sum(sum(row[columns[name]] > 0 for name in ['objectCalls', 'terrainCalls', 'modelCalls']) == n for row in rows) for n in range(4)},
                scopes={name: report(items) for name, items in values.items()}, totalPreparation=report(total),
                largestCategoryPerOriginalFrame=report(largest),
                removableOtherCategories=report([a-b for a, b in zip(total, largest)]),
                interpretation='Compare total with largest-category-per-frame only as an optimistic bound on cross-category stacking. Keep all non-preemptible calls and complete work; postponed work and fairness still require the real candidate.')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--kind', choices=['photon', 'curvature', 'preparation'], required=True)
    parser.add_argument('--rows', type=Path, required=True)
    parser.add_argument('--summary', type=Path, help='Original Photon summary or curvature result.json')
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    if args.kind != 'preparation' and args.summary is None: parser.error('--summary is required for Photon/curvature')
    result = summarize_preparation(args.rows) if args.kind == 'preparation' else summarize(args.kind, args.rows, args.summary)
    args.output.write_text(json.dumps(result, indent=2) + '\n', encoding='utf8')
    print(f"{result['frames']} preparation frames; {args.output}" if args.kind == 'preparation' else f"{result['quantilesVerified']} quantiles verified; {sum(result['samples'].values())} frames; {args.output}")
