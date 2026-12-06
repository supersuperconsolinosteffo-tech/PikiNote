package dev.pikinote.nbs;

/**
 * Pure OpenNBS-to-Minecraft conversion formulas for note pitch, velocity/layer volume, and stereo panning.
 */
public final class PitchConverter {

    /** Lowest vanilla Minecraft Note Block key (F#3, click 0, pitch 0.5). */
    public static final int MIN_VANILLA_KEY = 33;
    /** Center vanilla Minecraft Note Block key (F#4, click 12, pitch 1.0). */
    public static final int BASE_VANILLA_KEY = 45;
    /** Highest vanilla Minecraft Note Block key (F#5, click 24, pitch 2.0). */
    public static final int MAX_VANILLA_KEY = 57;

    /** Minimum sound pitch accepted by vanilla Minecraft clients. */
    public static final float MIN_PITCH = 0.5f;
    /** Maximum sound pitch accepted by vanilla Minecraft clients. */
    public static final float MAX_PITCH = 2.0f;

    /** Maximum master volume multiplier allowed in PikiNote configuration. */
    public static final float MAX_MASTER_VOLUME = 2.0f;

    /** OpenNBS centered panning value (0 = 2 blocks left, 100 = center, 200 = 2 blocks right). */
    public static final int CENTER_PANNING = 100;
    /** Maximum lateral stereo distance in blocks per OpenNBS specification. */
    public static final double MAX_STEREO_BLOCKS = 2.0;

    private PitchConverter() {
    }

    /**
     * Computes the unclamped mathematical frequency ratio {@code 2^((key - 45 + finePitchCents / 100) / 12)}.
     */
    public static double toRawPitch(int nbsKey, int finePitchCents) {
        double semitones = (nbsKey - BASE_VANILLA_KEY) + (finePitchCents / 100.0);
        return Math.pow(2.0, semitones / 12.0);
    }

    /**
     * Converts an NBS key and optional fine detune (cents) into a Minecraft sound pitch within {@code [0.5f, 2.0f]}.
     *
     * @param nbsKey                 Piano key index (0-87; 33-57 is vanilla F#3-F#5).
     * @param finePitchCents         Fine pitch offset in cents (+/-100 = +/-1 semitone).
     * @param transposeOutOfRange    If {@code true}, pitches outside F#3-F#5 are folded by octaves (+/-12 semitones)
     *                               to preserve pitch class; if {@code false}, raw pitch is directly clamped.
     * @return Minecraft pitch factor guaranteed to be within {@code [0.5f, 2.0f]}.
     */
    public static float toMinecraftPitch(int nbsKey, int finePitchCents, boolean transposeOutOfRange) {
        double semitones = (nbsKey - BASE_VANILLA_KEY) + (finePitchCents / 100.0);
        if (transposeOutOfRange) {
            while (semitones < -12.0) {
                semitones += 12.0;
            }
            while (semitones > 12.0) {
                semitones -= 12.0;
            }
        }
        float pitch = (float) Math.pow(2.0, semitones / 12.0);
        return clampPitch(pitch);
    }

    /**
     * Converts an NBS key and fine pitch using direct clamping to {@code [0.5f, 2.0f]}.
     */
    public static float toMinecraftPitchClamped(int nbsKey, int finePitchCents) {
        return toMinecraftPitch(nbsKey, finePitchCents, false);
    }

    /**
     * Returns whether an NBS key and fine pitch lie within Minecraft's native 2-octave Note Block range (F#3-F#5).
     */
    public static boolean isWithinVanillaRange(int nbsKey, int finePitchCents) {
        double semitones = (nbsKey - BASE_VANILLA_KEY) + (finePitchCents / 100.0);
        return semitones >= -12.0 && semitones <= 12.0;
    }

    public static float clampPitch(float pitch) {
        if (!Float.isFinite(pitch) || pitch < MIN_PITCH) {
            return MIN_PITCH;
        }
        if (pitch > MAX_PITCH) {
            return MAX_PITCH;
        }
        return pitch;
    }

    /**
     * Computes normalized note gain in {@code [0.0f, 1.0f]} from layer volume (0-100) and note velocity (0-100),
     * matching the OpenNBS formula {@code (layer_volume * note_velocity) / 100} divided by 100.
     */
    public static float computeBaseGain(int layerVolume, int noteVelocity) {
        int clampedLayer = clampRange(layerVolume, 0, 100);
        int clampedNote = clampRange(noteVelocity, 0, 100);
        return (clampedLayer * clampedNote) / 10_000.0f;
    }

    /**
     * Scales a pre-baked note gain by the configured master volume, clamped to {@code [0.0f, MAX_MASTER_VOLUME]}.
     */
    public static float scaleVolume(float baseGain, float masterVolume) {
        if (!Float.isFinite(baseGain) || !Float.isFinite(masterVolume) || baseGain <= 0.0f || masterVolume <= 0.0f) {
            return 0.0f;
        }
        float clampedMaster = Math.min(masterVolume, MAX_MASTER_VOLUME);
        return Math.min(baseGain * clampedMaster, MAX_MASTER_VOLUME);
    }

    /**
     * Combines layer stereo panning and note panning per the official OpenNBS specification:
     * if layer panning is 100 (center), note panning is used unchanged; otherwise {@code (layer + note) / 2}.
     */
    public static double combinePanning(int layerStereo, int notePanning) {
        int clampedLayer = clampRange(layerStereo, 0, 200);
        int clampedNote = clampRange(notePanning, 0, 200);
        if (clampedLayer == CENTER_PANNING) {
            return clampedNote;
        }
        return (clampedLayer + clampedNote) / 2.0;
    }

    /**
     * Converts combined OpenNBS panning (0-200) to a horizontal lateral offset in blocks
     * ({@code -2.0} = left, {@code 0.0} = center, {@code +2.0} = right).
     */
    public static double panningToBlockOffset(double effectivePanning) {
        double clamped = Math.max(0.0, Math.min(200.0, effectivePanning));
        return ((clamped - CENTER_PANNING) / 100.0) * MAX_STEREO_BLOCKS;
    }

    /**
     * Projects a signed lateral stereo offset (negative = left, positive = right) onto horizontal world X/Z deltas
     * based on a Minecraft player's yaw in degrees (0 = South/+Z, 90 = West/-X, 180 = North/-Z, -90 = East/+X).
     *
     * @return a 2-element array {@code {dx, dz}}.
     */
    public static double[] horizontalStereoOffset(float yawDegrees, double rightBlockOffset) {
        if (Math.abs(rightBlockOffset) < 1e-9) {
            return new double[] {0.0, 0.0};
        }
        double yawRad = Math.toRadians(yawDegrees);
        double rightX = -Math.cos(yawRad);
        double rightZ = -Math.sin(yawRad);
        return new double[] {rightX * rightBlockOffset, rightZ * rightBlockOffset};
    }

    private static int clampRange(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
