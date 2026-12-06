package dev.pikinote.playback;

/**
 * Cancellable handle representing a single scheduled playback wake-up for one player.
 */
public interface ScheduledHandle {

    void cancel();

    boolean isCancelled();
}
