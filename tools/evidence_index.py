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
loaded_artifacts = []
integrity_issues = []
production_jars = [jar for jar in jars if not jar['name'].endswith('-sources.jar')]
production_hashes = {jar['sha256'] for jar in production_jars}
for report in sorted(OUT.glob('*/server/server-*.json')):
    data = json.loads(report.read_text())
    loaded = data.get('loadedArtifact', {})
    record = {'scenario': report.parts[-3], 'role': report.stem, 'status': data.get('status'),
              'report': str(report.relative_to(OUT)), 'screenshots': [],
              'packagedJarVerified': loaded.get('verified') is True and loaded.get('sha256') in production_hashes}
    results.append(record)
    if loaded:
        loaded_artifacts.append({**record, 'loadedArtifact': loaded})
for result in sorted(OUT.glob('*/client/result.json')):
    data = json.loads(result.read_text())
    loaded = data.get('loadedArtifact', {})
    record = {'scenario': result.parts[-3], 'role': 'client', 'status': data.get('status'),
              'report': str(result.relative_to(OUT)),
              'packagedJarVerified': loaded.get('verified') is True and loaded.get('sha256') in production_hashes}
    if result.parts[-3] == 'no-client-companion':
        record['clientModScope'] = 'Companion-free test driver. Consult this client report for actual absence/join checks and the paired server record for its loaded JAR.'
    results.append(record)
    if loaded:
        loaded_artifacts.append({**record, 'loadedArtifact': loaded})
    for shot in data.get('screenshots', []):
        record = dict(shot)
        record['scenario'] = result.parts[-3]
        record['path'] = str((result.parent / shot['file']).relative_to(OUT))
        record['testedCommit'] = commit
        record['run'] = run_url
        record['clientLoadedJarSha256'] = loaded.get('sha256')
        record['serverLoadedJarSha256'] = next((item['loadedArtifact'].get('sha256') for item in loaded_artifacts
                                               if item['scenario'] == result.parts[-3] and item['role'] == 'server-initial'), None)
        capture = result.parent / shot['file']
        actual_sha256 = hashlib.sha256(capture.read_bytes()).hexdigest() if capture.is_file() else None
        record['archiveSha256'] = actual_sha256
        record['captureIntegrityVerified'] = actual_sha256 is not None and actual_sha256 == shot.get('sha256')
        if not record['captureIntegrityVerified']:
            integrity_issues.append(record['path'])
        images.append(record)
manifest = {'project': 'Server Restart Studio', 'commit': commit, 'run': run_url, 'jars': jars,
            'configuredExecution': 'Hosted NeoForge launcher with separate test driver, configured to load the packaged production JAR in companion clients and dedicated servers. The bare client is configured without Studio. Completed execution and artifact verification are established only by each process result below.',
            'screenshots': images, 'results': results, 'loadedArtifacts': loaded_artifacts,
            'captureIntegrityIssues': integrity_issues,
            'headlessEvidence': 'JUnit scheduler results and dedicated-server logs/results have no screenshots. Client screenshots are identified separately by actual scenario.',
            'excluded': ['live/TEST installation', 'panel credentials', 'real player data', 'unauthorized art', 'Unyielding custom emoji datapack'],
            'artifact': f'Server-Restart-Studio-evidence-{commit}'}
(OUT / 'EVIDENCE-INDEX.json').write_text(json.dumps(manifest, indent=2) + '\n')
lines = ['# Server Restart Studio evidence', '', f'Tested commit: `{commit}`', '', f'Actions run: {run_url}', '',
         'Client PNG entries identify original Minecraft framebuffer captures and verify the archived bytes against the capture report. Headless tests have logs/results and no screenshot.', '',
         'Configured test scope: companion clients and dedicated servers use the packaged production JAR through NeoForge\'s development launcher, with a separate test driver; the bare client omits Studio. The process table below establishes which runs actually completed and verified their loader-selected file and digest. A failed or incomplete workflow must not be read as successful verification.', '',
         '## Exact JARs', '']
for j in jars: lines.append(f'- `{j["name"]}` — SHA-256 `{j["sha256"]}`' + (' (source archive; not the installable mod)' if j['name'].endswith('-sources.jar') else ' (installable test mod)'))
lines += ['', '## Process results', '', '| Scenario | Process | Status | Exact production JAR |', '|---|---|---|---|']
for result in results:
    artifact_scope = 'Verified loader-selected file and SHA-256' if result['packagedJarVerified'] else ('Absent by design on bare client' if result['scenario'] == 'no-client-companion' and result['role'] == 'client' else 'Not verified')
    lines.append(f'| {result["scenario"]} | [{result["role"]}]({result["report"]}) | {result["status"]} | {artifact_scope} |')
lines += ['', '## Screenshots', '', '| Scenario | Capture | Actual scope |', '|---|---|---|']
for im in images: lines.append(f'| {im["scenario"]} | [{im["file"]}]({im["path"]}) | {im.get("scope", "Actual client capture")}' + ('' if im['captureIntegrityVerified'] else ' — FILE INTEGRITY FAILED') + ' |')
lines += ['', '## Compatibility limits', '', 'Full Unyielding, custom unyield-emoji fire/Pikachu, arbitrary font bridges, and host relaunch supervision are not proven by these fixtures. See docs/integration-audit.md.', '']
(OUT / 'README.md').write_text('\n'.join(lines))
print(json.dumps({'commit': commit, 'run': run_url, 'jars': jars, 'screenshots': len(images), 'results': results}, indent=2))
if integrity_issues:
    raise SystemExit('Screenshot archive integrity failed: ' + ', '.join(integrity_issues))
