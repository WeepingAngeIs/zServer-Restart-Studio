#!/usr/bin/env python3
"""Actual offline deadline and changed JVM-zone boot on a disposable hosted world."""
import hashlib
import json
import os
from pathlib import Path
import shutil
import signal
import subprocess
import time
import uuid

from edge_inputs import JAR_NAME, JAR_SHA

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / 'build/edge-evidence'
EXCHANGE = ROOT / 'build/edge-exchange'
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
motd=Disposable Studio offline scheduler edges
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
        raise RuntimeError('Refusing stale edge exchange state.')
    for role in ('server', 'client'):
        folder = ROOT / f'run-edge-{role}'
        if folder.exists():
            if not (folder / MARKER).is_file():
                raise RuntimeError('Refusing unmarked fixture directory.')
            shutil.rmtree(folder)
        folder.mkdir(); (folder / MARKER).write_text('Disposable hosted offline-edge fixture.\n')
    server = ROOT / 'run-edge-server'
    (server / 'eula.txt').write_text('eula=true\n')
    (server / 'server.properties').write_text(PROPERTIES)
    identity = str(uuid.UUID(bytes=hashlib.md5(b'OfflinePlayer:StudioOperator').digest(), version=3))
    write(server / 'ops.json', [{'uuid': identity, 'name': 'StudioOperator', 'level': 4, 'bypassesPlayerLimit': True}])
    write(server / 'whitelist.json', [])
    (ROOT / 'run-edge-client/options.txt').write_text(OPTIONS)
    write(OUT / 'host-parity.json', {'status': 'UNAVAILABLE', 'reason': 'No approved disposable PufferPanel or actual host-supervision fixture exists in the authorized repository.',
                                    'scope': 'Explicit fixture process launches prove application boot behavior only. No host access or relaunch claim.'})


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


def phase_run(phase):
    target = OUT / phase; target.mkdir(parents=True)
    processes, logs = {}, []
    for role in ('server', 'client'):
        folder = ROOT / f'run-edge-{role}'
        if not (folder / MARKER).is_file():
            raise RuntimeError('Missing disposable marker.')
        evidence = folder / 'evidence'
        if evidence.exists():
            shutil.rmtree(evidence)
        evidence.mkdir()

    def check():
        for role, process in processes.items():
            report = ROOT / f'run-edge-{role}/evidence/{role}.json'
            if report.is_file() and json.loads(report.read_text()).get('status') == 'FAIL':
                raise RuntimeError(f'{phase} {role} reported FAIL; see original report/log.')
            if process.poll() is not None and process.returncode != 0:
                raise RuntimeError(f'{phase} {role} exited {process.returncode}.')

    def start(role):
        command = ['gradle', '-p', 'edge-verification', '--no-daemon', '--project-cache-dir',
                   str(ROOT / f'build/edge-gradle-cache-{role}'), 'runEdgeServer' if role == 'server' else 'runEdgeClient',
                   f'-PedgeRole={role}', f'-PedgePhase={phase}']
        if role == 'client':
            command = ['xvfb-run', '-a', '-s', '-screen 0 1600x1000x24'] + command
        log = (target / f'{role}.log').open('w'); logs.append(log)
        processes[role] = subprocess.Popen(command, cwd=ROOT, stdout=log, stderr=subprocess.STDOUT, start_new_session=True)

    try:
        print(f'START {phase}: actual dedicated server and native operator, unchanged beta.2', flush=True)
        start('server'); deadline = time.monotonic() + 240
        while not (EXCHANGE / f'{phase}-server-ready.json').is_file():
            check()
            if processes['server'].poll() is not None or time.monotonic() > deadline:
                raise RuntimeError(f'{phase}: no server readiness.')
            time.sleep(1)
        start('client'); deadline = time.monotonic() + 360
        while any(p.poll() is None for p in processes.values()):
            check()
            if time.monotonic() > deadline:
                raise RuntimeError(f'{phase}: game process deadline exceeded.')
            time.sleep(1)
        check()
        results = []
        for role, process in processes.items():
            report = json.loads((ROOT / f'run-edge-{role}/evidence/{role}.json').read_text())
            artifact = report.get('loadedArtifact', {})
            if report.get('status') != 'PASS' or artifact.get('sha256') != JAR_SHA or artifact.get('verified') is not True:
                raise RuntimeError(f'{phase} {role}: missing exact-candidate PASS.')
            results.append({'role': role, 'exitCode': process.returncode, 'status': 'PASS', 'exactJarSha256': JAR_SHA,
                            'pid': report['pid'], 'bootId': report['bootId']})
        write(target / 'process-results.json', {'status': 'PASS', 'phase': phase, 'processes': results, 'scope': 'Actual normal stop and explicit disposable boot; no supervisor.'})
        return json.loads((ROOT / 'run-edge-server/evidence/server.json').read_text())
    finally:
        for process in processes.values():
            cleanup(process)
        for log in logs:
            log.close()
        for role in ('server', 'client'):
            source = ROOT / f'run-edge-{role}/evidence'
            dest = target / role; dest.mkdir(exist_ok=True)
            for path in source.iterdir():
                if path.is_file() and path.suffix in ('.json', '.png'):
                    shutil.copy2(path, dest / path.name)
        dest = OUT / 'checkpoints'; dest.mkdir(exist_ok=True)
        for path in EXCHANGE.glob('*.json'):
            shutil.copy2(path, dest / path.name)


