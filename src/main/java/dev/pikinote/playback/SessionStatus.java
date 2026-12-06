package dev.pikinote.playback;

import java.util.UUID;

/**
 * Immutable read-only snapshot of an individual player's current playback state.
 */
public record SessionStatus(
        UUID playerId,
        long sessionId,
        int songIndex,
        String songFileName,
        String songDisplayName,
        int currentNbsTick,
        long songElapsedServerTicks,
        boolean started,
        boolean paused,
        boolean stopped
) {
}
