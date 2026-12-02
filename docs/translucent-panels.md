# Compact translucent Studio panels

Beta.3 confines the Studio and schedule editor to centered panels capped at 420 by
288 logical pixels. The body is lightly tinted (alpha 112/255); headings, feedback,
individual labels and native controls have stronger local backing. The discard
prompt uses a 340 by 132 card. The private preview retains its separate vanilla
chat renderer, with a small locally backed header and no full-screen fill.
All views remain non-pausing and omit vanilla's full-screen menu background.

The shared local coordinates apply equally to painting and actual widget hit
targets. Panel-content wheel input pages the native forms; scrolling the world
outside the panel does not change the page. Compact empty-state text stays above
pagination. Authority, saving, schedule rules, network requests, message rendering
and preview isolation are unchanged.

## Focused hosted verification

The existing verification workflow selects its `panel` job only for the bounded
panel/version/driver paths. It uses the standard free `ubuntu-24.04` runner,
Minecraft 1.21.1, NeoForge 21.1.249 and Java 21. It packages beta.3, retrieves the
existing verified beta.2 artifact, and compares every production class outside
the five panel screen families byte for byte. The driver is a separate source set
and is never packaged in the product.

One real operator connects to a real dedicated loopback server in an approved
disposable world built from vanilla blocks. All Studio actions use the actual
chat entry command, mouse clicks, field keyboard events and wheel handling.
Native fields create five inactive one-off schedules. At 1280x720, GUI scale 2
(640x360 logical) and scale 3 (427x240 logical), the driver captures the schedule
list, scrolled list, rules, next stops, editor, paged editor, messages, private
preview and discard card. It exercises native return, keep-editing and discard.

Original menu-closed captures provide the world baseline. Read-only pixel checks
compare the visible world flanks and the translucent panel body; the fixture
leaves menu blur set to a nonzero value. The fixture waits for vanilla world
brightness/vignette adaptation before capturing that baseline. Geometry checks reject clipped or
overlapping controls and text. The dedicated observer confirms that world ticks
continue, preview emits no announcement, and approved state bytes stay identical
through visual navigation. Normal native fixture stop must exit both processes
successfully. This is not a scheduled shutdown or a host relaunch test.

One named artifact, `Server-Restart-Studio-panel-evidence-<commit>`, contains all
original PNGs, per-capture scenario/run/JAR/hash metadata, logs, read-only results,
package equivalence proof and an index. Server and package checks are headless
and have no screenshot. No worlds, player files, secrets or imported assets are
uploaded. The exact packaged candidate is a separate test-JAR artifact.

Driver-only corrections reuse the already packaged beta.3 bytes from build run
46935547556 (`7c72c4ad4ed4b8bd55db1a44663f3c8606c230e0`, SHA-256
`70384c25a2baf63583829d32af7077fba825fadd42b54f7d5e66fa2f3cfbf6e6`).
The manifest distinguishes that build identity from the actual verification
commit/run. Run 46935547556 built successfully and passed non-panel byte
equivalence, then its visual assertion rejected an unsettled world baseline;
it is not a completed visual pass.

## Compact pointer evidence follow-up

Run 46936177957, test commit `14f002bbe1328eda24d0985eac9aab9fb428f69d`,
passed the full focused panel check on those exact beta.3 bytes, producing 22
original captures. All sampled world flank pixels matched the settled baseline;
panel body world retention was approximately 55.9%. The native paths, geometry,
two private previews, approved state preservation and normal exits passed.

Visual review found ordinary hover tooltips obscuring some compact controls in
that otherwise passing run. A separate bounded follow-up exercises the actual
MouseHandler movement callback, records intentional hover and then pointer
dismissal, and captures unobstructed compact Schedules, Rules and Messages.
It reuses the exact JAR and imports all 22 prior originals without rerunning the
completed full check. The consolidated artifact distinguishes six new pointer
captures from the original 22 by actual run/commit/scope. No image is edited.

Prior green beta.2 UI, offline/timezone/reload and deferral-limit evidence remains
identified by its original candidate and run. It is not repeated or relabeled as
a beta.3 execution. Private full-pack/custom-font compatibility and actual
PufferPanel parity remain unavailable without approved disposable inputs.
