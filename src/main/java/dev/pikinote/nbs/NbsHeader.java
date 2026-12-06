package dev.pikinote.nbs;

import java.util.Objects;

/**
 * Immutable metadata header parsed from a Classic (v0) or OpenNBS (v1-v6) file.
 */
public record NbsHeader(
        int formatVersion,
        int vanillaInstrumentCount,
        int headerSongLength,
        int layerCount,
        String name,
        String author,
        String originalAuthor,
        String description,
        int tempoHundredths,
        boolean autoSaveEnabled,
        int autoSaveDuration,
        int timeSignature,
        int minutesSpent,
        int leftClicks,
        int rightClicks,
        int notesAdded,
        int notesRemoved,
        String midiFileName,
        boolean loopEnabled,
        int maxLoopCount,
        int loopStartTick
) {
    public NbsHeader {
        if (formatVersion < 0 || formatVersion > NbsParser.MAX_SUPPORTED_VERSION) {
            throw new IllegalArgumentException("Unsupported NBS format version: " + formatVersion);
        }
        if (vanillaInstrumentCount < 0 || vanillaInstrumentCount > 255) {
            throw new IllegalArgumentException("vanillaInstrumentCount out of range: " + vanillaInstrumentCount);
        }
        if (headerSongLength < 0) {
            throw new IllegalArgumentException("headerSongLength must be non-negative: " + headerSongLength);
        }
        if (layerCount < 0) {
            throw new IllegalArgumentException("layerCount must be non-negative: " + layerCount);
        }
        if (tempoHundredths <= 0) {
            throw new IllegalArgumentException("tempoHundredths must be positive: " + tempoHundredths);
        }
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(author, "author");
        Objects.requireNonNull(originalAuthor, "originalAuthor");
        Objects.requireNonNull(description, "description");
        Objects.requireNonNull(midiFileName, "midiFileName");
    }

    /**
     * Returns the song tempo in NBS ticks per second (stored as hundredths in the NBS header).
     */
    public double tempoTicksPerSecond() {
        return tempoHundredths / 100.0;
    }
}
