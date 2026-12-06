package dev.pikinote.playback;

import dev.pikinote.nbs.NbsSong;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * Immutable snapshot of loaded configuration, parsed songs, and per-track load diagnostics.
 * Swapped atomically on startup and {@code /pikinote reload}.
 */
public record PlaylistSnapshot(
        long generation,
        Instant loadedAt,
        PluginConfig config,
        List<NbsSong> loadedSongs,
        List<TrackLoadResult> results,
        List<String> installedDefaults
) {
    public PlaylistSnapshot {
        Objects.requireNonNull(loadedAt, "loadedAt");
        Objects.requireNonNull(config, "config");
        loadedSongs = List.copyOf(Objects.requireNonNull(loadedSongs, "loadedSongs"));
        results = List.copyOf(Objects.requireNonNull(results, "results"));
        installedDefaults = List.copyOf(Objects.requireNonNull(installedDefaults, "installedDefaults"));
    }

    public boolean hasSongs() {
        return !loadedSongs.isEmpty();
    }

    public int loadedCount() {
        return loadedSongs.size();
    }

    public int failedCount() {
        return (int) results.stream().filter(r -> !r.loaded()).count();
    }
}
