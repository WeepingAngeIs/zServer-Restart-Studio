#!/usr/bin/env python3
"""Prepare disposable hosted integration fixtures; does not compile or launch Java.

Run on a standard GitHub-hosted Actions runner:
    python tools/prepare_smoke.py emoji
    python -m http.server 8765 --bind 127.0.0.1 --directory run-fixtures

The missing mode removes only this script's emoji fixture datapack. World data
and Server Restart Studio's persistent settings/occurrence ledger are preserved,
including when --phase restart is used. Never point this at an installed pack.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import struct
import uuid


REPO = Path(__file__).resolve().parents[1]
MARKER = ".restartstudio-disposable-ci"
FIXTURE_NAME = "srs-emoji-fixture"
ALIAS = ":srs_test_fire:"
EMOJIFUL_SHA256 = "5a09713874ceccc50f433c26a50b6a44af8a4d01dd93ee1616f3d6fc32e7bf37"


def offline_uuid(name: str) -> str:
    """Match Minecraft's UUID.nameUUIDFromBytes for an offline player name."""
    digest = hashlib.md5(("OfflinePlayer:" + name).encode("utf-8")).digest()
    return str(uuid.UUID(bytes=digest, version=3))


def ensure_disposable(directory: Path) -> None:
    directory.mkdir(parents=True, exist_ok=True)
    marker = directory / MARKER
    if not marker.exists() and any(directory.iterdir()):
        raise SystemExit(f"Refusing nonempty unmarked directory: {directory}")
    marker.write_text("Disposable GitHub Actions fixture; no live pack.\n", encoding="utf-8")


def write_text(path: Path, content: str, *, replace: bool = False) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    if replace or not path.exists():
        path.write_text(content, encoding="utf-8")


def write_json(path: Path, content: object, *, replace: bool = False) -> None:
    write_text(path, json.dumps(content, indent=2) + "\n", replace=replace)


def _subblocks(data: bytes) -> bytes:
    return b"".join(bytes([len(data[i:i + 255])]) + data[i:i + 255]
                    for i in range(0, len(data), 255)) + b"\x00"


def _gif_lzw(pixels: list[int]) -> bytes:
    """A small legal GIF LZW stream, resetting between pixels for fixed 3-bit codes.

    The fixture is deliberately tiny. Repeated clear codes avoid a dictionary
    implementation or an image-library dependency in the hosted preparation.
    """
    codes = [code for pixel in pixels for code in (4, pixel)] + [5]
    value = 0
    count = 0
    output = bytearray()
    for code in codes:
        value |= code << count
        count += 3
        while count >= 8:
            output.append(value & 255)
            value >>= 8
            count -= 8
    if count:
        output.append(value & 255)
    return b"\x02" + _subblocks(bytes(output))


def original_fire_gif() -> bytes:
    """Original two-frame technical fixture, with no downloaded artwork."""
    shapes = [
        ["0000000000000000", "0000000300000000", "0000003300000000",
         "0000033300000000", "0000032330000000", "0000332230000000",
         "0003322233000000", "0033222223300000", "0032221222330000",
         "0332211122230000", "0322111112230000", "0322111112230000",
         "0032211122330000", "0033222223300000", "0003333333000000",
         "0000000000000000"],
        ["0000000000000000", "0000000030000000", "0000000330000000",
         "0000003330000000", "0000033230000000", "0000332233000000",
         "0003322223000000", "0033222223300000", "0032222122330000",
         "0332221112230000", "0322211112230000", "0322111112230000",
         "0032211122330000", "0033222223300000", "0003333333000000",
         "0000000000000000"],
    ]
    # Transparent black, warm yellow, orange, red; no bright whole-screen flash.
    palette = bytes([0, 0, 0, 255, 204, 92, 242, 124, 40, 192, 55, 30])
    data = bytearray(b"GIF89a" + struct.pack("<HHBBB", 16, 16, 0xF1, 0, 0))
    data.extend(palette)
    data.extend(b"\x21\xff\x0bNETSCAPE2.0\x03\x01\x00\x00\x00")
    for rows in shapes:
        pixels = [int(value) for row in rows for value in row]
        # Restore-to-background disposal, transparent index zero; 200 ms/frame.
        data.extend(b"\x21\xf9\x04\x09" + struct.pack("<H", 20) + b"\x00\x00")
        data.extend(b"\x2c" + struct.pack("<HHHHB", 0, 0, 16, 16, 0))
        data.extend(_gif_lzw(pixels))
    data.extend(b"\x3b")
    return bytes(data)


