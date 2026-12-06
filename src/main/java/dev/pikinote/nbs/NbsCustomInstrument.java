package dev.pikinote.nbs;

import java.util.Objects;

/**
 * Custom instrument definition parsed from Part 4 of an NBS file.
 * Stored for metadata accuracy and diagnostics; vanilla Minecraft clients without resource packs
 * cannot play arbitrary custom sound files, so custom-instrument notes are skipped with a load warning.
 */
public record NbsCustomInstrument(
        int index,
        String name,
        String soundFile,
        int soundKey,
        boolean pressKey
) {
    public NbsCustomInstrument {
        if (index < 0) {
            throw new IllegalArgumentException("index must be non-negative: " + index);
        }
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(soundFile, "soundFile");
    }
}
