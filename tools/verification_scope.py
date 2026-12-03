#!/usr/bin/env python3
"""Route the narrow UI fix to focused evidence, preserving the full manual suite."""
import json
import os
from pathlib import Path
import subprocess

event = json.loads(Path(os.environ['GITHUB_EVENT_PATH']).read_text())
focused = False
panel = False
package_panel = False
behavior = False
warning = False
access = False
paths = []
if os.environ['GITHUB_EVENT_NAME'] == 'workflow_dispatch':
    access = event.get('inputs', {}).get('suite') == 'access'
    warning = event.get('inputs', {}).get('suite') == 'warning'
    behavior = event.get('inputs', {}).get('suite') == 'behavior'
    focused = event.get('inputs', {}).get('suite') == 'ui'
    panel = event.get('inputs', {}).get('suite') == 'panel'
    package_panel = panel
else:
    before = event.get('before', '')
    after = os.environ['GITHUB_SHA']
    if before and set(before) != {'0'}:
        paths = subprocess.check_output(['git', 'diff', '--name-only', before, after], text=True).splitlines()
        access_allowed = lambda p: p in {
            '.github/workflows/verify.yml', 'tools/verification_scope.py', 'docs/hosted-beta3-access.md',
        } or p.startswith(('src/access/', 'access-verification/', 'tools/access_'))
        access = bool(paths) and any(p.startswith(('src/access/', 'access-verification/', 'tools/access_')) for p in paths) and all(access_allowed(p) for p in paths)
        warning_allowed = lambda p: p in {
            '.github/workflows/verify.yml', 'tools/verification_scope.py', 'docs/hosted-beta3-warning.md',
        } or p.startswith(('src/warning/', 'warning-verification/', 'tools/warning_'))
        warning = not access and bool(paths) and any(p.startswith(('src/warning/', 'warning-verification/', 'tools/warning_')) for p in paths) and all(warning_allowed(p) for p in paths)
        behavior_allowed = lambda p: p in {
            '.github/workflows/beta3-behavior.yml', '.github/workflows/verify.yml',
            'tools/verification_scope.py', 'docs/hosted-beta3-behavior.md',
        } or p.startswith(('src/behavior/', 'behavior-verification/', 'tools/behavior_'))
        behavior = not access and not warning and bool(paths) and all(behavior_allowed(p) for p in paths)
        panel_allowed = lambda p: p in {
            'src/main/java/dev/anya/restartstudio/client/StudioScreen.java',
            'src/main/java/dev/anya/restartstudio/client/StudioPanelScreen.java',
            'src/main/java/dev/anya/restartstudio/client/ScheduleEditScreen.java',
            'src/main/java/dev/anya/restartstudio/client/DiscardDraftScreen.java',
            'src/main/java/dev/anya/restartstudio/client/PrivatePreviewScreen.java',
            'gradle.properties', '.github/workflows/verify.yml', 'tools/verification_scope.py',
            'docs/translucent-panels.md',
        } or p.startswith(('src/panel/', 'panel-verification/', 'tools/panel_'))
        panel = not access and not warning and not behavior and bool(paths) and all(panel_allowed(p) for p in paths)
        if panel and 'gradle.properties' in paths:
            patch = subprocess.check_output(['git', 'diff', '--unified=0', before, after, '--', 'gradle.properties'], text=True)
            panel = all(line[1:].startswith('mod_version=') for line in patch.splitlines()
                        if line[:1] in ('+', '-') and not line.startswith(('+++', '---')))
        package_panel = panel and any(p.startswith('src/main/') or p == 'gradle.properties' for p in paths)
        allowed = lambda p: p in {
            'src/main/java/dev/anya/restartstudio/client/StudioScreen.java',
            'src/main/java/dev/anya/restartstudio/server/StudioService.java',
            'gradle.properties', '.github/workflows/verify.yml', 'tools/verification_scope.py',
            'docs/ui-verification.md',
        } or p.startswith(('src/ui/', 'ui-verification/', 'tools/ui_'))
        focused = not access and not warning and not behavior and not panel and bool(paths) and all(allowed(p) for p in paths)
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
    output.write(f'access={str(access).lower()}\n')
    output.write(f'warning={str(warning).lower()}\n')
    output.write(f'behavior={str(behavior).lower()}\n')
    output.write(f'focused={str(focused).lower()}\n')
    output.write(f'panel={str(panel).lower()}\n')
    output.write(f'package_panel={str(package_panel).lower()}\n')
print(json.dumps({'nativeAccessSuite': access, 'scheduledWarningSuite': warning, 'nativeBehaviorSuite': behavior, 'focusedUiSuite': focused, 'panelSuite': panel, 'packagePanel': package_panel, 'changedPaths': paths,
                  'reason': 'Native behavior-only changes reuse exact beta.3 in the existing workflow. Bounded UI/version/harness changes use focused evidence; other changes retain the full suite. Panel suite also proves all non-panel classes byte-identical to beta.2.'}, indent=2))