EMOJI_CONFIG = """[Emojiful]
enabled = true
emoji_selector = true
emoji_autocomplete = true
gifs = true
short_emoji_replacement = true
[Emojiful.EmojiTypes]
twemoji = false
custom = false
datapack = true
[ProfanityFilter]
enabled = false
replacement = ":swear:"
"""

SERVER_PROPERTIES = """# Disposable localhost-only hosted integration server.
online-mode=false
server-ip=127.0.0.1
server-port=25565
enable-rcon=false
enable-query=false
enforce-secure-profile=false
white-list=false
max-players=4
level-name=world
level-type=minecraft:flat
generator-settings={"layers":[{"block":"minecraft:bedrock","height":1},{"block":"minecraft:dirt","height":2},{"block":"minecraft:grass_block","height":1}],"biome":"minecraft:plains"}
view-distance=2
simulation-distance=2
spawn-protection=0
spawn-animals=false
spawn-monsters=false
spawn-npcs=false
difficulty=peaceful
gamemode=creative
allow-flight=true
max-tick-time=0
sync-chunk-writes=true
motd=Disposable Server Restart Studio verification
"""

CLIENT_OPTIONS = """version:3955
onboardAccessibility:false
skipMultiplayerWarning:true
guiScale:3
renderDistance:2
simulationDistance:2
enableVsync:false
maxFps:60
fullscreen:false
autoJump:false
narrator:0
chatVisibility:0
chatOpacity:1.0
gamma:1.0
"""


def prepare(mode: str, phase: str) -> None:
    if os.environ.get("GITHUB_ACTIONS", "").lower() != "true":
        raise SystemExit("This fixture preparation is restricted to disposable GitHub Actions.")
    server = REPO / "run-server"
    client = REPO / "run-client"
    fixtures = REPO / "run-fixtures"
    for folder in (server, client, fixtures):
        ensure_disposable(folder)

    write_text(server / "eula.txt", "eula=true\n")
    write_text(server / "server.properties", SERVER_PROPERTIES)
    write_json(server / "ops.json", [{
        "uuid": offline_uuid("StudioOperator"),
        "name": "StudioOperator",
        "level": 4,
        "bypassesPlayerLimit": True,
    }])
    write_json(server / "whitelist.json", [])
    write_text(client / "options.txt", CLIENT_OPTIONS)
    # Configuring this absent optional mod is harmless in the missing scenario.
    for folder in (server, client):
        write_text(folder / "config" / "emojiful-client.toml", EMOJI_CONFIG)

    gif = original_fire_gif()
    (fixtures / "fire.gif").write_bytes(gif)
    datapack = server / "world" / "datapacks" / FIXTURE_NAME
    if mode == "emoji":
        write_json(datapack / "pack.mcmeta", {
            "pack": {"pack_format": 48, "description": "Disposable original Studio emoji fixture"}
        }, replace=True)
        write_json(datapack / "data" / "srs_fixture" / "recipe" / "fire.json", {
            "type": "emojiful:emoji_recipe",
            "category": "Studio test fixture",
            "name": "srs_test_fire",
            "url": "http://127.0.0.1:8765/fire.gif",
        }, replace=True)
        # This exact cache layout is verified in Emojiful 5.2.4. The recipe still
        # travels through the actual server -> client recipe synchronization.
        cache = client / "emojiful" / "cache" / "srs_test_fire-1"
        cache.parent.mkdir(parents=True, exist_ok=True)
        cache.write_bytes(gif)
    elif datapack.exists():
        # Remove only our named test fixture; never erase the world or SRS state.
        shutil.rmtree(datapack)

    provenance = {
        "mode": mode,
        "phase": phase,
        "serverAddress": "127.0.0.1:25565",
        "operator": {"name": "StudioOperator", "uuid": offline_uuid("StudioOperator")},
        "observer": {"name": "StudioObserver", "uuid": offline_uuid("StudioObserver"), "op": False},
        "alias": ALIAS,
        "fixture": "Original two-frame 16x16 test-only flame; distinct from Unyielding custom assets",
        "gifSha256": hashlib.sha256(gif).hexdigest(),
        "gifSizeBytes": len(gif),
        "frameDelayMilliseconds": 200,
        "emojifulVersion": "5.2.4",
        "emojifulSha256": EMOJIFUL_SHA256,
        "worldAndStudioStatePreserved": True,
    }
    write_json(fixtures / "preparation.json", provenance, replace=True)
    print(json.dumps(provenance, indent=2))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=["emoji", "missing"])
    parser.add_argument("--phase", choices=["initial", "restart"], default="initial")
    arguments = parser.parse_args()
    prepare(arguments.mode, arguments.phase)
