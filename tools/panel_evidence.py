#!/usr/bin/env python3
"""Consolidate original connected-client captures with exact package/run scope."""
import hashlib
import json
import os
from pathlib import Path
import shutil

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / 'build/panel-evidence'
REVIEW = os.environ.get('SRS_PANEL_REVIEW') == 'true'


def read(path):
    return json.loads(path.read_text()) if path.is_file() else {}


def main():
    if os.environ.get('GITHUB_ACTIONS') != 'true':
        raise SystemExit('Hosted evidence indexing only.')
    OUT.mkdir(parents=True, exist_ok=True)
    commit, run = os.environ['GITHUB_SHA'], os.environ['GITHUB_RUN_ID']
    url = f'https://github.com/WeepingAngeIs/zServer-Restart-Studio/actions/runs/{run}'
    candidate = read(OUT / 'candidate.json')
    identity = {k: candidate.get(k) for k in ('file', 'sha256', 'bytes', 'commit', 'runId')}
    captures, reports, errors = [], [], []
    for role in ('server', 'client'):
        path = OUT / role / f'{role}.json'; report = read(path)
        artifact = report.get('loadedArtifact', {})
        reports.append({'role': role, 'status': report.get('status', 'NOT_RUN'), 'report': str(path.relative_to(OUT)),
                        'exactPackagedJarVerified': artifact.get('verified') is True and artifact.get('sha256') == identity.get('sha256'),
                        'screenshots': 'None: headless server logs/results only.' if role == 'server' else 'Original captures individually listed.'})
        for shot in report.get('screenshots', []):
            original = path.parent / shot['file']
            if not original.is_file() or hashlib.sha256(original.read_bytes()).hexdigest() != shot['sha256']:
                errors.append(f'Capture integrity differs: {original.name}')
            captures.append({**shot, 'file': str(original.relative_to(OUT)), 'testedCommit': commit, 'runUrl': url,
                             'testedJar': identity, 'originalUnmodified': True})
    process = read(OUT / 'result.json'); client = read(OUT / 'client/client.json')
    successful = process.get('status') == 'PASS'
    current_count = len(captures)
    prior_manifest = {}
    if REVIEW:
        source = ROOT / 'panel-inputs/prior-visual-evidence'
        prior_manifest = read(source / 'manifest.json')
        if prior_manifest.get('status') != 'PASS' or prior_manifest.get('runId') != '46936177957' or prior_manifest.get('candidate', {}).get('sha256') != identity.get('sha256'):
            errors.append('Missing exact-candidate prior green visual evidence.')
        else:
            for line in (source / 'SHA256SUMS.txt').read_text().splitlines():
                expected, name = line.split('  ', 1)
                if Path(name).is_absolute() or '..' in Path(name).parts or hashlib.sha256((source / name).read_bytes()).hexdigest() != expected:
                    raise RuntimeError('Prior evidence integrity differs: ' + name)
            dest = OUT / 'reused/46936177957'
            shutil.copytree(source, dest)
            for shot in prior_manifest['originalCaptures']:
                captures.append({**shot, 'file': 'reused/46936177957/' + shot['file'], 'reusedFromPriorPassingRun': True})
        if successful:
            names = {Path(s['file']).name for s in captures[:current_count]}
            expected = {f'compact-review-{n}' for n in ('00-world.png', '01-schedules-clear.png', '02-rules-clear.png', '03-messages-hover.png', '04-messages-clear.png', '05-stop.png')}
            if current_count != 6 or names != expected or client.get('previews') != 0 or client.get('announcements') != 0:
                errors.append('Missing bounded six-capture pointer follow-up.')
            for shot in captures[:current_count]:
                if 'layout' in shot and (shot.get('outsideWorld', {}).get('status') != 'PASS' or 'nativePointer' not in shot):
                    errors.append('Missing native pointer/world proof: ' + shot['file'])
    elif successful:
        if len(captures) != 22 or client.get('previews') != 2 or client.get('announcements') != 0:
            errors.append('Expected 22 originals, two private previews and no announcements.')
        for size in ('normal', 'compact'):
            views = [s for s in captures if s.get('size') == size and 'layout' in s]
            if len(views) < 9 or any(s.get('outsideWorld', {}).get('status') != 'PASS' for s in views):
                errors.append(f'Missing unobscured world checks: {size}')
            if not any(s.get('behindPanel', {}).get('status') == 'PASS' for s in views):
                errors.append(f'Missing world-through-panel proof: {size}')
    status = 'PASS' if successful and candidate.get('status') == 'PASS' and all(r['status'] == 'PASS' and r['exactPackagedJarVerified'] for r in reports) and not errors else 'INCOMPLETE_OR_FAILED'
    manifest = {'status': status, 'commit': commit, 'runId': run, 'runUrl': url, 'candidate': identity,
                'artifactName': f'Server-Restart-Studio-panel-evidence-{commit}', 'reports': reports,
                'originalCaptures': captures, 'captureCount': len(captures), 'currentCaptureCount': current_count,
                'reusedCaptureCount': len(captures) - current_count, 'integrityErrors': errors,
                'target': {'minecraft': '1.21.1', 'neoforge': '21.1.249', 'java': '21'},
                'newScope': 'Focused compact pointer/tooltip dismissal and unobstructed controls. The passing normal/compact visual/navigation/preview/state proof is reused from run 46936177957 with every original capture and its original run identity.' if REVIEW else 'Connected native compact/local translucent UI at 1280x720 GUI scales 2/3, world pixel comparison, control/text geometry, actual clicks/fields/wheel, private preview/draft return and unchanged approved state.',
                'headlessEvidence': 'Package byte equivalence and dedicated server state/lifecycle are headless checks: logs/results, no screenshot. Client originals are from the same connected test run, not a separate demo.',
                'nonPanelClassEquivalence': {'report': 'candidate.json', 'byteIdenticalClasses': len(candidate.get('byteIdenticalClasses', [])),
                                             'scope': 'Every production class outside the five changed panel screen families is byte-identical to verified beta.2.'},
                'reusedVisualEvidence': {'runId': prior_manifest.get('runId'), 'commit': prior_manifest.get('commit'),
                                        'manifest': 'reused/46936177957/manifest.json', 'status': prior_manifest.get('status')} if REVIEW else None,
                'reusedEvidence': [
                    {'runId': 46835673669, 'commit': '2ce40d01e4f31e0cdec1e7a56807d41e54483867', 'scope': 'Prior exact beta.2 native UI and two-client preview isolation, retained with original candidate identity.'},
                    {'runId': 46849152805, 'commit': '658ff692c3a86dea3c4befa2fcb88f3ce3c34520', 'scope': 'Prior beta.2 missed-offline, configured/JVM time zone and reload evidence. Not rerun or relabeled beta.3.'},
                    {'runId': 46933564768, 'commit': '50c695dc6645c65eeca6255ed7c940d914b7d668', 'scope': 'Prior exact beta.2 native minute/action deferral bounds. Not rerun or relabeled beta.3.'}],
                'limits': ['Only default vanilla assets, no private pack, player-world data, external resource pack or custom emoji input.',
                           'Real PufferPanel/host parity unavailable: no approved disposable fixture; no synthetic supervisor or relaunch claim.',
                           'This run changes and tests UI only; existing scheduler/permission evidence is separately identified and backed by exact non-panel class equivalence.',
                           'No live, TEST, Anya PC, paid runner, merge, release or installation. Isolated branch and standard ubuntu-24.04 GitHub-hosted runner only.',
                           'Native fixture /stop proves normal fixture exit, not scheduled shutdown or host relaunch.',
                           'Two explicitly measured GUI sizes; no claim for other resolutions, custom fonts, resource packs or graphics mods.']}
    (OUT / 'manifest.json').write_text(json.dumps(manifest, indent=2) + '\n')
    lines = ['# Server Restart Studio translucent panel evidence', '', f'Result: **{status}**', f'Run: {url}', f'Tested commit: `{commit}`',
             f'Candidate: `{identity}`', '', manifest['newScope'], '', manifest['headlessEvidence'], '',
             '## Original captures', '', '| Capture | GUI size | Actual run | Scenario |', '| --- | --- | --- | --- |']
    lines += [f'| [{Path(s["file"]).name}]({s["file"]}) | {s["size"]}, scale {s["guiScale"]} | {s["runUrl"].rsplit("/", 1)[-1]} | {s["scope"]} |' for s in captures]
    lines += ['', '## Evidence boundaries', ''] + [f'- {limit}' for limit in manifest['limits']]
    lines += ['', '## Reused baseline', ''] + [f'- Run {r["runId"]}, commit `{r["commit"]}`: {r["scope"]}' for r in manifest['reusedEvidence']]
    (OUT / 'README.md').write_text('\n'.join(lines) + '\n')
    sums = []
    for path in sorted(OUT.rglob('*')):
        if path.is_file() and path.name != 'SHA256SUMS.txt':
            if path.suffix not in ('.json', '.png', '.txt', '.md', '.log'):
                raise RuntimeError('Unexpected evidence file: ' + str(path))
            sums.append(f'{hashlib.sha256(path.read_bytes()).hexdigest()}  {path.relative_to(OUT)}')
    (OUT / 'SHA256SUMS.txt').write_text('\n'.join(sums) + '\n')
    print(json.dumps({'status': status, 'candidate': identity, 'captures': len(captures), 'currentCaptures': current_count, 'reusedCaptures': len(captures) - current_count, 'errors': errors}))
    if os.environ.get('GITHUB_STEP_SUMMARY'):
        with open(os.environ['GITHUB_STEP_SUMMARY'], 'a') as summary:
            summary.write('\n'.join(lines[:10]) + f'\n\nOriginal capture count: {len(captures)}.\n')
    if successful and status != 'PASS':
        raise SystemExit(1)


if __name__ == '__main__':
    main()
