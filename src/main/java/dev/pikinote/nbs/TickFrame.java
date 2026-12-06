package dev.pikinote.nbs;

import java.util.List;
import java.util.Objects;

/**
 * All simultaneous audible notes scheduled at a single NBS tick.
 * Empty ticks are omitted from {@link NbsSong#frames()} so silence consumes zero scheduler work.
 */
public record TickFrame(int tick, List<PlayableNote> notes) {
    public TickFrame {
        if (tick < 0) {
            throw new IllegalArgumentException("tick must be non-negative: " + tick);
        }
        Objects.requireNonNull(notes, "notes");
        notes = List.copyOf(notes);
    }
}
