package dev.pikinote.playback;

import dev.pikinote.nbs.NbsSong;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Immutable snapshot of {@code .nbs} files currently scanned from {@code plugins/PikiNote/songs/},
 * separating valid, loadable tracks from invalid/malformed files with human-readable reasons.
 */
public final class SongLibrary {

    /** A valid, parsed {@code .nbs} song available to include in the global playlist. */
    public record ValidSong(String fileName, NbsSong song, List<String> warnings) {
        public ValidSong {
            Objects.requireNonNull(fileName, "fileName");
            Objects.requireNonNull(song, "song");
            warnings = List.copyOf(Objects.requireNonNull(warnings, "warnings"));
        }
    }

    /** An unreadable, malformed, or unsupported {@code .nbs} file found in {@code songs/}. */
    public record InvalidSong(String fileName, String reason) {
        public InvalidSong {
            Objects.requireNonNull(fileName, "fileName");
            Objects.requireNonNull(reason, "reason");
        }
    }

    private final List<ValidSong> validSongs;
    private final List<InvalidSong> invalidSongs;
    private final Map<String, ValidSong> exactLookup;
    private final Map<String, ValidSong> lowerLookup;
    private final Map<String, InvalidSong> invalidLowerLookup;

    public SongLibrary(List<ValidSong> validSongs, List<InvalidSong> invalidSongs) {
        this.validSongs = List.copyOf(Objects.requireNonNull(validSongs, "validSongs"));
        this.invalidSongs = List.copyOf(Objects.requireNonNull(invalidSongs, "invalidSongs"));

        Map<String, ValidSong> exact = new LinkedHashMap<>();
        Map<String, ValidSong> lower = new LinkedHashMap<>();
        for (ValidSong entry : this.validSongs) {
            exact.put(entry.fileName(), entry);
            lower.putIfAbsent(normalizeKey(entry.fileName()), entry);
        }
        this.exactLookup = Collections.unmodifiableMap(exact);
        this.lowerLookup = Collections.unmodifiableMap(lower);

        Map<String, InvalidSong> invalidLower = new LinkedHashMap<>();
        for (InvalidSong bad : this.invalidSongs) {
            invalidLower.putIfAbsent(normalizeKey(bad.fileName()), bad);
        }
        this.invalidLowerLookup = Collections.unmodifiableMap(invalidLower);
    }

    public static SongLibrary empty() {
        return new SongLibrary(List.of(), List.of());
    }

    public List<ValidSong> validSongs() {
        return validSongs;
    }

    public List<InvalidSong> invalidSongs() {
        return invalidSongs;
    }

    /**
     * Resolves a playlist entry to a valid scanned song, preferring exact filename match
     * and falling back to case-insensitive slash-normalized lookup.
     */
    public Optional<ValidSong> findValid(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return Optional.empty();
        }
        String trimmed = fileName.trim().replace('\\', '/');
        ValidSong exact = exactLookup.get(trimmed);
        if (exact != null) {
            return Optional.of(exact);
        }
        return Optional.ofNullable(lowerLookup.get(normalizeKey(trimmed)));
    }

    /**
     * Returns the invalid-file reason if {@code fileName} corresponds to a malformed/unreadable song on disk.
     */
    public Optional<InvalidSong> findInvalid(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(invalidLowerLookup.get(normalizeKey(fileName)));
    }

    public static String normalizeKey(String fileName) {
        return fileName == null ? "" : fileName.trim().replace('\\', '/').toLowerCase(Locale.ROOT);
    }
}