def main():
    if os.environ.get('GITHUB_ACTIONS') != 'true':
        raise SystemExit('No local build, launch or testing. GitHub-hosted fixture only.')
    jar = ROOT / 'edge-inputs' / JAR_NAME
    if hashlib.sha256(jar.read_bytes()).hexdigest() != JAR_SHA:
        raise RuntimeError('Frozen candidate differs.')
    prepare()
    shutil.copy2(ROOT / 'edge-inputs/input-provenance.json', OUT / 'input-provenance.json')
    initial = phase_run('initial')
    plan = json.loads((EXCHANGE / 'plan.json').read_text())
    exited_ms = int(time.time() * 1000)
    if exited_ms >= plan['dueMillis']:
        raise RuntimeError('Initial game processes did not exit before the real deadline.')
    resume_after = plan['dueMillis'] + 35_000
    last_progress = 0
    while time.time() * 1000 < resume_after:
        now = time.monotonic()
        if now - last_progress >= 15:
            print(f'OFFLINE: both game processes exited; waiting {max(0, int((resume_after-time.time()*1000)/1000))}s past the original deadline.', flush=True)
            last_progress = now
        time.sleep(1)
    write(OUT / 'real-downtime.json', {'initialProcessesExitedMillis': exited_ms, 'originalDueMillis': plan['dueMillis'],
                                      'resumeLaunchMillis': int(time.time() * 1000), 'requiredPastDueMillis': 35_000,
                                      'clockMutation': False, 'persistedStateMutation': False, 'supervisor': False})
    resumed = phase_run('resume')
    if initial['pid'] == resumed['pid'] or initial['bootId'] == resumed['bootId']:
        raise RuntimeError('Distinct game processes not proven.')
    game_processes = [process for phase in ('initial', 'resume')
                      for process in json.loads((OUT / phase / 'process-results.json').read_text())['processes']]
    if len({p['pid'] for p in game_processes}) != 4 or len({p['bootId'] for p in game_processes}) != 4:
        raise RuntimeError('Expected four distinct actual game processes/boots.')
    write(OUT / 'result.json', {'status': 'PASS', 'initialPid': initial['pid'], 'resumedPid': resumed['pid'],
                              'initialBootId': initial['bootId'], 'resumedBootId': resumed['bootId'],
                              'initialJvmZone': initial['jvmZone'], 'resumedJvmZone': resumed['jvmZone'],
                              'scheduleZone': plan['zone'], 'candidateSha256': JAR_SHA, 'gameProcesses': game_processes,
                              'scope': 'Real offline missed one-off/daily/weekly reconciliation, deferred-original-deadline survival, changed JVM timezone and native reload idempotence. No host parity.'})
    print('PASS: exact beta.2, actual offline deadline, changed JVM zones, native rejoin and reload, four zero-exit game processes.', flush=True)


if __name__ == '__main__':
    main()
