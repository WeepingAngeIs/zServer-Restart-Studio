# Exact beta.3 scheduled warning

This single continuation reuses the exact 114,074-byte
`Server-Restart-Studio-1.21.1-neoforge-0.1.0-beta.3.jar`, SHA-256
`70384c25a2baf63583829d32af7077fba825fadd42b54f7d5e66fa2f3cfbf6e6`, from
product commit `7c72c4ad4ed4b8bd55db1a44663f3c8606c230e0` and packaging run
[46935547556](https://github.com/WeepingAngeIs/zServer-Restart-Studio/actions/runs/46935547556).
The product is never rebuilt or replaced by the test driver. Loaded-file digest,
size, mod version and runtime are checked independently in all three game processes.

Before preparing this check, the repository run inventory had no queued/running
run, no open issue or PR assignment, and no other active agent. The branch head
was `3655e2b00b99651da9f99194a7fd284eb0f0dfc7`. Existing beta.3 behavior run
[46947828097](https://github.com/WeepingAngeIs/zServer-Restart-Studio/actions/runs/46947828097)
used empty warnings and explicitly did not certify scheduled warning timing.
That evidence and its 34 originals are reused unchanged, not executed again.

## Narrow native scenario

Use the existing approved loopback vanilla flat-world fixture on standard free
`ubuntu-24.04` GitHub Actions, with Minecraft 1.21.1, NeoForge 21.1.249 and Java 21.
Gradle 8.14.3 and ModDevGradle 2.0.149 remain pinned as in the passing fixtures.
There is one dedicated server, one real operator client, and one regular client;
both clients load the exact packaged beta.3. No optional/private mod or asset input
is added. The existing `verify.yml` routes warning-only changes only to this job.

1. The operator opens `/restartstudio`, uses native fields to set one 60-second
   warning, creates one future UTC one-off, and clicks **Save & apply**. Keep the
   production normal warning and fallback templates completely unchanged.
2. Both clients return/remain in the actual world. Observe the ordinary packaged
   announcement handler and the actual vanilla `ChatComponent`: exactly one message
   per intended recipient, with gold `[Server]`, yellow `Stopping in 1m 0s.` and
   the white literal synthetic reason. Verify no preview, duplicate or screen change.
3. Independently read the server's durable warning ledger and live scheduler.
   Require its actual recorded warning time in `[due - 60000, due - 59000)` ms,
   within the configured 60-second countdown second. Record exact offsets rather
   than claiming zero scheduling/network delay. Each real receipt must be within
   two seconds of the threshold. No clock injection, sink override or direct
   control packets are used.
4. After both original warning captures, the operator reopens Studio and clicks
   **Cancel this run**. Require exactly one durable `CANCELLED` occurrence with at
   least 30 seconds remaining before its former stop. Observe ten seconds with
   unchanged state and one chat message per client, then use final native `/stop`
   solely for normal fixture cleanup. Require normal save/lifecycle and zero exits.

The runner independently aborts a failed fixture if cancellation is not proven
before the final 20-second safety window. Such cleanup is a failed test, never
scheduled stop/restart evidence. No server or client is restarted in this check.

## Evidence

One named `Server-Restart-Studio-beta3-warning-<test commit>` artifact retains five
unmodified original framebuffers from this same connected test, each annotated
with its actual run, scenario and exact JAR, plus disk/timing proofs, native input
and recipient records, process logs and a complete SHA-256 index. It also preserves
the 34 earlier originals with their actual run/scope provenance. Server timing,
disk and lifecycle assertions are headless logs/results with no screenshot; this
is not a separate visual demo. No world/player save, private assets or secrets are
included in the artifact.

Only this warning gap is covered. Prior native save/defer/cancel, panel/private
preview, offline/timezone/reload and boundary matrices are not rerun. There is no
new scheduled-shutdown, mixed-client, full-pack or custom-emoji claim. Real
PufferPanel/host integration is unavailable without an approved fixture. No TEST,
live or PC changes, new publication, paid runner, deployment, merge or release.

## Verified result — reuse this exact evidence

Run [47001925759](https://github.com/WeepingAngeIs/zServer-Restart-Studio/actions/runs/47001925759)
passed on test commit `bebaf0a310a443496e64eff432264bce15bf7690`, first attempt.
Only the warning job ran; behavior, UI, panel and full verification were skipped.
The three processes independently loaded the unchanged beta.3 digest above on
Minecraft 1.21.1, NeoForge 21.1.249 and Java 21.0.13.1+2-LTS.

- Server warning ledger: 235 ms after the configured 60-second threshold, with
  displayed countdown `1m 0s`. The maximum observed server poll gap was 59 ms.
- Regular recipient receipt: 246 ms after threshold; operator: 256 ms. Exactly
  one ordinary announcement and one actual vanilla chat message per recipient,
  with the original gold/yellow/white style and no preview.
- Native cancellation: persisted 56,316 ms before the former stop deadline,
  followed by 10.0466 seconds / 201 world ticks of unchanged cancelled state.
- No scheduled stop or restart. Final operator `/stop` performed normal fixture
  cleanup; all dimensions saved and all three game processes exited zero.

Original consolidated [artifact 15670966347](https://github.com/WeepingAngeIs/zServer-Restart-Studio/actions/runs/47001925759/artifacts/15670966347):
`Server-Restart-Studio-beta3-warning-bebaf0a310a443496e64eff432264bce15bf7690`,
10,414,852 bytes, ZIP SHA-256
`714f00369063311e1aa11b9324f358909574e60025d9c52830676e5331df5017`.
It contains five new original captures and 34 reused captures retaining their
actual scopes/runs. All 129 indexed files and 39 image hashes were verified after
download; all 95 reused artifact files match the previously harvested originals.
Real PufferPanel and full-pack parity remain outside this result.
