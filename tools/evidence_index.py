#!/usr/bin/env python3
import hashlib
import json
import os
from pathlib import Path
import zipfile

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / 'build/evidence'
OUT.mkdir(parents=True, exist_ok=True)
commit = os.environ.get('GITHUB_SHA', 'unavailable')
run = os.environ.get('GITHUB_RUN_ID', 'unavailable')
repo = os.environ.get('GITHUB_REPOSITORY', 'WeepingAngeIs/zServer-Restart-Studio')
run_url = f'https://github.com/{repo}/actions/runs/{run}'
jars = []
for jar in sorted((ROOT / 'build/libs').glob('*.jar')):
    digest = hashlib.sha256(jar.read_bytes()).hexdigest()
    with zipfile.ZipFile(jar) as archive:
        assert archive.testzip() is None
        assert not any('/smoke/' in name or '/bare/' in name for name in archive.namelist()), 'CI harness leaked into production JAR'
        assert not any(name.endswith(('.gif', '.mp3', '.ogg')) for name in archive.namelist()), 'Unexpected media bundled'
    jars.append({'name': jar.name, 'sha256': digest, 'bytes': jar.stat().st_size})
(ROOT / 'build/SHA256SUMS.txt').write_text(''.join(f'{j["sha256"]}  {j["name"]}\n' for j in jars))
images = []
results = []
for result in sorted(OUT.glob('*/client/result.json')):
    data = json.loads(result.read_text())
    results.append({'scenario': result.parts[-3], 'status': data.get('status'), 'report': str(result.relative_to(OUT))})
    for shot in data.get('screenshots', []):
        record = dict(shot)
        record['scenario'] = result.parts[-3]
        record['path'] = str((result.parent / shot['file']).relative_to(OUT))
        record['testedCommit'] = commit
        record['run'] = run_url
        images.append(record)
manifest = {'project': 'Server Restart Studio', 'commit': commit, 'run': run_url, 'jars': jars,
            'clientExecution': 'Actual development runtime from this commit, connected to a disposable dedicated server; packaged JAR integrity checked separately.',
            'screenshots': images, 'results': results,
            'headlessEvidence': 'JUnit scheduler results and dedicated-server logs/results have no screenshots. Client screenshots are identified separately by actual scenario.',
            'excluded': ['live/TEST installation', 'panel credentials', 'real player data', 'unauthorized art', 'Unyielding custom emoji datapack'],
            'artifact': f'Server-Restart-Studio-evidence-{commit}'}
(OUT / 'EVIDENCE-INDEX.json').write_text(json.dumps(manifest, indent=2) + '\n')
lines = ['# Server Restart Studio evidence', '', f'Tested commit: `{commit}`', '', f'Actions run: {run_url}', '',
         'All PNGs are original Minecraft framebuffer captures. Headless tests have logs/results and no screenshot.', '',
         'The client runs test this commit in a development runtime. The exact packaged test JAR is listed below; packaging is inspected separately.', '',
         '## Exact JARs', '']
for j in jars: lines.append(f'- `{j["name"]}` — SHA-256 `{j["sha256"]}`')
lines += ['', '## Screenshots', '', '| Scenario | Capture | Actual scope |', '|---|---|---|']
for im in images: lines.append(f'| {im["scenario"]} | [{im["file"]}]({im["path"]}) | {im.get("scope", "Actual client capture")} |')
lines += ['', '## Compatibility limits', '', 'Full Unyielding, custom unyield-emoji fire/Pikachu, arbitrary font bridges, and host relaunch supervision are not proven by these fixtures. See docs/integration-audit.md.', '']
(OUT / 'README.md').write_text('\n'.join(lines))
print(json.dumps({'commit': commit, 'run': run_url, 'jars': jars, 'screenshots': len(images), 'results': results}, indent=2))
