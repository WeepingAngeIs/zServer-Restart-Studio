#!/usr/bin/env python3
"""Native save, defer and cancel on the existing hosted disposable world."""
import hashlib
import json
import os
from pathlib import Path
import shutil
import signal
import subprocess
import time
import uuid

from behavior_inputs import JAR_NAME, JAR_SHA

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / 'build/behavior-evidence'
EXCHANGE = ROOT / 'build/behavior-exchange'
MARKER = '.restartstudio-disposable-ci'
PROPERTIES = '''online-mode=false
server-ip=127.0.0.1
server-port=25565
enable-rcon=false
enable-query=false
enforce-secure-profile=false
white-list=false
max-players=2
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
motd=Disposable Studio beta.3 scheduler behavior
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
        raise RuntimeError('Refusing stale beta.3 behavior exchange state.')
    for role in ('server', 'client'):
        folder = ROOT / f'run-behavior-{role}'
        if folder.exists():
            if not (folder / MARKER).is_file():
                raise RuntimeError('Refusing unmarked fixture directory.')
            shutil.rmtree(folder)
        folder.mkdir(); (folder / MARKER).write_text('Disposable hosted beta.3 behavior fixture.\n')
    server = ROOT / 'run-behavior-server'
    (server / 'eula.txt').write_text('eula=true\n')
    (server / 'server.properties').write_text(PROPERTIES)
    identity = str(uuid.UUID(bytes=hashlib.md5(b'OfflinePlayer:StudioOperator').digest(), version=3))
    write(server / 'ops.json', [{'uuid': identity, 'name': 'StudioOperator', 'level': 4, 'bypassesPlayerLimit': True}])
    write(server / 'whitelist.json', [])
    (ROOT / 'run-behavior-client/options.txt').write_text(OPTIONS)
    write(OUT / 'host-parity.json', {'status': 'UNAVAILABLE', 'reason': 'No approved disposable PufferPanel or actual host-supervision fixture exists in the authorized repository.',
                                    'scope': 'One dedicated fixture boot only. Actual PufferPanel/host relaunch is out of scope; no restart or reload test.'})


def cleanup(process):
    if process.poll() is None:
        # Failed fixture cleanup only. Successful claims require normal zero
        # exits before this function; this is never the mod's stop/save path.
        try:
            os.killpg(process.pid, signal.SIGTERM); process.wait(timeout=15)
        except subprocess.TimeoutExpired:
            os.killpg(process.pid, signal.SIGKILL); process.wait(timeout=10)
        except ProcessLookupError:
            pass


def main():
    if os.environ.get('GITHUB_ACTIONS') != 'true':
        raise SystemExit('No local build, launch or testing. GitHub-hosted fixture only.')
    jar = ROOT / 'behavior-inputs' / JAR_NAME
    if jar.stat().st_size != 114074 or hashlib.sha256(jar.read_bytes()).hexdigest() != JAR_SHA:
        raise RuntimeError('Frozen candidate differs.')
    prepare()
    shutil.copy2(ROOT / 'behavior-inputs/input-provenance.json', OUT / 'input-provenance.json')
    processes, logs = {}, []
    for role in ('server', 'client'):
        (ROOT / f'run-behavior-{role}/evidence').mkdir()

    def check():
        for role, process in processes.items():
            report = ROOT / f'run-behavior-{role}/evidence/{role}.json'
            if report.is_file() and json.loads(report.read_text()).get('status') == 'FAIL':
                raise RuntimeError(f'{role} reported FAIL; see original report/log.')
            if process.poll() is not None and process.returncode != 0:
                raise RuntimeError(f'{role} exited {process.returncode}.')

    def start(role):
        command = ['gradle', '-p', 'behavior-verification', '--no-daemon', '--project-cache-dir',
                   str(ROOT / f'build/behavior-gradle-cache-{role}'), 'runBehaviorServer' if role == 'server' else 'runBehaviorClient',
                   f'-PbehaviorRole={role}']
        if role == 'client':
            command = ['xvfb-run', '-a', '-s', '-screen 0 1600x1000x24'] + command
        log = (OUT / f'{role}.log').open('w'); logs.append(log)
        processes[role] = subprocess.Popen(command, cwd=ROOT, stdout=log, stderr=subprocess.STDOUT, start_new_session=True)

    try:
        print('START: actual dedicated server and native operator; frozen beta.3; no reload or restart.', flush=True)
        start('server'); deadline = time.monotonic() + 240
        while not (EXCHANGE / 'server-ready.json').is_file():
            check()
            if processes['server'].poll() is not None or time.monotonic() > deadline:
                raise RuntimeError('No server readiness.')
            time.sleep(1)
        start('client'); deadline = time.monotonic() + 480
        while any(p.poll() is None for p in processes.values()):
            check()
            if time.monotonic() > deadline:
                raise RuntimeError('Native behavior test exceeded its deadline.')
            time.sleep(1)
        check()
        results = []
        for role, process in processes.items():
            report = json.loads((ROOT / f'run-behavior-{role}/evidence/{role}.json').read_text())
            artifact = report.get('loadedArtifact', {})
            if report.get('status') != 'PASS' or artifact.get('sha256') != JAR_SHA or artifact.get('verified') is not True:
                raise RuntimeError(f'{role}: missing exact-candidate PASS.')
            results.append({'role': role, 'exitCode': process.returncode, 'status': 'PASS', 'exactJarSha256': JAR_SHA,
                            'pid': report['pid'], 'bootId': report['bootId']})
        proof_names = ['01-save-proof.json', '02-defer-proof.json', '03-cancel-proof.json', '04-deadlines-proof.json']
        proofs = [json.loads((EXCHANGE / name).read_text()) for name in proof_names]
        if any(p.get('status') != 'PASS' for p in proofs) or len({p['pid'] for p in results}) != 2:
            raise RuntimeError('Missing native behavior proof or distinct game processes.')
        client = json.loads((ROOT / 'run-behavior-client/evidence/client.json').read_text())
        if client.get('announcements') != 0 or client.get('previews') != 0:
            raise RuntimeError('Unexpected announcement or preview during this narrow behavior check.')
        write(OUT / 'result.json', {'status': 'PASS', 'candidateSha256': JAR_SHA, 'gameProcesses': results,
                                  'nativeMutations': 3, 'proofs': proof_names, 'originalCaptures': len(client['screenshots']),
                                  'scope': 'One native active save, one-minute deferral, explicit cancel and real-time observation past both deadlines. One server boot; no restart/reload or host parity.'})
        print('PASS: native save/defer/cancel and cancelled deadlines, exact frozen beta.3, both game processes exited zero.', flush=True)
    finally:
        for process in processes.values():
            cleanup(process)
        for log in logs:
            log.close()
        for role in ('server', 'client'):
            source = ROOT / f'run-behavior-{role}/evidence'
            dest = OUT / role; dest.mkdir(exist_ok=True)
            for path in source.iterdir():
                if path.is_file() and path.suffix in ('.json', '.png'):
                    shutil.copy2(path, dest / path.name)
        dest = OUT / 'checkpoints'; dest.mkdir(exist_ok=True)
        for path in EXCHANGE.glob('*.json'):
            shutil.copy2(path, dest / path.name)


if __name__ == '__main__':
    main()
