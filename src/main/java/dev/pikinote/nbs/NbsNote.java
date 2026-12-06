package dev.pikinote.nbs;

/**
 * Raw note block event parsed directly from Part 2 of an NBS file.
 *
 * @param tick       Zero-based horizontal tick position.
 * @param layer      Zero-based vertical layer index.
 * @param instrument Unsigned instrument ID (0-15 are vanilla MC 1.21.11 Note Block instruments).
 * @param key        Piano key index (0-87; 33-57 is Minecraft's vanilla 2-octave range F#3-F#5).
 * @param velocity   Per-note volume percentage (0-100; defaults to 100 in NBS v0-v3).
 * @param panning    Per-note stereo panning (0-200; 0 = 2 blocks left, 100 = center, 200 = 2 blocks right).
 * @param pitchCents Fine detune in cents (signed 16-bit; +/-100 cents = +/-1 semitone; 0 in NBS v0-v3).
 */
public record NbsNote(
        int tick,
        int layer,
        int instrument,
        int key,
        int velocity,
        int panning,
        int pitchCents
) {
    public NbsNote {
        if (tick < 0) {
            throw new IllegalArgumentException("tick must be non-negative: " + tick);
        }
        if (layer < 0) {
            throw new IllegalArgumentException("layer must be non-negative: " + layer);
        }
        if (instrument < 0 || instrument > 255) {
            throw new IllegalArgumentException("instrument must be in 0..255: " + instrument);
        }
    }
}
