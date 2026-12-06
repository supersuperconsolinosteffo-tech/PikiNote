package dev.pikinote.playback;

import dev.pikinote.nbs.PlayableNote;
import dev.pikinote.paper.PaperConfigReader;
import dev.pikinote.testutil.NbsTestWriter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class PlaylistLoaderAndConfigTest {

    private static InputStream openBundled(String resourcePath) {
        return PlaylistLoaderAndConfigTest.class.getClassLoader().getResourceAsStream(resourcePath);
    }

    @Test
    void createsEmptySongsDirectoryOnFirstRunAndLoadsManuallyPlacedSongs(@TempDir Path tempDir) throws Exception {
        Path songsDir = tempDir.resolve("songs");
        assertTrue(Files.notExists(songsDir));

        // First startup creates plugins/PikiNote/songs/ and leaves it completely empty,
        // with zero hardcoded original song filenames and zero spurious failures.
        assertTrue(PluginConfig.DEFAULT_PLAYLIST.isEmpty(), "Default playlist must not hardcode original bundled filenames");
        PlaylistSnapshot first = PlaylistLoader.load(1L, PluginConfig.defaults(), songsDir);
        assertTrue(Files.isDirectory(songsDir));
        try (Stream<Path> entries = Files.list(songsDir)) {
            assertEquals(0L, entries.count(), "songs/ directory must remain empty on first run");
        }
        assertTrue(first.installedDefaults().isEmpty());
        assertEquals(0, first.loadedCount());
        assertEquals(0, first.failedCount());
        assertTrue(first.results().isEmpty());

        // PlaybackManager handles an empty loaded playlist gracefully without crashing.
        PlaybackManager manager = new PlaybackManager();
        long gen1 = manager.nextReloadGeneration();
        PlaylistSnapshot snap1 = PlaylistLoader.load(gen1, PluginConfig.defaults(), songsDir);
        assertTrue(manager.applyReloadSnapshot(snap1, List.of()));
        assertEquals(0, manager.activeSessionCount());
        try (Stream<Path> entries = Files.list(songsDir)) {
            assertEquals(0L, entries.count(), "subsequent load must not copy or restore any bundled songs");
        }

        // Manually placing .nbs files in songs/ works with the existing playlist and playback system.
        byte[] trackA = new NbsTestWriter().name("Summer Track A").addNote(0, 0, 7, 45).toBytes();
        byte[] trackB = new NbsTestWriter().name("Summer Track B").addNote(0, 0, 15, 50).toBytes();
        Files.write(songsDir.resolve("track_a.nbs"), trackA);
        Files.write(songsDir.resolve("track_b.nbs"), trackB);

        PluginConfig customCfg = new PluginConfig(
                true, 1.0f, 0L, 0L, "RECORDS", true,
                List.of("track_a.nbs", "track_b.nbs")
        );
        long gen2 = manager.nextReloadGeneration();
        PlaylistSnapshot loaded = PlaylistLoader.load(gen2, customCfg, songsDir);
        assertTrue(loaded.installedDefaults().isEmpty());
        assertEquals(2, loaded.loadedCount());
        assertEquals(0, loaded.failedCount());
        assertEquals("Summer Track A", loaded.loadedSongs().get(0).displayName());
        assertEquals("Summer Track B", loaded.loadedSongs().get(1).displayName());
        assertArrayEquals(trackA, Files.readAllBytes(songsDir.resolve("track_a.nbs")));

        // Verify a player joining plays the manually placed song cleanly.
        assertTrue(manager.applyReloadSnapshot(loaded, List.of()));
        UUID playerId = UUID.randomUUID();
        List<PlayableNote> played = new ArrayList<>();
        List<Runnable> pendingTasks = new ArrayList<>();
        PlayerTarget target = new PlayerTarget(
                playerId,
                new SoundSink() {
                    @Override
                    public UUID playerId() {
                        return playerId;
                    }

                    @Override
                    public boolean isOnline() {
                        return true;
                    }

                    @Override
                    public void playNote(PlayableNote note, float masterVolume) {
                        played.add(note);
                    }
                },
                (delayTicks, task, onRetired) -> {
                    pendingTasks.add(task);
                    return new ScheduledHandle() {
                        private boolean cancelled;

                        @Override
                        public void cancel() {
                            cancelled = true;
                        }

                        @Override
                        public boolean isCancelled() {
                            return cancelled;
                        }
                    };
                }
        );

        assertTrue(manager.handlePlayerJoin(target));
        assertEquals(1, manager.activeSessionCount());
        assertFalse(pendingTasks.isEmpty());
        pendingTasks.get(0).run();
        assertEquals(1, played.size());
        manager.stopAll();
    }

    @Test
    void reportsMissingMalformedUnsafeAndWrongExtensionFilesWhileLoadingValidOnes(@TempDir Path tempDir) throws Exception {
        Path songsDir = tempDir.resolve("songs");
        Files.createDirectories(songsDir);

        byte[] valid = new NbsTestWriter().name("Good Song").addNote(0, 0, 0, 45).toBytes();
        byte[] withCustom = new NbsTestWriter()
                .version(5)
                .vanillaInstruments(16)
                .name("Mixed Song")
                .addNote(0, 0, 0, 45)
                .addNote(4, 0, 16, 45)
                .toBytes();
        Files.write(songsDir.resolve("good.nbs"), valid);
        Files.write(songsDir.resolve("mixed.nbs"), withCustom);
        Files.writeString(songsDir.resolve("corrupt.nbs"), "not binary nbs");
        Files.writeString(songsDir.resolve("notes.txt"), "wrong extension");
        Files.createDirectories(songsDir.resolve("folder.nbs"));

        PluginConfig cfg = new PluginConfig(
                true,
                1.0f,
                10L,
                0L,
                "RECORDS",
                true,
                List.of(
                        "good.nbs",
                        "missing.nbs",
                        "corrupt.nbs",
                        "notes.txt",
                        "folder.nbs",
                        "../escape.nbs",
                        "/abs/path.nbs",
                        "   ",
                        "mixed.nbs",
                        "good.nbs" // duplicate entry hits parse cache
                )
        );

        PlaylistSnapshot snap = PlaylistLoader.load(1L, cfg, songsDir);
        assertEquals(3, snap.loadedCount()); // good, mixed, good
        assertEquals(7, snap.failedCount());
        assertEquals(10, snap.results().size());

        assertTrue(snap.results().get(0).loaded());
        assertFalse(snap.results().get(1).loaded());
        assertFalse(snap.results().get(2).loaded());
        assertTrue(snap.results().get(2).errorMessage().contains("Malformed"));
        assertFalse(snap.results().get(3).loaded());
        assertTrue(snap.results().get(3).errorMessage().contains(".nbs"));
        assertFalse(snap.results().get(4).loaded());
        assertFalse(snap.results().get(5).loaded());
        assertTrue(snap.results().get(5).errorMessage().toLowerCase().contains("traversal"));
        assertFalse(snap.results().get(6).loaded());
        assertFalse(snap.results().get(7).loaded());
        assertTrue(snap.results().get(8).loaded());
        assertFalse(snap.results().get(8).warnings().isEmpty());
        assertSame(snap.results().get(0).song(), snap.results().get(9).song());
    }

    @Test
    void readsBundledConfigAndClampsInvalidValuesSafely(@TempDir Path tempDir) throws Exception {
        // Bundled default config.yml
        Path defaultCfgFile = tempDir.resolve("default-config.yml");
        try (InputStream in = openBundled("config.yml")) {
            assertNotNull(in);
            Files.copy(in, defaultCfgFile);
        }
        PluginConfig defaults = PaperConfigReader.read(defaultCfgFile, null);
        assertTrue(defaults.autoPlayOnJoin());
        assertEquals(1.0f, defaults.volume(), 1e-6f);
        assertEquals(10L, defaults.joinDelayTicks());
        assertEquals(0L, defaults.songGapTicks());
        assertEquals("RECORDS", defaults.soundCategory());
        assertTrue(defaults.transposeOutOfRangeNotes());
        assertEquals(List.of(), defaults.playlist());
        assertEquals(PluginConfig.DEFAULT_PLAYLIST, defaults.playlist());

        // Clamping out-of-range values
        Path weirdCfgFile = tempDir.resolve("weird-config.yml");
        Files.writeString(weirdCfgFile, """
                auto-play-on-join: false
                volume: 99.5
                join-delay-ticks: -15
                song-gap-ticks: -5
                sound-category: BOGUS
                transpose-out-of-range-notes: false
                playlist:
                  - custom_two.nbs
                  - custom_one.nbs
                """, StandardCharsets.UTF_8);
        PluginConfig clamped = PaperConfigReader.read(weirdCfgFile, null);
        assertFalse(clamped.autoPlayOnJoin());
        assertEquals(2.0f, clamped.volume(), 1e-6f);
        assertEquals(0L, clamped.joinDelayTicks());
        assertEquals(0L, clamped.songGapTicks());
        assertEquals("RECORDS", clamped.soundCategory());
        assertFalse(clamped.transposeOutOfRangeNotes());
        assertEquals(List.of("custom_two.nbs", "custom_one.nbs"), clamped.playlist());

        // Negative volume clamps to 0.0
        Path negVol = tempDir.resolve("neg-vol.yml");
        Files.writeString(negVol, "volume: -3.0\n", StandardCharsets.UTF_8);
        assertEquals(0.0f, PaperConfigReader.read(negVol, null).volume(), 1e-6f);

        // Broken YAML reports diagnostic issue and falls back to empty playlist (never original bundled filenames)
        Path broken = tempDir.resolve("broken.yml");
        Files.writeString(broken, "playlist: [unclosed\n  :\n", StandardCharsets.UTF_8);
        PaperConfigReader.ReadResult brokenResult = PaperConfigReader.readWithDiagnostics(broken, null);
        assertEquals(PluginConfig.defaults(), brokenResult.config());
        assertTrue(brokenResult.config().playlist().isEmpty());
        assertFalse(brokenResult.issues().isEmpty());
        assertTrue(brokenResult.issues().get(0).contains("Failed to parse config.yml"));
    }

    @Test
    void handlesBomInvalidEncodingBlankPlaylistScalarPlaylistAndUnquotedColonsWithoutHardcodedFallback(@TempDir Path tempDir) throws Exception {
        // UTF-8 BOM prefix is stripped cleanly
        Path bomCfg = tempDir.resolve("bom.yml");
        Files.writeString(bomCfg, "\uFEFFplaylist:\n  - alpha.nbs\n  - beta.nbs\n", StandardCharsets.UTF_8);
        PaperConfigReader.ReadResult bomRes = PaperConfigReader.readWithDiagnostics(bomCfg, null);
        assertTrue(bomRes.issues().isEmpty());
        assertEquals(List.of("alpha.nbs", "beta.nbs"), bomRes.config().playlist());

        // Blank playlist: (YAML null) yields empty list, never hardcoded Christmas songs
        Path blankPlaylist = tempDir.resolve("blank.yml");
        Files.writeString(blankPlaylist, "playlist:\n  # - commented_out.nbs\n", StandardCharsets.UTF_8);
        PaperConfigReader.ReadResult blankRes = PaperConfigReader.readWithDiagnostics(blankPlaylist, null);
        assertTrue(blankRes.issues().isEmpty());
        assertTrue(blankRes.config().playlist().isEmpty());

        // Omitted playlist key yields empty list
        Path omittedPlaylist = tempDir.resolve("omitted.yml");
        Files.writeString(omittedPlaylist, "volume: 0.9\n", StandardCharsets.UTF_8);
        PaperConfigReader.ReadResult omittedRes = PaperConfigReader.readWithDiagnostics(omittedPlaylist, null);
        assertTrue(omittedRes.issues().isEmpty());
        assertTrue(omittedRes.config().playlist().isEmpty());

        // Non-list scalar playlist yields diagnostic issue + empty list
        Path scalarPlaylist = tempDir.resolve("scalar.yml");
        Files.writeString(scalarPlaylist, "playlist: single_song.nbs\n", StandardCharsets.UTF_8);
        PaperConfigReader.ReadResult scalarRes = PaperConfigReader.readWithDiagnostics(scalarPlaylist, null);
        assertTrue(scalarRes.config().playlist().isEmpty());
        assertTrue(scalarRes.issues().stream().anyMatch(s -> s.contains("not a YAML list")));

        // Unquoted colon parsed by YAML as a mapping surfaces quote guidance
        Path colonPlaylist = tempDir.resolve("colon.yml");
        Files.writeString(colonPlaylist, "playlist:\n  - Composer: Theme.nbs\n", StandardCharsets.UTF_8);
        PaperConfigReader.ReadResult colonRes = PaperConfigReader.readWithDiagnostics(colonPlaylist, null);
        assertTrue(colonRes.issues().stream().anyMatch(s -> s.contains("double quotes")));

        // Invalid UTF-8 bytes report explicit UTF-8 diagnostic and empty playlist
        Path badEncoding = tempDir.resolve("bad-utf8.yml");
        Files.write(badEncoding, new byte[] {'p', 'l', 'a', 'y', 'l', 'i', 's', 't', ':', '\n', ' ', ' ', '-', ' ', (byte) 0xE8, '.', 'n', 'b', 's'});
        PaperConfigReader.ReadResult encRes = PaperConfigReader.readWithDiagnostics(badEncoding, null);
        assertTrue(encRes.config().playlist().isEmpty());
        assertTrue(encRes.issues().stream().anyMatch(s -> s.contains("UTF-8")));
    }

    @Test
    void supportsEllipsisFilenamesCaseInsensitiveLookupSubdirectoriesAndRejectsAmbiguityOrEscapingSymlinks(@TempDir Path tempDir) throws Exception {
        Path songsDir = tempDir.resolve("songs");
        Path subDir = songsDir.resolve("Ambient");
        Files.createDirectories(subDir);

        byte[] songBytes = new NbsTestWriter().name("Custom Track").addNote(0, 0, 7, 45).toBytes();
        Files.write(songsDir.resolve("Wait... What.nbs"), songBytes);
        Files.write(songsDir.resolve("Summer-Vibes.NBS"), songBytes);
        Files.write(subDir.resolve("Rainy Day.nbs"), songBytes);

        // Outside file targeted by symlink inside songs/
        Path outside = tempDir.resolve("secret.nbs");
        Files.write(outside, songBytes);
        Path symlink = songsDir.resolve("escape_link.nbs");
        boolean createdSymlink = false;
        try {
            Files.createSymbolicLink(symlink, outside);
            createdSymlink = true;
        } catch (UnsupportedOperationException | SecurityException | java.io.IOException ignored) {
            // Skip symlink assertion only on filesystems without symlink support.
        }

        List<String> entries = new ArrayList<>(List.of(
                "Wait... What.nbs",
                "summer-vibes.nbs",
                "ambient/rainy day.nbs",
                "songs/Summer-Vibes.NBS",
                "sub\\..\\..\\escape.nbs",
                "C:\\Windows\\song.nbs"
        ));
        if (createdSymlink) {
            entries.add("escape_link.nbs");
        }

        PluginConfig cfg = new PluginConfig(true, 1.0f, 0L, 0L, "RECORDS", true, entries);
        PlaylistSnapshot snap = PlaylistLoader.load(1L, cfg, songsDir);

        assertEquals(3, snap.loadedCount());
        assertTrue(snap.results().get(0).loaded());
        assertTrue(snap.results().get(0).warnings().isEmpty());

        // Case-insensitive matches succeed and emit clear disk-casing warnings
        assertTrue(snap.results().get(1).loaded());
        assertTrue(snap.results().get(1).warnings().stream().anyMatch(w -> w.contains("Summer-Vibes.NBS")));
        assertTrue(snap.results().get(2).loaded());
        assertEquals("Ambient/Rainy Day.nbs", snap.results().get(2).song().fileName());
        assertTrue(snap.results().get(2).warnings().stream().anyMatch(w -> w.contains("Ambient/Rainy Day.nbs")));

        // Leading 'songs/' prefix provides actionable hint
        assertFalse(snap.results().get(3).loaded());
        assertTrue(snap.results().get(3).errorMessage().contains("songs/"));

        // Windows traversal and drive prefix are rejected
        assertFalse(snap.results().get(4).loaded());
        assertTrue(snap.results().get(4).errorMessage().toLowerCase().contains("traversal"));
        assertFalse(snap.results().get(5).loaded());
        assertTrue(snap.results().get(5).errorMessage().toLowerCase().contains("traversal"));

        if (createdSymlink) {
            assertFalse(snap.results().get(6).loaded());
            assertTrue(snap.results().get(6).errorMessage().contains("escapes"));
        }

        // Diagnostic discovery lists valid in-root .nbs files without ever auto-loading them
        assertTrue(snap.availableSongs().contains("Wait... What.nbs"));
        assertTrue(snap.availableSongs().contains("Summer-Vibes.NBS"));
        assertTrue(snap.availableSongs().contains("Ambient/Rainy Day.nbs"));
        assertFalse(snap.availableSongs().contains("escape_link.nbs"));

        // Ambiguous case-only collision on case-sensitive filesystems reports explicit error
        Path conflictDir = tempDir.resolve("case-conflict");
        Files.createDirectories(conflictDir);
        Path lower = conflictDir.resolve("theme.nbs");
        Path upper = conflictDir.resolve("Theme.nbs");
        Files.write(lower, songBytes);
        Files.write(upper, songBytes);
        if (!Files.isSameFile(lower, upper)) {
            PluginConfig ambigCfg = new PluginConfig(true, 1.0f, 0L, 0L, "RECORDS", true, List.of("THEME.nbs", "theme.nbs"));
            PlaylistSnapshot ambigSnap = PlaylistLoader.load(2L, ambigCfg, conflictDir);
            assertFalse(ambigSnap.results().get(0).loaded());
            assertTrue(ambigSnap.results().get(0).errorMessage().contains("Ambiguous"));
            assertTrue(ambigSnap.results().get(1).loaded(), "Exact-case match must always win");
        }
    }

    @Test
    void autoDiscoversSongsWhenPlaylistIsEmptyOrAllConfiguredEntriesAreMissingWithoutMaskingExplicitOrBrokenConfigs(@TempDir Path tempDir) throws Exception {
        Path songsDir = tempDir.resolve("songs");
        Files.createDirectories(songsDir);

        byte[] s1 = new NbsTestWriter().name("Deck Bell").addNote(0, 0, 7, 45).toBytes();
        byte[] s2 = new NbsTestWriter().name("Jingle Bell").addNote(0, 0, 7, 47).toBytes();
        byte[] s3 = new NbsTestWriter().name("Wish Bell").addNote(0, 0, 7, 49).toBytes();
        Files.write(songsDir.resolve("we_wish_you_a_merry_christmas_bell (1).nbs"), s3);
        Files.write(songsDir.resolve("deck_the_halls_bell (1).nbs"), s1);
        Files.write(songsDir.resolve("jingle_bells_bell (1).nbs"), s2);

        // 1. Exact user scenario: pre-existing config.yml still lists 3 missing old filenames,
        // while songs/ holds 3 replacement .nbs files with spaces and parentheses.
        PluginConfig staleCfg = new PluginConfig(true, 1.0f, 0L, 0L, "RECORDS", true, List.of(
                "old_missing_one.nbs",
                "old_missing_two.nbs",
                "old_missing_three.nbs"
        ));
        PlaylistSnapshot fallbackSnap = PlaylistLoader.load(1L, staleCfg, songsDir);
        assertTrue(fallbackSnap.autoDiscovered());
        assertFalse(fallbackSnap.autoDiscoveryNotice().isEmpty());
        assertTrue(fallbackSnap.autoDiscoveryNotice().contains("old_missing_one.nbs"));
        assertEquals(3, fallbackSnap.loadedCount());
        assertEquals(0, fallbackSnap.failedCount());
        assertEquals(
                List.of(
                        "deck_the_halls_bell (1).nbs",
                        "jingle_bells_bell (1).nbs",
                        "we_wish_you_a_merry_christmas_bell (1).nbs"
                ),
                fallbackSnap.loadedSongs().stream().map(s -> s.fileName()).toList()
        );

        // 2. Empty playlist: [] auto-discovers all .nbs files cleanly with zero warning notice.
        PlaylistSnapshot emptyCfgSnap = PlaylistLoader.load(2L, PluginConfig.defaults(), songsDir);
        assertTrue(emptyCfgSnap.autoDiscovered());
        assertEquals("", emptyCfgSnap.autoDiscoveryNotice());
        assertEquals(3, emptyCfgSnap.loadedCount());
        assertEquals(0, emptyCfgSnap.failedCount());

        // 3. Explicit playlist matching at least one file strictly respects order and excludes unconfigured files.
        PluginConfig explicitCfg = new PluginConfig(true, 1.0f, 0L, 0L, "RECORDS", true, List.of(
                "we_wish_you_a_merry_christmas_bell (1).nbs",
                "deck_the_halls_bell (1).nbs"
        ));
        PlaylistSnapshot explicitSnap = PlaylistLoader.load(3L, explicitCfg, songsDir);
        assertFalse(explicitSnap.autoDiscovered());
        assertEquals(2, explicitSnap.loadedCount());
        assertEquals("we_wish_you_a_merry_christmas_bell (1).nbs", explicitSnap.loadedSongs().get(0).fileName());
        assertEquals("deck_the_halls_bell (1).nbs", explicitSnap.loadedSongs().get(1).fileName());

        // 4. Malformed file in songs/ is reported gracefully during auto-discovery without stopping valid tracks.
        Files.writeString(songsDir.resolve("zz_corrupt.nbs"), "not nbs", StandardCharsets.UTF_8);
        PlaylistSnapshot mixedAuto = PlaylistLoader.load(4L, PluginConfig.defaults(), songsDir);
        assertTrue(mixedAuto.autoDiscovered());
        assertEquals(3, mixedAuto.loadedCount());
        assertEquals(1, mixedAuto.failedCount());

        // 5. Explicitly configuring only a corrupt file does NOT silently auto-discover other songs.
        PluginConfig onlyCorrupt = new PluginConfig(true, 1.0f, 0L, 0L, "RECORDS", true, List.of("zz_corrupt.nbs"));
        PlaylistSnapshot corruptSnap = PlaylistLoader.load(5L, onlyCorrupt, songsDir);
        assertFalse(corruptSnap.autoDiscovered());
        assertEquals(0, corruptSnap.loadedCount());
        assertEquals(1, corruptSnap.failedCount());

        // 6. Fatal config.yml parse error disables auto-discovery so broken configs are never silently bypassed.
        Path brokenCfg = tempDir.resolve("broken-config.yml");
        Files.writeString(brokenCfg, "playlist: [unclosed\n", StandardCharsets.UTF_8);
        PaperConfigReader.ReadResult brokenRead = PaperConfigReader.readWithDiagnostics(brokenCfg, null);
        assertTrue(brokenRead.fatalError());
        PlaylistSnapshot brokenSnap = PlaylistLoader.load(
                6L, brokenRead.config(), songsDir, brokenRead.issues(), !brokenRead.fatalError()
        );
        assertFalse(brokenSnap.autoDiscovered());
        assertEquals(0, brokenSnap.loadedCount());
        assertFalse(brokenSnap.configIssues().isEmpty());
        assertFalse(brokenSnap.availableSongs().isEmpty());

        // 7. Missing configured entries with an empty songs/ folder still report File not found.
        Path emptyDir = tempDir.resolve("empty-songs");
        PlaylistSnapshot missingInEmpty = PlaylistLoader.load(7L, staleCfg, emptyDir);
        assertFalse(missingInEmpty.autoDiscovered());
        assertEquals(0, missingInEmpty.loadedCount());
        assertEquals(3, missingInEmpty.failedCount());
        assertTrue(missingInEmpty.results().stream().allMatch(r -> r.errorMessage().contains("File not found")));
    }
}
