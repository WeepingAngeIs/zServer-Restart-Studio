#!/usr/bin/env python3
"""Only the open gates, with the unchanged production JAR and disposable processes."""
import datetime as dt
import hashlib
import json
import os
from pathlib import Path
import shutil
import signal
import subprocess
import time
import uuid

from compat_inputs import JAR_NAME, JAR_SHA, SS_SHA

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / 'build/compat-evidence'
EXCHANGE = ROOT / 'build/compat-exchange'
SERVER = ROOT / 'run-compat-server'
CLIENT = ROOT / 'run-compat-client'
MARKER = '.restartstudio-disposable-ci'

SERVER_PROPERTIES = '''# Disposable localhost-only compatibility fixture.
online-mode=false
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
motd=Disposable Server Restart Studio open-gate verification
'''
CLIENT_OPTIONS = '''version:3955
onboardAccessibility:false
skipMultiplayerWarning:true
joinedFirstServer:true
tutorialStep:none
guiScale:2
renderDistance:2
simulationDistance:2
enableVsync:false
maxFps:60
fullscreen:false
autoJump:false
narrator:0
chatVisibility:0
chatOpacity:1.0
gamma:1.0
'''


def write_json(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, indent=2) + '\n')


def fresh_fixture():
    for folder in (SERVER, CLIENT):
        if folder.exists():
            if not (folder / MARKER).is_file():
                raise RuntimeError(f'Refusing to replace an unmarked fixture: {folder}')
            shutil.rmtree(folder)
        folder.mkdir(parents=True)
        (folder / MARKER).write_text('Disposable hosted fixture only.\n')
    EXCHANGE.mkdir(parents=True, exist_ok=True)
    if any(EXCHANGE.iterdir()):
        raise RuntimeError('Compatibility exchange is not empty; do not silently reuse prior process state.')
    (SERVER / 'eula.txt').write_text('eula=true\n')
    (SERVER / 'server.properties').write_text(SERVER_PROPERTIES)
    fixture_uuid = str(uuid.UUID(bytes=hashlib.md5(b'OfflinePlayer:StudioOperator').digest(), version=3))
    write_json(SERVER / 'ops.json', [{'uuid': fixture_uuid, 'name': 'StudioOperator', 'level': 4, 'bypassesPlayerLimit': True}])
    write_json(SERVER / 'whitelist.json', [])
    (CLIENT / 'options.txt').write_text(CLIENT_OPTIONS)
    write_json(OUT / 'fixture.json', {
        'address': '127.0.0.1:25565', 'operator': 'StudioOperator', 'operatorLevel': 4,
        'levelReason': 'Studio requires level2; the disposable operator uses level4 solely to submit the normal Minecraft /stop command.',
        'timezone': 'UTC', 'timezoneScope': 'Explicit fixture JVM and schedule zone; not a claim about the live server.',
        'world': 'new empty flat fixture', 'noPrivateInputs': True,
        'restartScope': 'The test explicitly launches the next independent JVM after a normal stop. No PufferPanel or host supervisor is present.'
    })


def prepare_serverstopper():
    stop_time = (dt.datetime.now(dt.timezone.utc) + dt.timedelta(hours=6)).strftime('%H:%M')
    contents = f'''["Server Stop Settings"]
stopTimes = ["{stop_time}"]
warningSeconds = []
messagePrefix = "[Server Stop]"
warningMessage = "Server restart in {{time}} {{unit}}! Please get to safety."
finalMessage = "Server restarting NOW! Rejoin in a moment."
'''
    # Both paths are inside this marked disposable fixture. The actual loaded
    # ConfigValues are verified by the server observer, not inferred from files.
    for relative in ('config/serverstopper-server.toml', 'world/serverconfig/serverstopper-server.toml'):
        path = SERVER / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(contents)
    expected = {'version': '1.0.5', 'sha256': SS_SHA, 'stopTimes': [stop_time], 'warningSeconds': [],
                'jvmTimezone': 'UTC', 'scope': 'Old scheduler active with its own stop six hours away; Studio due/warning crossings are tested much sooner.'}
    write_json(EXCHANGE / 'serverstopper-fixture.json', expected)
    write_json(OUT / 'serverstopper-fixture.json', expected)


def require_report(path):
    report = json.loads(path.read_text())
    if report.get('status') != 'PASS':
        raise RuntimeError(f'{path.name}: status={report.get("status")}; detail={report.get("detail", report.get("error"))}')
    loaded = report.get('loadedArtifact', {})
    if loaded.get('verified') is not True or loaded.get('sha256') != JAR_SHA:
        raise RuntimeError(f'{path.name}: exact loaded production JAR was not verified.')
    return report


def stop_failed_fixture(process):
    if process is None or process.poll() is not None:
        return
    # This is failed-test cleanup for our process group only, never the mod's
    # scheduled stop path and never a successful-save/clean-exit assertion.
    try:
        os.killpg(process.pid, signal.SIGTERM)
    except ProcessLookupError:
        return
    try:
        process.wait(timeout=15)
    except subprocess.TimeoutExpired:
        os.killpg(process.pid, signal.SIGKILL)
        process.wait(timeout=15)


def collect_evidence(target):
    for folder, role in ((SERVER, 'server'), (CLIENT, 'client')):
        evidence = folder / 'evidence'
        if evidence.is_dir():
            dest = target / role
            dest.mkdir(parents=True, exist_ok=True)
            for file in evidence.iterdir():
                if file.is_file() and file.suffix in ('.json', '.png', '.txt'):
                    shutil.copy2(file, dest / file.name)
    checkpoints = OUT / 'checkpoints'
    checkpoints.mkdir(exist_ok=True)
    for file in EXCHANGE.glob('*.json'):
        shutil.copy2(file, checkpoints / file.name)


