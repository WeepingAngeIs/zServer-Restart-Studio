# Real offline deadline and configured-zone persistence

This continuation tests an unverified combination on the **unchanged** green beta.2 JAR, SHA-256 `9714823652a16895a932879319809e328ba3cc46d422f25e701679596101c51a`, 111,985 bytes, from [build run 46835673669](https://github.com/WeepingAngeIs/zServer-Restart-Studio/actions/runs/46835673669), source commit `2ce40d01e4f31e0cdec1e7a56807d41e54483867`. Production is not rebuilt. Existing preview, basic persistence, ServerStopper and deterministic clock/DST checks are referenced instead of rerun.

## New meaningful coverage

1. A real operator client opens `/restartstudio` and uses native fields/buttons to set the explicit fixture schedule zone **Asia/Kathmandu**. It creates a one-off, daily, weekly (one chosen weekday), and a second one-off at the same real future local minute. Empty warnings keep the test quiet.
2. The operator defers the second one-off by ten minutes, then uses native `/stop` before the original deadline. The independent server observer only reads approved memory, durable scheduler state and lifecycle events.
3. Both game processes remain exited until the real original deadline plus 35 seconds. No fake clock, system-clock change, scheduler-state edit or engine mutation is used by the observer/orchestrator.
4. A distinct dedicated-server JVM starts with **Pacific/Auckland** as its default timezone instead of the first JVM's **Pacific/Honolulu**. The stored schedule zone remains Asia/Kathmandu; the actual connected client uses UTC. These are deliberate fixture zones, not live configuration.
5. Startup must record exactly three `MISSED_OFFLINE` identities, skip the expired one-off, advance daily and weekly runs by their respective local day/week, and retain the still-future deferred occurrence with its identity and counters unchanged even though its original deadline passed.
6. Actual native reload/reopen and a ten-second connected observation must preserve that reconciled result without duplicate history, revived work, announcements or catch-up shutdown. Both phases finish through native `/stop` and normal zero exits.

Every game process verifies the NeoForge owning JAR file, exact digest and version. The test project is independent of production. All compilation and game execution is restricted to the standard free hosted workflow in the existing authorized branch.

## Evidence and unavailable host parity

One named `Server-Restart-Studio-scheduler-edges-<harness commit>` artifact contains original framebuffer captures, individual scenario/commit/run/JAR provenance, logs and safe scheduler checkpoints. Headless server and downtime assertions have results/logs **and no screenshot**. The actual client screenshots belong to the same test phases, not a separate visual demo. No world/player files, private inputs or third-party assets are uploaded.

There is **no approved disposable PufferPanel or actual host-supervision fixture** in this repository. Explicit test-process launch establishes application restart behavior only; actual host parity and relaunch remain unavailable. No live host, TEST, owner's PC, paid runner, merge, install or release is used. This test does not claim full Unyielding or live DST-transition parity.
