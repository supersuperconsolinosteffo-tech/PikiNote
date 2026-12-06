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
        List<String> installedDefaults,
        List<String> configIssues,
        List<String> availableSongs,
        boolean autoDiscovered,
        String autoDiscoveryNotice
) {
    public PlaylistSnapshot {
        Objects.requireNonNull(loadedAt, "loadedAt");
        Objects.requireNonNull(config, "config");
        loadedSongs = List.copyOf(Objects.requireNonNull(loadedSongs, "loadedSongs"));
        results = List.copyOf(Objects.requireNonNull(results, "results"));
        installedDefaults = List.copyOf(Objects.requireNonNull(installedDefaults, "installedDefaults"));
        configIssues = List.copyOf(Objects.requireNonNull(configIssues, "configIssues"));
        availableSongs = List.copyOf(Objects.requireNonNull(availableSongs, "availableSongs"));
        autoDiscoveryNotice = (autoDiscoveryNotice == null) ? "" : autoDiscoveryNotice;
    }

    public PlaylistSnapshot(
            long generation,
            Instant loadedAt,
            PluginConfig config,
            List<NbsSong> loadedSongs,
            List<TrackLoadResult> results,
            List<String> installedDefaults
    ) {
        this(generation, loadedAt, config, loadedSongs, results, installedDefaults, List.of(), List.of(), false, "");
    }

    public PlaylistSnapshot(
            long generation,
            Instant loadedAt,
            PluginConfig config,
            List<NbsSong> loadedSongs,
            List<TrackLoadResult> results,
            List<String> installedDefaults,
            List<String> configIssues,
            List<String> availableSongs
    ) {
        this(generation, loadedAt, config, loadedSongs, results, installedDefaults, configIssues, availableSongs, false, "");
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
