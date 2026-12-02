#!/usr/bin/env python3
"""One evidence artifact: unchanged candidate, original captures and honest scope."""
import hashlib
import json
import os
from pathlib import Path

from edge_inputs import JAR_NAME, JAR_SHA, SOURCE_COMMIT, SOURCE_RUN

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / 'build/edge-evidence'


def main():
    if os.environ.get('GITHUB_ACTIONS') != 'true':
        raise SystemExit('Hosted evidence indexing only.')
    OUT.mkdir(parents=True, exist_ok=True)
    commit, run = os.environ['GITHUB_SHA'], os.environ['GITHUB_RUN_ID']
    url = f'https://github.com/WeepingAngeIs/zServer-Restart-Studio/actions/runs/{run}'
    candidate = {'file': JAR_NAME, 'sha256': JAR_SHA, 'bytes': 111985, 'sourceCommit': SOURCE_COMMIT, 'sourceRunId': SOURCE_RUN, 'rebuilt': False}
    reports, captures, errors = [], [], []
    for phase in ('initial', 'resume'):
        for role in ('server', 'client'):
            path = OUT / phase / role / f'{role}.json'
            report = json.loads(path.read_text()) if path.is_file() else {}
            artifact = report.get('loadedArtifact', {})
            reports.append({'phase': phase, 'role': role, 'status': report.get('status', 'NOT_RUN'), 'report': str(path.relative_to(OUT)),
                            'exactPackagedJarVerified': artifact.get('verified') is True and artifact.get('sha256') == JAR_SHA,
                            'screenshots': [] if role == 'server' else 'Original captures listed individually'})
            for shot in report.get('screenshots', []):
                original = path.parent / shot['file']
                if hashlib.sha256(original.read_bytes()).hexdigest() != shot['sha256']:
                    errors.append(f'Original capture integrity differs: {original}')
                captures.append({**shot, 'file': str(original.relative_to(OUT)), 'harnessCommit': commit, 'runUrl': url,
                                 'testedJar': candidate, 'originalUnmodified': True})
    result_path = OUT / 'result.json'
    result = json.loads(result_path.read_text()) if result_path.is_file() else {}
    status = 'PASS' if result.get('status') == 'PASS' and all(r['status'] == 'PASS' and r['exactPackagedJarVerified'] for r in reports) and not errors else 'INCOMPLETE_OR_FAILED'
    manifest = {'status': status, 'harnessCommit': commit, 'runId': run, 'runUrl': url, 'candidate': candidate,
                'artifactName': f'Server-Restart-Studio-scheduler-edges-{commit}', 'reports': reports,
                'originalCaptures': captures, 'captureCount': len(captures), 'integrityErrors': errors,
                'target': {'minecraft': '1.21.1', 'neoforge': '21.1.249', 'java': '21'},
                'headlessEvidence': 'Server lifecycle/state observations and real downtime have logs/results and no screenshots. Client captures come from the same test phases, not a separate visual demo.',
                'reusedEvidence': [
                    {'runId': SOURCE_RUN, 'commit': SOURCE_COMMIT, 'scope': 'Exact unchanged beta.2 UI/preview pass; not rerun.'},
                    {'runId': 46810450255, 'commit': 'c98217c2605bcdc2be52ca14dfab9ccd01a31242', 'scope': 'Earlier beta.1 basic native persistence and exact ServerStopper gate; not rerun or relabeled.'},
                    {'runId': 46524178529, 'commit': '5cc28b4fb07372bc7cfdee0e5b83d88a028e841c', 'scope': 'Earlier deterministic clock/DST/unit and broader baseline; not rerun.'}],
                'limits': ['Actual host/PufferPanel parity unavailable: no approved disposable host fixture. Explicit JVM launches are not supervisor evidence.',
                           'Fixture zones are Asia/Kathmandu (schedule), Pacific/Honolulu then Pacific/Auckland (server JVM), UTC (client); no inference about live timezone.',
                           'No OS clock changes, injected clocks, edited scheduler state or production rebuild. This is a real missed wall-clock deadline, not a live DST transition test.',
                           'No live/TEST/PC access, private full-pack inputs, new dependency/emoji coexistence test, paid runner, merge, install or release.',
                           'Operator level four permits native /stop; earlier permission and preview coverage is reused.']}
    (OUT / 'manifest.json').write_text(json.dumps(manifest, indent=2) + '\n')
    lines = ['# Server Restart Studio offline scheduler edges', '', f'Result: **{status}**', f'Run: {url}', f'Harness commit: `{commit}`',
             f'Unchanged candidate: `{JAR_NAME}`', f'SHA-256: `{JAR_SHA}`', f'Product source commit: `{SOURCE_COMMIT}`; original build run: {SOURCE_RUN}.', '',
             '## Original in-game captures', '', '| Original | Scenario |', '| --- | --- |']
    lines += [f'| [{s["file"]}]({s["file"]}) | {s["scope"]} |' for s in captures]
    lines += ['', '## Scope', '', manifest['headlessEvidence'], ''] + [f'- {limit}' for limit in manifest['limits']]
    (OUT / 'README.md').write_text('\n'.join(lines) + '\n')
    sums = [f'{hashlib.sha256(p.read_bytes()).hexdigest()}  {p.relative_to(OUT)}' for p in sorted(OUT.rglob('*')) if p.is_file() and p.name != 'SHA256SUMS.txt']
    (OUT / 'SHA256SUMS.txt').write_text('\n'.join(sums) + '\n')
    if os.environ.get('GITHUB_STEP_SUMMARY'):
        with open(os.environ['GITHUB_STEP_SUMMARY'], 'a') as summary:
            summary.write('\n'.join(lines[:8]) + f'\n\nOriginal captures: {len(captures)}. Actual host parity unavailable.\n')
    print(json.dumps({'status': status, 'candidate': candidate, 'captures': len(captures), 'errors': errors}))
    if errors:
        raise SystemExit(1)


if __name__ == '__main__':
    main()
