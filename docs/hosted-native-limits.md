# Native deferral boundary check

This focused continuation retrieves the exact **beta.2** JAR from [build run 46835673669](https://github.com/WeepingAngeIs/zServer-Restart-Studio/actions/runs/46835673669), product source `2ce40d01e4f31e0cdec1e7a56807d41e54483867`. It requires 111,985 bytes and SHA-256 `9714823652a16895a932879319809e328ba3cc46d422f25e701679596101c51a`; it never rebuilds production. The dedicated server and rendered client both verify the actual loader-selected packaged file, Minecraft 1.21.1, NeoForge 21.1.249 and Java 21.

## Uncovered native behavior

Earlier tests covered valid deferral and persistence, and unit tests covered a minute budget. This check exercises actual native rejection feedback and recovery with both limits independently binding. It uses the approved disposable free Ubuntu/Xvfb/Mesa fixture and no optional mods or new external inputs.

An actual connected fixture operator opens `/restartstudio` through chat and Enter. Native fields/buttons create two future one-offs in UTC, disable warnings for this focused check, and approve **three cumulative minutes / two actions per occurrence**.

| Request | Occurrence | Requested minutes | Expected result | Resulting minutes / actions |
| --- | --- | ---: | --- | --- |
| 1 | Minute budget | 2 | Accept | 2 / 1 |
| 2 | Minute budget | 2 | Reject: one minute remains; one action still available | 2 / 1 |
| 3 | Minute budget | 1 | Accept exact remainder; rejected request consumed no action | 3 / 2 |
| 4 | Action count | 1 | Accept | 1 / 1 |
| 5 | Action count | 1 | Accept | 2 / 2 |
| 6 | Action count | 1 | Reject: action cap reached even though one minute still fits | 2 / 2 |

Every request uses the actual Next stops field and button. The client requires a new authoritative response, correct rendered footer/error/waiting state, exact deadline/counter delta, stable identities and config revision, and an unchanged other occurrence. A separate read-only server observer checkpoints durable state before each click, then compares the full semantic state after the response with live engine state. Only the ordinary high-water time cursor is excluded from equality. No scheduler method mutates state in the observer; exchange files contain test coordination/evidence only.

The client then uses native `/stop`; both processes must exit normally with code zero. This is fixture completion, not a new scheduled-shutdown or relaunch claim. No reload, restart, offline wait, clock shift, warning timing or preview test is repeated.

## Evidence and limits

One `Server-Restart-Studio-native-limits-<harness commit>` artifact contains eight original framebuffer captures (approved rules, six outcomes, normal disconnect), scenario labels, exact JAR/source/harness/run provenance, logs and before/after proofs. Server assertions are headless and have **no screenshot**. Client captures come from the same real test, not a separate visual demo. The artifact excludes world/player files, secrets and private assets.

The successful [offline/timezone/reload run 46849152805](https://github.com/WeepingAngeIs/zServer-Restart-Studio/actions/runs/46849152805) and prior UI evidence are reused. Only changes under the new native-limit driver/workflow paths trigger this job. Actual host/PufferPanel behavior remains unavailable and out of scope without an approved disposable fixture. No live/TEST/PC access, paid runner, product installation, merge or release is performed.
