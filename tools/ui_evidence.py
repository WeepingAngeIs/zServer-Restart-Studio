#!/usr/bin/env python3
"""Keep original UI captures and their tested-candidate provenance together."""
import hashlib
import json
import os
from pathlib import Path
import zipfile

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / 'build/ui-evidence'


def main():
    if os.environ.get('GITHUB_ACTIONS') != 'true':
        raise SystemExit('Hosted evidence indexing only.')
    OUT.mkdir(parents=True, exist_ok=True)
    commit, run = os.environ['GITHUB_SHA'], os.environ['GITHUB_RUN_ID']
    url = f'https://github.com/WeepingAngeIs/zServer-Restart-Studio/actions/runs/{run}'
    jar = ROOT / 'build/libs/Server-Restart-Studio-1.21.1-neoforge-0.1.0-beta.2.jar'
    candidate = {'file': jar.name, 'commit': commit, 'runId': run}
    if jar.is_file():
        candidate.update(sha256=hashlib.sha256(jar.read_bytes()).hexdigest(), bytes=jar.stat().st_size)
        with zipfile.ZipFile(jar) as archive:
            assert archive.testzip() is None
            assert not any('/ui/' in n or '/smoke/' in n or '/compat/' in n for n in archive.namelist()), 'Harness leaked into production.'
        (OUT / 'CANDIDATE-SHA256.txt').write_text(f'{candidate["sha256"]}  {jar.name}\n')
    captures, reports, errors = [], [], []
    for role in ('server', 'operator', 'witness'):
        path = OUT / role / f'{role}.json'
        report = json.loads(path.read_text()) if path.is_file() else {}
        artifact = report.get('loadedArtifact', {})
        reports.append({'role': role, 'status': report.get('status', 'NOT_RUN'), 'report': str(path.relative_to(OUT)),
                        'exactPackagedJarVerified': artifact.get('verified') is True and artifact.get('sha256') == candidate.get('sha256'),
                        'screenshots': [] if role == 'server' else 'Original captures listed individually'})
        for shot in report.get('screenshots', []):
            original = path.parent / shot['file']
            actual = hashlib.sha256(original.read_bytes()).hexdigest()
            if actual != shot['sha256']:
                errors.append(f'Capture integrity differs: {original.name}')
            captures.append({**shot, 'file': str(original.relative_to(OUT)), 'testedCommit': commit, 'runUrl': url,
                             'testedJar': candidate, 'originalUnmodified': True})
    process_path = OUT / 'process-results.json'
    process = json.loads(process_path.read_text()) if process_path.is_file() else {}
    status = 'PASS' if process.get('status') == 'PASS' and all(r['status'] == 'PASS' and r['exactPackagedJarVerified'] for r in reports) and not errors else 'INCOMPLETE_OR_FAILED'
    manifest = {'status': status, 'commit': commit, 'runId': run, 'runUrl': url, 'candidate': candidate,
                'artifactName': f'Server-Restart-Studio-ui-evidence-{commit}', 'reports': reports,
                'originalCaptures': captures, 'captureCount': len(captures), 'integrityErrors': errors,
                'target': {'minecraft': '1.21.1', 'neoforge': '21.1.249', 'java': '21'},
                'headlessEvidence': 'Server state/lifecycle checks have logs/results and no screenshots. Actual connected client captures are separately identified.',
                'reusedEvidence': [
                    {'runId': 46524178529, 'commit': '5cc28b4fb07372bc7cfdee0e5b83d88a028e841c', 'scope': 'Prior beta.1 scheduler/unit, emoji, mixed-client and broad visual coverage; not rerun or relabeled as beta.2.'},
                    {'runId': 46810450255, 'commit': 'c98217c2605bcdc2be52ca14dfab9ccd01a31242', 'scope': 'Prior beta.1 native persistence and exact ServerStopper coexistence; not rerun or relabeled as beta.2.'},
                    {'runId': 46834844429, 'commit': 'bd8cc324387c3bf3c214b78edc18d54cc339cb41', 'jarSha256': '7ed3af9c0e688107d3bc106d2b8083dc857417319215d525fb56c1981dfa468d', 'scope': 'Prior focused beta.2 UI pass. Screenshot review then found stale Preparing feedback after preview; final candidate checks truthful return feedback on updated bytes.'}],
                'limits': ['No full Unyielding or private inputs.', 'No new emoji/dependency coexistence or restart test of beta.2; unchanged code retains separately identified baseline evidence.',
                           'No live/TEST/panel/PC access, host supervision, merge, release or product publication.',
                           'Operator level four permits native /stop; second actual client is a non-operator.',
                           'Sound reports retain every request; only already-muted background MusicManager requests without Studio client callers are excluded from quietness assertions.',
                           'All captures are from this run, not a separate visual demo.']}
    (OUT / 'manifest.json').write_text(json.dumps(manifest, indent=2) + '\n')
    lines = ['# Server Restart Studio focused UI evidence', '', f'Result: **{status}**', f'Run: {url}', f'Tested commit: `{commit}`',
             f'Candidate: `{candidate}`', '', 'The test uses three actual game processes: dedicated server, operator client and second non-operator client.',
             'Only native production commands/fields/buttons change product state. The server observer is read-only.', '',
             '## Original captures', '', '| Capture | Actual scope |', '| --- | --- |']
    lines += [f'| [{Path(s["file"]).name}]({s["file"]}) | {s["scope"]} |' for s in captures]
    lines += ['', '## Evidence boundaries', '', manifest['headlessEvidence'], ''] + [f'- {limit}' for limit in manifest['limits']]
    lines += ['', '## Reused baseline', ''] + [f'- Run {r["runId"]}, commit `{r["commit"]}`: {r["scope"]}' for r in manifest['reusedEvidence']]
    (OUT / 'README.md').write_text('\n'.join(lines) + '\n')
    sums = []
    for path in sorted(OUT.rglob('*')):
        if path.is_file() and path.name != 'SHA256SUMS.txt':
            assert path.suffix in ('.json', '.png', '.txt', '.md', '.log')
            sums.append(f'{hashlib.sha256(path.read_bytes()).hexdigest()}  {path.relative_to(OUT)}')
    (OUT / 'SHA256SUMS.txt').write_text('\n'.join(sums) + '\n')
    print(json.dumps({'status': status, 'candidate': candidate, 'captures': len(captures), 'errors': errors}))
    if os.environ.get('GITHUB_STEP_SUMMARY'):
        with open(os.environ['GITHUB_STEP_SUMMARY'], 'a') as summary:
            summary.write('\n'.join(lines[:9]) + f'\n\nOriginal capture count: {len(captures)}.\n')
    if errors:
        raise SystemExit(1)


if __name__ == '__main__':
    main()
