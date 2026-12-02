#!/usr/bin/env python3
"""Select and verify the existing green beta.2 bytes; never compile production."""
import hashlib
import json
import os
from pathlib import Path
import shutil

ROOT = Path(__file__).resolve().parents[1]
JAR_NAME = 'Server-Restart-Studio-1.21.1-neoforge-0.1.0-beta.2.jar'
JAR_SHA = '9714823652a16895a932879319809e328ba3cc46d422f25e701679596101c51a'
SOURCE_COMMIT = '2ce40d01e4f31e0cdec1e7a56807d41e54483867'
SOURCE_RUN = 46835673669


def main():
    if os.environ.get('GITHUB_ACTIONS') != 'true':
        raise SystemExit('Hosted-only frozen input preparation.')
    source = list((ROOT / 'limit-inputs/prior-artifact').rglob(JAR_NAME))
    if len(source) != 1:
        raise RuntimeError('Exactly one existing packaged beta.2 artifact is required; no substitute build.')
    data = source[0].read_bytes()
    if len(data) != 111985 or hashlib.sha256(data).hexdigest() != JAR_SHA:
        raise RuntimeError('Existing beta.2 artifact hash/size differs.')
    shutil.copy2(source[0], ROOT / 'limit-inputs' / JAR_NAME)
    provenance = {'file': JAR_NAME, 'sha256': JAR_SHA, 'bytes': len(data), 'sourceCommit': SOURCE_COMMIT,
                  'sourceRunId': SOURCE_RUN, 'sourceArtifactId': 15582321239, 'rebuilt': False,
                  'scope': 'Exact existing green candidate. No new private or third-party inputs.'}
    (ROOT / 'limit-inputs/input-provenance.json').write_text(json.dumps(provenance, indent=2) + '\n')
    print(json.dumps(provenance))


if __name__ == '__main__':
    main()
