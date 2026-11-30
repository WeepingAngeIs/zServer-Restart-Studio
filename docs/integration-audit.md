# Unyielding integration audit

Audit date: 2026-11-30. This is a read-only inspection of supplied pack files,
uploaded logs/configuration, and the upstream Emojiful implementation. Nothing
in this audit changes an installed mod, server configuration, world, or panel.

## Evidence and provenance

| Input | Finding | SHA-256 where original bytes were accessible |
| --- | --- | --- |
| `Cobblemon Unyielding-1.0.15.zip` | Manifest targets Minecraft 1.21.1 and `neoforge-21.1.249`. | `a8675046c89baef05428269218160e121f1452e7bf6c7ce07f1cb1b171dcc27e` |
| Pack `manifest.json` | Emojiful CurseForge project 284324, file 8411168, required. | `86df698dfa4367147b4149df00c97c3e892495209bee967023863b14a1341271` |
| Pack `overrides/config/emojiful-client.toml` | Rendering, GIFs, custom emojis and datapack emojis enabled. Twemoji and profanity filter disabled. | `d50402f326389452a6ed579d9436251e872cedbab6b8f94f74299b3e2a137822` |
| Uploaded client `latest(4).log` | Loads `Emojiful-Neoforge-1.21-5.2.4-all.jar`, mod ID `emojiful`, version 5.2.4. | `c2dc32dcb549c868de5bab01eb3a93ad5ba535c5cce733964b3e9db1e68e3816` |
| Uploaded server `debug(3).log`, 2026-11-30 | Loads `serverstopper-1.0.5.jar`, `cu-server-fixes-1.0.3.jar`, and a custom datapack named `unyield-emoji`. | Original bytes not copied; inspected through the supplied file text. |
| Uploaded `serverstopper-server(1).toml`, 2026-10-24 | Stops at 09:00 and 21:00, warnings at 3600, 600, 300, 60 and 10 seconds. No timezone field. | Original bytes not copied; inspected through the supplied file text. |

The November 30 server log explicitly says that ServerStopper's current server
time was 21:06 and its configured stop times were `[09:00, 21:00]`. This agrees
with the October 24 uploaded configuration. It does **not** establish the JVM's
IANA timezone, UTC offset, daylight-saving policy, or the current panel settings.

An earlier generated file also named `serverstopper-server.toml` contains 04:00
and 16:00 and a different table name. It is not the chosen source for an import.
An October 18 log records 08:00/20:00; it is historical and likewise must not
override the November evidence.

## Actual emoji integration

The inspected pack uses **Emojiful 5.2.4**, rather than a dependency named
EmojiCraft. The user's existing Discord/custom-emoji setup is retained.

The exact distribution can be fetched for disposable CI verification from:

