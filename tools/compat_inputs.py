#!/usr/bin/env python3
"""Resolve only the existing production artifact and the exact public test dependency."""
import hashlib
import json
import os
from pathlib import Path
import shutil
import urllib.request
import zipfile

ROOT = Path(__file__).resolve().parents[1]
INPUTS = ROOT / 'compat-inputs'
JAR_NAME = 'Server-Restart-Studio-1.21.1-neoforge-0.1.0-beta.1.jar'
JAR_SHA = 'cb2030ec9c1900fbcdbc8ca3c1efaf8e26f36f6bc55debed3834d0bde9bd83f2'
SOURCE_COMMIT = '5cc28b4fb07372bc7cfdee0e5b83d88a028e841c'
SOURCE_RUN = 46524178529
SS_SHA = '64c15c896bbcd7b8634fe27de8d1084d4095d9532d1fac455f4c8c2f6a320fac'
SS_URLS = [
    'https://edge.forgecdn.net/files/8128/426/serverstopper-1.0.5.jar',
    'https://www.cursemaven.com/curse/maven/server-stopper-1549794/8128426/server-stopper-1549794-8128426.jar',
]


def main():
    if os.environ.get('GITHUB_ACTIONS') != 'true':
        raise SystemExit('Hosted-only input preparation; no local build or game run.')
    INPUTS.mkdir(parents=True, exist_ok=True)
    candidates = list((INPUTS / 'prior-artifact').rglob(JAR_NAME))
    if len(candidates) != 1:
        raise RuntimeError('Expected exactly one original production JAR in the prior green artifact.')
    data = candidates[0].read_bytes()
    if len(data) != 111151 or hashlib.sha256(data).hexdigest() != JAR_SHA:
        raise RuntimeError('Prior artifact does not contain the exact authorized current JAR.')
    with zipfile.ZipFile(candidates[0]) as archive:
        if archive.testzip() is not None:
            raise RuntimeError('Production archive integrity failed.')
    shutil.copy2(candidates[0], INPUTS / JAR_NAME)
    provenance = {
        'production': {'name': JAR_NAME, 'sha256': JAR_SHA, 'bytes': len(data),
                       'sourceCommit': SOURCE_COMMIT, 'sourceRun': SOURCE_RUN,
                       'sourceRunUrl': f'https://github.com/WeepingAngeIs/zServer-Restart-Studio/actions/runs/{SOURCE_RUN}',
                       'rebuilt': False},
        'target': {'minecraft': '1.21.1', 'neoforge': '21.1.249', 'java': '21'},
        'serverStopper': {
            'status': 'UNAVAILABLE', 'name': 'serverstopper-1.0.5.jar', 'version': '1.0.5',
            'sha256': SS_SHA, 'bytes': 8470,
            'officialFile': 'https://www.curseforge.com/minecraft/mc-mods/server-stopper/files/8128426',
            'permissionSource': 'https://www.curseforge.com/minecraft/mc-mods/server-stopper',
            'usageScope': 'Unmodified ephemeral server use under the author\'s stated server-modpack permission. All Rights Reserved; no redistribution or source-license grant is claimed.',
            'excludedFromArtifactsAndCaches': True,
        },
        'privateInputsHosted': [],
        'supervisorScope': 'No panel or host supervisor. The test explicitly starts each disposable process.'
    }
    errors = []
    for url in SS_URLS:
        try:
            request = urllib.request.Request(url, headers={'User-Agent': 'ServerRestartStudio-hosted-verification/1'})
            with urllib.request.urlopen(request, timeout=45) as response:
                payload = response.read(1_000_001)
            if len(payload) != 8470 or hashlib.sha256(payload).hexdigest() != SS_SHA:
                raise RuntimeError('Exact dependency size/hash mismatch; no substitute accepted.')
            target = INPUTS / 'serverstopper-1.0.5.jar'
            target.write_bytes(payload)
            with zipfile.ZipFile(target) as archive:
                if archive.testzip() is not None:
                    raise RuntimeError('ServerStopper archive integrity failed.')
                metadata = archive.read('META-INF/neoforge.mods.toml').decode('utf-8')
                if 'serverstopper' not in metadata or '1.0.5' not in metadata:
                    raise RuntimeError('Unexpected dependency mod metadata.')
            provenance['serverStopper'].update({'status': 'AVAILABLE', 'downloadUrl': url})
            break
        except Exception as failure:
            errors.append({'source': url, 'reason': str(failure)[:300]})
    if provenance['serverStopper']['status'] != 'AVAILABLE':
        (INPUTS / 'serverstopper-1.0.5.jar').unlink(missing_ok=True)
        provenance['serverStopper']['blockers'] = errors
        print('BLOCKED_INPUT: exact ServerStopper unavailable; native persistence gate can still run.')
    (INPUTS / 'input-provenance.json').write_text(json.dumps(provenance, indent=2) + '\n')
    print(json.dumps(provenance, indent=2))


if __name__ == '__main__':
    main()
