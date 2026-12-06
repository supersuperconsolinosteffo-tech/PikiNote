package dev.pikinote.playback;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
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
 * clean disconnect teardown, generation-guarded reload application without duplicate tasks, and safe shutdown.
 */
public final class PlaybackManager {

    private final ConcurrentHashMap<UUID, PlayerSession> sessions = new ConcurrentHashMap<>();
    private final AtomicReference<PlaylistSnapshot> currentSnapshot = new AtomicReference<>();
    private final AtomicLong reloadGeneration = new AtomicLong(0L);
    private final AtomicLong sessionIdGenerator = new AtomicLong(0L);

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
     * Returns the number of currently active (non-stopped) player playback sessions.
     */
    public int activeSessionCount() {
        return sessions.size();
    }

    /**
     * Returns an immutable status view of the specified player's active session, if any.
     */
    public Optional<SessionStatus> sessionStatus(UUID playerId) {
        PlayerSession session = sessions.get(playerId);
        return (session != null && !session.isStopped()) ? Optional.of(session.status()) : Optional.empty();
    }

    /**
     * Handles a player joining the server by starting a fresh, independent playback session
     * at the beginning of the playlist (song 0, tick 0) when auto-play is enabled and songs are loaded.
     * Existing sessions for all other players are untouched.
     *
     * @return {@code true} if a session was started for this player.
     */
    public synchronized boolean handlePlayerJoin(PlayerTarget target) {
        Objects.requireNonNull(target, "target");
        PlaylistSnapshot snapshot = currentSnapshot.get();
        if (snapshot == null || !snapshot.config().autoPlayOnJoin() || !snapshot.hasSongs()) {
            return false;
        }
        return startFreshSession(target, snapshot, snapshot.config().joinDelayTicks());
    }

    /**
     * Stops and cleans up the disconnecting player's playback session without affecting any other player.
     *
     * @return {@code true} if an active session was stopped.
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
     * Atomically applies a newly loaded {@link PlaylistSnapshot} if its generation is still current.
     * Stops every existing player session first so reload can never leak tasks or produce overlapping music,
     * then starts a fresh independent session for each online player if auto-play is enabled and songs exist.
     *
     * @return {@code true} if this snapshot was applied, or {@code false} if superseded by a newer reload.
     */
    public synchronized boolean applyReloadSnapshot(
            PlaylistSnapshot newSnapshot,
            Collection<? extends PlayerTarget> onlinePlayers
    ) {
        Objects.requireNonNull(newSnapshot, "newSnapshot");
        Objects.requireNonNull(onlinePlayers, "onlinePlayers");

        if (newSnapshot.generation() < reloadGeneration.get()) {
            return false;
        }

        currentSnapshot.set(newSnapshot);
        stopAll();

        if (!newSnapshot.config().autoPlayOnJoin() || !newSnapshot.hasSongs()) {
            return true;
        }

        for (PlayerTarget target : onlinePlayers) {
            if (target != null && target.sink().isOnline()) {
                startFreshSession(target, newSnapshot, 0L);
            }
        }
        return true;
    }

    /**
     * Stops and removes every active player playback session (called on reload and plugin disable).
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

        boolean scheduled = session.start(initialDelayTicks);
        if (!scheduled) {
            sessions.remove(playerId, session);
        }
        return scheduled;
    }
}
