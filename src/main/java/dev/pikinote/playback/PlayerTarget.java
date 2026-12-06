package dev.pikinote.playback;

import java.util.Objects;
import java.util.UUID;

/**
 * Encapsulates an individual online player's private sound sink and dedicated entity scheduler.
 */
public record PlayerTarget(UUID playerId, SoundSink sink, PlayerTaskScheduler scheduler) {
    public PlayerTarget {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(sink, "sink");
        Objects.requireNonNull(scheduler, "scheduler");
    }
}
