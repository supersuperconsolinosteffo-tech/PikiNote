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

        // First startup creates plugins/PikiNote/songs/ and leaves it completely empty.
        PlaylistSnapshot first = PlaylistLoader.load(1L, PluginConfig.defaults(), songsDir);
        assertTrue(Files.isDirectory(songsDir));
        try (Stream<Path> entries = Files.list(songsDir)) {
            assertEquals(0L, entries.count(), "songs/ directory must remain empty on first run");
        }
        assertTrue(first.installedDefaults().isEmpty());
        assertEquals(0, first.loadedCount());
        assertEquals(3, first.failedCount());
        for (TrackLoadResult result : first.results()) {
            assertFalse(result.loaded());
            assertTrue(result.errorMessage().contains("File not found"));
        }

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
                  - Deck-The-Halls.nbs
                  - jingle_bells_starlight.nbs
                """, StandardCharsets.UTF_8);
        PluginConfig clamped = PaperConfigReader.read(weirdCfgFile, null);
        assertFalse(clamped.autoPlayOnJoin());
        assertEquals(2.0f, clamped.volume(), 1e-6f);
        assertEquals(0L, clamped.joinDelayTicks());
        assertEquals(0L, clamped.songGapTicks());
        assertEquals("RECORDS", clamped.soundCategory());
        assertFalse(clamped.transposeOutOfRangeNotes());
        assertEquals(List.of("Deck-The-Halls.nbs", "jingle_bells_starlight.nbs"), clamped.playlist());

        // Negative volume clamps to 0.0
        Path negVol = tempDir.resolve("neg-vol.yml");
        Files.writeString(negVol, "volume: -3.0\n", StandardCharsets.UTF_8);
        assertEquals(0.0f, PaperConfigReader.read(negVol, null).volume(), 1e-6f);

        // Broken YAML falls back cleanly to defaults
        Path broken = tempDir.resolve("broken.yml");
        Files.writeString(broken, "playlist: [unclosed\n  :\n", StandardCharsets.UTF_8);
        assertEquals(PluginConfig.defaults(), PaperConfigReader.read(broken, null));
    }
}
