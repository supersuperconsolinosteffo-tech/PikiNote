package dev.pikinote.playback;

import dev.pikinote.nbs.NbsSong;
import dev.pikinote.nbs.PlayableNote;
import dev.pikinote.nbs.TickFrame;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Completely independent, self-rescheduling playback session for a single player.
 * <p>
 * Maintains its own song index, frame cursor, and elapsed server tick counter with zero shared global timer.
 * At most one scheduled task is active per player at any time; empty ticks are skipped without waking up
 * the scheduler, and all simultaneous notes at a tick are dispatched within a single wake-up directly to
 * that player's private {@link SoundSink}.
 */
public final class PlayerSession {

    private final UUID playerId;
    private final long sessionId;
    private final PlaylistSnapshot snapshot;
    private final SoundSink sink;
    private final PlayerTaskScheduler scheduler;
    private final Runnable onTermination;

    private int songIndex = 0;
    private int nextFrameIndex = 0;
    private long songElapsedServerTicks = 0L;
    private int currentNbsTick = 0;
    private boolean started = false;
    private boolean stopped = false;
    private boolean terminationNotified = false;
    private long taskToken = 0L;
    private ScheduledHandle activeTask = null;

    public PlayerSession(
            UUID playerId,
            long sessionId,
            PlaylistSnapshot snapshot,
            SoundSink sink,
            PlayerTaskScheduler scheduler,
            Runnable onTermination
    ) {
        this.playerId = Objects.requireNonNull(playerId, "playerId");
        this.sessionId = sessionId;
        this.snapshot = Objects.requireNonNull(snapshot, "snapshot");
        this.sink = Objects.requireNonNull(sink, "sink");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
        this.onTermination = Objects.requireNonNull(onTermination, "onTermination");
        if (!snapshot.hasSongs()) {
            throw new IllegalArgumentException("Cannot create PlayerSession with an empty playlist snapshot");
        }
    }

    public UUID playerId() {
        return playerId;
    }

    public long sessionId() {
        return sessionId;
    }

    public PlaylistSnapshot snapshot() {
        return snapshot;
    }

    public synchronized boolean isStopped() {
        return stopped;
    }

    public synchronized SessionStatus status() {
        NbsSong song = snapshot.loadedSongs().get(songIndex);
        return new SessionStatus(
                playerId,
                sessionId,
                songIndex,
                song.fileName(),
                song.displayName(),
                currentNbsTick,
                songElapsedServerTicks,
                started,
                stopped
        );
    }

    /**
     * Starts this session from the very first song (index 0) at tick zero after {@code initialDelayTicks}.
     * Calling {@code start} more than once or after {@link #stop()} is safely ignored.
     *
     * @return {@code true} if the initial task was scheduled successfully.
     */
    public synchronized boolean start(long initialDelayTicks) {
        if (started || stopped) {
            return false;
        }
        if (!sink.isOnline()) {
            stop();
            return false;
        }
        started = true;
        songIndex = 0;
        nextFrameIndex = 0;
        songElapsedServerTicks = 0L;
        currentNbsTick = 0;

        long safeDelay = Math.max(0L, initialDelayTicks);
        // advanceTicks is 0 on initial launch so playback always begins at exact tick 0 of song 0.
        return scheduleNext(safeDelay, 0L);
    }

    /**
     * Stops this session immediately, cancels its active scheduled task if any, and triggers cleanup once.
     * Safe to invoke from any thread and idempotent across repeated calls.
     */
    public void stop() {
        ScheduledHandle toCancel;
        boolean notify;
        synchronized (this) {
            stopped = true;
            taskToken++;
            toCancel = activeTask;
            activeTask = null;
            notify = !terminationNotified;
            terminationNotified = true;
        }
        if (toCancel != null) {
            toCancel.cancel();
        }
        if (notify) {
            onTermination.run();
        }
    }

    private void onWakeUp(long expectedToken, long advanceServerTicks) {
        synchronized (this) {
            if (stopped || expectedToken != taskToken) {
                return;
            }
            activeTask = null;

            if (!sink.isOnline()) {
                stop();
                return;
            }

            songElapsedServerTicks += advanceServerTicks;
            List<NbsSong> songs = snapshot.loadedSongs();
            float masterVolume = snapshot.config().volume();
            long songGapTicks = snapshot.config().songGapTicks();

            // Bounded loop protects against pathological playlists where endTick could somehow be reached immediately.
            int transitions = 0;
            while (transitions <= songs.size()) {
                NbsSong currentSong = songs.get(songIndex);
                int tempoHundredths = currentSong.header().tempoHundredths();
                List<TickFrame> frames = currentSong.frames();

                // Dispatch all frames due at or before this server tick (supports simultaneous notes & fast tempos).
                while (nextFrameIndex < frames.size()) {
                    TickFrame frame = frames.get(nextFrameIndex);
                    long frameServerTick = TickSchedule.nbsTickToServerTick(frame.tick(), tempoHundredths);
                    if (frameServerTick > songElapsedServerTicks) {
                        break;
                    }
                    currentNbsTick = frame.tick();
                    for (PlayableNote note : frame.notes()) {
                        sink.playNote(note, masterVolume);
                    }
                    nextFrameIndex++;
                }

                // If more notes remain in the current song, jump directly to the next active frame (skipping empty ticks).
                if (nextFrameIndex < frames.size()) {
                    TickFrame nextFrame = frames.get(nextFrameIndex);
                    long nextServerTick = TickSchedule.nbsTickToServerTick(nextFrame.tick(), tempoHundredths);
                    long delay = Math.max(1L, nextServerTick - songElapsedServerTicks);
                    scheduleNext(delay, delay);
                    return;
                }

                // All notes in the current song have played; wait until the end of the final NBS tick (+ optional gap).
                long endServerTick = TickSchedule.songEndServerTick(currentSong, songGapTicks);
                if (songElapsedServerTicks < endServerTick) {
                    long delay = endServerTick - songElapsedServerTicks;
                    scheduleNext(delay, delay);
                    return;
                }

                // Transition sequentially to the next song in the playlist (looping back to 0 indefinitely).
                songIndex = (songIndex + 1) % songs.size();
                nextFrameIndex = 0;
                songElapsedServerTicks = 0L;
                currentNbsTick = 0;
                transitions++;
            }

            // Fallback safeguard: always wait at least 1 tick before trying again.
            scheduleNext(1L, 1L);
        }
    }

    private boolean scheduleNext(long delayTicks, long advanceServerTicks) {
        if (stopped) {
            return false;
        }
        long token = ++taskToken;
        ScheduledHandle handle = scheduler.scheduleDelayed(
                delayTicks,
                () -> onWakeUp(token, advanceServerTicks),
                () -> onRetired(token)
        );
        if (handle == null) {
            stop();
            return false;
        }
        activeTask = handle;
        return true;
    }

    private void onRetired(long expectedToken) {
        boolean shouldStop;
        synchronized (this) {
            shouldStop = !stopped && expectedToken == taskToken;
        }
        if (shouldStop) {
            stop();
        }
    }
}
