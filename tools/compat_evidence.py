#!/usr/bin/env python3
"""Index only original captures and results from this targeted hosted run."""
import datetime as dt
import hashlib
import json
import os
from pathlib import Path
import struct

from compat_inputs import JAR_NAME, JAR_SHA, SOURCE_COMMIT, SOURCE_RUN, SS_SHA

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / 'build/compat-evidence'
REPO = 'https://github.com/WeepingAngeIs/zServer-Restart-Studio'


def read_json(path):
    return json.loads(path.read_text()) if path.is_file() else None


def main():
    if os.environ.get('GITHUB_ACTIONS') != 'true':
        raise SystemExit('Evidence indexing is part of the hosted workflow only.')
    OUT.mkdir(parents=True, exist_ok=True)
    run_id = os.environ['GITHUB_RUN_ID']
    commit = os.environ['GITHUB_SHA']
    run_url = f'{REPO}/actions/runs/{run_id}'
    errors, phases, captures, loaded = [], [], [], []
    for phase in ('initial', 'rejoin', 'coexistence'):
        process = read_json(OUT / phase / 'process-results.json')
        reports = {}
        for role in ('server', 'client'):
            path = OUT / phase / role / f'{role}-{phase}.json'
            report = read_json(path)
            reports[role] = report
            if report is None:
                continue
            artifact = report.get('loadedArtifact', {})
            loaded.append({'phase': phase, 'role': role, 'verified': artifact.get('verified') is True,
                           'sha256': artifact.get('sha256'), 'report': str(path.relative_to(OUT))})
            if artifact.get('verified') is not True or artifact.get('sha256') != JAR_SHA:
                errors.append(f'{phase}/{role}: exact production JAR ownership was not verified.')
            if role == 'server':
                if report.get('screenshots') != []:
                    errors.append(f'{phase}/server: headless observer must report no screenshots.')
                continue
            for original in report.get('screenshots', []):
                filename = original['file']
                if Path(filename).name != filename or not filename.endswith('.png'):
                    errors.append(f'{phase}: invalid original capture name.')
                    continue
                png = path.parent / filename
                if not png.is_file():
                    errors.append(f'{phase}: original capture missing: {filename}')
                    continue
                data = png.read_bytes()
                digest = hashlib.sha256(data).hexdigest()
                if data[:8] != b'\x89PNG\r\n\x1a\n' or len(data) < 24:
                    errors.append(f'{phase}: invalid PNG: {filename}')
                    continue
                width, height = struct.unpack('>II', data[16:24])
                if digest != original.get('sha256'):
                    errors.append(f'{phase}: original capture hash differs: {filename}')
                if original.get('testedProduction', {}).get('sha256') != JAR_SHA:
                    errors.append(f'{phase}: capture does not identify the frozen production JAR: {filename}')
                captures.append({**original, 'file': str(png.relative_to(OUT)), 'sha256': digest,
                                 'pngWidth': width, 'pngHeight': height, 'bytes': len(data),
                                 'harnessCommit': commit, 'runId': run_id, 'runUrl': run_url,
                                 'originalUnmodifiedCapture': True})
        phase_pass = process is not None and process.get('status') == 'PASS' and all(
            reports[role] is not None and reports[role].get('status') == 'PASS' for role in ('server', 'client'))
        if phase == 'coexistence' and phase_pass:
            dependency = reports['server'].get('loadedServerStopper', {})
            if dependency.get('verified') is not True or dependency.get('sha256') != SS_SHA or dependency.get('actualConfigVerified') is not True:
                errors.append('coexistence: exact loaded ServerStopper and real ConfigValue verification missing.')
        phases.append({'phase': phase, 'status': 'PASS' if phase_pass else 'NOT_PASSED',
                       'serverStatus': reports['server'].get('status') if reports['server'] else 'NOT_RUN',
                       'clientStatus': reports['client'].get('status') if reports['client'] else 'NOT_RUN',
                       'headlessServerScreenshots': [],
                       'headlessScope': 'Server lifecycle, state and command logs/results; no screenshot.',
                       'visualScope': 'Actual connected native client in this same phase/run, with its own result report.',
                       'processResult': f'{phase}/process-results.json' if process else None})
    blocker = read_json(OUT / 'coexistence-input-blocker.json')
    persistence = read_json(OUT / 'restart-process-proof.json')
    available_pass = all(p['status'] == 'PASS' for p in phases[:2]) and persistence and persistence.get('status') == 'PASS'
    status = 'PASS' if available_pass and phases[2]['status'] == 'PASS' and not errors else (
        'PARTIAL_BLOCKED_INPUT' if available_pass and blocker and not errors else 'INCOMPLETE_OR_FAILED')
    manifest = {
        'schema': 1, 'status': status, 'generatedUtc': dt.datetime.now(dt.timezone.utc).isoformat(),
        'artifactName': f'Server-Restart-Studio-open-gates-{commit}',
        'runId': run_id, 'runAttempt': os.environ.get('GITHUB_RUN_ATTEMPT'), 'runUrl': run_url,
        'harnessCommit': commit, 'harnessCommitUrl': f'{REPO}/commit/{commit}',
        'production': {'name': JAR_NAME, 'sha256': JAR_SHA, 'sourceCommit': SOURCE_COMMIT,
                       'sourceRunId': SOURCE_RUN, 'sourceRunUrl': f'{REPO}/actions/runs/{SOURCE_RUN}', 'rebuilt': False},
        'target': {'minecraft': '1.21.1', 'neoforge': '21.1.249', 'java': '21'},
        'phases': phases, 'loadedArtifactChecks': loaded, 'originalCaptures': captures,
        'captureCount': len(captures), 'indexErrors': errors, 'unavailableInput': blocker,
        'reusedEvidence': {'runId': SOURCE_RUN, 'sourceCommit': SOURCE_COMMIT,
            'artifactId': 15430420534, 'originalCaptureCount': 31, 'junitTests': 26,
            'scope': 'Prior green baseline is referenced, not rerun or represented as new-run results. It includes preview/emoji/fallback, non-operator and mixed-client cases, deterministic scheduling and prior clean-stop coverage.'},
        'limits': [
            'Explicit test-process launch proves application persistence, not real PufferPanel/host relaunch.',
            'The operator fixture uses level 4 to exercise native /stop; this batch is not a separate permission-level-2 or non-operator test.',
            'No live/TEST access or installation, full Unyielding pack, live timezone/config import, or current live dependency-hash comparison.',
            'ServerStopper is the exact official 1.0.5 binary, used unmodified only inside the disposable server; no third-party JAR/assets or caches are uploaded.',
            'CU Server Fixes is not loaded in this hosted fixture. Private input audit is separate and is not hosted or embedded here.',
            'No production source compilation, rebuild, publication, merge or release in this targeted workflow.'
        ]
    }
    (OUT / 'manifest.json').write_text(json.dumps(manifest, indent=2) + '\n')
    lines = [f'# Server Restart Studio: focused compatibility evidence — {status}', '',
             f'- Hosted run: {run_url}', f'- Test harness commit: `{commit}`',
             f'- Frozen production source commit: `{SOURCE_COMMIT}`',
             f'- Frozen production JAR: `{JAR_NAME}`', f'- Frozen production SHA-256: `{JAR_SHA}`',
             '- Target: Minecraft 1.21.1 / NeoForge 21.1.249 / Java 21.',
             '- Production artifact downloaded unchanged from its prior green run; no production rebuild.', '',
             '## Phase results', '', '| Phase | Client | Headless server | Combined |', '| --- | --- | --- | --- |']
    for phase in phases:
        lines.append(f'| {phase["phase"]} | {phase["clientStatus"]} | {phase["serverStatus"]}; no screenshot | {phase["status"]} |')
    lines += ['', '## Original in-game captures', '',
              'These are original framebuffer PNGs from the connected Minecraft clients in the run above. '
              'Each image has its own scenario, timestamp and SHA-256 in manifest.json. '
              'They show the client scenario; server persistence/shutdown claims also require the independent logs/results.', '',
              '| Original PNG | Scenario |', '| --- | --- |']
    for capture in captures:
        lines.append(f'| [{Path(capture["file"]).name}]({capture["file"]}) | {capture["scope"]} |')
    lines += ['', '## Reused baseline', '',
              f'[Original green run]({REPO}/actions/runs/{SOURCE_RUN}) — 26 unit tests and 31 original captures. '
              'Those completed cases were not rerun by this workflow.', '', '## Scope and limits', '']
    lines += [f'- {limit}' for limit in manifest['limits']]
    if blocker:
        lines += ['', '## Unavailable dependency', '', json.dumps(blocker, indent=2)]
    if errors:
        lines += ['', '## Evidence-index errors', ''] + [f'- {error}' for error in errors]
    (OUT / 'README.md').write_text('\n'.join(lines) + '\n')
    sums = []
    for path in sorted(OUT.rglob('*')):
        if path.is_file() and path.name != 'SHA256SUMS.txt':
            if path.suffix not in ('.json', '.png', '.txt', '.md', '.log'):
                raise RuntimeError(f'Unexpected non-evidence artifact type: {path.relative_to(OUT)}')
            sums.append(f'{hashlib.sha256(path.read_bytes()).hexdigest()}  {path.relative_to(OUT)}')
    (OUT / 'SHA256SUMS.txt').write_text('\n'.join(sums) + '\n')
    summary = os.environ.get('GITHUB_STEP_SUMMARY')
    if summary:
        with open(summary, 'a') as output:
            output.write('\n'.join(lines[:18]) + f'\n\nOriginal capture count: {len(captures)}. Full scope is in the single evidence artifact.\n')
    print(f'Evidence index: {status}; {len(captures)} original captures; {len(errors)} index errors.')
    if errors:
        raise SystemExit(1)


if __name__ == '__main__':
    main()
