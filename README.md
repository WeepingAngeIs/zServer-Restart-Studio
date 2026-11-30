# Server Restart Studio

An original, standalone Minecraft **1.21.1 / NeoForge 21.1.249 / Java 21** mod for operator-managed shutdown schedules and quiet chat announcements. This is a test branch, not a release. It replaces ServerStopper's scheduling role when an administrator later performs an approved cutover.

## Operator workflow

Install the same test JAR on the server and on an operator's client to use the Studio. Open `/restartstudio` with operator level 2 or above. The normal workflow uses the native in-game screens, not a config editor:

1. Add daily, weekly, or dated one-off schedules. Set an explicit IANA time zone and local clock time.
2. Choose warning intervals, maximum total deferral and deferral count, and whether cancellation is allowed.
3. Write a quiet message and a readable fallback. Preview an example countdown privately, including a zero-second final message.
4. Enable scheduling in the draft and **Save & apply** to approve it on the server.

Fresh installations have no schedules and are **inactive**. Drafts and previews never activate it. Every read/mutation is checked on the server; stale revisions cannot overwrite another administrator's work. Ordinary clients may join without the companion and receive plain system-chat announcements. Opening the Studio or private preview requires the client companion.

## Messages and emoji

Messages support literal Unicode, `&0`–`&f` colors, `&#RRGGBB`, bold/italic/underline/strikethrough and reset. Obfuscated text, JSON click events, links, commands, title/actionbar overlays, world particles, pings and audio are not generated. Placeholders are `{remaining}`, `{seconds}`, `{time}`, `{reason}`, and `{schedule}`; substitution occurs once. Limits bound schedules, expanded messages, network requests and request rate.

The private preview uses a separate **vanilla ChatComponent**, the same styling builder and the same font/Emojiful checks as announcements. It does not write to live chat history. It returns only to the requesting operator and has no stop or broadcast path. The UI uses silent buttons.

The supplied Unyielding pack contains **Emojiful 5.2.4**. Optional support inspects that installed renderer and its actual loaded aliases/assets; it does not bundle or require Emojiful. Missing/disabled/unloaded emoji or missing font glyphs select readable fallback. Clients without this companion receive the configured fallback as simple ASCII system chat. An unrecognized font/resource-pack bridge is not claimed as supported.

The server log lists a custom `unyield-emoji` datapack, absent from the supplied client pack. Its fire/Pikachu aliases and animation cannot be promised. Hosted testing uses an **original, test-only animated fire GIF** through the actual Emojiful 5.2.4 datapack and chat path. It is not the private Unyielding asset and is not bundled in the delivered JAR. See [the integration audit](docs/integration-audit.md).

## Scheduling behavior

| Situation | Behavior |
|---|---|
| Daily/weekly | Wall-clock time in the explicitly chosen zone |
| Spring DST gap | Nonexistent occurrence is skipped |
| Autumn DST overlap | Earlier offset once; repeated wall-clock hour does not duplicate it |
| Server offline at deadline | Expired work is missed, never an immediate catch-up stop |
| Tick/forward clock gap over 60 seconds | Already-due occurrences are skipped |
| Deadline over 30 seconds late | Skipped rather than an unexpected catch-up stop |
| Clock backwards | Wait for durable high-water time |
| Simultaneous deadlines | Consume all due identities; one shutdown request |
| Cancel | Consume selected occurrence; recurring schedule retains later dates |
| Defer | Keep identity; obey total-minute and count limits |
| Template edit | Preserve current deferral and warning history |
| Reload/restart | Keep settings, consumed work, cancellations and deferrals |
| Persistence failure | Inhibit scheduling; no fail-open shutdown |

Warning crossings coalesce instead of replaying a burst. Occurrence identities and warnings are persisted before effects. An interrupted shutdown attempt needs explicit operator recovery. Settings use atomic replacement and flush-to-disk; corrupt state is preserved and inhibits scheduling.

## Save, stop, and host supervision

The mod requests a **stop**. It never starts a JVM, runs shell commands, calls a panel, stores panel credentials, or promises a restart. PufferPanel or another host can relaunch only if supervision is independently configured.

The server thread first calls Minecraft's normal `saveEverything(false, true, true)`, including player data and flushed chunk IO. Because Minecraft sometimes swallows save failures into logs, the guard vetoes a stop on **WARN or ERROR during that save window**, a false return, or an exception. After successful save it delivers the final chat and calls `halt(false)` for normal shutdown. There is no production force-kill or stop timeout.

An unrelated warning in the same save window can conservatively veto a stop. Arbitrary mods that hide asynchronous save errors, or custom logging configurations bypassing the root logger, cannot be universally verified. Hosted tests inject swallowed WARN/ERROR logs through a real level-save event and verify vetoes; this is distinct from a real filesystem failure. Successful save/clean exit is checked with a world sentinel after a second server process starts.

## Persistence, cutover, and recovery

Approved settings and occurrence history live together at `<world>/serverrestartstudio/state.json`. Back it up with the world. The Studio remains the standard editing path. `/restartstudio status` is a read-only summary; `/restartstudio reload` explicitly recovers after reviewing a fault. Applying settings also recovers without erasing consumed identities.

Scheduling is blocked while ServerStopper is loaded; this mod does not alter its files. A later approved cutover must remove the old scheduler from the loaded set while keeping a rollback copy. Existing 09:00/21:00 times have **not** been imported because the server zone is unconfirmed. CU Server Fixes' unrelated origin and Mimi-cry fixes must remain; its restart overlap is not verified from source. See the audit for provenance, cutover and rollback.

## Hosted verification and evidence

The workflow uses the standard public-repository `ubuntu-24.04` GitHub-hosted runner and Java 21. No local compilation, game launch or test execution is part of this work.

- JUnit scheduler checks: timing, DST, missed/duplicate work, cancellation, deferral, persistence, malformed state, save refusal and stale edits.
- Disposable dedicated server: fresh inactivity, denied handlers, swallowed-save vetoes, normal flush, actual timed stop, clean exit and cross-process persistence.
- Real Xvfb/Mesa clients: native Studio/preview with and without Emojiful, revoked-operator packets, GUI scales, normal chat and scheduled countdowns.
- A separate client without this mod: mixed-client join, plain-chat fallback and companion-install guidance.

Original PNGs, scenario manifests and logs are consolidated in `Server-Restart-Studio-evidence-<commit>`. The index identifies scenario, tested commit, exact built JAR hash and Actions run. Headless tests have logs/results **and no screenshot**. Dedicated servers and companion clients load the exact packaged production JAR inside NeoForge's hosted development launcher, with a separate test driver. Each process verifies its actual loader-selected JAR path and SHA-256 against the deliverable. The companion-free client has no Studio JAR; its paired server performs the same artifact check. Full Unyielding, private custom emoji assets and panel supervision are outside the verified fixture scope.

No live/TEST install, default-branch merge, release or publication is performed by the workflow. MIT license; copyright 2026 anya6666. No ServerStopper code or third-party emoji artwork is bundled.
