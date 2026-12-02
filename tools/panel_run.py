#!/usr/bin/env python3
"""Real connected native panel verification, standard hosted runner only."""
import hashlib
import json
import os
from pathlib import Path
import shutil
import signal
import subprocess
import time
import uuid

from panel_candidate import JAR_NAME

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / 'build/panel-evidence'
EXCHANGE = ROOT / 'build/panel-exchange'
MARKER = '.restartstudio-disposable-ci'
REVIEW = os.environ.get('SRS_PANEL_REVIEW') == 'true'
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
motd=Disposable translucent Studio panel verification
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
bobView:false
renderClouds:false
menuBackgroundBlurriness:5.0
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
        raise RuntimeError('Refusing stale visual exchange state.')
    for role in ('server', 'client'):
        folder = ROOT / f'run-panel-{role}'
        if folder.exists():
            if not (folder / MARKER).is_file():
                raise RuntimeError('Refusing unmarked fixture directory.')
            shutil.rmtree(folder)
        folder.mkdir(); (folder / MARKER).write_text('Disposable hosted panel fixture.\n')
        (folder / 'evidence').mkdir()
    server = ROOT / 'run-panel-server'
    (server / 'eula.txt').write_text('eula=true\n')
    (server / 'server.properties').write_text(PROPERTIES)
    identity = str(uuid.UUID(bytes=hashlib.md5(b'OfflinePlayer:StudioOperator').digest(), version=3))
    write(server / 'ops.json', [{'uuid': identity, 'name': 'StudioOperator', 'level': 4, 'bypassesPlayerLimit': True}])
    write(server / 'whitelist.json', [])
    (ROOT / 'run-panel-client/options.txt').write_text(OPTIONS)
    write(OUT / 'fixture.json', {'scope': 'One actual dedicated server and connected operator on the same standard ubuntu-24.04 hosted runner. Loopback only, vanilla blocks, no external resource packs.',
                               'framebuffer': [1280, 720], 'guiScales': [3] if REVIEW else [2, 3], 'menuBackgroundBlurriness': 5.0,
                               'focusedPointerReview': REVIEW,
                               'originalCaptures': True, 'worldOrPlayerDataUploaded': False,
                               'hostParity': 'UNAVAILABLE: no approved disposable PufferPanel fixture. No synthetic relaunch claim.'})


def cleanup(process):
    if process.poll() is None:
        # Failed disposable-fixture cleanup only; PASS requires normal exits first.
        try:
            os.killpg(process.pid, signal.SIGTERM); process.wait(timeout=15)
        except subprocess.TimeoutExpired:
            os.killpg(process.pid, signal.SIGKILL); process.wait(timeout=10)
        except ProcessLookupError:
            pass


def main():
    if os.environ.get('GITHUB_ACTIONS') != 'true':
        raise SystemExit('No local build, launch or testing. GitHub-hosted fixture only.')
    candidate = json.loads((OUT / 'candidate.json').read_text())
    sha = hashlib.sha256((ROOT / 'build/libs' / JAR_NAME).read_bytes()).hexdigest()
    if candidate['status'] != 'PASS' or candidate['sha256'] != sha:
        raise RuntimeError('Packaged candidate/provenance differs.')
    prepare(); processes, logs = {}, []

    def check():
        for role, process in processes.items():
            report = ROOT / f'run-panel-{role}/evidence/{role}.json'
            if report.is_file() and json.loads(report.read_text()).get('status') == 'FAIL':
                raise RuntimeError(f'{role} reported FAIL; see original report/log.')
            if process.poll() is not None and process.returncode != 0:
                raise RuntimeError(f'{role} exited {process.returncode}.')

    def start(role):
        command = ['gradle', '-p', 'panel-verification', '--no-daemon', '--project-cache-dir',
                   str(ROOT / f'build/panel-gradle-cache-{role}'), 'runPanelServer' if role == 'server' else 'runPanelClient',
                   f'-PpanelRole={role}', f'-PcandidateSha={sha}',
                   f'-PcandidateBuildCommit={candidate["commit"]}', f'-PcandidateBuildRun={candidate["runId"]}',
                   f'-PpanelReview={str(REVIEW).lower()}']
        if role == 'client':
            command = ['xvfb-run', '-a', '-s', '-screen 0 1600x1000x24'] + command
        log = (OUT / f'{role}.log').open('w'); logs.append(log)
        processes[role] = subprocess.Popen(command, cwd=ROOT, stdout=log, stderr=subprocess.STDOUT, start_new_session=True)

    try:
        print('START: actual packaged beta.3; ' + ('compact pointer dismissal follow-up only.' if REVIEW else 'native normal and compact panel controls.'), flush=True)
        start('server'); deadline = time.monotonic() + 240
        while not (EXCHANGE / 'server-ready.json').is_file():
            check()
            if processes['server'].poll() is not None or time.monotonic() > deadline:
                raise RuntimeError('No server readiness.')
            time.sleep(1)
        start('client'); deadline = time.monotonic() + 600
        while any(p.poll() is None for p in processes.values()):
            check()
            if time.monotonic() > deadline:
                raise RuntimeError('Visual fixture exceeded its deadline.')
            time.sleep(1)
        check(); results = []
        for role, process in processes.items():
            report = json.loads((ROOT / f'run-panel-{role}/evidence/{role}.json').read_text())
            artifact = report.get('loadedArtifact', {})
            if report.get('status') != 'PASS' or artifact.get('sha256') != sha or artifact.get('verified') is not True:
                raise RuntimeError(f'{role}: missing exact-candidate PASS.')
            results.append({'role': role, 'exitCode': process.returncode, 'status': 'PASS', 'exactJarSha256': sha, 'pid': report['pid']})
        if len({p['pid'] for p in results}) != 2:
            raise RuntimeError('Expected two distinct actual game processes.')
        write(OUT / 'result.json', {'status': 'PASS', 'candidateSha256': sha, 'gameProcesses': results, 'focusedPointerReview': REVIEW,
                                  'scope': 'Compact native pointer dismissal and clear captures only; prior full panel evidence reused.' if REVIEW else 'Native local translucent panels at GUI scales 2/3; original framebuffer comparison, geometry, private preview and unchanged approved state. No host parity or repeated scheduler edge tests.'})
        print('PASS: ' + ('compact pointer follow-up' if REVIEW else 'normal/compact native panels') + ', original screenshots, state preservation, both game processes exited zero.', flush=True)
    finally:
        for process in processes.values():
            cleanup(process)
        for log in logs:
            log.close()
        for role in ('server', 'client'):
            source = ROOT / f'run-panel-{role}/evidence'; dest = OUT / role; dest.mkdir(exist_ok=True)
            for path in source.iterdir():
                if path.is_file() and path.suffix in ('.json', '.png'):
                    shutil.copy2(path, dest / path.name)
        dest = OUT / 'checkpoints'; dest.mkdir(exist_ok=True)
        for path in EXCHANGE.glob('*.json'):
            shutil.copy2(path, dest / path.name)


if __name__ == '__main__':
    main()
