#!/usr/bin/env python3
"""Native deferral boundaries on an approved disposable hosted world."""
import hashlib
import json
import os
from pathlib import Path
import shutil
import signal
import subprocess
import time
import uuid

from limit_inputs import JAR_NAME, JAR_SHA

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / 'build/limit-evidence'
EXCHANGE = ROOT / 'build/limit-exchange'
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
motd=Disposable Studio native deferral limits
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
        raise RuntimeError('Refusing stale native-limit exchange state.')
    for role in ('server', 'client'):
        folder = ROOT / f'run-limit-{role}'
        if folder.exists():
            if not (folder / MARKER).is_file():
                raise RuntimeError('Refusing unmarked fixture directory.')
            shutil.rmtree(folder)
        folder.mkdir(); (folder / MARKER).write_text('Disposable hosted native-limit fixture.\n')
    server = ROOT / 'run-limit-server'
    (server / 'eula.txt').write_text('eula=true\n')
    (server / 'server.properties').write_text(PROPERTIES)
    identity = str(uuid.UUID(bytes=hashlib.md5(b'OfflinePlayer:StudioOperator').digest(), version=3))
    write(server / 'ops.json', [{'uuid': identity, 'name': 'StudioOperator', 'level': 4, 'bypassesPlayerLimit': True}])
    write(server / 'whitelist.json', [])
    (ROOT / 'run-limit-client/options.txt').write_text(OPTIONS)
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
    jar = ROOT / 'limit-inputs' / JAR_NAME
    if jar.stat().st_size != 111985 or hashlib.sha256(jar.read_bytes()).hexdigest() != JAR_SHA:
        raise RuntimeError('Frozen candidate differs.')
    prepare()
    shutil.copy2(ROOT / 'limit-inputs/input-provenance.json', OUT / 'input-provenance.json')
    processes, logs = {}, []
    for role in ('server', 'client'):
        (ROOT / f'run-limit-{role}/evidence').mkdir()

    def check():
        for role, process in processes.items():
            report = ROOT / f'run-limit-{role}/evidence/{role}.json'
            if report.is_file() and json.loads(report.read_text()).get('status') == 'FAIL':
                raise RuntimeError(f'{role} reported FAIL; see original report/log.')
            if process.poll() is not None and process.returncode != 0:
                raise RuntimeError(f'{role} exited {process.returncode}.')

    def start(role):
        command = ['gradle', '-p', 'limit-verification', '--no-daemon', '--project-cache-dir',
                   str(ROOT / f'build/limit-gradle-cache-{role}'), 'runLimitServer' if role == 'server' else 'runLimitClient',
                   f'-PlimitRole={role}']
        if role == 'client':
            command = ['xvfb-run', '-a', '-s', '-screen 0 1600x1000x24'] + command
        log = (OUT / f'{role}.log').open('w'); logs.append(log)
        processes[role] = subprocess.Popen(command, cwd=ROOT, stdout=log, stderr=subprocess.STDOUT, start_new_session=True)

    try:
        print('START: actual dedicated server and native operator; frozen beta.2; no reload or restart.', flush=True)
        start('server'); deadline = time.monotonic() + 240
        while not (EXCHANGE / 'server-ready.json').is_file():
            check()
            if processes['server'].poll() is not None or time.monotonic() > deadline:
                raise RuntimeError('No server readiness.')
            time.sleep(1)
        start('client'); deadline = time.monotonic() + 360
        while any(p.poll() is None for p in processes.values()):
            check()
            if time.monotonic() > deadline:
                raise RuntimeError('Native boundary test exceeded its deadline.')
            time.sleep(1)
        check()
        results = []
        for role, process in processes.items():
            report = json.loads((ROOT / f'run-limit-{role}/evidence/{role}.json').read_text())
            artifact = report.get('loadedArtifact', {})
            if report.get('status') != 'PASS' or artifact.get('sha256') != JAR_SHA or artifact.get('verified') is not True:
                raise RuntimeError(f'{role}: missing exact-candidate PASS.')
            results.append({'role': role, 'exitCode': process.returncode, 'status': 'PASS', 'exactJarSha256': JAR_SHA,
                            'pid': report['pid'], 'bootId': report['bootId']})
        proofs = sorted(EXCHANGE.glob('*-proof.json'))
        if len(proofs) != 6:
            raise RuntimeError('Expected exactly six native request proofs.')
        outcomes = [json.loads(p.read_text()) for p in proofs]
        if any(p.get('status') != 'PASS' for p in outcomes):
            raise RuntimeError('Missing passing native request proof.')
        accepted = sum(p['scenario']['accepted'] for p in outcomes)
        if accepted != 4 or len({p['pid'] for p in results}) != 2:
            raise RuntimeError('Wrong outcomes or game-process identity.')
        write(OUT / 'result.json', {'status': 'PASS', 'candidateSha256': JAR_SHA, 'gameProcesses': results,
                                  'nativeRequests': 6, 'acceptedRequests': 4, 'rejectedRequests': 2,
                                  'scope': 'Native cumulative-minute rejection, exact-remaining recovery and independent action-count rejection. No restart/reload or host parity.'})
        print('PASS: six native requests, four accepted and two rejected, exact frozen beta.2, both game processes exited zero.', flush=True)
    finally:
        for process in processes.values():
            cleanup(process)
        for log in logs:
            log.close()
        for role in ('server', 'client'):
            source = ROOT / f'run-limit-{role}/evidence'
            dest = OUT / role; dest.mkdir(exist_ok=True)
            for path in source.iterdir():
                if path.is_file() and path.suffix in ('.json', '.png'):
                    shutil.copy2(path, dest / path.name)
        dest = OUT / 'checkpoints'; dest.mkdir(exist_ok=True)
        for path in EXCHANGE.glob('*.json'):
            shutil.copy2(path, dest / path.name)


if __name__ == '__main__':
    main()
