# Focused schedule and preview UI continuation

Candidate `0.1.0-beta.2` changes two product surfaces: truthful save feedback from the approved scheduler state, and a native Messages-tab selector for the draft schedule used by preview. Selection is retained by schedule ID across tab/page/scale changes; deleting the selected schedule falls back to the remaining schedule, and an empty draft uses the existing generic example. The selector does not save or enable anything. A separate row keeps it clear of message fields, pagination and countdown controls at compact scale.

Review of the original captures from [the first focused UI pass](https://github.com/WeepingAngeIs/zServer-Restart-Studio/actions/runs/46834844429) also confirmed stale “Preparing” feedback after returning from preview. The final candidate uses a neutral statement that remains accurate before and after preview; every native return now checks it. That earlier pass tested JAR SHA-256 `7ed3af9c0e688107d3bc106d2b8083dc857417319215d525fb56c1981dfa468d` at commit `bd8cc324387c3bf3c214b78edc18d54cc339cb41`; the next evidence manifest identifies the updated exact candidate separately.

The existing authorized branch and standard free hosted workflow are retained. A small scope job routes only the bounded UI/version/harness changes to focused checks. A change to scheduler/core or other product files continues to use the full workflow; the permitted server-service difference is restricted to the exact save-feedback replacement. Manual full verification remains available. No prior suite is silently represented as testing the new candidate.

## Native test scope

- Build one packaged beta.2 JAR on GitHub and verify its loader-selected file and digest in every actual game process. The new test driver is a separate project and cannot enter the product JAR.
- Real operator client: create two one-off schedules with native input; save inactive; verify exact inactive footer. Use native Messages controls for six private previews: first/second schedule, 300/65/0/1/60/5-second examples, normal/compact GUI, retained selection and draft on return, deletion fallback and an empty-draft example. Reject invalid example values locally.
- Real second non-operator client: remain connected throughout previews and verify zero preview/announcement payloads, unchanged chat/overlays and no Studio-origin or unattributed sound requests. Both clients record every sound request with its source and caller classes. Only background MUSIC requested by Minecraft MusicManager, with its category already muted and no Studio client caller, is excluded from the quietness assertion; it remains in the evidence. The witness is not a simulated player or protocol-only substitute.
- Read-only server observer: compare full persisted-state bytes and approved configuration across the entire preview interval; require no pending work, no template-executed command, and a running server.
- Return through native draft-discard/refresh; prove both approved schedules and original templates remain. Native enabled and disabled Saves must each report the correct resulting state. Finish with normal operator `/stop` and zero process exits.

Original client framebuffer PNGs, reports, safe checkpoints and logs go into one named UI evidence artifact. Headless server assertions explicitly have no screenshots. No world/player files, private inputs or third-party media are uploaded.

## Reuse and limits

Reuse [baseline run 46524178529](https://github.com/WeepingAngeIs/zServer-Restart-Studio/actions/runs/46524178529) and [compatibility run 46810450255](https://github.com/WeepingAngeIs/zServer-Restart-Studio/actions/runs/46810450255), clearly labeled as beta.1 evidence. This focused beta.2 test does not repeat the full scheduler, emoji, mixed-client, process-restart or ServerStopper suites. Those implementations remain unchanged except for the save acknowledgement text.

Target: Minecraft 1.21.1 / NeoForge 21.1.249 / Java 21. No live/TEST/PC launch, panel access, host-supervision claim, paid runner, merge, release or product publication. Full current Unyielding and unavailable custom emoji assets remain outside verified scope.
