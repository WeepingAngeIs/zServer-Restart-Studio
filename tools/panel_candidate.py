#!/usr/bin/env python3
"""Identify the hosted beta.3 package and prove non-panel classes are unchanged."""
import hashlib
import json
import os
from pathlib import Path
import zipfile

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / 'build/panel-evidence'
JAR_NAME = 'Server-Restart-Studio-1.21.1-neoforge-0.1.0-beta.3.jar'
PRIOR_NAME = 'Server-Restart-Studio-1.21.1-neoforge-0.1.0-beta.2.jar'
PRIOR_SHA = '9714823652a16895a932879319809e328ba3cc46d422f25e701679596101c51a'
UI_ROOTS = {'StudioScreen', 'StudioPanelScreen', 'ScheduleEditScreen', 'DiscardDraftScreen', 'PrivatePreviewScreen'}


def digest(data):
    return hashlib.sha256(data).hexdigest()


def main():
    if os.environ.get('GITHUB_ACTIONS') != 'true':
        raise SystemExit('Hosted-only package verification; no local build/test.')
    sources = list((ROOT / 'panel-inputs/prior-artifact').rglob(PRIOR_NAME))
    if len(sources) != 1:
        raise RuntimeError('One exact previously verified beta.2 artifact is required.')
    previous = sources[0].read_bytes()
    if len(previous) != 111985 or digest(previous) != PRIOR_SHA:
        raise RuntimeError('Prior beta.2 size/digest differs.')
    candidate = ROOT / 'build/libs' / JAR_NAME
    data = candidate.read_bytes()
    unchanged, changed = [], []
    with zipfile.ZipFile(sources[0]) as old, zipfile.ZipFile(candidate) as new:
        if old.testzip() or new.testzip():
            raise RuntimeError('JAR CRC failure.')
        classes = {n for n in old.namelist() + new.namelist() if n.endswith('.class')}
        for name in sorted(classes):
            permitted = name.startswith('dev/anya/restartstudio/client/') and name.rsplit('/', 1)[1].split('$')[0].removesuffix('.class') in UI_ROOTS
            before = old.read(name) if name in old.namelist() else None
            after = new.read(name) if name in new.namelist() else None
            if before != after:
                if not permitted:
                    raise RuntimeError('Unexpected class change outside the five panel screens: ' + name)
                changed.append(name)
            else:
                unchanged.append({'class': name, 'sha256': digest(after)})
        if not changed or len(unchanged) < 20:
            raise RuntimeError('Missing meaningful panel change/non-panel equivalence proof.')
        if any(n.startswith('dev/anya/restartstudio/panel/') for n in new.namelist()):
            raise RuntimeError('Test driver leaked into candidate.')
    commit, run = os.environ['GITHUB_SHA'], os.environ['GITHUB_RUN_ID']
    report = {'status': 'PASS', 'file': JAR_NAME, 'sha256': digest(data), 'bytes': len(data),
              'commit': commit, 'runId': run,
              'runUrl': f'https://github.com/WeepingAngeIs/zServer-Restart-Studio/actions/runs/{run}',
              'runtime': {'minecraft': '1.21.1', 'neoforge': '21.1.249', 'javaFeature': 21},
              'priorCandidate': {'file': PRIOR_NAME, 'sha256': PRIOR_SHA, 'bytes': 111985,
                                 'commit': '2ce40d01e4f31e0cdec1e7a56807d41e54483867', 'runId': 46835673669, 'artifactId': 15582321239},
              'changedPanelClasses': changed, 'byteIdenticalClasses': unchanged,
              'scope': 'Only the five UI panel class families may change. Every other production class, including authority, scheduler, network, persistence and announcement rendering, must match the previously verified package byte for byte.'}
    OUT.mkdir(parents=True, exist_ok=True)
    (OUT / 'candidate.json').write_text(json.dumps(report, indent=2) + '\n')
    (OUT / 'CANDIDATE-SHA256.txt').write_text(f'{digest(data)}  {JAR_NAME}\n')
    print(json.dumps({k: v for k, v in report.items() if k != 'byteIdenticalClasses'}))
    print(f'{len(unchanged)} production classes are byte-identical to beta.2.')


if __name__ == '__main__':
    main()
