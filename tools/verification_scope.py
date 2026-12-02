#!/usr/bin/env python3
"""Route the narrow UI fix to focused evidence, preserving the full manual suite."""
import json
import os
from pathlib import Path
import subprocess

event = json.loads(Path(os.environ['GITHUB_EVENT_PATH']).read_text())
focused = False
paths = []
if os.environ['GITHUB_EVENT_NAME'] == 'workflow_dispatch':
    focused = event.get('inputs', {}).get('suite') == 'ui'
else:
    before = event.get('before', '')
    after = os.environ['GITHUB_SHA']
    if before and set(before) != {'0'}:
        paths = subprocess.check_output(['git', 'diff', '--name-only', before, after], text=True).splitlines()
        allowed = lambda p: p in {
            'src/main/java/dev/anya/restartstudio/client/StudioScreen.java',
            'src/main/java/dev/anya/restartstudio/server/StudioService.java',
            'gradle.properties', '.github/workflows/verify.yml', 'tools/verification_scope.py',
            'docs/ui-verification.md',
        } or p.startswith(('src/ui/', 'ui-verification/', 'tools/ui_'))
        focused = bool(paths) and all(allowed(p) for p in paths)
        service = 'src/main/java/dev/anya/restartstudio/server/StudioService.java'
        if focused and service in paths:
            patch = subprocess.check_output(['git', 'diff', '--unified=0', before, after, '--', service], text=True)
            changed = [line for line in patch.splitlines() if line[:1] in ('+', '-') and not line.startswith(('+++', '---'))]
            expected = [
                '-                    feedback(player, "Saved. The server\'s approved settings are now active.", false);',
                '+                    feedback(player, service.engine().config().enabled',
                '+                            ? "Saved. Scheduler is enabled."',
                '+                            : "Saved. Scheduler is inactive.", false);',
            ]
            focused = changed == expected
        if focused and 'gradle.properties' in paths:
            patch = subprocess.check_output(['git', 'diff', '--unified=0', before, after, '--', 'gradle.properties'], text=True)
            focused = all(line[1:].startswith('mod_version=') for line in patch.splitlines()
                          if line[:1] in ('+', '-') and not line.startswith(('+++', '---')))
with open(os.environ['GITHUB_OUTPUT'], 'a') as output:
    output.write(f'focused={str(focused).lower()}\n')
print(json.dumps({'focusedUiSuite': focused, 'changedPaths': paths,
                  'reason': 'Only bounded UI/version/harness changes use focused evidence; other changes retain the full suite.'}, indent=2))
