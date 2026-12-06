package dev.pikinote.nbs;

import java.util.List;
import java.util.Objects;

/**
 * Immutable parsed NBS song containing both raw OpenNBS metadata/data and pre-baked playback frames.
 */
public record NbsSong(
        String fileName,
        NbsHeader header,
        List<NbsNote> rawNotes,
        List<NbsLayer> layers,
        List<NbsCustomInstrument> customInstruments,
        List<TickFrame> frames,
        int maxNoteTick,
        int skippedUnsupportedNotes,
        int mutedNotes,
        int playableNoteCount
) {
    public NbsSong {
        Objects.requireNonNull(fileName, "fileName");
        Objects.requireNonNull(header, "header");
        rawNotes = List.copyOf(Objects.requireNonNull(rawNotes, "rawNotes"));
        layers = List.copyOf(Objects.requireNonNull(layers, "layers"));
        customInstruments = List.copyOf(Objects.requireNonNull(customInstruments, "customInstruments"));
        frames = List.copyOf(Objects.requireNonNull(frames, "frames"));
    }

    /**
     * Returns the song's human-readable title, falling back to the filename if blank.
     */
    public String displayName() {
        String name = header.name().trim();
        return name.isEmpty() ? fileName : name;
    }

    /**
     * Returns the highest zero-based tick index belonging to the song (inclusive), or {@code -1} for an empty zero-length song.
     */
    public int lastTickInclusive() {
        if (maxNoteTick < 0 && header.headerSongLength() == 0) {
            return -1;
        }
        return Math.max(header.headerSongLength(), maxNoteTick);
    }

    /**
     * Total song duration in NBS ticks, including the final active tick.
     * For example, a song with notes from tick 0 through tick 256 inclusive has duration 257 ticks.
     */
    public int durationTicks() {
        int last = lastTickInclusive();
        return last < 0 ? 0 : last + 1;
    }

    /**
     * Total song duration in seconds derived from the song's own NBS tempo metadata.
     */
    public double durationSeconds() {
        return durationTicks() / header.tempoTicksPerSecond();
    }
}
