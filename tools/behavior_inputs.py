#!/usr/bin/env python3
"""Retrieve exact already packaged beta.3 bytes; production is never rebuilt."""
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess

ROOT = Path(__file__).resolve().parents[1]
JAR_NAME = 'Server-Restart-Studio-1.21.1-neoforge-0.1.0-beta.3.jar'
JAR_SHA = '70384c25a2baf63583829d32af7077fba825fadd42b54f7d5e66fa2f3cfbf6e6'
SOURCE_COMMIT = '7c72c4ad4ed4b8bd55db1a44663f3c8606c230e0'
SOURCE_RUN = 46935547556


def main():
    if os.environ.get('GITHUB_ACTIONS') != 'true':
        raise SystemExit('Hosted-only frozen input preparation.')
    source = list((ROOT / 'behavior-inputs/prior-artifact').rglob(JAR_NAME))
    if len(source) != 1:
        raise RuntimeError('Exactly one existing packaged beta.3 artifact is required; no substitute build.')
    data = source[0].read_bytes()
    if len(data) != 114074 or hashlib.sha256(data).hexdigest() != JAR_SHA:
        raise RuntimeError('Existing beta.3 artifact hash/size differs.')
    changed = subprocess.check_output(['git', 'diff', '--name-only', SOURCE_COMMIT, 'HEAD', '--',
                                       'src/main', 'gradle.properties', 'build.gradle', 'settings.gradle'], cwd=ROOT, text=True)
    if changed.strip():
        raise RuntimeError('Production source differs from frozen beta.3; refusing stale-candidate coverage.')
    shutil.copy2(source[0], ROOT / 'behavior-inputs' / JAR_NAME)
    provenance = {'file': JAR_NAME, 'sha256': JAR_SHA, 'bytes': len(data), 'sourceCommit': SOURCE_COMMIT,
                  'sourceRunId': SOURCE_RUN, 'sourceArtifactId': 15637427140, 'rebuilt': False,
                  'productionSourceEquivalentToHarnessCommit': True, 'harnessCommit': os.environ['GITHUB_SHA'],
                  'scope': 'Exact beta.3 previously verified by connected panel runs. No new private or third-party input.'}
    (ROOT / 'behavior-inputs/input-provenance.json').write_text(json.dumps(provenance, indent=2) + '\n')
    print(json.dumps(provenance))


if __name__ == '__main__':
    main()
