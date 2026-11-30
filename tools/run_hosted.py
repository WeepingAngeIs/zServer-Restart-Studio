#!/usr/bin/env python3
"""Run only disposable hosted game processes; never targets an installed instance."""
import json
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import sys
import time

ROOT = Path(__file__).resolve().parents[1]
EVIDENCE = ROOT / 'build' / 'evidence'


def require_report(path, expected_jar_sha256=None):
    value = json.loads(path.read_text())
    if value.get('status') != 'PASS':
        raise RuntimeError(f'{path}: {value}')
    if expected_jar_sha256 is not None:
        loaded = value.get('loadedArtifact', {})
        if loaded.get('verified') is not True or loaded.get('sha256') != expected_jar_sha256:
            raise RuntimeError(f'{path}: runtime did not prove it loaded the exact deliverable JAR')
    return value


def clean_fixture():
    for name in ('run-server', 'run-client', 'run-fixtures'):
        folder = ROOT / name
        if folder.exists():
            if not (folder / '.restartstudio-disposable-ci').exists():
                raise RuntimeError(f'Refusing unmarked directory {folder}')
            shutil.rmtree(folder)


def run():
    if os.environ.get('GITHUB_ACTIONS') != 'true':
        raise SystemExit('Hosted-only verification: do not run locally.')
    production_jars = [path for path in (ROOT / 'build/libs').glob('*.jar') if not path.name.endswith('-sources.jar')]
    if len(production_jars) != 1:
        raise RuntimeError('Expected exactly one packaged production JAR before game verification')
    expected_jar_sha256 = hashlib.sha256(production_jars[0].read_bytes()).hexdigest()
    EVIDENCE.mkdir(parents=True, exist_ok=True)
    for scenario in ('without-emojiful', 'emojiful-5.2.4', 'no-client-companion'):
        clean_fixture()
        target = EVIDENCE / scenario
        target.mkdir(parents=True, exist_ok=True)
        emoji = scenario == 'emojiful-5.2.4'
        mode = 'emoji' if emoji else 'missing'
        subprocess.run([sys.executable, 'tools/prepare_smoke.py', mode], cwd=ROOT, check=True)
        # Cache and recipe point to original, test-only media on loopback.
        http = subprocess.Popen([sys.executable, '-m', 'http.server', '8765', '--bind', '127.0.0.1',
                                 '--directory', str(ROOT / 'run-fixtures')], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        server = None
        try:
            with (target / 'server-initial.log').open('w') as log:
                server = subprocess.Popen(['gradle', '--no-daemon', 'runServer', f'-Pemoji={str(emoji).lower()}', '-PsmokePhase=initial'],
                                          cwd=ROOT, stdout=log, stderr=subprocess.STDOUT)
                deadline = time.monotonic() + 240
                ready = ROOT / 'run-server/evidence/ready.txt'
                while not ready.exists():
                    if server.poll() is not None:
                        raise RuntimeError(f'Dedicated server exited before readiness: {scenario}')
                    if time.monotonic() > deadline:
                        raise RuntimeError(f'Dedicated server did not become ready: {scenario}')
                    time.sleep(1)
                task = 'runBareClient' if scenario == 'no-client-companion' else 'runClient'
                with (target / 'client.log').open('w') as client_log:
                    result = subprocess.run(['xvfb-run', '-a', '-s', '-screen 0 1600x1000x24', 'gradle', '--no-daemon',
                                             task, f'-Pemoji={str(emoji).lower()}'], cwd=ROOT,
                                            stdout=client_log, stderr=subprocess.STDOUT, timeout=540)
                if result.returncode:
                    raise RuntimeError(f'Client process failed: {scenario}, exit {result.returncode}')
                require_report(ROOT / 'run-client/evidence/result.json', None if scenario == 'no-client-companion' else expected_jar_sha256)
                code = server.wait(timeout=90)
                if code:
                    raise RuntimeError(f'Dedicated server process failed: {scenario}, exit {code}')
                require_report(ROOT / 'run-server/evidence/server-initial.json', expected_jar_sha256)
            subprocess.run([sys.executable, 'tools/prepare_smoke.py', mode, '--phase', 'restart'], cwd=ROOT, check=True)
            with (target / 'server-restart.log').open('w') as restart_log:
                result = subprocess.run(['gradle', '--no-daemon', 'runServer', f'-Pemoji={str(emoji).lower()}', '-PsmokePhase=restart'],
                                        cwd=ROOT, stdout=restart_log, stderr=subprocess.STDOUT, timeout=180)
            if result.returncode:
                raise RuntimeError(f'Restarted server process failed: {scenario}, exit {result.returncode}')
            require_report(ROOT / 'run-server/evidence/server-restart.json', expected_jar_sha256)
        finally:
            for path, dest in ((ROOT / 'run-server/evidence', target / 'server'),
                               (ROOT / 'run-client/evidence', target / 'client'),
                               (ROOT / 'run-fixtures/preparation.json', target / 'fixture-provenance.json')):
                if path.is_dir(): shutil.copytree(path, dest, dirs_exist_ok=True)
                elif path.is_file(): shutil.copy2(path, dest)
            # Only test logs/screenshots/results are artifacts. Worlds/player files are not uploaded.
            http.terminate()
            http.wait(timeout=10)
            if server is not None and server.poll() is None:
                # Failed harness cleanup only, never used for a scheduled production stop.
                server.terminate()
                try: server.wait(timeout=20)
                except subprocess.TimeoutExpired: server.kill()
        print(f'PASS: {scenario}', flush=True)


if __name__ == '__main__':
    run()
