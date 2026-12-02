#!/usr/bin/env python3
"""Focused native UI verification; never runs outside the hosted disposable fixture."""
import hashlib
import json
import os
from pathlib import Path
import shutil
import signal
import subprocess
import time
import uuid

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / 'build/ui-evidence'
EXCHANGE = ROOT / 'build/ui-exchange'
JAR = ROOT / 'build/libs/Server-Restart-Studio-1.21.1-neoforge-0.1.0-beta.2.jar'
MARKER = '.restartstudio-disposable-ci'
PROCESSES, HANDLES = {}, []
PROPERTIES = '''online-mode=false
server-ip=127.0.0.1
server-port=25565
enable-rcon=false
enable-query=false
enforce-secure-profile=false
white-list=false
max-players=3
level-name=world
level-type=minecraft:flat
generator-settings={"layers":[{"block":"minecraft:bedrock","height":1},{"block":"minecraft:dirt","height":2},{"block":"minecraft:grass_block","height":1}],"biome":"minecraft:plains"}
view-distance=2
simulation-distance=2
spawn-protection=0
spawn-animals=false
spawn-monsters=false
spawn-npcs=false
difficulty=peaceful
gamemode=creative
allow-flight=true
max-tick-time=0
sync-chunk-writes=true
motd=Disposable Studio native UI verification
'''
OPTIONS = '''version:3955
onboardAccessibility:false
skipMultiplayerWarning:true
joinedFirstServer:true
tutorialStep:none
guiScale:2
renderDistance:2
simulationDistance:2
enableVsync:false
maxFps:40
fullscreen:false
autoJump:false
narrator:0
chatVisibility:0
chatOpacity:1.0
gamma:1.0
soundCategory_music:0.0
soundCategory_ambient:0.0
soundCategory_weather:0.0
'''


def write(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, indent=2) + '\n')


def prepare():
    OUT.mkdir(parents=True, exist_ok=True)
    EXCHANGE.mkdir(parents=True, exist_ok=True)
    if any(EXCHANGE.iterdir()):
        raise RuntimeError('Refusing stale UI exchange state.')
    for role in ('server', 'operator', 'witness'):
        folder = ROOT / f'run-ui-{role}'
        if folder.exists():
            if not (folder / MARKER).is_file():
                raise RuntimeError('Refusing unmarked fixture directory.')
            shutil.rmtree(folder)
        folder.mkdir()
        (folder / MARKER).write_text('Disposable hosted UI fixture.\n')
        (folder / 'evidence').mkdir()
        if role != 'server':
            (folder / 'options.txt').write_text(OPTIONS)
    server = ROOT / 'run-ui-server'
    (server / 'eula.txt').write_text('eula=true\n')
    (server / 'server.properties').write_text(PROPERTIES)
    operator_uuid = str(uuid.UUID(bytes=hashlib.md5(b'OfflinePlayer:StudioOperator').digest(), version=3))
    write(server / 'ops.json', [{'uuid': operator_uuid, 'name': 'StudioOperator', 'level': 4, 'bypassesPlayerLimit': True}])
    write(server / 'whitelist.json', [])


def start(role, digest):
    command = ['gradle', '-p', 'ui-verification', '--no-daemon', '--project-cache-dir',
               str(ROOT / f'build/ui-gradle-cache-{role}'),
               'runUiServer' if role == 'server' else 'runUiClient',
               f'-PuiRole={role}', f'-PcandidateSha={digest}']
    if role != 'server':
        command = ['xvfb-run', '-a', '-s', '-screen 0 1600x1000x24'] + command
    log = (OUT / f'{role}.log').open('w'); HANDLES.append(log)
    PROCESSES[role] = subprocess.Popen(command, cwd=ROOT, stdout=log, stderr=subprocess.STDOUT, start_new_session=True)


def check_failures():
    for role, process in PROCESSES.items():
        report = ROOT / f'run-ui-{role}/evidence/{role}.json'
        if report.is_file() and json.loads(report.read_text()).get('status') == 'FAIL':
            raise RuntimeError(f'{role} reported FAIL; see original report/log.')
        if process.poll() is not None and process.returncode != 0:
            raise RuntimeError(f'{role} process failed with exit {process.returncode}.')


def wait_for(name, role):
    deadline = time.monotonic() + 240
    while not (EXCHANGE / name).is_file():
        check_failures()
        if PROCESSES[role].poll() is not None or time.monotonic() > deadline:
            raise RuntimeError(f'{role} did not reach {name}.')
        time.sleep(1)


def main():
    if os.environ.get('GITHUB_ACTIONS') != 'true':
        raise SystemExit('No local build/game/testing. Hosted execution only.')
    prepare()
    digest = hashlib.sha256(JAR.read_bytes()).hexdigest()
    write(OUT / 'candidate.json', {'file': JAR.name, 'sha256': digest, 'bytes': JAR.stat().st_size,
                                 'commit': os.environ['GITHUB_SHA'], 'runId': os.environ['GITHUB_RUN_ID']})
    try:
        start('server', digest); wait_for('server-ready.json', 'server')
        start('witness', digest); wait_for('witness-ready.json', 'witness')
        start('operator', digest)
        deadline = time.monotonic() + 600
        while any(p.poll() is None for p in PROCESSES.values()):
            check_failures()
            if time.monotonic() > deadline:
                raise RuntimeError('Focused UI runtime exceeded its deadline.')
            time.sleep(1)
        check_failures()
        results = []
        for role, process in PROCESSES.items():
            report = json.loads((ROOT / f'run-ui-{role}/evidence/{role}.json').read_text())
            if report.get('status') != 'PASS' or report.get('loadedArtifact', {}).get('sha256') != digest or report['loadedArtifact'].get('verified') is not True:
                raise RuntimeError(f'{role}: missing exact-candidate PASS proof.')
            results.append({'role': role, 'exitCode': process.returncode, 'status': report['status'], 'exactJarSha256': digest})
        write(OUT / 'process-results.json', {'status': 'PASS', 'processes': results,
                                           'scope': 'Three actual game processes; native UI and normal /stop. No supervisor or host relaunch.'})
        print('PASS: native UI fixes, six private previews, actual second-client isolation, normal stop.', flush=True)
    finally:
        # Only our failed disposable process groups are cleaned up. Successful
        # PASS records require normal zero exits before this cleanup is entered.
        for process in PROCESSES.values():
            if process.poll() is None:
                try:
                    os.killpg(process.pid, signal.SIGTERM); process.wait(timeout=15)
                except subprocess.TimeoutExpired:
                    os.killpg(process.pid, signal.SIGKILL); process.wait(timeout=10)
                except ProcessLookupError:
                    pass
        for handle in HANDLES:
            handle.close()
        for role in ('server', 'operator', 'witness'):
            source = ROOT / f'run-ui-{role}/evidence'
            if source.exists():
                dest = OUT / role; dest.mkdir(exist_ok=True)
                for path in source.iterdir():
                    if path.is_file() and path.suffix in ('.json', '.png'):
                        shutil.copy2(path, dest / path.name)
        dest = OUT / 'checkpoints'; dest.mkdir(exist_ok=True)
        for path in EXCHANGE.glob('*.json'):
            shutil.copy2(path, dest / path.name)


if __name__ == '__main__':
    main()
