# Exact beta.3 native scheduler behavior

This focused continuation uses the already packaged **beta.3** JAR, 114,074 bytes,
SHA-256 `70384c25a2baf63583829d32af7077fba825fadd42b54f7d5e66fa2f3cfbf6e6`,
from product commit `7c72c4ad4ed4b8bd55db1a44663f3c8606c230e0` and build run
[46935547556](https://github.com/WeepingAngeIs/zServer-Restart-Studio/actions/runs/46935547556).
That run packaged the JAR but failed its initial visual baseline check. The exact
bytes subsequently passed connected panel runs
[46936177957](https://github.com/WeepingAngeIs/zServer-Restart-Studio/actions/runs/46936177957)
and [46938882963](https://github.com/WeepingAngeIs/zServer-Restart-Studio/actions/runs/46938882963).
Those passing visual/preview cases are reused, not rerun here.

The focused job is routed through the existing `verify.yml` workflow. Changes
limited to this driver and its routing select only that job; full, UI and panel
jobs are skipped. The unused standalone trigger is removed.

## Narrow behavior gap

A fresh dedicated fixture and real connected operator load the identical packaged
beta.3, Minecraft 1.21.1, NeoForge 21.1.249 and Java 21. The test driver is separate
from the product; no production class is compiled or replaced. A source-equivalence
gate also refuses to claim coverage if production sources differ from the JAR's
build commit.

1. Open `/restartstudio` through actual chat and Enter. Use native fields and page
   buttons to create one future UTC one-off, with warnings empty, one allowed
   minute/action of deferral and cancellation allowed. Click **Save & apply** with
   the scheduler enabled. Verify the actual reply, displayed feedback, live engine
   and on-disk settings/occurrence all agree.
2. Use **Next stops**, type one minute and click **Defer this run**. Check a precise
   60,000 ms deadline increase, one minute/action, stable identity and unchanged
   approved configuration/revision, independently in the reply and state file.
3. Click **Cancel this run**. Check empty pending state, exactly one `CANCELLED`
   history entry and the consumed occurrence cursor, with unchanged enabled config.
4. Keep the same server/client alive past both original and deferred deadlines,
   using real elapsed time. Require unchanged cancelled state, continued world
   ticks, a healthy active scheduler, no announcement/preview and no stop. Native
   **Refresh** must still show no pending run. Then use fixture `/stop` and require
   both game processes to exit normally with code zero.

The server observer only reads scheduler state. Its exchange-file writes are test
coordination and evidence, never configuration. This test does not inject clock
values, mutate the engine directly or send control packets outside the native UI.

## Evidence and limits

One `Server-Restart-Studio-beta3-behavior-<harness commit>` artifact contains six
new original framebuffers, exact runtime/JAR provenance, native input records,
before/after disk proofs, deadline observation and process logs. It also retains
the 28 previous panel captures unchanged with their actual original runs and
scopes. Server and package checks are headless: logs/results and **no screenshot**.
These client captures are from the connected behavior test, not a visual demo.

This closes the beta.3 native save/defer/cancel evidence gap only. The earlier
beta.2 offline/timezone/reload and deferral-boundary matrices retain their own
identities. No warning-timing, permission matrix, restart, full-pack, custom emoji
or scheduled-shutdown claim is added. Final fixture `/stop` is not host relaunch.
Actual PufferPanel integration remains unavailable without an approved fixture.
Only the existing authorized branch, standard free Ubuntu GitHub-hosted runner and
approved disposable vanilla fixture are used. No TEST/live/PC changes, private
inputs, deployment, merge, release or new exposure.
