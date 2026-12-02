#!/usr/bin/env python3
"""Index one artifact of original native-limit captures and exact-candidate results."""
import hashlib
import json
import os
from pathlib import Path

from limit_inputs import JAR_NAME, JAR_SHA, SOURCE_COMMIT, SOURCE_RUN

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / 'build/limit-evidence'


def main():
    if os.environ.get('GITHUB_ACTIONS') != 'true':
        raise SystemExit('Hosted evidence indexing only.')
    OUT.mkdir(parents=True, exist_ok=True)
    commit, run = os.environ['GITHUB_SHA'], os.environ['GITHUB_RUN_ID']
    url = f'https://github.com/WeepingAngeIs/zServer-Restart-Studio/actions/runs/{run}'
    candidate = {'file': JAR_NAME, 'sha256': JAR_SHA, 'bytes': 111985, 'sourceCommit': SOURCE_COMMIT,
                 'sourceRunId': SOURCE_RUN, 'rebuilt': False}
    reports, captures, errors = [], [], []
    for role in ('server', 'client'):
        path = OUT / role / f'{role}.json'
        report = json.loads(path.read_text()) if path.is_file() else {}
        artifact = report.get('loadedArtifact', {})
        reports.append({'role': role, 'status': report.get('status', 'NOT_RUN'), 'report': str(path.relative_to(OUT)),
                        'exactPackagedJarVerified': artifact.get('verified') is True and artifact.get('sha256') == JAR_SHA,
                        'screenshots': [] if role == 'server' else 'Original captures listed individually'})
        for shot in report.get('screenshots', []):
            original = path.parent / shot['file']
            if not original.is_file() or hashlib.sha256(original.read_bytes()).hexdigest() != shot['sha256']:
                errors.append(f'Original capture integrity differs: {original.name}')
            captures.append({**shot, 'file': str(original.relative_to(OUT)), 'harnessCommit': commit, 'runUrl': url,
                             'testedJar': candidate, 'originalUnmodified': True})
    result_path = OUT / 'result.json'
    result = json.loads(result_path.read_text()) if result_path.is_file() else {}
    passed = result.get('status') == 'PASS' and all(r['status'] == 'PASS' and r['exactPackagedJarVerified'] for r in reports)
    if passed and len(captures) != 8:
        errors.append(f'Expected eight original captures, received {len(captures)}.')
    status = 'PASS' if passed and not errors else 'INCOMPLETE_OR_FAILED'
    manifest = {'status': status, 'harnessCommit': commit, 'runId': run, 'runUrl': url, 'candidate': candidate,
                'artifactName': f'Server-Restart-Studio-native-limits-{commit}', 'reports': reports,
                'originalCaptures': captures, 'captureCount': len(captures), 'integrityErrors': errors,
                'target': {'minecraft': '1.21.1', 'neoforge': '21.1.249', 'java': '21'},
                'scope': 'Native deferral minute-budget rejection/recovery and independent action-count rejection; six actual requests with before/after durable proof.',
                'headlessEvidence': 'Server memory, disk and lifecycle checks have logs/results and no screenshot. Original client captures are from this same test, not a separate demo.',
                'reusedEvidence': [
                    {'runId': SOURCE_RUN, 'commit': SOURCE_COMMIT, 'scope': 'Existing exact beta.2 build/UI/preview evidence; not rerun.'},
                    {'runId': 46849152805, 'commit': '658ff692c3a86dea3c4befa2fcb88f3ce3c34520',
                     'scope': 'Existing exact beta.2 offline/timezone/reload evidence; not rerun.'},
                    {'runId': 46810450255, 'commit': 'c98217c2605bcdc2be52ca14dfab9ccd01a31242',
                     'scope': 'Prior beta.1 ServerStopper coexistence and basic persistence; not relabeled as beta.2 or rerun.'}],
                'limits': [
                    'No approved disposable PufferPanel/host fixture. Actual host behavior remains unavailable and out of scope.',
                    'One dedicated server and one real operator client with the same exact beta.2 JAR. No full-pack or optional dependency parity claim.',
                    'Warnings intentionally empty; no new warning-timing, preview, permission, offline, reload, timezone or scheduled-shutdown certification.',
                    'No injected clock, direct control packets, scheduler mutation, product rebuild or scheduler-state edit by test code.',
                    'Level-four synthetic fixture operator allows final native /stop. No world/player files, secrets or private assets are included.',
                    'Standard free hosted Ubuntu fixture only. No live/TEST/PC access, paid runner, install, merge, release or new dependency input.']}
    (OUT / 'manifest.json').write_text(json.dumps(manifest, indent=2) + '\n')
    lines = ['# Server Restart Studio native deferral limits', '', f'Result: **{status}**', f'Run: {url}',
             f'Harness commit: `{commit}`', f'Unchanged candidate: `{JAR_NAME}`', f'SHA-256: `{JAR_SHA}`',
             f'Product source: `{SOURCE_COMMIT}`; original build run: {SOURCE_RUN}.', '', manifest['scope'], '',
             '## Original in-game captures', '', '| Original | Scenario |', '| --- | --- |']
    lines += [f'| [{s["file"]}]({s["file"]}) | {s["scope"]} |' for s in captures]
    lines += ['', '## Evidence scope', '', manifest['headlessEvidence'], ''] + [f'- {limit}' for limit in manifest['limits']]
    (OUT / 'README.md').write_text('\n'.join(lines) + '\n')
    sums = [f'{hashlib.sha256(p.read_bytes()).hexdigest()}  {p.relative_to(OUT)}'
            for p in sorted(OUT.rglob('*')) if p.is_file() and p.name != 'SHA256SUMS.txt']
    (OUT / 'SHA256SUMS.txt').write_text('\n'.join(sums) + '\n')
    if os.environ.get('GITHUB_STEP_SUMMARY'):
        with open(os.environ['GITHUB_STEP_SUMMARY'], 'a') as summary:
            summary.write('\n'.join(lines[:10]) + f'\n\nOriginal captures: {len(captures)}. Actual host parity unavailable.\n')
    print(json.dumps({'status': status, 'candidate': candidate, 'captures': len(captures), 'errors': errors}))
    if errors:
        raise SystemExit(1)


if __name__ == '__main__':
    main()
