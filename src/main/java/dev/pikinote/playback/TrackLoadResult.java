package dev.pikinote.playback;

import dev.pikinote.nbs.NbsSong;

import java.util.List;
import java.util.Objects;

/**
 * Load/validation outcome for a single configured playlist track entry.
 */
public record TrackLoadResult(
        String fileName,
        boolean loaded,
        NbsSong song,
        String errorMessage,
        List<String> warnings
) {
    public TrackLoadResult {
        Objects.requireNonNull(fileName, "fileName");
        warnings = List.copyOf(Objects.requireNonNull(warnings, "warnings"));
        if (loaded && song == null) {
            throw new IllegalArgumentException("Loaded TrackLoadResult must include a non-null song");
        }
        if (!loaded && (errorMessage == null || errorMessage.isBlank())) {
            throw new IllegalArgumentException("Failed TrackLoadResult must include an error message");
        }
    }

    public static TrackLoadResult success(String fileName, NbsSong song, List<String> warnings) {
        return new TrackLoadResult(fileName, true, song, null, warnings);
    }

    public static TrackLoadResult failure(String fileName, String errorMessage) {
        return new TrackLoadResult(fileName, false, null, errorMessage, List.of());
    }
}