def phase_run(phase, prepare_coexistence):
    target = OUT / phase
    target.mkdir(parents=True, exist_ok=True)
    for folder in (SERVER, CLIENT):
        if not (folder / MARKER).is_file():
            raise RuntimeError('Disposable fixture marker missing.')
        evidence = folder / 'evidence'
        if evidence.exists():
            shutil.rmtree(evidence)
        evidence.mkdir()
    if phase == 'coexistence':
        prepare_serverstopper()
    server = client = None
    common = ['gradle', '-p', 'compatibility', '--no-daemon']
    properties = [f'-PcompatPhase={phase}', f'-PprepareCoexistence={str(prepare_coexistence).lower()}']
    print(f'START {phase}: frozen production JAR, actual server and native operator client', flush=True)
    try:
        with (target / 'server.log').open('w') as server_log, (target / 'client.log').open('w') as client_log:
            server = subprocess.Popen(common + ['runCompatServer'] + properties + [f'-Pcoexistence={str(phase == "coexistence").lower()}'],
                                      cwd=ROOT, stdout=server_log, stderr=subprocess.STDOUT, start_new_session=True)
            ready = SERVER / f'evidence/ready-{phase}.txt'
            deadline = time.monotonic() + 240
            while not ready.is_file():
                if server.poll() is not None:
                    raise RuntimeError(f'{phase}: server exited before ready; see server.log')
                report = SERVER / f'evidence/server-{phase}.json'
                if report.is_file() and json.loads(report.read_text()).get('status') == 'FAIL':
                    raise RuntimeError(f'{phase}: observer failed before readiness; see report')
                if time.monotonic() > deadline:
                    raise RuntimeError(f'{phase}: server readiness timeout')
                time.sleep(1)
            client = subprocess.Popen(['xvfb-run', '-a', '-s', '-screen 0 1600x1000x24'] + common + ['runCompatClient']
                                      + properties + ['-Pcoexistence=false'], cwd=ROOT, stdout=client_log,
                                      stderr=subprocess.STDOUT, start_new_session=True)
            client_deadline = time.monotonic() + 600
            while client.poll() is None:
                observer_path = SERVER / f'evidence/server-{phase}.json'
                if observer_path.is_file() and json.loads(observer_path.read_text()).get('status') == 'FAIL':
                    raise RuntimeError(f'{phase}: independent server observer failed; see its report')
                if time.monotonic() > client_deadline:
                    raise RuntimeError(f'{phase}: real client timed out; see its report and log')
                time.sleep(1)
            code = client.returncode
            if code != 0:
                raise RuntimeError(f'{phase}: actual client exited {code}; see client.log')
            client_report = require_report(CLIENT / f'evidence/client-{phase}.json')
            code = server.wait(timeout=90)
            if code != 0:
                raise RuntimeError(f'{phase}: server exited {code}; not a clean-exit pass')
            server_report = require_report(SERVER / f'evidence/server-{phase}.json')
            write_json(target / 'process-results.json', {
                'phase': phase, 'status': 'PASS', 'clientExitCode': 0, 'serverExitCode': 0,
                'serverPid': server_report.get('pid'), 'serverBootId': server_report.get('bootId'),
                'clientReport': f'client/client-{phase}.json', 'serverReport': f'server/server-{phase}.json',
                'productionJarSha256': JAR_SHA,
                'restartScope': 'Explicit disposable test-process launch; no host supervisor or PufferPanel claim.'
            })
            return server_report, client_report
    finally:
        stop_failed_fixture(client)
        stop_failed_fixture(server)
        collect_evidence(target)


def main():
    if os.environ.get('GITHUB_ACTIONS') != 'true':
        raise SystemExit('All compatibility execution is restricted to GitHub-hosted fixtures.')
    OUT.mkdir(parents=True, exist_ok=True)
    provenance = json.loads((ROOT / 'compat-inputs/input-provenance.json').read_text())
    shutil.copy2(ROOT / 'compat-inputs/input-provenance.json', OUT / 'input-provenance.json')
    production = ROOT / 'compat-inputs' / JAR_NAME
    if hashlib.sha256(production.read_bytes()).hexdigest() != JAR_SHA:
        raise RuntimeError('Frozen production artifact changed before execution.')
    use_serverstopper = provenance['serverStopper']['status'] == 'AVAILABLE'
    fresh_fixture()
    first, _ = phase_run('initial', use_serverstopper)
    second, _ = phase_run('rejoin', use_serverstopper)
    if first.get('pid') == second.get('pid') or first.get('bootId') == second.get('bootId'):
        raise RuntimeError('Restart was not established as a distinct game JVM and boot.')
    write_json(OUT / 'restart-process-proof.json', {
        'status': 'PASS', 'initialPid': first['pid'], 'rejoinedPid': second['pid'],
        'initialBootId': first['bootId'], 'rejoinedBootId': second['bootId'],
        'scope': 'Deferred occurrence survived normal stop and an explicitly launched new disposable process. Real PufferPanel/host relaunch was not tested.'
    })
    if use_serverstopper:
        phase_run('coexistence', True)
    else:
        write_json(OUT / 'coexistence-input-blocker.json', {
            'status': 'BLOCKED_INPUT', 'reason': provenance['serverStopper'].get('blockers', []),
            'scope': 'No substitute ServerStopper version or simulated mod-ID proof used.'
        })
    print('PASS: all available open compatibility gates; consult the evidence for any unavailable input.', flush=True)


if __name__ == '__main__':
    main()
