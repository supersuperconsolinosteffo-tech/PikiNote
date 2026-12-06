package dev.pikinote.nbs;

import java.util.Objects;

/**
 * Layer metadata parsed from Part 3 of an NBS file.
 *
 * @param index  Zero-based layer index.
 * @param name   Display name of the layer.
 * @param lock   Lock state in OpenNBS v4+: {@code 0} = unlocked, {@code 1} = locked (muted), {@code 2} = solo.
 * @param volume Layer volume percentage (0-100).
 * @param stereo Layer stereo panning (0-200; 0 = 2 blocks left, 100 = center, 200 = 2 blocks right).
 */
public record NbsLayer(
        int index,
        String name,
        int lock,
        int volume,
        int stereo
) {
    public static final int LOCK_UNLOCKED = 0;
    public static final int LOCK_MUTED = 1;
    public static final int LOCK_SOLO = 2;

    public static final int DEFAULT_VOLUME = 100;
    public static final int DEFAULT_STEREO = 100;

    public NbsLayer {
        if (index < 0) {
            throw new IllegalArgumentException("index must be non-negative: " + index);
        }
        Objects.requireNonNull(name, "name");
    }

    public boolean isMuted() {
        return lock == LOCK_MUTED;
    }

    public boolean isSolo() {
        return lock == LOCK_SOLO;
    }
}
