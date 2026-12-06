# PikiNote

A lightweight, standalone **Paper 1.21.11** plugin that reads Note Block Studio (`.nbs`) files directly and plays a sequential Christmas music playlist **independently for every online player** using exclusively vanilla Minecraft Note Block sound events.

- **Zero external dependencies** — no NoteBox, no NoteBlockAPI, no resource packs, no client mods.
- **Vanilla client compatible** — works out of the box with standard Minecraft 1.21.11 Java Edition clients.
- **Strictly per-player playback** — no global broadcasts, no world-wide sounds, no shared playback timer or playlist position.
- **Built for public hub servers** — async config/NBS parsing off the main thread, sparse frame scheduling that skips empty ticks, Paper `EntityScheduler` lifecycle safety, and clean teardown on disconnect, reload, and shutdown.

---

## Playlist Assets

No `.nbs` files are bundled inside the plugin JAR or extracted automatically on startup, so PikiNote can be used year-round with any playlist. Copy your desired `.nbs` files manually into `plugins/PikiNote/songs/` and list them in `plugins/PikiNote/config.yml`.

The three pre-existing arrangements remain untouched in the repository root for reference:

| # | File | Title | Format | Tempo | Time Sig | Notes | Duration |
|---|------|-------|--------|-------|----------|-------|----------|
| 1 | `jingle_bells_starlight.nbs` | Jingle Bells - Starlight | OpenNBS v5 | 10.00 TPS | 4/4 | 150 | 25.7 s (ticks 0–256) |
| 2 | `We-Wish-You-A-Merry-Christmas.nbs` | We Wish You a Merry Christmas | OpenNBS v5 | 10.00 TPS | 3/4 | 131 | 19.3 s (ticks 0–192) |
| 3 | `Deck-The-Halls.nbs` | Deck the Halls | OpenNBS v5 | 10.00 TPS | 4/4 | 177 | 26.5 s (ticks 0–264) |

Each player loops indefinitely through:

```text
Jingle Bells - Starlight → We Wish You a Merry Christmas → Deck the Halls → repeat
```

The original `.nbs` files in the repository root remain untouched:

| File | SHA-256 |
|------|---------|
| `jingle_bells_starlight.nbs` | `a9c1b0e849550d4c5ff16426e791eddb32febb60497868dcef58535785c08738` |
| `We-Wish-You-A-Merry-Christmas.nbs` | `7283355c000d749f778cd6ec29dd6a275b8012e3a0b72fd64bcc3f1618d4bf8b` |
| `Deck-The-Halls.nbs` | `e2f46d60747b69549f296261fa0e995fb1cd56f4e5bd169ccdfaf55d8d5f98e6` |

---

## Requirements

- **Server:** Paper **1.21.11** (API version `1.21.11`)
- **Java:** Java **21** (e.g. Eclipse Temurin 21)
- **Clients:** Ordinary vanilla Minecraft **1.21.11** clients (no mods or resource packs required)

---

## Installation

