#!/usr/bin/env python3
"""One real scheduled warning in the existing loopback disposable fixture; no local execution."""
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import time
import uuid

from behavior_run import MARKER, OPTIONS, PROPERTIES, cleanup, write
from warning_inputs import JAR_NAME, JAR_SHA

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / 'build/warning-evidence'
EXCHANGE = ROOT / 'build/warning-exchange'
ROLES = ('server', 'operator', 'witness')


def main():
    if os.environ.get('GITHUB_ACTIONS') != 'true':
        raise SystemExit('No local build, launch or testing. Existing standard GitHub-hosted fixture only.')
    jar = ROOT / 'warning-inputs' / JAR_NAME
    if jar.stat().st_size != 114074 or hashlib.sha256(jar.read_bytes()).hexdigest() != JAR_SHA:
        raise RuntimeError('Exact beta.3 bytes differ; no substitute/rebuild.')
    OUT.mkdir(parents=True, exist_ok=True)
    EXCHANGE.mkdir(parents=True, exist_ok=True)
    if any(EXCHANGE.iterdir()):
        raise RuntimeError('Refusing stale exchange state.')
    for role in ROLES:
        folder = ROOT / f'run-warning-{role}'
        if folder.exists():
            if not (folder / MARKER).is_file():
                raise RuntimeError('Refusing unmarked disposable fixture directory.')
            shutil.rmtree(folder)
        folder.mkdir(); (folder / MARKER).write_text('Disposable hosted scheduled warning fixture.\n')
        (folder / 'evidence').mkdir()
        if role != 'server':
            (folder / 'options.txt').write_text(OPTIONS)
    server = ROOT / 'run-warning-server'
    (server / 'eula.txt').write_text('eula=true\n')
    (server / 'server.properties').write_text(PROPERTIES.replace('scheduler behavior', 'scheduled warning'))
    identity = str(uuid.UUID(bytes=hashlib.md5(b'OfflinePlayer:StudioOperator').digest(), version=3))
    write(server / 'ops.json', [{'uuid': identity, 'name': 'StudioOperator', 'level': 4, 'bypassesPlayerLimit': True}])
    write(server / 'whitelist.json', [])
    shutil.copy2(ROOT / 'warning-inputs/input-provenance.json', OUT / 'input-provenance.json')
    write(OUT / 'host-parity.json', {'status': 'UNAVAILABLE', 'reason': 'No approved disposable PufferPanel/host-supervision fixture.',
                                    'scope': 'No scheduled stop, restart, reload or host integration; final native /stop is fixture cleanup only.'})
    processes, logs = {}, []

    def check():
        for role, process in processes.items():
            report = ROOT / f'run-warning-{role}/evidence/{role}.json'
            if report.is_file() and json.loads(report.read_text()).get('status') == 'FAIL':
                raise RuntimeError(f'{role} reported FAIL; see its original report/log.')
            if process.poll() is not None and process.returncode != 0:
                raise RuntimeError(f'{role} exited {process.returncode}.')
        plan = EXCHANGE / 'plan.json'
        if plan.is_file() and not (EXCHANGE / '03-cancel-proof.json').is_file():
            if time.time() * 1000 >= json.loads(plan.read_text())['abortBeforeMillis']:
                raise RuntimeError('Pre-deadline safety guard: stop this failed fixture at least 20 seconds before the scheduled deadline.')

    def start(role):
        command = ['gradle', '-p', 'warning-verification', '--no-daemon', '--project-cache-dir',
                   str(ROOT / f'build/warning-gradle-cache-{role}'), 'runWarningServer' if role == 'server' else 'runWarningClient',
                   f'-PwarningRole={role}']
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
        print('START: unchanged beta.3, real dedicated server/operator/regular recipient, one normal warning and native pre-stop cancel.', flush=True)
        start('server'); wait('server-ready.json', 'server')
        start('witness'); wait('witness-ready.json', 'witness')
        start('operator'); deadline = time.monotonic() + 360
        while any(p.poll() is None for p in processes.values()):
            check()
            if time.monotonic() > deadline:
                raise RuntimeError('Warning-only fixture timeout.')
            time.sleep(0.5)
        check()
        results, capture_count = [], 0
        for role, process in processes.items():
            report = json.loads((ROOT / f'run-warning-{role}/evidence/{role}.json').read_text())
            if report.get('status') != 'PASS' or report.get('loadedArtifact', {}).get('sha256') != JAR_SHA or not report['loadedArtifact'].get('verified'):
                raise RuntimeError(f'{role}: exact-candidate PASS absent.')
            if role != 'server' and (report.get('announcements') != 1 or report.get('previews') != 0 or len(report.get('deliveries', [])) != 1):
                raise RuntimeError(f'{role}: expected one actual warning, no preview.')
            capture_count += len(report.get('screenshots', []))
            results.append({'role': role, 'pid': report['pid'], 'bootId': report['bootId'], 'exitCode': process.returncode,
                            'status': 'PASS', 'exactJarSha256': JAR_SHA})
        proof_names = ['01-approved-proof.json', '02-warning-timing-proof.json', '03-cancel-proof.json', '04-single-delivery-proof.json']
        if any(json.loads((EXCHANGE / name).read_text()).get('status') != 'PASS' for name in proof_names):
            raise RuntimeError('Missing authoritative warning proof.')
        if len({x['pid'] for x in results}) != 3 or capture_count != 5:
            raise RuntimeError('Expected three distinct game processes and five original captures.')
        log_text = (OUT / 'server.log').read_text()
        if log_text.count('Announcement: [Server] Stopping in 1m 0s. Disposable warning check') != 1:
            raise RuntimeError('Server log must record exactly one expected normal-template broadcast.')
        write(OUT / 'result.json', {'status': 'PASS', 'candidateSha256': JAR_SHA, 'gameProcesses': results,
                                  'intendedRecipients': 2, 'warningsPerRecipient': 1, 'serverBroadcasts': 1,
                                  'proofs': proof_names, 'originalCaptures': capture_count,
                                  'scope': 'One actual normal-template 60-second warning, two rendered recipient deliveries and native cancel before stop. No prior scheduler/preview matrix rerun.'})
        print('PASS: one scheduled warning per actual recipient at the configured countdown second; native cancellation; all three game exits zero.', flush=True)
    finally:
        for process in processes.values():
            cleanup(process)
        for log in logs:
            log.close()
        for role in ROLES:
            source = ROOT / f'run-warning-{role}/evidence'; dest = OUT / role; dest.mkdir(exist_ok=True)
            for path in source.iterdir():
                if path.is_file() and path.suffix in ('.json', '.png'):
                    shutil.copy2(path, dest / path.name)
        dest = OUT / 'checkpoints'; dest.mkdir(exist_ok=True)
        for path in EXCHANGE.glob('*.json'):
            shutil.copy2(path, dest / path.name)


if __name__ == '__main__':
    main()
