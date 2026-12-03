#!/usr/bin/env python3
"""Retain actual access originals and reuse the existing passing beta.3 evidence unchanged."""
import hashlib
import json
import os
from pathlib import Path
import shutil

from access_inputs import JAR_NAME, JAR_SHA, SOURCE_COMMIT, SOURCE_RUN

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / 'build/access-evidence'
PRIOR_RUN = '47001925759'
PRIOR_COMMIT = 'bebaf0a310a443496e64eff432264bce15bf7690'


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main():
    if os.environ.get('GITHUB_ACTIONS') != 'true':
        raise SystemExit('Hosted evidence indexing only.')
    OUT.mkdir(parents=True, exist_ok=True)
    commit, run = os.environ['GITHUB_SHA'], os.environ['GITHUB_RUN_ID']
    url = f'https://github.com/WeepingAngeIs/zServer-Restart-Studio/actions/runs/{run}'
    candidate = {'file': JAR_NAME, 'sha256': JAR_SHA, 'bytes': 114074, 'sourceCommit': SOURCE_COMMIT, 'sourceRunId': SOURCE_RUN, 'rebuilt': False}
    reports, captures, errors = [], [], []
    for role in ('server', 'operator', 'witness'):
        path = OUT / role / f'{role}.json'
        report = json.loads(path.read_text()) if path.is_file() else {}
        artifact = report.get('loadedArtifact', {})
        reports.append({'role': role, 'status': report.get('status', 'NOT_RUN'), 'report': str(path.relative_to(OUT)),
                        'exactPackagedJarVerified': artifact.get('verified') is True and artifact.get('sha256') == JAR_SHA,
                        'screenshots': 'None: headless logs/results.' if role == 'server' else 'Original captures from this connected access test.'})
        for shot in report.get('screenshots', []):
            original = path.parent / shot['file']
            if not original.is_file() or digest(original) != shot['sha256']:
                errors.append(f'Original hash differs: {role}/{shot["file"]}')
            captures.append({**shot, 'file': str(original.relative_to(OUT)), 'harnessCommit': commit, 'runUrl': url,
                             'testedJar': candidate, 'originalUnmodified': True})
    current_count = len(captures)
    prior = ROOT / 'access-inputs/prior-warning-evidence'
    reused = False
    if (prior / 'manifest.json').is_file():
        previous = json.loads((prior / 'manifest.json').read_text())
        if (previous.get('status') != 'PASS' or previous.get('runId') != PRIOR_RUN or previous.get('harnessCommit') != PRIOR_COMMIT
                or previous.get('candidate', {}).get('sha256') != JAR_SHA or previous.get('captureCount') != 39):
            errors.append('Prior artifact is not the exact expected passing beta.3 evidence.')
        elif not (prior / 'SHA256SUMS.txt').is_file():
            errors.append('Prior artifact lacks its original full hash index.')
        else:
            for line in (prior / 'SHA256SUMS.txt').read_text().splitlines():
                expected, name = line.split('  ', 1); item = Path(name)
                if item.is_absolute() or '..' in item.parts or not (prior / item).is_file() or digest(prior / item) != expected:
                    errors.append(f'Prior hash mismatch: {name}')
            prefix = Path('reused') / f'warning-{PRIOR_RUN}'
            shutil.copytree(prior, OUT / prefix, dirs_exist_ok=True)
            for shot in previous['originalCaptures']:
                relative = Path(shot['file'])
                if relative.is_absolute() or '..' in relative.parts or digest(prior / relative) != shot['sha256']:
                    raise RuntimeError('Unsafe or mismatched reused capture.')
                captures.append({**shot, 'file': str(prefix / relative), 'reusedFromPriorPassingRun': True})
            reused = True
    result = json.loads((OUT / 'result.json').read_text()) if (OUT / 'result.json').is_file() else {}
    passed = result.get('status') == 'PASS' and all(x['status'] == 'PASS' and x['exactPackagedJarVerified'] for x in reports)
    if passed and (current_count != 3 or not reused or len(captures) != 42):
        errors.append('Expected three current and 39 reused original captures.')
    status = 'PASS' if passed and not errors else 'INCOMPLETE_OR_FAILED'
    manifest = {'status': status, 'harnessCommit': commit, 'runId': run, 'runUrl': url, 'candidate': candidate,
                'artifactName': f'Server-Restart-Studio-beta3-access-{commit}', 'reports': reports,
                'originalCaptures': captures, 'captureCount': len(captures), 'currentCaptureCount': current_count,
                'reusedCaptureCount': len(captures) - current_count, 'integrityErrors': errors,
                'target': {'minecraft': '1.21.1', 'neoforge': '21.1.249', 'java': '21'},
                'newScope': 'Ordinary regular player submits /restartstudio using actual ChatScreen Enter, sees native denial and receives no Studio snapshot. Operator reopens the same entry on the same server. One distant future baseline entry/pending occurrence remains byte-identical on disk and equal in live state.',
                'accessCriterion': 'One regular native command attempt; no forged packet or direct handler request. Read-only actual command guard is false for permission level 0 and true for level 4. Operator receives the same approved configuration and pending occurrence after denial.',
                'headlessEvidence': 'Server permission, disk identity and lifecycle have logs/results and no screenshot. The three new framebuffers are from this same connected access test, not a separate visual demo.',
                'reusedEvidence': {'runId': PRIOR_RUN, 'commit': PRIOR_COMMIT, 'status': 'PASS' if reused else 'UNAVAILABLE',
                                   'manifest': f'reused/warning-{PRIOR_RUN}/manifest.json', 'scope': 'Existing scheduled-warning, native save/defer/cancel, panel and private-preview evidence reused byte-for-byte with original run identities.'},
                'limits': ['No approved PufferPanel fixture; no actual host/relaunch integration.',
                           'No scheduler, warning, cancellation, reload/restart, offline/timezone or forged-packet permission matrix rerun.',
                           'Two exact-companion clients in the approved vanilla disposable fixture; no new mixed-client, full-pack or custom-emoji claim.',
                           'One native baseline save is setup for state-integrity comparison, not a repeat of the scheduler behavior matrix. Default warning templates/rules remain unchanged; the occurrence is approximately 24 hours in the future.',
                           'Final native operator /stop is explicit disposable cleanup after completed access proof, not scheduled-stop or restart proof.',
                           'Standard free ubuntu-24.04 hosted runner, authorized isolated branch only; no private assets/player saves, TEST/live/PC changes, publication, merge or release.']}
    (OUT / 'manifest.json').write_text(json.dumps(manifest, indent=2) + '\n')
    (OUT / 'CANDIDATE-SHA256.txt').write_text(f'{JAR_SHA}  {JAR_NAME}\n')
    lines = ['# Server Restart Studio beta.3 ordinary native access evidence', '', f'Result: **{status}**', f'Run: {url}',
             f'Harness commit: `{commit}`', f'Unchanged candidate: `{JAR_NAME}`', f'SHA-256: `{JAR_SHA}`', '', manifest['newScope'],
             '', '## Original captures from this run', '', '| Original | Scenario |', '| --- | --- |']
    lines += [f'| [{s["file"]}]({s["file"]}) | {s["scope"]} |' for s in captures[:current_count]]
    lines += ['', manifest['accessCriterion'], '', manifest['headlessEvidence'], '', '## Scope limits', '']
    lines += [f'- {limit}' for limit in manifest['limits']]
    (OUT / 'README.md').write_text('\n'.join(lines) + '\n')
    sums = [f'{digest(p)}  {p.relative_to(OUT)}' for p in sorted(OUT.rglob('*')) if p.is_file() and p != OUT / 'SHA256SUMS.txt']
    (OUT / 'SHA256SUMS.txt').write_text('\n'.join(sums) + '\n')
    if os.environ.get('GITHUB_STEP_SUMMARY'):
        with open(os.environ['GITHUB_STEP_SUMMARY'], 'a') as summary:
            summary.write('\n'.join(lines[:9]) + f'\n\nOriginals: {current_count} current; {len(captures)-current_count} reused. Host parity unavailable.\n')
    print(json.dumps({'status': status, 'candidate': candidate, 'newCaptures': current_count, 'reusedCaptures': len(captures)-current_count, 'errors': errors}))
    if errors or not passed:
        raise SystemExit(1)


if __name__ == '__main__':
    main()