1. Build `PikiNote-1.0.0.jar` (see [Building from Source](#building-from-source)) or grab the compiled JAR artifact.
2. Copy `PikiNote-1.0.0.jar` into your Paper 1.21.11 server's `plugins/` folder.
3. Start (or restart) the server.

On first startup, PikiNote automatically creates `plugins/PikiNote/config.yml` and an empty `plugins/PikiNote/songs/` directory — no manual folder creation is required, and no song files are copied automatically:

```text
plugins/
└── PikiNote/
    ├── config.yml
    └── songs/          # Created empty — place your .nbs files here
```

Place your `.nbs` files in `plugins/PikiNote/songs/`, update `playlist` in `plugins/PikiNote/config.yml` if needed, and run `/pikinote reload`. Missing tracks referenced in `config.yml` are reported cleanly without crashing.

---

## Configuration (`plugins/PikiNote/config.yml`)

```yaml
# Automatically start the playlist when a player joins the server.
auto-play-on-join: true

# Master playback volume multiplier (range: 0.0 to 2.0, default: 1.0).
# Each NBS file's layer volumes and per-note velocities are preserved and multiplied by this value.
volume: 1.0

# Delay in Minecraft server ticks (20 ticks = 1 second) after joining before the first note plays.
# Default: 10 ticks (0.5 seconds) so clients finish login transition cleanly. Set to 0 for no delay.
join-delay-ticks: 10

# Optional pause in Minecraft server ticks (20 ticks = 1 second) between consecutive songs.
# Default: 0 (transitions directly after the song's final NBS tick, preserving exact song duration).
song-gap-ticks: 0

# Vanilla Minecraft sound slider category used for player-targeted playback.
# Valid options: MASTER, MUSIC, RECORDS, WEATHER, BLOCKS, HOSTILE, NEUTRAL, PLAYERS, AMBIENT, VOICE, UI
# RECORDS maps to the "Jukebox/Note Blocks" slider in vanilla Minecraft settings.
sound-category: RECORDS

# Transpose notes outside Minecraft's vanilla 2-octave range (NBS keys 33-57, F#3-F#5) by octaves
# so they remain in key on vanilla clients without resource packs.
transpose-out-of-range-notes: true

# Sequential playlist order (filenames located inside plugins/PikiNote/songs/).
# Repeats indefinitely: track 1 -> track 2 -> track 3 -> track 1 -> ...
# Place your own .nbs files in plugins/PikiNote/songs/, list their filenames below,
# and run /pikinote reload to load them without restarting the server.
# Wrap filenames containing special YAML characters (such as ': ', '#', '[', or quotes) in double quotes.
# Example:
# playlist:
#   - first_track.nbs
#   - "Artist: Second Track.nbs"
playlist: []
```

### Configuration Reference

| Key | Type | Default | Description |
|-----|------|---------|-------------|
| `auto-play-on-join` | boolean | `true` | Starts each joining player's own playlist from track 1, tick 0. When set to `false` and reloaded, all active sessions stop cleanly. |
| `volume` | float (`0.0`–`2.0`) | `1.0` | Master volume multiplier applied on top of each note's `(layer_volume / 100) * (note_velocity / 100)`. Values outside `0.0`–`2.0` are clamped with a console warning. |
| `join-delay-ticks` | integer (`>= 0`) | `10` | Delay in server ticks (20 ticks = 1 s) after join before track 1, tick 0 fires. Playback always begins at exact NBS tick 0 regardless of delay. |
| `song-gap-ticks` | integer (`>= 0`) | `0` | Optional silent pause in server ticks between consecutive songs. `0` preserves exact NBS song duration without extra gap. |
| `sound-category` | string | `RECORDS` | Minecraft sound slider category (`RECORDS` = Jukebox/Note Blocks). Unrecognized names fall back to `RECORDS` with a console warning. |
| `transpose-out-of-range-notes` | boolean | `true` | Octave-folds keys outside vanilla `33..57` (`F#3`–`F#5`) into `[0.5, 2.0]` pitch range to preserve pitch class instead of clamping. |
| `playlist` | list of strings | `[]` (auto-discover) | Leave `[]` to automatically load all valid `.nbs` files in `plugins/PikiNote/songs/` in alphabetical order. Otherwise specify ordered `.nbs` filenames to play strictly in that order (if zero configured entries exist on disk while `.nbs` files exist in `songs/`, PikiNote falls back to auto-loading `songs/` with a warning). Path traversal (`..` segments, absolute paths, escaping symlinks) is rejected. |

---

## Commands & Permissions

PikiNote provides four administrative subcommands (no player controls, no region system):

| Command | Permission | Description |
|---------|------------|-------------|
| `/pikinote reload` | `pikinote.admin` | Asynchronously reloads `config.yml` and `.nbs` files, validates every track, reports `[OK]` / `[FAIL]` / `[WARN]` per track, clears any active global pause, resumes preserved player sessions (or restarts cleanly during normal reload) without duplicates. |
| `/pikinote info` | `pikinote.admin` | Displays plugin version, Paper/Minecraft compatibility info, loaded/failed song counts, playlist order with tempos and durations, active/paused player sessions, and playback status. |
| `/pikinote stop` | `pikinote.admin` | Globally pauses music playback for every online player while preserving playback progress, cancels all scheduled playback tasks, silences ringing note-block sounds, and prevents joining or reconnecting players from hearing music until `/pikinote reload` is executed or the server restarts. Does not disable the plugin or modify `.nbs` files. |
| `/pikinote playlist` | `pikinote.admin` | Opens the in-game double-chest GUI for managing the global playlist order, adding valid `.nbs` files from `plugins/PikiNote/songs/`, removing tracks (without deleting files), paginating large lists, and saving to `config.yml` without restarting. |

| Permission | Default | Description |
|------------|---------|-------------|
| `pikinote.admin` | `op` | Grants access to `/pikinote reload`, `/pikinote info`, `/pikinote stop`, and `/pikinote playlist` (including tab completion). Assign this permission node to staff ranks via your permissions plugin if desired. Unauthorized players receive a clear permission error. |

### Playlist GUI Controls (`/pikinote playlist`)

- **Playlist Editor view:** Shows all draft tracks with `#1`, `#2`, `#3` position badges and stack counts (45 per page).
  - **Left-Click:** Move track up (`#n` → `#n-1`)
  - **Right-Click:** Move track down (`#n` → `#n+1`)
  - **Shift + Left-Click:** Move track to top (`#1`)
  - **Shift + Right-Click** (or **Q / Drop**): Remove track from playlist *(never deletes the `.nbs` file on disk)*
  - **Chest (Slot 47):** Open **Add Songs** browser | **Orange Dye (Slot 48):** Clear draft playlist
- **Add Songs view:** Shows only valid, loadable `.nbs` files from `plugins/PikiNote/songs/` (malformed files are summarized on the Info book in slot 49). Songs already in the playlist glow (`BOOK`, gold `[In Playlist]` badge + position numbers); unadded songs appear as plain `PAPER`.
  - **Left-Click:** Add song to end | **Shift + Left-Click:** Add song at `#1` | **Right-Click / Q:** Remove from playlist
  - **Comparator (Slot 48):** Toggle between all valid songs and only songs not yet in the playlist
- **Shared actions:** **Arrows (Slots 45/53)** paginate | **Red Concrete (Slot 50)** / `Esc` discards unsaved changes | **Emerald Block (Slot 51)** saves atomically to `config.yml` (preserving `volume` and all other settings) and updates global playback without clearing `/pikinote stop` global pause.

---

## Architecture & NBS Engine Details

- **Independent Per-Player Sessions (`PlaybackManager`, `PlayerSession`):**
  - Every online player owns a dedicated `PlayerSession` keyed by `UUID` with its own `songIndex`, `nextFrameIndex`, and `songElapsedServerTicks`.
  - Scheduled exclusively through Paper's per-entity `Player#getScheduler()` (`EntityScheduler`). At most **one** scheduled task exists per online player at any instant.
  - Empty NBS ticks are omitted from pre-baked `TickFrame` lists so silent spans trigger zero wake-ups. All simultaneous notes on a tick play within a single wake-up.
  - Reloads use a monotonic `generation` counter so overlapping async reloads can never apply stale state or leave duplicate scheduled tasks.
  - Disconnects (`PlayerQuitEvent`), unexpected entity retirements (`EntityScheduler` `retired` callback), duplicate joins, reloads, and plugin shutdown (`onDisable`) all cancel tasks idempotently and use two-argument `ConcurrentHashMap#remove(key, session)` so a retired old session can never remove a freshly reconnected session.

- **Player-Targeted Sound Playback (`PaperSoundSink`):**
  - Centered notes call `player.playSound(player, sound, category, volume, pitch)` so music follows the player seamlessly while moving around a hub.
  - Stereo-panned notes (OpenNBS `0` = 2 blocks left, `100` = center, `200` = 2 blocks right) calculate a lateral offset from the player's eye location and yaw and call `player.playSound(offsetLocation, sound, category, volume, pitch)`.
  - `World#playSound` and global broadcasts are never used anywhere in the plugin.

- **NBS Binary Parser (`NbsParser`):**
  - Supports Classic NBS (`v0`) and OpenNBS (`v1`–`v6`) in little-endian encoding, respecting each file's tempo (`tempoHundredths / 100.0` ticks/sec), time signature, note ticks, layers, layer lock/solo flags (`0` unlocked, `1` muted, `2` solo), layer volumes, note velocities, combined stereo panning, fine pitch detune (cents), loop metadata, and optional layers/custom-instrument sections.
  - Maps all 16 vanilla NBS instrument IDs (`0`–`15`) to their exact Minecraft 1.21.11 `org.bukkit.Sound.BLOCK_NOTE_BLOCK_*` events:
    - `0` Harp, `1` Bass, `2` Basedrum, `3` Snare, `4` Hat, `5` Guitar, `6` Flute, `7` Bell, `8` Chime, `9` Xylophone, `10` Iron Xylophone, `11` Cow Bell, `12` Didgeridoo, `13` Bit, `14` Banjo, `15` Pling.
  - Custom instruments (and OpenNBS v6 copper trumpet IDs `16`–`19`, which do not exist in Minecraft 1.21.11) are skipped safely with a single load-time warning rather than crashing or spamming the console.
  - Guards against empty files, truncated streams, negative/out-of-bounds string lengths, non-positive tempos, oversized files (> 16 MiB), and unsupported format versions.

- **Tempo Timing (`TickSchedule`):**
  - Maps each NBS tick directly from song start via `Math.round((nbsTick * 2000.0) / tempoHundredths)` against Minecraft's 20 TPS server tick clock, preventing cumulative rounding drift on fractional tempos (e.g. 12.25 TPS).
  - For the three approved 10.00 TPS songs, every NBS tick maps to an exact integer multiple of 2 server ticks (100 ms).
  - Plays `0..lastTickInclusive` so final tonic chords stored at `tick == headerSongLength` (ticks 256, 192, and 264 in the bundled files) are always played in full.

---

## Building from Source

Requires **JDK 21** and internet access to fetch `io.papermc.paper:paper-api:1.21.11-R0.1-SNAPSHOT` (PaperMC Maven repo) and JUnit 5 (Maven Central):

```bash
./gradlew clean check build
```

Compiled plugin JAR output:

```text
build/libs/PikiNote-1.0.0.jar
```

Run automated tests only:

```bash
./gradlew test
```

---

## Automated Tests

The JUnit 5 test suite under `src/test/java/dev/pikinote/` covers:

- `NbsParserTest` — parsing all three real repo `.nbs` files, SHA-256 preservation, confirming no `.nbs` files are bundled in plugin resources, Classic v0 and OpenNBS v1–v6 compatibility, layer lock/solo/muted filtering, and malformed/truncated/unsupported files.
- `InstrumentAndPitchTest` — all 16 vanilla NBS instrument mappings, reflection check against Paper 1.21.11 `org.bukkit.Sound` constants, sound category fallback, vanilla 2-octave pitch conversion, fine pitch cents, out-of-range octave transposition vs clamping, volume gain, and stereo panning yaw projection.
- `TickScheduleTest` — exact tick calculations for integer tempos, zero-drift fractional tempos (e.g. 12.25 TPS), fast tempos (> 20 TPS), approved song end ticks, and empty-song safety floor.
- `PlaybackEngineTest` — full sequential playback and indefinite looping across all three real arrangements, tick-0 start with join delay, simultaneous notes in a single wake-up, skipping empty ticks, optional song gaps, 3 independent concurrent players on different songs/positions without cross-player interference, disconnect/retire/duplicate-join/shutdown cleanup, reload without duplicate sessions, and stale reload generation rejection.
- `PlaylistLoaderAndConfigTest` — automatic creation of an empty `songs/` directory on first run without extracting any songs, graceful reporting of missing tracks, loading/playing manually placed `.nbs` files, missing/corrupt/wrong-extension/path-traversal error handling, warnings on custom instruments, duplicate-entry parse caching, and YAML config validation/clamping.
- `PikiNoteCommandTest` — `pikinote.admin` permission enforcement, strict `reload`/`info` subcommand surface and tab completion, `/pikinote info` output fields, and `/pikinote reload` success/warning/failure reporting.
- `PluginMetadataTest` — processed `plugin.yml` name, expanded version, main class, `api-version: 1.21.11`, zero external dependencies, single `/pikinote` command, and `pikinote.admin` default `op`.
- `PaperSoundSinkTest` — early-exit guards skipping packet emission for offline players or zero effective volume.

---

## Limitations & Runtime Notes

- **Sub-50 ms tick quantization:** Playback uses Paper's 20 TPS `EntityScheduler` (`50 ms` server ticks) for strict thread safety with zero drift over long songs. All three bundled songs run at `10.00 TPS` (`100 ms` per NBS tick = exactly 2 server ticks), so their timing is exact. Custom `.nbs` songs with tempos not dividing `20 TPS` evenly (e.g. `12.25 TPS`) are rounded to the nearest `50 ms` server tick without cumulative drift.
- **Custom / post-1.21.11 instruments:** Because PikiNote targets vanilla Minecraft 1.21.11 clients without resource packs, custom instrument audio files and OpenNBS v6 copper trumpet IDs (`16`–`19`) are skipped with a warning on load.
- **Per-song NBS loop header:** OpenNBS v4+ loop metadata is parsed and stored on `NbsHeader`, while playlist playback plays each song once through and advances sequentially through the configured playlist indefinitely so a single-song infinite loop header cannot block later playlist tracks.
- **Live server testing:** Automated JUnit 5 tests verify parsing, math, playback scheduling, concurrency/reload behavior, config loading, and command handling; live in-game audio verification should be performed on an actual Paper 1.21.11 server with a vanilla Minecraft 1.21.11 client.
