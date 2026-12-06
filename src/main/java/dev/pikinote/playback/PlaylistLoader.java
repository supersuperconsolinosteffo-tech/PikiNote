package dev.pikinote.playback;

import dev.pikinote.nbs.NbsParseException;
import dev.pikinote.nbs.NbsParser;
import dev.pikinote.nbs.NbsSong;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Loads and validates all configured {@code .nbs} songs from the plugin's {@code songs/} directory.
 * Designed to execute safely off the main Minecraft server thread.
 */
public final class PlaylistLoader {

    private PlaylistLoader() {
    }

    /**
     * Ensures {@code songsDir} exists, creating an empty directory when absent.
     * No bundled songs are copied or extracted into it.
     */
    public static void ensureSongsDirectory(Path songsDir) throws IOException {
        Objects.requireNonNull(songsDir, "songsDir");
        if (Files.notExists(songsDir)) {
            Files.createDirectories(songsDir);
        } else if (!Files.isDirectory(songsDir)) {
            throw new IOException("Expected songs directory, but found regular file: " + songsDir);
        }
    }

    /**
     * Loads and validates every entry in {@link PluginConfig#playlist()} from {@code songsDir}.
     * Missing, unreadable, unsafe, or malformed entries produce failed {@link TrackLoadResult} items
     * without preventing valid tracks from loading.
     */
    public static PlaylistSnapshot load(
            long generation,
            PluginConfig config,
            Path songsDir
    ) {
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(songsDir, "songsDir");

        try {
            ensureSongsDirectory(songsDir);
        } catch (IOException ex) {
            // Report via per-track checks below if directory could not be initialized.
            List<TrackLoadResult> failures = new ArrayList<>();
            for (String entry : config.playlist()) {
                failures.add(TrackLoadResult.failure(
                        entry == null ? "<null>" : entry,
                        "Failed to initialize songs directory: " + ex.getMessage()
                ));
            }
            return new PlaylistSnapshot(generation, Instant.now(), config, List.of(), failures, List.of());
        }

        Path normalizedRoot = songsDir.toAbsolutePath().normalize();
        List<NbsSong> loadedSongs = new ArrayList<>();
        List<TrackLoadResult> results = new ArrayList<>();
        Map<Path, TrackLoadResult> parsedCache = new HashMap<>();

        for (String rawEntry : config.playlist()) {
            String fileName = (rawEntry == null) ? "" : rawEntry.trim();
            if (fileName.isEmpty()) {
                results.add(TrackLoadResult.failure("<blank>", "Playlist entry is blank"));
                continue;
            }
            if (fileName.contains("..") || fileName.startsWith("/") || fileName.startsWith("\\")) {
                results.add(TrackLoadResult.failure(fileName, "Invalid song filename (path traversal is not allowed)"));
                continue;
            }

            Path resolved;
            try {
                resolved = normalizedRoot.resolve(fileName).normalize();
            } catch (Exception ex) {
                results.add(TrackLoadResult.failure(fileName, "Invalid filename syntax: " + ex.getMessage()));
                continue;
            }

            if (!resolved.startsWith(normalizedRoot) || resolved.equals(normalizedRoot)) {
                results.add(TrackLoadResult.failure(fileName, "Resolved path escapes plugins/PikiNote/songs/"));
                continue;
            }

            TrackLoadResult cached = parsedCache.get(resolved);
            if (cached != null) {
                results.add(cached);
                if (cached.loaded()) {
                    loadedSongs.add(cached.song());
                }
                continue;
            }

            TrackLoadResult outcome = loadSingleFile(fileName, resolved, config.transposeOutOfRangeNotes());
            parsedCache.put(resolved, outcome);
            results.add(outcome);
            if (outcome.loaded()) {
                loadedSongs.add(outcome.song());
            }
        }

        return new PlaylistSnapshot(generation, Instant.now(), config, loadedSongs, results, List.of());
    }

    private static TrackLoadResult loadSingleFile(String fileName, Path filePath, boolean transposeOutOfRange) {
        if (Files.notExists(filePath)) {
            return TrackLoadResult.failure(fileName, "File not found in plugins/PikiNote/songs/");
        }
        if (!Files.isRegularFile(filePath)) {
            return TrackLoadResult.failure(fileName, "Path is not a regular file");
        }
        if (!fileName.toLowerCase(Locale.ROOT).endsWith(".nbs")) {
            return TrackLoadResult.failure(fileName, "Unsupported file extension (expected .nbs)");
        }

        try {
            NbsSong song = NbsParser.parse(filePath, transposeOutOfRange);
            List<String> warnings = new ArrayList<>();
            if (song.skippedUnsupportedNotes() > 0) {
                warnings.add("Skipped " + song.skippedUnsupportedNotes()
                        + " note(s) using custom or unsupported (>1.21.11) instruments");
            }
            if (song.playableNoteCount() == 0) {
                warnings.add("Song contains 0 audible vanilla notes");
            }
            return TrackLoadResult.success(fileName, song, warnings);
        } catch (NbsParseException ex) {
            return TrackLoadResult.failure(fileName, "Malformed or unsupported NBS file: " + ex.getMessage());
        } catch (IOException ex) {
            return TrackLoadResult.failure(fileName, "I/O error reading file: " + ex.getMessage());
        }
    }
}
