# Focused compatibility continuation

This workflow closes only open compatibility gates for the existing test JAR. It does not rebuild the product or repeat the prior green suite.

## Frozen target and prior evidence

- Repository/branch: `WeepingAngeIs/zServer-Restart-Studio`, `codex/server-restart-studio`.
- Minecraft 1.21.1, NeoForge 21.1.249, Java 21.
- Production source: `5cc28b4fb07372bc7cfdee0e5b83d88a028e841c`.
- Production JAR: `Server-Restart-Studio-1.21.1-neoforge-0.1.0-beta.1.jar`, 111,151 bytes.
- SHA-256: `cb2030ec9c1900fbcdbc8ca3c1efaf8e26f36f6bc55debed3834d0bde9bd83f2`.
- [Prior green run](https://github.com/WeepingAngeIs/zServer-Restart-Studio/actions/runs/46524178529): 26 unit tests and 31 original screenshots. Existing preview, emoji/fallback, permissions, mixed-client, scheduler and clean-stop coverage is reused.

The separate `compatibility/` Gradle project compiles only the new disposable driver. The product is a file dependency downloaded from the exact prior Actions artifact. Each game process verifies the loader-selected owning file, regular JAR identity, version and frozen SHA-256. Neither production source directories nor the old mutation-based smoke harness are loaded.

## Native operator protocol

1. An actual connected client opens the production Studio by submitting `/restartstudio` through native chat and Enter. Native fields/buttons approve a future UTC one-off, warnings `3600,60`, maximum 15 deferred minutes and two actions.
2. After one actual warning, native Next stops controls defer that occurrence by seven minutes. Actual `/restartstudio reload` must acknowledge success. Full approved config, occurrence ID, original/effective due and deferral counters remain equal. The independent read-only observer also checks the nonempty warning ledger.
3. The operator submits vanilla `/stop`. The server's normal stopping/stopped lifecycle, final disk readback and process exit are recorded. The harness starts a distinct server JVM over the same disposable world; a new real client rejoins and opens the Studio through the same command. The deferred occurrence, configuration and warning history must survive without warning replay.
4. Only after that proof, the native editor prepares a separate near-future one-off for coexistence. A third dedicated process loads exact ServerStopper 1.0.5. Native enabled Save and re-enable must be rejected. Existing enabled work remains blocked across its warning thresholds and deadline plus eight seconds, with no Studio announcement or stop. Native disable is tested only after the independent deadline checkpoint completes.

The disposable operator is level 4 because vanilla `/stop` requires it. The Studio itself requires level 2; earlier permission cases remain baseline evidence. Client inputs use native screen event handlers, not direct Studio mutation packets. The server observer does not call mutation, clock, save or shutdown methods.

## Exact ServerStopper input

- [Official project](https://www.curseforge.com/minecraft/mc-mods/server-stopper), author guardian_606.
- [Official file 8128426](https://www.curseforge.com/minecraft/mc-mods/server-stopper/files/8128426), version 1.0.5, 8,470 bytes.
- SHA-256: `64c15c896bbcd7b8634fe27de8d1084d4095d9532d1fac455f4c8c2f6a320fac`.

The project page permits adding the mod to a server modpack. It otherwise states All Rights Reserved; this workflow claims only ordinary unmodified disposable server use, not a source license or redistribution right. The JAR is downloaded directly into the ephemeral runner, omitted from evidence, and never uploaded in a Gradle cache. A download/hash/metadata failure records an unavailable exact input; it does not substitute a version or fake mod ID.

The inspected binary registers SERVER config under `serverstopper-server.toml` and uses the quoted category `["Server Stop Settings"]`. The fixture sets one stop approximately six hours away and empty warnings, with explicit JVM UTC. The observer checks the actual loaded public ConfigValues, owning JAR and hash. These are fixture settings; live timezone/config and the live binary hash are not inferred. No import is proposed.

## Evidence and limits

The workflow uploads one named artifact, `Server-Restart-Studio-open-gates-<harness-commit>`. It includes original framebuffer PNGs, per-phase client/server reports, native input/command records, semantic persistence checkpoints, process results and logs. The manifest distinguishes the harness commit/run from the unchanged product commit/JAR. Headless server assertions have logs/results and explicitly no screenshots. No world/player data, third-party JAR, private dependency, cache or resource-pack asset is uploaded.

The workflow runs on a standard free GitHub-hosted Ubuntu runner and a marked localhost-only disposable fixture. It does not access a live server, Windows TEST, panel or owner's PC. Its explicit launch of a new JVM verifies application persistence; it is not PufferPanel relaunch evidence. No paid runner, merge, release or new product publication is involved. CU Server Fixes is not hosted in this workflow; any private input audit remains separate. Full current Unyielding runtime compatibility and host supervision remain outside this fixture's verified scope.
