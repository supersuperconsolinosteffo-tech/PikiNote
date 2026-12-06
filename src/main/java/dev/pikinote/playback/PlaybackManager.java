package dev.pikinote.playback;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Coordinates all independent per-player {@link PlayerSession} instances.
 * <p>
 * Enforces strictly one active session per online player, zero shared playback position or global timer,
 * clean disconnect teardown, global pause via {@code /pikinote stop} preserving playback progress,
 * generation-guarded reload application without duplicate tasks, and safe shutdown.
 */
public final class PlaybackManager {

    private final ConcurrentHashMap<UUID, PlayerSession> sessions = new ConcurrentHashMap<>();
    private final AtomicReference<PlaylistSnapshot> currentSnapshot = new AtomicReference<>();
    private final AtomicLong reloadGeneration = new AtomicLong(0L);
    private final AtomicLong sessionIdGenerator = new AtomicLong(0L);
    private volatile boolean globallyPaused = false;

    /**
     * Allocates a new monotonically increasing generation token for an upcoming asynchronous reload.
     */
    public long nextReloadGeneration() {
        return reloadGeneration.incrementAndGet();
    }

    /**
     * Returns the latest loaded {@link PlaylistSnapshot}, or empty if initial loading has not yet completed.
     */
    public Optional<PlaylistSnapshot> currentSnapshot() {
        return Optional.ofNullable(currentSnapshot.get());
    }

    /**
     * Returns whether music playback is currently paused globally via {@code /pikinote stop}.
     */
    public boolean isGloballyPaused() {
        return globallyPaused;
    }

    /**
     * Returns the number of currently actively playing (non-paused, non-stopped) player playback sessions.
     */
    public int activeSessionCount() {
        int count = 0;
        for (PlayerSession session : sessions.values()) {
            if (!session.isStopped() && !session.isPaused()) {
                count++;
            }
        }
        return count;
    }

    /**
     * Returns the number of currently paused player sessions with preserved playback positions.
     */
    public int pausedSessionCount() {
        int count = 0;
        for (PlayerSession session : sessions.values()) {
            if (session.isPaused()) {
                count++;
            }
        }
        return count;
    }

    /**
     * Returns an immutable status view of the specified player's active or paused session, if any.
     */
    public Optional<SessionStatus> sessionStatus(UUID playerId) {
        PlayerSession session = sessions.get(playerId);
        return (session != null && !session.isStopped()) ? Optional.of(session.status()) : Optional.empty();
    }

    /**
     * Handles a player joining the server by starting a fresh, independent playback session
     * at the beginning of the playlist (song 0, tick 0) when auto-play is enabled, songs are loaded,
     * and playback is not globally paused. Existing sessions for all other players are untouched.
     *
     * @return {@code true} if a session was started for this player.
     */
    public synchronized boolean handlePlayerJoin(PlayerTarget target) {
        Objects.requireNonNull(target, "target");
        if (globallyPaused) {
            return false;
        }
        PlaylistSnapshot snapshot = currentSnapshot.get();
        if (snapshot == null || !snapshot.config().autoPlayOnJoin() || !snapshot.hasSongs()) {
            return false;
        }
        return startFreshSession(target, snapshot, snapshot.config().joinDelayTicks());
    }

    /**
     * Stops and cleans up the disconnecting player's active or paused playback session without affecting any other player.
     *
     * @return {@code true} if a session was stopped and removed.
     */
    public synchronized boolean handlePlayerQuit(UUID playerId) {
        Objects.requireNonNull(playerId, "playerId");
        PlayerSession existing = sessions.remove(playerId);
        if (existing != null) {
            existing.stop();
            return true;
        }
        return false;
    }

    /**
     * Enables global pause across the server: immediately suspends all active sessions, cancels their
     * scheduled playback tasks, silences ringing note-block sounds for those players, and blocks playback
     * for any players joining or reconnecting until {@code /pikinote reload} is executed or the server restarts.
     * <p>
     * Each currently active session's song and tick progress is preserved intact. Any asynchronous reload
     * already in flight prior to this call is invalidated so it cannot inadvertently resume playback.
     *
     * @return Number of sessions that transitioned from active to paused.
     */
    public synchronized int pauseAll() {
        globallyPaused = true;
        reloadGeneration.incrementAndGet();
        int newlyPaused = 0;
        for (PlayerSession session : sessions.values()) {
            if (session.pause()) {
                newlyPaused++;
            }
        }
        return newlyPaused;
    }

    /**
     * Atomically applies a newly loaded {@link PlaylistSnapshot} if its generation is still current,
     * clearing any active global pause (used by {@code /pikinote reload} and startup).
     *
     * @return {@code true} if this snapshot was applied, or {@code false} if superseded by a newer reload or pause.
     */
    public synchronized boolean applyReloadSnapshot(
            PlaylistSnapshot newSnapshot,
            Collection<? extends PlayerTarget> onlinePlayers
    ) {
        return applyReloadSnapshot(newSnapshot, onlinePlayers, true);
    }

