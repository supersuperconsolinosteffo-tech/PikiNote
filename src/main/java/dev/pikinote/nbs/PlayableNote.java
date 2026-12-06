package dev.pikinote.nbs;

import java.util.Objects;

/**
 * Pre-computed audible note ready for zero-allocation playback during a player session.
 *
 * @param instrument         Mapped vanilla Minecraft 1.21.11 Note Block instrument.
 * @param baseGain           Combined layer volume and note velocity gain in {@code (0.0f, 1.0f]}.
 * @param pitch              Final Minecraft sound pitch in {@code [0.5f, 2.0f]}.
 * @param panningBlockOffset Lateral stereo offset in blocks ({@code -2.0} = left, {@code 0.0} = center, {@code +2.0} = right).
 */
public record PlayableNote(
        VanillaInstrument instrument,
        float baseGain,
        float pitch,
        double panningBlockOffset
) {
    private static final double CENTER_EPSILON = 1e-6;

    public PlayableNote {
        Objects.requireNonNull(instrument, "instrument");
        if (!Float.isFinite(baseGain) || baseGain < 0.0f || baseGain > 1.0f) {
            throw new IllegalArgumentException("baseGain must be in [0.0, 1.0]: " + baseGain);
        }
        if (!Float.isFinite(pitch) || pitch < PitchConverter.MIN_PITCH || pitch > PitchConverter.MAX_PITCH) {
            throw new IllegalArgumentException("pitch must be in [0.5, 2.0]: " + pitch);
        }
    }

    /**
     * Returns {@code true} when the note has no stereo offset and should play directly on the player entity.
     */
    public boolean isCentered() {
        return Math.abs(panningBlockOffset) < CENTER_EPSILON;
    }
}
