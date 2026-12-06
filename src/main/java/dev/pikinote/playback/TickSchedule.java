package dev.pikinote.playback;

import dev.pikinote.nbs.NbsSong;

/**
 * Zero-drift tempo and tick conversion math between NBS ticks and Minecraft server ticks (20 TPS).
 * <p>
 * Target ticks are always derived directly from {@code nbsTick} relative to the start of the song
 * rather than accumulating rounded per-tick deltas, preventing drift even on fractional tempos
 * such as 12.25 ticks/sec.
 */
public final class TickSchedule {

    /** Standard Minecraft server tick rate (ticks per second). */
    public static final double SERVER_TICKS_PER_SECOND = 20.0;

    /** Milliseconds per Minecraft server tick. */
    public static final double MILLISECONDS_PER_SERVER_TICK = 1000.0 / SERVER_TICKS_PER_SECOND;

    private TickSchedule() {
    }

    /**
     * Converts a zero-based NBS tick index to its exact nearest zero-based Minecraft server tick
     * relative to the start of the song.
     *
     * @param nbsTick         Zero-based NBS tick (>= 0).
     * @param tempoHundredths Song tempo in hundredths of NBS ticks per second (> 0; e.g. 1000 = 10.00 t/s).
     */
    public static long nbsTickToServerTick(int nbsTick, int tempoHundredths) {
        if (nbsTick < 0) {
            throw new IllegalArgumentException("nbsTick must be non-negative: " + nbsTick);
        }
        if (tempoHundredths <= 0) {
            throw new IllegalArgumentException("tempoHundredths must be positive: " + tempoHundredths);
        }
        // nbsTick / (tempoHundredths / 100.0) * 20.0 == (nbsTick * 2000.0) / tempoHundredths
        return Math.round((nbsTick * 2000.0) / tempoHundredths);
    }

    /**
     * Computes the server tick offset at which the given song finishes playing (after its final inclusive NBS tick
     * plus any optional configured {@code songGapTicks}). Always returns at least {@code 1} so empty or extremely
     * fast songs can never trigger a zero-delay tight loop.
     */
    public static long songEndServerTick(NbsSong song, long songGapTicks) {
        int durationNbsTicks = Math.max(1, song.durationTicks());
        long endTick = Math.max(1L, nbsTickToServerTick(durationNbsTicks, song.header().tempoHundredths()));
        long safeGap = Math.max(0L, songGapTicks);
        return endTick + safeGap;
    }

    /**
     * Returns the duration of one NBS tick in milliseconds.
     */
    public static double millisecondsPerNbsTick(int tempoHundredths) {
        if (tempoHundredths <= 0) {
            throw new IllegalArgumentException("tempoHundredths must be positive: " + tempoHundredths);
        }
        return 100_000.0 / tempoHundredths;
    }

    /**
     * Returns the exact duration in seconds represented by {@code serverTicks} at 20 TPS.
     */
    public static double serverTicksToSeconds(long serverTicks) {
        return serverTicks / SERVER_TICKS_PER_SECOND;
    }
}
