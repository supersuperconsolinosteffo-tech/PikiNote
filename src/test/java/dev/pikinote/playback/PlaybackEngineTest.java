package dev.pikinote.playback;

import dev.pikinote.nbs.NbsParser;
import dev.pikinote.nbs.NbsSong;
import dev.pikinote.nbs.PlayableNote;
import dev.pikinote.nbs.VanillaInstrument;
import dev.pikinote.paper.PaperConfigReader;
import dev.pikinote.testutil.NbsTestWriter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class PlaybackEngineTest {

    private static final List<String> REPO_FIXTURE_PLAYLIST = List.of(
            "jingle_bells_starlight.nbs",
            "We-Wish-You-A-Merry-Christmas.nbs",
            "Deck-The-Halls.nbs"
    );

    private static Path repoRoot() {
        String configured = System.getProperty("pikinote.repoRoot");
        return configured != null ? Path.of(configured) : Path.of("").toAbsolutePath();
    }

    private record PlayedEvent(long serverTick, UUID playerId, PlayableNote note, float masterVolume) {
    }

    private static final class FakeHandle implements ScheduledHandle {
        final long id;
        final long executeAtTick;
        final Runnable task;
        final Runnable onRetired;
        boolean cancelled = false;
        boolean executed = false;

        FakeHandle(long id, long executeAtTick, Runnable task, Runnable onRetired) {
            this.id = id;
            this.executeAtTick = executeAtTick;
            this.task = task;
            this.onRetired = onRetired;
        }

        @Override
        public void cancel() {
            cancelled = true;
        }

        @Override
        public boolean isCancelled() {
            return cancelled;
        }

        boolean isPending() {
            return !cancelled && !executed;
        }
    }

    private static final class FakeClock {
        private long now = 0L;
        private final AtomicLong idGen = new AtomicLong();
        private final PriorityQueue<FakeHandle> queue = new PriorityQueue<>(
                Comparator.comparingLong((FakeHandle h) -> h.executeAtTick).thenComparingLong(h -> h.id)
        );
        private final List<FakeHandle> allHandles = new ArrayList<>();

        long now() {
            return now;
        }

        FakeHandle schedule(long delayTicks, Runnable task, Runnable onRetired) {
            long target = now + Math.max(0L, delayTicks);
            FakeHandle handle = new FakeHandle(idGen.incrementAndGet(), target, task, onRetired);
            queue.add(handle);
            allHandles.add(handle);
            return handle;
        }

        void advanceTo(long targetTick) {
            assertTrue(targetTick >= now, "Cannot move clock backwards");
            while (!queue.isEmpty() && queue.peek().executeAtTick <= targetTick) {
                FakeHandle next = queue.poll();
                if (next.cancelled) {
                    continue;
                }
                now = next.executeAtTick;
                next.executed = true;
                next.task.run();
            }
            now = targetTick;
        }

        int pendingTaskCount() {
            int count = 0;
            for (FakeHandle h : queue) {
                if (h.isPending()) {
                    count++;
                }
            }
            return count;
        }
    }

    private static final class FakePlayer {
        final UUID id = UUID.randomUUID();
        final FakeClock clock;
        final List<PlayedEvent> events = new ArrayList<>();
        final List<FakeHandle> scheduledHandles = new ArrayList<>();
        final AtomicInteger wakeUps = new AtomicInteger();
        final AtomicInteger stopSoundsCalls = new AtomicInteger();
        boolean online = true;
        boolean retired = false;

        FakePlayer(FakeClock clock) {
            this.clock = clock;
        }

        PlayerTarget target() {
            SoundSink sink = new SoundSink() {
                @Override
                public UUID playerId() {
                    return id;
                }

                @Override
                public boolean isOnline() {
                    return online && !retired;
                }

                @Override
                public void playNote(PlayableNote note, float masterVolume) {
                    events.add(new PlayedEvent(clock.now(), id, note, masterVolume));
                }

                @Override
                public void stopPlayingSounds() {
                    stopSoundsCalls.incrementAndGet();
                }
            };
            PlayerTaskScheduler scheduler = (delayTicks, task, onRetired) -> {
                if (retired) {
                    return null;
                }
                FakeHandle handle = clock.schedule(delayTicks, () -> {
                    wakeUps.incrementAndGet();
                    task.run();
                }, onRetired);
                scheduledHandles.add(handle);
                return handle;
            };
            return new PlayerTarget(id, sink, scheduler);
        }

        int pendingTaskCount() {
            int count = 0;
            for (FakeHandle h : scheduledHandles) {
                if (h.isPending()) {
                    count++;
                }
            }
            return count;
        }

        void simulateRetire() {
            retired = true;
            online = false;
            for (FakeHandle h : List.copyOf(scheduledHandles)) {
                if (h.isPending()) {
                    h.cancel();
                    if (h.onRetired != null) {
                        h.onRetired.run();
                    }
                }
            }
        }
    }

    private static PlaylistSnapshot loadApprovedSnapshot(long gen, PluginConfig config) throws Exception {
        Path root = repoRoot();
        List<NbsSong> songs = new ArrayList<>();
        List<TrackLoadResult> results = new ArrayList<>();
        for (String name : config.playlist()) {
            NbsSong song = NbsParser.parse(root.resolve(name), config.transposeOutOfRangeNotes());
            songs.add(song);
            results.add(TrackLoadResult.success(name, song, List.of()));
        }
        return new PlaylistSnapshot(gen, Instant.now(), config, songs, results, List.of());
    }

    private static PlaylistSnapshot snapshotOf(long gen, PluginConfig config, NbsSong... songs) {
        List<TrackLoadResult> results = new ArrayList<>();
        for (NbsSong s : songs) {
            results.add(TrackLoadResult.success(s.fileName(), s, List.of()));
        }
        return new PlaylistSnapshot(gen, Instant.now(), config, List.of(songs), results, List.of());
    }

    @Test
    void playsFullApprovedPlaylistSequentiallyAndLoopsIndefinitelyFromTickZero() throws Exception {
        FakeClock clock = new FakeClock();
        PlaybackManager manager = new PlaybackManager();
        PluginConfig config = new PluginConfig(true, 0.8f, 10L, 0L, "RECORDS", true, REPO_FIXTURE_PLAYLIST);
        long gen = manager.nextReloadGeneration();
        assertTrue(manager.applyReloadSnapshot(loadApprovedSnapshot(gen, config), List.of()));

        FakePlayer alice = new FakePlayer(clock);
        assertTrue(manager.handlePlayerJoin(alice.target()));
        assertEquals(1, manager.activeSessionCount());
        assertEquals(1, alice.pendingTaskCount());

        // Before join delay completes (tick 9), nothing has played yet.
        clock.advanceTo(9L);
        assertTrue(alice.events.isEmpty());

        // At tick 10 (joinDelayTicks), Song 0 (Jingle Bells) MUST start at exact NBS tick 0 (2 simultaneous notes).
        clock.advanceTo(10L);
        assertEquals(2, alice.events.size());
        assertEquals(10L, alice.events.get(0).serverTick());
        assertEquals(10L, alice.events.get(1).serverTick());
        assertEquals(0.8f, alice.events.get(0).masterVolume());
        assertEquals("jingle_bells_starlight.nbs", manager.sessionStatus(alice.id).orElseThrow().songFileName());
        assertEquals(0, manager.sessionStatus(alice.id).orElseThrow().currentNbsTick());

        // Jingle Bells final chord plays at tick 10 + 256*2 = 522 (total 150 notes).
        clock.advanceTo(522L);
        assertEquals(150, alice.events.size());
        assertEquals("jingle_bells_starlight.nbs", manager.sessionStatus(alice.id).orElseThrow().songFileName());
        assertEquals(256, manager.sessionStatus(alice.id).orElseThrow().currentNbsTick());

        // At tick 10 + 514 = 524, seamless transition to Song 1 (We Wish You a Merry Christmas), tick 0 (2 notes).
        clock.advanceTo(524L);
        assertEquals(152, alice.events.size());
        assertEquals("We-Wish-You-A-Merry-Christmas.nbs", manager.sessionStatus(alice.id).orElseThrow().songFileName());
        assertEquals(0, manager.sessionStatus(alice.id).orElseThrow().currentNbsTick());

        // Song 1 finishes after 386 ticks => tick 524 + 386 = 910 transitions to Song 2 (Deck the Halls).
        clock.advanceTo(909L);
        assertEquals(150 + 131, alice.events.size());
        clock.advanceTo(910L);
        assertEquals(150 + 131 + 2, alice.events.size());
        assertEquals("Deck-The-Halls.nbs", manager.sessionStatus(alice.id).orElseThrow().songFileName());
        assertEquals(0, manager.sessionStatus(alice.id).orElseThrow().currentNbsTick());

        // Song 2 finishes after 530 ticks => tick 910 + 530 = 1440 loops back to Song 0 (Jingle Bells), tick 0!
        clock.advanceTo(1439L);
        int oneFullCycleNotes = 150 + 131 + 177;
        assertEquals(oneFullCycleNotes, alice.events.size());
        clock.advanceTo(1440L);
        assertEquals(oneFullCycleNotes + 2, alice.events.size());
        assertEquals("jingle_bells_starlight.nbs", manager.sessionStatus(alice.id).orElseThrow().songFileName());
        assertEquals(0, manager.sessionStatus(alice.id).orElseThrow().currentNbsTick());

        // Run a second complete cycle and verify exact note count & only 1 active scheduled task.
        clock.advanceTo(1440L + 514L + 386L + 530L - 1L);
        assertEquals(oneFullCycleNotes * 2, alice.events.size());
        assertEquals(1, alice.pendingTaskCount());
        assertEquals(1, clock.pendingTaskCount());

        // Verify efficient scheduling: wake-ups equal active frames + transitions, far fewer than total notes or ticks!
        int totalNotesPlayed = alice.events.size(); // 916 notes over 2869 server ticks
        assertTrue(alice.wakeUps.get() < totalNotesPlayed / 2,
                "Expected far fewer wake-ups than individual notes, got " + alice.wakeUps.get());
    }

    @Test
    void dispatchesSimultaneousNotesInSingleWakeUpAndSkipsEmptyTicks() throws Exception {
        byte[] data = new NbsTestWriter()
                .tempoHundredths(1000)
                .songLength(500)
                .addNote(0, 0, 0, 45)
                .addNote(0, 1, 1, 39)
                .addNote(0, 2, 7, 50)
                .addNote(0, 3, 15, 57)
                .addNote(500, 0, 7, 45) // 499 empty ticks between tick 0 and tick 500!
                .toBytes();
        NbsSong song = NbsParser.parse("sparse.nbs", data);

        FakeClock clock = new FakeClock();
        PlaybackManager manager = new PlaybackManager();
        PluginConfig cfg = new PluginConfig(true, 1.0f, 0L, 0L, "RECORDS", true, List.of("sparse.nbs"));
        manager.applyReloadSnapshot(snapshotOf(manager.nextReloadGeneration(), cfg, song), List.of());

        FakePlayer player = new FakePlayer(clock);
        manager.handlePlayerJoin(player.target());

        clock.advanceTo(0L);
        assertEquals(1, player.wakeUps.get());
        assertEquals(4, player.events.size(), "All 4 simultaneous notes must fire on single wake-up");
        assertEquals(1, player.pendingTaskCount());

        // During 499 empty NBS ticks (server ticks 1..999), ZERO wake-ups occur.
        clock.advanceTo(999L);
        assertEquals(1, player.wakeUps.get());
        assertEquals(4, player.events.size());

        // Tick 500 (server tick 1000) fires on the 2nd wake-up.
        clock.advanceTo(1000L);
        assertEquals(2, player.wakeUps.get());
        assertEquals(5, player.events.size());
        assertEquals(VanillaInstrument.BELL, player.events.get(4).note().instrument());
    }

    @Test
    void honorsOptionalSongGapTicksBetweenSongs() throws Exception {
        byte[] s1 = new NbsTestWriter().songLength(2).tempoHundredths(1000).addNote(0, 0, 0, 45).addNote(2, 0, 0, 47).toBytes();
        byte[] s2 = new NbsTestWriter().songLength(2).tempoHundredths(1000).addNote(0, 0, 7, 50).toBytes();
        NbsSong song1 = NbsParser.parse("s1.nbs", s1);
        NbsSong song2 = NbsParser.parse("s2.nbs", s2);

        FakeClock clock = new FakeClock();
        PlaybackManager manager = new PlaybackManager();
        PluginConfig cfg = new PluginConfig(true, 1.0f, 0L, 20L, "RECORDS", true, List.of("s1.nbs", "s2.nbs"));
        manager.applyReloadSnapshot(snapshotOf(manager.nextReloadGeneration(), cfg, song1, song2), List.of());

        FakePlayer p = new FakePlayer(clock);
        manager.handlePlayerJoin(p.target());

        // song1 ticks: 0 -> server 0, 2 -> server 4, duration = 3 NBS ticks = 6 server ticks + 20 gap = server 26
        clock.advanceTo(25L);
        assertEquals(2, p.events.size());
        assertEquals(0L, p.events.get(0).serverTick());
        assertEquals(4L, p.events.get(1).serverTick());

        clock.advanceTo(26L);
        assertEquals(3, p.events.size());
        assertEquals(26L, p.events.get(2).serverTick());
        assertEquals(VanillaInstrument.BELL, p.events.get(2).note().instrument());
    }

    @Test
    void maintainsCompletelyIndependentPlaybackAcrossThreeConcurrentPlayers() throws Exception {
        FakeClock soloClock = new FakeClock();
        PlaybackManager soloManager = new PlaybackManager();
        PluginConfig cfg = new PluginConfig(true, 1.0f, 0L, 0L, "RECORDS", true, REPO_FIXTURE_PLAYLIST);
        soloManager.applyReloadSnapshot(loadApprovedSnapshot(soloManager.nextReloadGeneration(), cfg), List.of());
        FakePlayer baselineAlice = new FakePlayer(soloClock);
        soloManager.handlePlayerJoin(baselineAlice.target());
        soloClock.advanceTo(1500L);

        // Multi-player run: Alice joins at 0, Bob joins at 400, Charlie joins at 950.
        FakeClock clock = new FakeClock();
        PlaybackManager manager = new PlaybackManager();
        manager.applyReloadSnapshot(loadApprovedSnapshot(manager.nextReloadGeneration(), cfg), List.of());

        FakePlayer alice = new FakePlayer(clock);
        manager.handlePlayerJoin(alice.target());

        clock.advanceTo(400L);
        FakePlayer bob = new FakePlayer(clock);
        manager.handlePlayerJoin(bob.target());

        // Bob starts at song 0, tick 0 while Alice is mid-way through song 0 (NBS tick 200).
        clock.advanceTo(400L);
        assertEquals("jingle_bells_starlight.nbs", manager.sessionStatus(bob.id).orElseThrow().songFileName());
        assertEquals(0, manager.sessionStatus(bob.id).orElseThrow().currentNbsTick());
        assertEquals(200, manager.sessionStatus(alice.id).orElseThrow().currentNbsTick());

        // Advance to tick 950: Alice is in Song 2 (Deck the Halls), Bob is in Song 1 (We Wish You a Merry Christmas).
        clock.advanceTo(950L);
        FakePlayer charlie = new FakePlayer(clock);
        manager.handlePlayerJoin(charlie.target());
        clock.advanceTo(950L);

        assertEquals(3, manager.activeSessionCount());
        assertEquals(3, clock.pendingTaskCount());
        assertEquals("Deck-The-Halls.nbs", manager.sessionStatus(alice.id).orElseThrow().songFileName());
        assertEquals("We-Wish-You-A-Merry-Christmas.nbs", manager.sessionStatus(bob.id).orElseThrow().songFileName());
        assertEquals("jingle_bells_starlight.nbs", manager.sessionStatus(charlie.id).orElseThrow().songFileName());
        assertEquals(0, manager.sessionStatus(charlie.id).orElseThrow().currentNbsTick());

        // Verify strictly player-targeted sinks (no cross-player leakage).
        assertTrue(alice.events.stream().allMatch(e -> e.playerId().equals(alice.id)));
        assertTrue(bob.events.stream().allMatch(e -> e.playerId().equals(bob.id)));
        assertTrue(charlie.events.stream().allMatch(e -> e.playerId().equals(charlie.id)));

        // Advance to tick 1500 and confirm Alice's full event history is 100% identical to solo baseline!
        clock.advanceTo(1500L);
        assertEquals(baselineAlice.events.size(), alice.events.size());
        for (int i = 0; i < baselineAlice.events.size(); i++) {
            PlayedEvent expected = baselineAlice.events.get(i);
            PlayedEvent actual = alice.events.get(i);
            assertEquals(expected.serverTick(), actual.serverTick());
            assertEquals(expected.note(), actual.note());
            assertEquals(expected.masterVolume(), actual.masterVolume());
        }

        // Bob's first event happened strictly at tick 400 (matching baseline Alice shifted by +400).
        assertEquals(400L, bob.events.get(0).serverTick());
        assertEquals(baselineAlice.events.get(0).note(), bob.events.get(0).note());
        // Charlie's first event happened strictly at tick 950.
        assertEquals(950L, charlie.events.get(0).serverTick());
        assertEquals(baselineAlice.events.get(0).note(), charlie.events.get(0).note());
    }

    @Test
    void cleansUpOnDisconnectRetireDuplicateJoinAndDisableWithoutAffectingOtherPlayers() throws Exception {
        FakeClock clock = new FakeClock();
        PlaybackManager manager = new PlaybackManager();
        PluginConfig cfg = new PluginConfig(true, 1.0f, 0L, 0L, "RECORDS", true, REPO_FIXTURE_PLAYLIST);
        manager.applyReloadSnapshot(loadApprovedSnapshot(manager.nextReloadGeneration(), cfg), List.of());

        FakePlayer alice = new FakePlayer(clock);
        FakePlayer bob = new FakePlayer(clock);
        manager.handlePlayerJoin(alice.target());
        manager.handlePlayerJoin(bob.target());
        clock.advanceTo(100L);

        // Duplicate join for Alice replaces old session safely with ZERO duplicate tasks.
        manager.handlePlayerJoin(alice.target());
        assertEquals(2, manager.activeSessionCount());
        assertEquals(1, alice.pendingTaskCount());
        assertEquals(2, clock.pendingTaskCount());

        // Alice disconnects mid-song.
        int aliceEventsAtQuit = alice.events.size();
        int bobEventsAtAliceQuit = bob.events.size();
        assertTrue(manager.handlePlayerQuit(alice.id));
        assertFalse(manager.handlePlayerQuit(alice.id)); // idempotent
        assertEquals(1, manager.activeSessionCount());
        assertEquals(0, alice.pendingTaskCount());
        assertTrue(manager.sessionStatus(alice.id).isEmpty());

        clock.advanceTo(250L);
        assertEquals(aliceEventsAtQuit, alice.events.size(), "Disconnected player must receive zero further notes");
        assertTrue(bob.events.size() > bobEventsAtAliceQuit, "Remaining player must continue uninterrupted");

        // Unexpected entity retirement cleans up Bob automatically.
        bob.simulateRetire();
        assertEquals(0, manager.activeSessionCount());
        assertEquals(0, clock.pendingTaskCount());

        // Fast reconnect: stale retire callback from old session must NOT remove new session!
        FakePlayer charlieOld = new FakePlayer(clock);
        manager.handlePlayerJoin(charlieOld.target());
        FakeHandle oldHandle = charlieOld.scheduledHandles.get(0);

        FakePlayer charlieNew = new FakePlayer(clock);
        // Simulate same UUID reconnecting by building a target with charlieOld.id
        PlayerTarget reconnectTarget = new PlayerTarget(charlieOld.id, charlieNew.target().sink(), charlieNew.target().scheduler());
        manager.handlePlayerJoin(reconnectTarget);
        long newSessionId = manager.sessionStatus(charlieOld.id).orElseThrow().sessionId();
        oldHandle.onRetired.run(); // stale callback from previous session
        assertEquals(1, manager.activeSessionCount());
        assertEquals(newSessionId, manager.sessionStatus(charlieOld.id).orElseThrow().sessionId());

        // Plugin disable stops everything cleanly.
        manager.stopAll();
        assertEquals(0, manager.activeSessionCount());
        assertEquals(0, clock.pendingTaskCount());
    }

    @Test
    void handlesReloadWithoutDuplicateSessionsAndRejectsStaleGenerations() throws Exception {
        FakeClock clock = new FakeClock();
        PlaybackManager manager = new PlaybackManager();
        PluginConfig cfg1 = new PluginConfig(true, 1.0f, 0L, 0L, "RECORDS", true, REPO_FIXTURE_PLAYLIST);
        manager.applyReloadSnapshot(loadApprovedSnapshot(manager.nextReloadGeneration(), cfg1), List.of());

        FakePlayer p1 = new FakePlayer(clock);
        FakePlayer p2 = new FakePlayer(clock);
        manager.handlePlayerJoin(p1.target());
        manager.handlePlayerJoin(p2.target());
        clock.advanceTo(120L);

        // Remember old pending tasks to ensure they are cancelled after reload.
        List<FakeHandle> preReloadPending = new ArrayList<>();
        p1.scheduledHandles.stream().filter(FakeHandle::isPending).forEach(preReloadPending::add);
        p2.scheduledHandles.stream().filter(FakeHandle::isPending).forEach(preReloadPending::add);
        assertEquals(2, preReloadPending.size());

        // Trigger two overlapping async reloads: genA completes AFTER genB -> genA must be rejected!
        long genA = manager.nextReloadGeneration();
        long genB = manager.nextReloadGeneration();

        PluginConfig cfgB = new PluginConfig(
                true, 0.5f, 10L, 0L, "MUSIC", true,
                List.of("Deck-The-Halls.nbs")
        );
        PlaylistSnapshot snapB = loadApprovedSnapshot(genB, cfgB);
        PlaylistSnapshot snapA = loadApprovedSnapshot(genA, cfg1);

        assertTrue(manager.applyReloadSnapshot(snapB, List.of(p1.target(), p2.target())));
        assertFalse(manager.applyReloadSnapshot(snapA, List.of(p1.target(), p2.target())),
                "Stale reload generation must be ignored");

        // All pre-reload tasks must be cancelled; strictly 1 pending task per online player (no duplicates!).
        assertTrue(preReloadPending.stream().allMatch(FakeHandle::isCancelled));
        assertEquals(2, manager.activeSessionCount());
        assertEquals(1, p1.pendingTaskCount());
        assertEquals(1, p2.pendingTaskCount());
        assertEquals(2, clock.pendingTaskCount());

        // Manually invoke a cancelled stale runnable to ensure internal token guard rejects it too.
        int countBeforeStale = p1.events.size();
        preReloadPending.get(0).task.run();
        assertEquals(countBeforeStale, p1.events.size());

        // Next tick plays the newly reloaded playlist (Deck-The-Halls) at updated volume 0.5f.
        clock.advanceTo(120L);
        assertEquals("Deck-The-Halls.nbs", manager.sessionStatus(p1.id).orElseThrow().songFileName());
        assertEquals(0.5f, p1.events.get(p1.events.size() - 1).masterVolume());

        // Reload with auto-play-on-join=false stops all active sessions.
        PluginConfig disabledCfg = new PluginConfig(false, 1.0f, 10L, 0L, "RECORDS", true, REPO_FIXTURE_PLAYLIST);
        assertTrue(manager.applyReloadSnapshot(
                loadApprovedSnapshot(manager.nextReloadGeneration(), disabledCfg),
                List.of(p1.target(), p2.target())
        ));
        assertEquals(0, manager.activeSessionCount());
        assertEquals(0, clock.pendingTaskCount());
        assertFalse(manager.handlePlayerJoin(new FakePlayer(clock).target()));

        // Reload with 0 valid songs leaves 0 active sessions cleanly.
        PluginConfig emptyCfg = new PluginConfig(true, 1.0f, 0L, 0L, "RECORDS", true, List.of());
        PlaylistSnapshot emptySnap = new PlaylistSnapshot(
                manager.nextReloadGeneration(), Instant.now(), emptyCfg, List.of(), List.of(), List.of()
        );
        assertTrue(manager.applyReloadSnapshot(emptySnap, List.of(p1.target(), p2.target())));
        assertEquals(0, manager.activeSessionCount());
        assertTrue(manager.playbackStatusSummary().contains("no valid songs"));
    }

    @Test
    void handlesFastTempoAbove20TpsAndSilentSongsSafely() throws Exception {
        // 40.00 TPS (2 NBS ticks per server tick): ticks 0 and 1 should not be dropped.
        byte[] fastBytes = new NbsTestWriter()
                .tempoHundredths(4000)
                .songLength(3)
                .addNote(0, 0, 0, 45)
                .addNote(1, 0, 1, 47)
                .addNote(2, 0, 7, 49)
                .addNote(3, 0, 15, 50)
                .toBytes();
        // Silent 0-note song with length 4 at 10 TPS (10 server ticks)
        byte[] silentBytes = new NbsTestWriter()
                .tempoHundredths(1000)
                .songLength(4)
                .toBytes();

        NbsSong fastSong = NbsParser.parse("fast.nbs", fastBytes);
        NbsSong silentSong = NbsParser.parse("silent.nbs", silentBytes);

        FakeClock clock = new FakeClock();
        PlaybackManager manager = new PlaybackManager();
        PluginConfig cfg = new PluginConfig(true, 1.0f, 0L, 0L, "RECORDS", true, List.of("fast.nbs", "silent.nbs"));
        manager.applyReloadSnapshot(snapshotOf(manager.nextReloadGeneration(), cfg, fastSong, silentSong), List.of());

        FakePlayer player = new FakePlayer(clock);
        manager.handlePlayerJoin(player.target());

        // Fast song completes all 4 notes within 2 server ticks
        clock.advanceTo(2L);
        assertEquals(4, player.events.size());
        assertEquals("silent.nbs", manager.sessionStatus(player.id).orElseThrow().songFileName());

        // Silent song waits 10 server ticks (duration=5 NBS ticks at 10 TPS) then loops back to fast.nbs at tick 12
        clock.advanceTo(11L);
        assertEquals(4, player.events.size());
        clock.advanceTo(12L);
        assertTrue(player.events.size() >= 5);
        assertEquals("fast.nbs", manager.sessionStatus(player.id).orElseThrow().songFileName());
    }

    @Test
    void globalPauseSilencesEveryoneBlocksJoinsAndReconnectsAndResumesPreservedPositionsOnReload() throws Exception {
        FakeClock clock = new FakeClock();
        PlaybackManager manager = new PlaybackManager();
        PluginConfig cfg = new PluginConfig(true, 1.0f, 0L, 0L, "RECORDS", true, REPO_FIXTURE_PLAYLIST);
        PlaylistSnapshot initialSnapshot = loadApprovedSnapshot(manager.nextReloadGeneration(), cfg);
        manager.applyReloadSnapshot(initialSnapshot, List.of());

        // Alice joins at tick 0; Bob joins at tick 400.
        FakePlayer alice = new FakePlayer(clock);
        manager.handlePlayerJoin(alice.target());
        clock.advanceTo(400L);

        FakePlayer bob = new FakePlayer(clock);
        manager.handlePlayerJoin(bob.target());
        clock.advanceTo(950L);

        // At tick 950: Alice is in Song 2 (Deck-The-Halls.nbs), Bob is in Song 1 (We-Wish-You-A-Merry-Christmas.nbs).
        SessionStatus aliceBefore = manager.sessionStatus(alice.id).orElseThrow();
        SessionStatus bobBefore = manager.sessionStatus(bob.id).orElseThrow();
        assertEquals("Deck-The-Halls.nbs", aliceBefore.songFileName());
        assertTrue(aliceBefore.currentNbsTick() > 0);
        assertEquals("We-Wish-You-A-Merry-Christmas.nbs", bobBefore.songFileName());
        assertTrue(bobBefore.currentNbsTick() > 0);

        List<FakeHandle> prePausePending = new ArrayList<>();
        alice.scheduledHandles.stream().filter(FakeHandle::isPending).forEach(prePausePending::add);
        bob.scheduledHandles.stream().filter(FakeHandle::isPending).forEach(prePausePending::add);
        assertEquals(2, prePausePending.size());

        // Start an async reload BEFORE /pikinote stop to verify stop invalidates in-flight reloads.
        long preStopReloadGen = manager.nextReloadGeneration();

        // Execute global pause (/pikinote stop).
        int newlyPaused = manager.pauseAll();
        assertEquals(2, newlyPaused);
        assertTrue(manager.isGloballyPaused());
        assertEquals(0, manager.activeSessionCount());
        assertEquals(2, manager.pausedSessionCount());
        assertEquals(0, clock.pendingTaskCount(), "All scheduled playback tasks must be cancelled");
        assertTrue(prePausePending.stream().allMatch(FakeHandle::isCancelled));
        assertEquals(1, alice.stopSoundsCalls.get());
        assertEquals(1, bob.stopSoundsCalls.get());

        // Verify exact playback positions are preserved (not reset to tick 0).
        SessionStatus alicePaused = manager.sessionStatus(alice.id).orElseThrow();
        assertTrue(alicePaused.paused());
        assertEquals(aliceBefore.songIndex(), alicePaused.songIndex());
        assertEquals(aliceBefore.songFileName(), alicePaused.songFileName());
        assertEquals(aliceBefore.currentNbsTick(), alicePaused.currentNbsTick());
        assertEquals(aliceBefore.songElapsedServerTicks(), alicePaused.songElapsedServerTicks());

        // In-flight reload created before /pikinote stop must be rejected and NOT resume music.
        PlaylistSnapshot staleReload = loadApprovedSnapshot(preStopReloadGen, cfg);
        assertFalse(manager.applyReloadSnapshot(staleReload, List.of(alice.target(), bob.target())));
        assertTrue(manager.isGloballyPaused());
        assertEquals(0, clock.pendingTaskCount());

        int aliceCountAtPause = alice.events.size();
        int bobCountAtPause = bob.events.size();

        // Manually firing stale pre-pause tasks while paused must emit zero notes and zero new tasks.
        for (FakeHandle stale : prePausePending) {
            stale.task.run();
        }
        assertEquals(aliceCountAtPause, alice.events.size());
        assertEquals(bobCountAtPause, bob.events.size());
        assertEquals(0, clock.pendingTaskCount());

        // New player (Charlie) joining while globally paused must NOT start playback.
        clock.advanceTo(1100L);
        FakePlayer charlie = new FakePlayer(clock);
        assertFalse(manager.handlePlayerJoin(charlie.target()));
        assertTrue(manager.sessionStatus(charlie.id).isEmpty());
        assertEquals(0, charlie.pendingTaskCount());

        // Existing paused player (Bob) disconnects and reconnects while paused: cleaned up & stays silent.
        assertTrue(manager.handlePlayerQuit(bob.id));
        assertEquals(1, manager.pausedSessionCount());
        assertTrue(manager.sessionStatus(bob.id).isEmpty());
        FakePlayer bobReconnected = new FakePlayer(clock);
        PlayerTarget bobReconnectTarget = new PlayerTarget(
                bob.id, bobReconnected.target().sink(), bobReconnected.target().scheduler()
        );
        assertFalse(manager.handlePlayerJoin(bobReconnectTarget));
        assertEquals(0, clock.pendingTaskCount());

        // Advancing time further while globally paused produces zero notes for everyone.
        clock.advanceTo(1500L);
        assertEquals(aliceCountAtPause, alice.events.size());
        assertEquals(bobCountAtPause, bob.events.size());
        assertTrue(bobReconnected.events.isEmpty());
        assertTrue(charlie.events.isEmpty());
        assertEquals(0, clock.pendingTaskCount());

        // Execute /pikinote reload (new generation): clears global pause, resumes Alice from preserved position,
        // and starts Charlie & reconnected Bob from song 0, tick 0.
        PlaylistSnapshot resumedSnapshot = loadApprovedSnapshot(manager.nextReloadGeneration(), cfg);
        assertTrue(manager.applyReloadSnapshot(
                resumedSnapshot,
                List.of(alice.target(), bobReconnectTarget, charlie.target())
        ));
        assertFalse(manager.isGloballyPaused());
        assertEquals(3, manager.activeSessionCount());
        assertEquals(0, manager.pausedSessionCount());
        assertEquals(3, clock.pendingTaskCount());

        // Alice stayed in Deck-The-Halls.nbs at her preserved tick (not reset to Jingle Bells tick 0).
        SessionStatus aliceResumed = manager.sessionStatus(alice.id).orElseThrow();
        assertFalse(aliceResumed.paused());
        assertEquals("Deck-The-Halls.nbs", aliceResumed.songFileName());
        assertEquals(aliceBefore.currentNbsTick(), aliceResumed.currentNbsTick());

        // Determine the exact next unplayed frame in Deck-The-Halls.nbs after Alice's paused tick.
        NbsSong deckSong = resumedSnapshot.loadedSongs().get(2);
        var expectedNextFrame = deckSong.frames().stream()
                .filter(f -> f.tick() > aliceBefore.currentNbsTick())
                .findFirst()
                .orElseThrow();

        // Advance clock by 20 ticks: Alice's first resumed note is the exact next frame (no double-play, no reset!).
        clock.advanceTo(1520L);
        assertTrue(alice.events.size() > aliceCountAtPause);
        assertEquals(expectedNextFrame.notes().get(0), alice.events.get(aliceCountAtPause).note());

        // Charlie and reconnected Bob began cleanly at song 0 (jingle_bells_starlight.nbs), tick 0.
        assertEquals("jingle_bells_starlight.nbs", manager.sessionStatus(charlie.id).orElseThrow().songFileName());
        assertFalse(charlie.events.isEmpty());
        assertEquals("jingle_bells_starlight.nbs", manager.sessionStatus(bob.id).orElseThrow().songFileName());
        assertFalse(bobReconnected.events.isEmpty());

        // New player (Diana) joining AFTER reload automatically starts normal playback.
        FakePlayer diana = new FakePlayer(clock);
        assertTrue(manager.handlePlayerJoin(diana.target()));
        assertEquals(4, manager.activeSessionCount());
        assertEquals(4, clock.pendingTaskCount());
    }

    @Test
    void globalPauseHandlesPreFirstNoteJoinDelayAndRemovedSongFallbackOnReload() throws Exception {
        byte[] s1Bytes = new NbsTestWriter().songLength(8).tempoHundredths(1000)
                .addNote(0, 0, 0, 45)
                .addNote(4, 0, 7, 49)
                .toBytes();
        byte[] s2Bytes = new NbsTestWriter().songLength(8).tempoHundredths(1000)
                .addNote(0, 0, 15, 52)
                .toBytes();
        NbsSong s1 = NbsParser.parse("s1.nbs", s1Bytes);
        NbsSong s2 = NbsParser.parse("s2.nbs", s2Bytes);

        FakeClock clock = new FakeClock();
        PlaybackManager manager = new PlaybackManager();
        PluginConfig cfgWithDelay = new PluginConfig(true, 1.0f, 20L, 0L, "RECORDS", true, List.of("s1.nbs", "s2.nbs"));
        manager.applyReloadSnapshot(snapshotOf(manager.nextReloadGeneration(), cfgWithDelay, s1, s2), List.of());

        // Player paused during join-delay-ticks before tick 0 executes -> resumes at tick 0 without skipping it!
        FakePlayer early = new FakePlayer(clock);
        manager.handlePlayerJoin(early.target());
        clock.advanceTo(5L);
        assertTrue(early.events.isEmpty());
        assertEquals(1, manager.pauseAll());
        clock.advanceTo(50L);
        assertTrue(early.events.isEmpty());

        manager.applyReloadSnapshot(snapshotOf(manager.nextReloadGeneration(), cfgWithDelay, s1, s2), List.of(early.target()));
        clock.advanceTo(50L);
        assertEquals(1, early.events.size());
        assertEquals(VanillaInstrument.HARP, early.events.get(0).note().instrument());

        // Pause again, then reload with s1.nbs removed -> falls back gracefully to s2.nbs tick 0.
        assertEquals(1, manager.pauseAll());
        PluginConfig s2Only = new PluginConfig(true, 1.0f, 0L, 0L, "RECORDS", true, List.of("s2.nbs"));
        manager.applyReloadSnapshot(snapshotOf(manager.nextReloadGeneration(), s2Only, s2), List.of(early.target()));
        clock.advanceTo(50L);
        assertEquals("s2.nbs", manager.sessionStatus(early.id).orElseThrow().songFileName());
        assertEquals(VanillaInstrument.PLING, early.events.get(early.events.size() - 1).note().instrument());
    }

    @Test
    void loadsPlaysReplacesAndReloadsArbitraryCustomSongsFromDiskWithoutOriginalBundledFiles(@TempDir Path tempDir) throws Exception {
        Path configPath = tempDir.resolve("config.yml");
        Path songsDir = tempDir.resolve("songs");
        Files.createDirectories(songsDir);

        // 1. Write 3 completely new NBS songs with filenames unrelated to the original bundled songs.
        // Each song is 4 NBS ticks long (ticks 0..3 -> duration 4 ticks = 8 server ticks at 10 TPS).
        Files.write(songsDir.resolve("aurora_dawn.nbs"), new NbsTestWriter()
                .name("Aurora Dawn").tempoHundredths(1000).songLength(3)
                .addNote(0, 0, VanillaInstrument.HARP.nbsId(), 45)
                .addNote(2, 0, VanillaInstrument.HARP.nbsId(), 49)
                .toBytes());
        Files.write(songsDir.resolve("Wait... Midnight.nbs"), new NbsTestWriter()
                .name("Wait Midnight").tempoHundredths(1000).songLength(3)
                .addNote(0, 0, VanillaInstrument.FLUTE.nbsId(), 47)
                .toBytes());
        Files.write(songsDir.resolve("Ocean-Breeze.NBS"), new NbsTestWriter()
                .name("Ocean Breeze").tempoHundredths(1000).songLength(3)
                .addNote(0, 0, VanillaInstrument.BELL.nbsId(), 52)
                .toBytes());

        Files.writeString(configPath, """
                auto-play-on-join: true
                volume: 1.0
                join-delay-ticks: 0
                song-gap-ticks: 0
                sound-category: RECORDS
                transpose-out-of-range-notes: true
                playlist:
                  - aurora_dawn.nbs
                  - Wait... Midnight.nbs
                  - ocean-breeze.nbs
                """, StandardCharsets.UTF_8);

        FakeClock clock = new FakeClock();
        PlaybackManager manager = new PlaybackManager();

        PaperConfigReader.ReadResult r1 = PaperConfigReader.readWithDiagnostics(configPath, null);
        assertTrue(r1.issues().isEmpty());
        PlaylistSnapshot snap1 = PlaylistLoader.load(manager.nextReloadGeneration(), r1.config(), songsDir, r1.issues());
        assertEquals(3, snap1.loadedCount());
        assertEquals(0, snap1.failedCount());
        assertTrue(manager.applyReloadSnapshot(snap1, List.of()));

        // 2. Verify all 3 custom songs play in exact playlist order and loop back to track 1.
        FakePlayer player = new FakePlayer(clock);
        assertTrue(manager.handlePlayerJoin(player.target()));
        clock.advanceTo(0L);
        assertEquals("aurora_dawn.nbs", manager.sessionStatus(player.id).orElseThrow().songFileName());
        assertEquals(VanillaInstrument.HARP, player.events.get(0).note().instrument());

        clock.advanceTo(8L);
        assertEquals("Wait... Midnight.nbs", manager.sessionStatus(player.id).orElseThrow().songFileName());
        assertEquals(VanillaInstrument.FLUTE, player.events.get(player.events.size() - 1).note().instrument());

        clock.advanceTo(16L);
        assertEquals("Ocean-Breeze.NBS", manager.sessionStatus(player.id).orElseThrow().songFileName());
        assertEquals(VanillaInstrument.BELL, player.events.get(player.events.size() - 1).note().instrument());

        clock.advanceTo(24L);
        assertEquals("aurora_dawn.nbs", manager.sessionStatus(player.id).orElseThrow().songFileName());

        // 3. Overwrite aurora_dawn.nbs in place with a completely different valid NBS song and reload (no stale cache!).
        Files.write(songsDir.resolve("aurora_dawn.nbs"), new NbsTestWriter()
                .name("Aurora Reimagined").tempoHundredths(1000).songLength(3)
                .addNote(0, 0, VanillaInstrument.BANJO.nbsId(), 50)
                .toBytes());
        PaperConfigReader.ReadResult r2 = PaperConfigReader.readWithDiagnostics(configPath, null);
        PlaylistSnapshot snap2 = PlaylistLoader.load(manager.nextReloadGeneration(), r2.config(), songsDir, r2.issues());
        assertEquals("Aurora Reimagined", snap2.loadedSongs().get(0).displayName());
        assertNotSame(snap1.loadedSongs().get(0), snap2.loadedSongs().get(0));
        int eventsBeforeOverwriteReload = player.events.size();
        assertTrue(manager.applyReloadSnapshot(snap2, List.of(player.target())));
        clock.advanceTo(24L);
        assertTrue(player.events.size() > eventsBeforeOverwriteReload);
        assertEquals(VanillaInstrument.BANJO, player.events.get(eventsBeforeOverwriteReload).note().instrument());

        // 4. Pause globally (/pikinote stop), verify new join is silent, then replace all files + playlist in config.yml.
        assertEquals(1, manager.pauseAll());
        assertTrue(manager.isGloballyPaused());
        FakePlayer lateJoiner = new FakePlayer(clock);
        assertFalse(manager.handlePlayerJoin(lateJoiner.target()));
        int countWhilePaused = player.events.size();
        clock.advanceTo(40L);
        assertEquals(countWhilePaused, player.events.size());
        assertTrue(lateJoiner.events.isEmpty());

        // Delete old files, write 3 brand-new files with different names, update config.yml, and reload.
        Files.delete(songsDir.resolve("aurora_dawn.nbs"));
        Files.delete(songsDir.resolve("Wait... Midnight.nbs"));
        Files.delete(songsDir.resolve("Ocean-Breeze.NBS"));

        Files.write(songsDir.resolve("sunset_groove.nbs"), new NbsTestWriter()
                .name("Sunset Groove").tempoHundredths(1000).songLength(3)
                .addNote(0, 0, VanillaInstrument.GUITAR.nbsId(), 45)
                .toBytes());
        Files.write(songsDir.resolve("neon_city.nbs"), new NbsTestWriter()
                .name("Neon City").tempoHundredths(1000).songLength(3)
                .addNote(0, 0, VanillaInstrument.BIT.nbsId(), 48)
                .toBytes());
        Files.write(songsDir.resolve("starlight_cafe.nbs"), new NbsTestWriter()
                .name("Starlight Cafe").tempoHundredths(1000).songLength(3)
                .addNote(0, 0, VanillaInstrument.PLING.nbsId(), 52)
                .toBytes());

        Files.writeString(configPath, """
                auto-play-on-join: true
                volume: 0.75
                join-delay-ticks: 0
                song-gap-ticks: 0
                sound-category: RECORDS
                transpose-out-of-range-notes: true
                playlist:
                  - sunset_groove.nbs
                  - neon_city.nbs
                  - starlight_cafe.nbs
                """, StandardCharsets.UTF_8);

        PaperConfigReader.ReadResult r3 = PaperConfigReader.readWithDiagnostics(configPath, null);
        assertTrue(r3.issues().isEmpty());
        PlaylistSnapshot snap3 = PlaylistLoader.load(manager.nextReloadGeneration(), r3.config(), songsDir, r3.issues());
        assertEquals(3, snap3.loadedCount());
        assertEquals(0, snap3.failedCount());
        assertEquals(
                List.of("sunset_groove.nbs", "neon_city.nbs", "starlight_cafe.nbs"),
                snap3.loadedSongs().stream().map(NbsSong::fileName).toList()
        );

        assertTrue(manager.applyReloadSnapshot(snap3, List.of(player.target(), lateJoiner.target())));
        assertFalse(manager.isGloballyPaused());
        assertEquals(2, manager.activeSessionCount());

        // Old song was removed, so both players start smoothly at sunset_groove.nbs and progress through the new playlist.
        clock.advanceTo(40L);
        assertEquals("sunset_groove.nbs", manager.sessionStatus(player.id).orElseThrow().songFileName());
        assertEquals(VanillaInstrument.GUITAR, player.events.get(countWhilePaused).note().instrument());
        assertEquals(0.75f, player.events.get(countWhilePaused).masterVolume());
        assertEquals(VanillaInstrument.GUITAR, lateJoiner.events.get(0).note().instrument());

        clock.advanceTo(48L);
        assertEquals("neon_city.nbs", manager.sessionStatus(player.id).orElseThrow().songFileName());
        assertEquals(VanillaInstrument.BIT, player.events.get(player.events.size() - 1).note().instrument());

        clock.advanceTo(56L);
        assertEquals("starlight_cafe.nbs", manager.sessionStatus(player.id).orElseThrow().songFileName());
        assertEquals(VanillaInstrument.PLING, player.events.get(player.events.size() - 1).note().instrument());
    }

    @Test
    void swappingSongsInFolderWithoutEditingConfigImmediatelyPlaysNewSongsAndPreservesGlobalPause(@TempDir Path tempDir) throws Exception {
        Path songsDir = tempDir.resolve("songs");
        Files.createDirectories(songsDir);

        // First set of files (with spaces and parentheses, matching live drop-in uploads)
        Files.write(songsDir.resolve("alpha_bell (1).nbs"), new NbsTestWriter()
                .name("Alpha Bell").tempoHundredths(1000).songLength(3)
                .addNote(0, 0, VanillaInstrument.BELL.nbsId(), 45)
                .addNote(2, 0, VanillaInstrument.BELL.nbsId(), 49)
                .toBytes());
        Files.write(songsDir.resolve("beta_chime (1).nbs"), new NbsTestWriter()
                .name("Beta Chime").tempoHundredths(1000).songLength(3)
                .addNote(0, 0, VanillaInstrument.CHIME.nbsId(), 50)
                .toBytes());

        // Legacy config pointing at old removed filenames is NOT edited at all.
        PluginConfig uneditedLegacyCfg = new PluginConfig(true, 1.0f, 0L, 0L, "RECORDS", true, List.of(
                "legacy_track_1.nbs",
                "legacy_track_2.nbs"
        ));

        FakeClock clock = new FakeClock();
        PlaybackManager manager = new PlaybackManager();
        PlaylistSnapshot snap1 = PlaylistLoader.load(manager.nextReloadGeneration(), uneditedLegacyCfg, songsDir);
        assertTrue(snap1.autoDiscovered());
        assertEquals(2, snap1.loadedCount());
        assertTrue(manager.applyReloadSnapshot(snap1, List.of()));

        FakePlayer player = new FakePlayer(clock);
        assertTrue(manager.handlePlayerJoin(player.target()));
        clock.advanceTo(0L);
        assertEquals("alpha_bell (1).nbs", manager.sessionStatus(player.id).orElseThrow().songFileName());
        assertEquals(VanillaInstrument.BELL, player.events.get(0).note().instrument());

        // Pause globally mid-song, ensure joining player hears nothing, then resume same folder -> preserves tick!
        assertEquals(1, manager.pauseAll());
        FakePlayer pausedJoiner = new FakePlayer(clock);
        assertFalse(manager.handlePlayerJoin(pausedJoiner.target()));
        int eventsAtPause = player.events.size();
        clock.advanceTo(20L);
        assertEquals(eventsAtPause, player.events.size());
        assertTrue(pausedJoiner.events.isEmpty());

        PlaylistSnapshot resumeSnap = PlaylistLoader.load(manager.nextReloadGeneration(), uneditedLegacyCfg, songsDir);
        assertTrue(manager.applyReloadSnapshot(resumeSnap, List.of(player.target(), pausedJoiner.target())));
        assertFalse(manager.isGloballyPaused());
        clock.advanceTo(24L);
        // Preserved alpha_bell (1).nbs plays its second note (key 49) instead of restarting at key 45
        assertEquals("alpha_bell (1).nbs", manager.sessionStatus(player.id).orElseThrow().songFileName());
        assertTrue(player.events.size() > eventsAtPause);
        assertNotEquals(player.events.get(0).note().pitch(), player.events.get(eventsAtPause).note().pitch());

        // Now delete old files, drop completely different file without editing config, and reload!
        Files.delete(songsDir.resolve("alpha_bell (1).nbs"));
        Files.delete(songsDir.resolve("beta_chime (1).nbs"));
        Files.write(songsDir.resolve("gamma_flute.nbs"), new NbsTestWriter()
                .name("Gamma Flute").tempoHundredths(1000).songLength(3)
                .addNote(0, 0, VanillaInstrument.FLUTE.nbsId(), 52)
                .toBytes());

        int beforeSwap = player.events.size();
        PlaylistSnapshot snap2 = PlaylistLoader.load(manager.nextReloadGeneration(), uneditedLegacyCfg, songsDir);
        assertTrue(snap2.autoDiscovered());
        assertEquals(1, snap2.loadedCount());
        assertTrue(manager.applyReloadSnapshot(snap2, List.of(player.target())));
        clock.advanceTo(24L);
        assertEquals("gamma_flute.nbs", manager.sessionStatus(player.id).orElseThrow().songFileName());
        assertEquals(VanillaInstrument.FLUTE, player.events.get(beforeSwap).note().instrument());
    }
}