    /**
     * Atomically applies a newly loaded {@link PlaylistSnapshot} if its generation is still current.
     * Clears every existing player session first so reload can never leak tasks or produce overlapping music.
     * When {@code clearGlobalPause} is {@code false} and playback is currently globally paused, the new
     * playlist snapshot is stored immediately without scheduling tasks or playing any sound; paused cursors
     * whose songs remain in the updated playlist stay preserved until {@code /pikinote reload}.
     *
     * @return {@code true} if this snapshot was applied, or {@code false} if superseded by a newer reload or pause.
     */
    public synchronized boolean applyReloadSnapshot(
            PlaylistSnapshot newSnapshot,
            Collection<? extends PlayerTarget> onlinePlayers,
            boolean clearGlobalPause
    ) {
        Objects.requireNonNull(newSnapshot, "newSnapshot");
        Objects.requireNonNull(onlinePlayers, "onlinePlayers");

        if (newSnapshot.generation() < reloadGeneration.get()) {
            return false;
        }

        boolean wasGloballyPaused = globallyPaused;
        Map<UUID, PlayerSession.SavedPosition> savedPositions = new HashMap<>();
        if (wasGloballyPaused) {
            for (Map.Entry<UUID, PlayerSession> entry : sessions.entrySet()) {
                PlayerSession session = entry.getValue();
                if (session.isPaused()) {
                    savedPositions.put(entry.getKey(), session.capturePosition());
                }
            }
        }

        boolean keepPaused = wasGloballyPaused && !clearGlobalPause;
        globallyPaused = keepPaused;
        currentSnapshot.set(newSnapshot);
        stopAll();

        if (!newSnapshot.config().autoPlayOnJoin() || !newSnapshot.hasSongs()) {
            return true;
        }

        if (keepPaused) {
            for (PlayerTarget target : onlinePlayers) {
                if (target != null && target.sink().isOnline()) {
                    PlayerSession.SavedPosition saved = savedPositions.get(target.playerId());
                    if (saved != null) {
                        PlayerSession session = registerSession(target, newSnapshot);
                        if (!session.initPausedAt(saved)) {
                            sessions.remove(target.playerId(), session);
                        }
                    }
                }
            }
            return true;
        }

        for (PlayerTarget target : onlinePlayers) {
            if (target != null && target.sink().isOnline()) {
                PlayerSession.SavedPosition saved = savedPositions.get(target.playerId());
                if (saved != null) {
                    startResumedSession(target, newSnapshot, saved);
                } else {
                    startFreshSession(target, newSnapshot, 0L);
                }
            }
        }
        return true;
    }

    /**
     * Stops and removes every active or paused player playback session (called on reload and plugin disable).
     */
    public synchronized void stopAll() {
        List<PlayerSession> active = new ArrayList<>(sessions.values());
        sessions.clear();
        for (PlayerSession session : active) {
            session.stop();
        }
    }

    /**
     * Human-readable summary of current playback state for {@code /pikinote info}.
     */
    public String playbackStatusSummary() {
        if (globallyPaused) {
            int paused = pausedSessionCount();
            return paused > 0
                    ? "Paused globally (" + paused + (paused == 1 ? " session preserved" : " sessions preserved")
                    + "; run /pikinote reload to resume)"
                    : "Paused globally (run /pikinote reload to resume)";
        }
        PlaylistSnapshot snapshot = currentSnapshot.get();
        if (snapshot == null) {
            return "Loading initial playlist...";
        }
        if (!snapshot.hasSongs()) {
            return "Stopped (no valid songs loaded)";
        }
        if (!snapshot.config().autoPlayOnJoin()) {
            return "Disabled (auto-play-on-join is false)";
        }
        int active = activeSessionCount();
        if (active == 0) {
            return "Idle (ready; no active player sessions)";
        }
        return "Playing (" + active + (active == 1 ? " active session)" : " active sessions)");
    }

    private boolean startFreshSession(PlayerTarget target, PlaylistSnapshot snapshot, long initialDelayTicks) {
        PlayerSession session = registerSession(target, snapshot);
        boolean scheduled = session.start(initialDelayTicks);
        if (!scheduled) {
            sessions.remove(target.playerId(), session);
        }
        return scheduled;
    }

    private boolean startResumedSession(
            PlayerTarget target,
            PlaylistSnapshot snapshot,
            PlayerSession.SavedPosition savedPosition
    ) {
        PlayerSession session = registerSession(target, snapshot);
        boolean scheduled = session.startFromPosition(savedPosition);
        if (!scheduled) {
            sessions.remove(target.playerId(), session);
        }
        return scheduled;
    }

    private PlayerSession registerSession(PlayerTarget target, PlaylistSnapshot snapshot) {
        UUID playerId = target.playerId();
        long sessionId = sessionIdGenerator.incrementAndGet();

        // Use a holder array so the termination callback removes only this exact session instance.
        PlayerSession[] holder = new PlayerSession[1];
        PlayerSession session = new PlayerSession(
                playerId,
                sessionId,
                snapshot,
                target.sink(),
                target.scheduler(),
                () -> {
                    PlayerSession self = holder[0];
                    if (self != null) {
                        sessions.remove(playerId, self);
                    }
                }
        );
        holder[0] = session;

        // Atomically replace any prior session for the same player and immediately stop it.
        PlayerSession previous = sessions.put(playerId, session);
        if (previous != null) {
            previous.stop();
        }
        return session;
    }
}