- [CurseForge file 8411168](https://www.curseforge.com/minecraft/mc-mods/emojiful/files/8411168)
- [Curse Maven binary](https://www.cursemaven.com/curse/maven/emojiful-284324/8411168/emojiful-284324-8411168.jar)

Verified bytes: 259,509; SHA-256
`5a09713874ceccc50f433c26a50b6a44af8a4d01dd93ee1616f3d6fc32e7bf37`;
SHA-1 `b5b72bf9a052e7c47f3be7081eec56447e9d2136`.
Its manifest identifies Implementation-Version 5.2.4. The `all` distribution
embeds `yamlbeans-1.17.jar`; its declared external requirements are Minecraft
and NeoForge.

The matching upstream implementation is commit
[`46343c17918b55f0e42cd2048304009f3d938df3`](https://github.com/InnovativeOnlineIndustries/Emojiful/tree/46343c17918b55f0e42cd2048304009f3d938df3).
The current `1.21` branch already declares 5.2.5, so reading its moving head
would not establish the pack's exact behavior.

### Rendering and aliases

Emojiful's `FontRendererMixin` and `ComponentRenderUtilsMixin` process ordinary
Minecraft text/components, including styled components wrapped into chat
lines. Its `CommonClass.onRecipesUpdated` reads actual `emojiful:emoji_recipe`
recipes and registers each custom name as `:<name>:`. A custom emoji recipe has
`category`, `name`, `url`, and `type` fields. That syntax comes from the upstream
serializer and supplied example, not a guessed EmojiCraft format.

Server Restart Studio can therefore send safe literal styled chat components
and use the same rendering path for private preview. It does not need to bundle
Emojiful, implement its renderer, access Discord, or generate a bot. The optional
adapter must remain client-only and fail to readable text if the integration is
absent or incompatible.

Useful exact 5.2.4 reflection surfaces for optional readiness checks are:

- `com.hrznstudio.emojiful.Constants.EMOJI_LIST`.
- Each emoji's public `strings`, `frames`, and `finishedLoading` fields.
- `com.hrznstudio.emojiful.platform.Services.CONFIG`, implementing
  `IConfigHelper.renderEmoji()` and `loadGifEmojis()`.
- `Emoji.checkLoad()` requests a missing asset; it must be used from the client
  thread and must not be called on a dedicated server.

The error/no-signal texture is `emojiful:textures/gui/26d4.png`; the loading
texture is `emojiful:textures/gui/26a0.png`. Presence of an alias alone does not
prove its image is ready. A ready emoji has completed loading, nonempty valid
frames, and no loading/error sentinel. Rendering being disabled also requires
fallback. GIF animation depends on the client's `gifs` setting; a client may
choose a still image.

### Animated assets actually established

The upstream custom catalog at commit
[`e33f32d18cdc6c5d5411511c9d9349a291a5ad21`](https://github.com/InnovativeOnlineIndustries/emojiful-assets/tree/e33f32d18cdc6c5d5411511c9d9349a291a5ad21)
includes these aliases:

| Alias | Upstream asset | Verified scope |
| --- | --- | --- |
| `:bongocat:` | `assets/discord/bongocat.gif` | An actual supported animated custom emoji; 128 by 128, two frames, each 50 ms. |
| `:catjam:` | `assets/discord/catjam.gif` | Listed as a GIF in upstream `Discord.yml`. |
| `:scyes:` | `assets/discord/scyes.gif` | Listed as a GIF in upstream `Discord.yml`. |
| `:fire:` | `assets/Travel & Places/fire.png` | The upstream asset is static; an animated fire cannot be claimed from this alias. |
| Pikachu | No matching upstream asset identified | Requires the real custom datapack/alias to establish support. |

The tiny [official bongocat GIF](https://raw.githubusercontent.com/InnovativeOnlineIndustries/emojiful-assets/e33f32d18cdc6c5d5411511c9d9349a291a5ad21/assets/discord/bongocat.gif)
is 5,133 bytes, SHA-256
`f6b0b4256a3b03b134976566ea5d4b6bf5ac474fa6ca77a6dd3f41a401609939`.
It may be downloaded by CI without bundling it in the mod. Exact 5.2.4 uses
`emojiful/cache/<name>-<version>` and prefixes catalog names with `custom_`, so
this asset's cache name is `custom_bongocat-1`.

The active **`unyield-emoji` datapack was identified by name in the server log,
but its contents and referenced assets were not supplied in the inspected
client pack or found among accessible uploaded files**. Its exact fire/Pikachu
aliases, GIF contents, and current URLs remain unverified. The mod must discover
eligible installed aliases at runtime and provide text when they are missing.

### Disposable CI fixture option

A deterministic integration check can use an original, test-only two-frame GIF
and a real Emojiful recipe named `srs_test_fire`. The recipe's asset can be
served over loopback HTTP in the disposable GitHub runner, or seeded into that
test client's 5.2.4 cache. `custom=false` and `twemoji=false` remove catalog
network dependence while `datapack=true`, `gifs=true` exercise the actual
datapack/rendering path. This fixture belongs only to test inputs, never to the
production JAR or an existing server.

The test should verify synchronized recipe registration, a discovered alias,
completed loading, at least two distinct frame resources, the styled
announcement in chat, and private preview through the same rendering path.
Use a separate absent/disabled-integration case to verify plain-text fallback.
A test fixture establishes integration behavior; it cannot certify an
unavailable real-server asset.

## CU Server Fixes overlap

The supplied November 30 log verifies **CU Server Fixes 1.0.3**, mod ID
`cuserverfixes`. It reports two non-restart behaviors that must be preserved:

- NeoOrigins origin announcements and `/originchange`.
- The Simply More 1.3.0_alpha Mimi-cry crash fix.

No accessible `cu-server-fixes-1.0.3.jar`, source archive, or exact configuration
was found in the supplied files or current workspaces. The uploaded log does
not identify an exact restart option or prove that a restart feature is enabled.
Therefore the audit **cannot certify its restart overlap or name a safe toggle**
from the evidence available. Do not remove CU Server Fixes, invent a setting,
or alter its other behavior. Obtain its exact JAR/source and config for that
remaining audit before an eventual cutover.

## One-scheduler cutover and rollback

This is documentation for a future authorized installation, not an instruction
to modify the live server during the build.

1. Keep Server Restart Studio inactive while checking the current ServerStopper
   config and the server JVM timezone. Record the actual timezone in the Studio;
   do not infer it from Anya's location, chat timezone, or the runner timezone.
2. Obtain and audit CU Server Fixes' exact restart behavior. Retain all unrelated
   fixes and origin features. Identify every active scheduler, including the
   host's own timed jobs, before deciding which component owns shutdown timing.
3. Copy only the verified schedule/warning/template values into an inactive
   Studio draft. Review next occurrence in the chosen timezone and use private
   preview, including each desired custom emoji and its fallback.
4. In one planned maintenance change, remove the ServerStopper JAR from that
   server's loaded mod set, preserving its JAR and recorded configuration for
   rollback. Studio conservatively blocks activation and scheduled ticks while
   the `serverstopper` mod ID is present, even if someone has emptied its stop
   times. For any restart feature in CU Server Fixes, use only its audited
   scheduler-specific mechanism and retain the mod's other features. Then
   activate Studio. There must be one owner for scheduled shutdown timing.
   Merely installing a second scheduler does not constitute a cutover.
5. Check normal save/stop and host supervision in a disposable copy first.
   Server Restart Studio stops Minecraft; PufferPanel or the host relaunches it
   only if separately configured. No panel credentials or remote execution are
   part of this mod.
6. For rollback, deactivate Studio first, preserve its state/settings, then
   restore the recorded prior scheduler JAR and configuration in the next
   planned maintenance start. Do not re-enable both schedulers at once. Keep
   all unrelated CU Server Fixes behavior intact.

The build task makes no live/TEST installation, panel change, scheduler
disablement, default-branch merge, release, or publication.

## Limits of this audit

Confirmed: pack loader/version, exact Emojiful artifact and source version,
client emoji settings, actual alias/rendering mechanism, supported upstream
animated GIFs, ServerStopper version/times, presence of a custom emoji datapack,
CU Server Fixes version and logged unrelated features.

Not confirmed: live JVM timezone, current host supervision, contents of
`unyield-emoji`, actual animated fire/Pikachu aliases/assets, exact CU Server
Fixes restart implementation/configuration, full-pack runtime compatibility.
Runtime test claims belong in the build's verification report and must identify
the precise disposable server/client combination used.

## Normal-save semantics and guard limits

Static inspection of the official Minecraft 1.21.1 server distribution was used
to check the save contract. The binary's Mojang SHA-1 is
`59353fb40c36d304f2035d51e7d6e6baa98dc05c`; the official server mappings SHA-1 is
`03f8985492bda0afc0898465341eb0acef35f570`. Sources are Mojang's
[server binary](https://piston-data.mojang.com/v1/objects/59353fb40c36d304f2035d51e7d6e6baa98dc05c/server.jar)
and [official names/method mappings](https://piston-data.mojang.com/v1/objects/03f8985492bda0afc0898465341eb0acef35f570/server.txt).
This was inspection of class bytes, not a local build or server/client run.

`MinecraftServer.saveEverything(false, true, true)` saves players and calls
`saveAllChunks`. Its boolean indicates that at least one level was visited by
the save loop; it is **not an aggregate success result**. Vanilla also swallows
some failures after logging them:

| Save operation | Observed failure reporting |
| --- | --- |
| Player data | `PlayerDataStorage.save` catches the exception and logs WARN. |
| Saved data | `SavedData.save` catches the exception and logs ERROR. |
| `level.dat` | `LevelStorageAccess` catches the exception and logs ERROR. |
| Chunk storage | `IOWorker` logs ERROR when storing a chunk fails, and WARN when synchronization fails. |

The vanilla forced flush calls `IOWorker.synchronize(true).join()`. The normal
chunk failure callback also reports through `MinecraftServer` at ERROR level.
Observing WARN or higher during the synchronous forced flush therefore covers
more of vanilla's failure reporting than relying on the return boolean or an
exception alone.

The mod conservatively refuses its scheduled stop if a warning/error is
observed during that save window. An unrelated concurrent warning can also
refuse the stop; unattended shutdown deliberately favors keeping the server
running. No force-kill fallback is provided.

This guard cannot certify arbitrary mods that swallow errors without logging,
write asynchronously outside Minecraft's forced flush, change logger routing,
or fail during a later host/filesystem event. The subsequent ordinary Minecraft
shutdown has its own final-save/close phase. The mod does not replace that path
or promise transactional persistence across every installed mod. Hosted tests
must verify clean exit plus refusal for swallowed WARN/ERROR save failures and
report the actual scope exercised.
