#!/usr/bin/env python3
"""Consolidate new native behavior proof and unchanged earlier beta.3 originals."""
import hashlib
import json
import os
from pathlib import Path
import shutil

from behavior_inputs import JAR_NAME, JAR_SHA, SOURCE_COMMIT, SOURCE_RUN

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / 'build/behavior-evidence'
PRIOR_RUN = '46938882963'
PRIOR_COMMIT = 'b1b9656b91a155523c8570e4820c697108e89542'


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main():
    if os.environ.get('GITHUB_ACTIONS') != 'true':
        raise SystemExit('Hosted evidence indexing only.')
    OUT.mkdir(parents=True, exist_ok=True)
    commit, run = os.environ['GITHUB_SHA'], os.environ['GITHUB_RUN_ID']
    url = f'https://github.com/WeepingAngeIs/zServer-Restart-Studio/actions/runs/{run}'
    candidate = {'file': JAR_NAME, 'sha256': JAR_SHA, 'bytes': 114074, 'sourceCommit': SOURCE_COMMIT,
                 'sourceRunId': SOURCE_RUN, 'rebuilt': False}
    reports, captures, errors = [], [], []
    for role in ('server', 'client'):
        path = OUT / role / f'{role}.json'
        report = json.loads(path.read_text()) if path.is_file() else {}
        artifact = report.get('loadedArtifact', {})
        reports.append({'role': role, 'status': report.get('status', 'NOT_RUN'), 'report': str(path.relative_to(OUT)),
                        'exactPackagedJarVerified': artifact.get('verified') is True and artifact.get('sha256') == JAR_SHA,
                        'screenshots': 'None: headless server logs/results only.' if role == 'server' else 'New original captures listed individually.'})
        for shot in report.get('screenshots', []):
            original = path.parent / shot['file']
            if not original.is_file() or digest(original) != shot['sha256']:
                errors.append(f'New original integrity differs: {original.name}')
            captures.append({**shot, 'file': str(original.relative_to(OUT)), 'harnessCommit': commit, 'runUrl': url,
                             'testedJar': candidate, 'originalUnmodified': True})
    current_count = len(captures)
    prior = ROOT / 'behavior-inputs/prior-panel-evidence'
    prior_manifest = prior / 'manifest.json'
    reused = False
    if prior_manifest.is_file():
        previous = json.loads(prior_manifest.read_text())
        if (previous.get('status') != 'PASS' or previous.get('runId') != PRIOR_RUN
                or previous.get('commit') != PRIOR_COMMIT or previous.get('candidate', {}).get('sha256') != JAR_SHA
                or previous.get('captureCount') != 28):
            errors.append('Prior panel evidence is not the exact expected green beta.3 artifact.')
        else:
            # Preserve the earlier reports as well as the original images exactly.
            sums = prior / 'SHA256SUMS.txt'
            if not sums.is_file():
                errors.append('Prior green evidence has no complete hash index.')
            else:
                for line in sums.read_text().splitlines():
                    expected, name = line.split('  ', 1)
                    item = Path(name)
                    if item.is_absolute() or '..' in item.parts or not (prior / item).is_file() or digest(prior / item) != expected:
                        errors.append(f'Prior evidence hash index differs: {name}')
            prefix = Path('reused') / f'panels-{PRIOR_RUN}'
            shutil.copytree(prior, OUT / prefix, dirs_exist_ok=True)
            for shot in previous['originalCaptures']:
                relative = Path(shot['file'])
                if relative.is_absolute() or '..' in relative.parts:
                    raise RuntimeError('Unsafe prior capture path.')
                original = prior / relative
                if not original.is_file() or digest(original) != shot['sha256']:
                    errors.append(f'Reused original integrity differs: {relative}')
                captures.append({**shot, 'file': str(prefix / relative), 'reusedFromPriorPassingRun': True})
            reused = True
    result_path = OUT / 'result.json'
    result = json.loads(result_path.read_text()) if result_path.is_file() else {}
    passed = result.get('status') == 'PASS' and all(r['status'] == 'PASS' and r['exactPackagedJarVerified'] for r in reports)
    if passed and (current_count != 6 or not reused or len(captures) != 34):
        errors.append(f'Expected six new and 28 reused originals; got {current_count} new and {len(captures) - current_count} reused.')
    status = 'PASS' if passed and not errors else 'INCOMPLETE_OR_FAILED'
    manifest = {'status': status, 'harnessCommit': commit, 'runId': run, 'runUrl': url, 'candidate': candidate,
                'artifactName': f'Server-Restart-Studio-beta3-behavior-{commit}', 'reports': reports,
                'originalCaptures': captures, 'captureCount': len(captures), 'currentCaptureCount': current_count,
                'reusedCaptureCount': len(captures) - current_count, 'integrityErrors': errors,
                'target': {'minecraft': '1.21.1', 'neoforge': '21.1.249', 'java': '21'},
                'newScope': 'One native active schedule save, one-minute deferral, explicit cancel and real-time observation past both deadlines, with native Refresh. One dedicated boot and exact beta.3 bytes.',
                'headlessEvidence': 'Package identity, server disk/live state and lifecycle checks have logs/results and no screenshot. New captures are from this connected behavior test; reused panel captures retain their actual prior runs/scopes. No separate visual demo.',
                'reusedPanelEvidence': {'runId': PRIOR_RUN, 'commit': PRIOR_COMMIT, 'status': 'PASS' if reused else 'UNAVAILABLE',
                                        'manifest': f'reused/panels-{PRIOR_RUN}/manifest.json', 'scope': 'Both GUI sizes, compact tooltip dismissal and private preview; 28 originals reused without rerunning.'},
                'reusedEarlierEvidence': [
                    {'runId': 46849152805, 'commit': '658ff692c3a86dea3c4befa2fcb88f3ce3c34520', 'candidate': 'beta.2',
                     'scope': 'Offline/timezone/reload evidence not rerun or relabeled.'},
                    {'runId': 46933564768, 'commit': '50c695dc6645c65eeca6255ed7c940d914b7d668', 'candidate': 'beta.2',
                     'scope': 'Deferral rejection/recovery boundaries not rerun or relabeled.'}],
                'limits': [
                    'No approved disposable PufferPanel/host fixture. Real panel integration remains unavailable and out of scope.',
                    'No clock injection, direct control packets, scheduler mutations or state-file edits by the driver/observer.',
                    'Warnings are intentionally empty. No new warning timing, permission matrix, offline, restart, reload, timezone or scheduled-shutdown certification.',
                    'Final native /stop is normal disposable fixture completion, not a scheduled stop or host relaunch claim.',
                    'Default vanilla fixture only; no full-pack, custom emoji, private font/resource-pack or graphics-mod parity claim.',
                    'One fresh dedicated server and one real operator client; no world/player files, private assets or secrets in this artifact.',
                    'Standard free ubuntu-24.04 GitHub-hosted Actions on the existing isolated branch only. No live/TEST/PC changes, deployment, merge or release.']}
    (OUT / 'manifest.json').write_text(json.dumps(manifest, indent=2) + '\n')
    (OUT / 'CANDIDATE-SHA256.txt').write_text(f'{JAR_SHA}  {JAR_NAME}\n')
    lines = ['# Server Restart Studio beta.3 native scheduler behavior', '', f'Result: **{status}**', f'Run: {url}',
             f'Harness commit: `{commit}`', f'Exact unchanged candidate: `{JAR_NAME}`', f'SHA-256: `{JAR_SHA}`',
             f'Product source: `{SOURCE_COMMIT}`; original packaging run: {SOURCE_RUN}.', '', manifest['newScope'], '',
             '## New original in-game captures', '', '| Original | Scenario |', '| --- | --- |']
    lines += [f'| [{s["file"]}]({s["file"]}) | {s["scope"]} |' for s in captures[:current_count]]
    lines += ['', f'Reused panel originals: {len(captures) - current_count}; every original run and hash is retained in manifest.json.',
              '', '## Evidence scope', '', manifest['headlessEvidence'], '']
    lines += [f'- {limit}' for limit in manifest['limits']]
    (OUT / 'README.md').write_text('\n'.join(lines) + '\n')
    sums = [f'{digest(p)}  {p.relative_to(OUT)}' for p in sorted(OUT.rglob('*')) if p.is_file() and p != OUT / 'SHA256SUMS.txt']
    (OUT / 'SHA256SUMS.txt').write_text('\n'.join(sums) + '\n')
    if os.environ.get('GITHUB_STEP_SUMMARY'):
        with open(os.environ['GITHUB_STEP_SUMMARY'], 'a') as summary:
            summary.write('\n'.join(lines[:10]) + f'\n\nOriginal captures: {current_count} new, {len(captures) - current_count} reused. Real panel integration unavailable.\n')
    print(json.dumps({'status': status, 'candidate': candidate, 'newCaptures': current_count, 'reusedCaptures': len(captures) - current_count, 'errors': errors}))
    if errors:
        raise SystemExit(1)


if __name__ == '__main__':
    main()
