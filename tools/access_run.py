#!/usr/bin/env python3
"""One ordinary native permission boundary in the existing loopback disposable fixture; no local execution."""
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import time
import uuid

from behavior_run import MARKER, OPTIONS, PROPERTIES, cleanup, write
from access_inputs import JAR_NAME, JAR_SHA

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / 'build/access-evidence'
EXCHANGE = ROOT / 'build/access-exchange'
ROLES = ('server', 'operator', 'witness')


def main():
    if os.environ.get('GITHUB_ACTIONS') != 'true':
        raise SystemExit('No local build, launch or testing. Existing standard GitHub-hosted fixture only.')
    jar = ROOT / 'access-inputs' / JAR_NAME
    if jar.stat().st_size != 114074 or hashlib.sha256(jar.read_bytes()).hexdigest() != JAR_SHA:
        raise RuntimeError('Exact beta.3 bytes differ; no substitute/rebuild.')
    OUT.mkdir(parents=True, exist_ok=True)
    EXCHANGE.mkdir(parents=True, exist_ok=True)
    if any(EXCHANGE.iterdir()):
        raise RuntimeError('Refusing stale exchange state.')
    for role in ROLES:
        folder = ROOT / f'run-access-{role}'
        if folder.exists():
            if not (folder / MARKER).is_file():
                raise RuntimeError('Refusing unmarked disposable fixture directory.')
            shutil.rmtree(folder)
        folder.mkdir(); (folder / MARKER).write_text('Disposable hosted native access fixture.\n')
        (folder / 'evidence').mkdir()
        if role != 'server':
            (folder / 'options.txt').write_text(OPTIONS)
    server = ROOT / 'run-access-server'
    (server / 'eula.txt').write_text('eula=true\n')
    (server / 'server.properties').write_text(PROPERTIES.replace('scheduler behavior', 'native access'))
    identity = str(uuid.UUID(bytes=hashlib.md5(b'OfflinePlayer:StudioOperator').digest(), version=3))
    write(server / 'ops.json', [{'uuid': identity, 'name': 'StudioOperator', 'level': 4, 'bypassesPlayerLimit': True}])
    write(server / 'whitelist.json', [])
    shutil.copy2(ROOT / 'access-inputs/input-provenance.json', OUT / 'input-provenance.json')
    write(OUT / 'host-parity.json', {'status': 'UNAVAILABLE', 'reason': 'No approved disposable PufferPanel/host-supervision fixture.',
                                    'scope': 'No scheduler/warning/cancel matrix, restart, reload or host integration; final native /stop is fixture cleanup only.'})
    processes, logs = {}, []

    def check():
        for role, process in processes.items():
            report = ROOT / f'run-access-{role}/evidence/{role}.json'
            if report.is_file() and json.loads(report.read_text()).get('status') == 'FAIL':
                raise RuntimeError(f'{role} reported FAIL; see its original report/log.')
            if process.poll() is not None and process.returncode != 0:
                raise RuntimeError(f'{role} exited {process.returncode}.')

    def start(role):
        command = ['gradle', '-p', 'access-verification', '--no-daemon', '--project-cache-dir',
                   str(ROOT / f'build/access-gradle-cache-{role}'), 'runAccessServer' if role == 'server' else 'runAccessClient',
                   f'-PaccessRole={role}']
        if role != 'server':
            command = ['xvfb-run', '-a', '-s', '-screen 0 1600x1000x24'] + command
        log = (OUT / f'{role}.log').open('w'); logs.append(log)
        processes[role] = subprocess.Popen(command, cwd=ROOT, stdout=log, stderr=subprocess.STDOUT, start_new_session=True)

    def wait(name, role):
        deadline = time.monotonic() + 240
        while not (EXCHANGE / name).is_file():
            check()
            if processes[role].poll() is not None or time.monotonic() > deadline:
                raise RuntimeError(f'{role} did not reach {name}.')
            time.sleep(0.5)

    try:
        print('START: unchanged beta.3, same dedicated server, regular-player native entry denial and operator positive control.', flush=True)
        start('server'); wait('server-ready.json', 'server')
        start('witness'); wait('witness-ready.json', 'witness')
        start('operator'); deadline = time.monotonic() + 360
        while any(p.poll() is None for p in processes.values()):
            check()
            if time.monotonic() > deadline:
                raise RuntimeError('Native access fixture timeout.')
            time.sleep(0.5)
        check()
        results, capture_count = [], 0
        for role, process in processes.items():
            report = json.loads((ROOT / f'run-access-{role}/evidence/{role}.json').read_text())
            if report.get('status') != 'PASS' or report.get('loadedArtifact', {}).get('sha256') != JAR_SHA or not report['loadedArtifact'].get('verified'):
                raise RuntimeError(f'{role}: exact-candidate PASS absent.')
            if role != 'server' and (report.get('announcements') != 0 or report.get('previews') != 0):
                raise RuntimeError(f'{role}: no announcement or preview expected during access check.')
            if role == 'witness' and (report.get('snapshots') != 0 or report.get('studioEverOpened')
                                     or [x.get('command') for x in report['nativeInputs']] != ['restartstudio']):
                raise RuntimeError('Regular player must attempt only the ordinary entry and receive no Studio/snapshot.')
            if role == 'operator' and (report.get('snapshots') != 3 or not report.get('studioEverOpened')):
                raise RuntimeError('Operator must receive baseline open, approval and positive-control open only.')
            capture_count += len(report.get('screenshots', []))
            results.append({'role': role, 'pid': report['pid'], 'bootId': report['bootId'], 'exitCode': process.returncode,
                            'status': 'PASS', 'exactJarSha256': JAR_SHA})
        proof_names = ['01-baseline-proof.json', '02-denied-proof.json', '03-operator-proof.json', '04-access-proof.json']
        if any(json.loads((EXCHANGE / name).read_text()).get('status') != 'PASS' for name in proof_names):
            raise RuntimeError('Missing authoritative native access proof.')
        if len({x['pid'] for x in results}) != 3 or capture_count != 3:
            raise RuntimeError('Expected three distinct game processes and three original captures.')
        log_text = (OUT / 'server.log').read_text()
        if 'Announcement:' in log_text or 'All dimensions are saved' not in log_text:
            raise RuntimeError('Unexpected announcement or absent normal cleanup save evidence.')
        proof = json.loads((EXCHANGE / '04-access-proof.json').read_text())
        if proof['baselineSha256'] != proof['currentSha256'] or len(proof['state']['pending']) != 1:
            raise RuntimeError('Nonempty approved baseline changed.')
        write(OUT / 'result.json', {'status': 'PASS', 'candidateSha256': JAR_SHA, 'gameProcesses': results,
                                  'regularEntryDenied': True, 'operatorEntryAllowed': True, 'sameServerBoot': True,
                                  'baselineStateSha256': proof['baselineSha256'], 'finalStateSha256': proof['currentSha256'],
                                  'proofs': proof_names, 'originalCaptures': capture_count,
                                  'scope': 'Ordinary native entry denied for regular player; operator opens Studio on the same server. Nonempty approved schedule/pending state unchanged. No matrix rerun.'})
        print('PASS: native regular denial and operator access, byte-identical saved state, three original captures; all three game exits zero.', flush=True)
    finally:
        for process in processes.values():
            cleanup(process)
        for log in logs:
            log.close()
        for role in ROLES:
            source = ROOT / f'run-access-{role}/evidence'; dest = OUT / role; dest.mkdir(exist_ok=True)
            for path in source.iterdir():
                if path.is_file() and path.suffix in ('.json', '.png'):
                    shutil.copy2(path, dest / path.name)
        dest = OUT / 'checkpoints'; dest.mkdir(exist_ok=True)
        for path in EXCHANGE.glob('*.json'):
            shutil.copy2(path, dest / path.name)


if __name__ == '__main__':
    main()
