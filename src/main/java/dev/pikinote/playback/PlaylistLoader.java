package dev.pikinote.playback;

import dev.pikinote.nbs.NbsParseException;
import dev.pikinote.nbs.NbsParser;
import dev.pikinote.nbs.NbsSong;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * Loads and validates all configured {@code .nbs} songs directly from the plugin's {@code songs/} directory.
 * Always reads fresh files from disk on every invocation (no cross-reload caching) and is safe to execute
 * off the main Minecraft server thread.
 */
public final class PlaylistLoader {

    private static final int MAX_DISCOVERY_DEPTH = 2;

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
     */
    public static PlaylistSnapshot load(
            long generation,
            PluginConfig config,
            Path songsDir
    ) {
        return load(generation, config, songsDir, List.of());
    }

    /**
     * Loads and validates every entry in {@link PluginConfig#playlist()} from {@code songsDir},
     * preserving any configuration diagnostics supplied by the caller.
     */
    public static PlaylistSnapshot load(
            long generation,
            PluginConfig config,
            Path songsDir,
            List<String> configIssues
    ) {
        return load(generation, config, songsDir, configIssues, true);
    }

    /**
     * Loads and validates every entry in {@link PluginConfig#playlist()} from {@code songsDir},
     * preserving any configuration diagnostics supplied by the caller.
     * <p>
     * When {@code allowAutoDiscover} is {@code true}, PikiNote automatically loads all valid {@code .nbs}
     * files present in {@code songsDir} (in deterministic alphabetical order) if:
     * <ul>
     *   <li>{@code playlist} in {@code config.yml} is empty ({@code []}), OR</li>
     *   <li>none of the configured playlist entries exist on disk (e.g., an outdated {@code config.yml}
     *       after replacing every file in {@code songs/}), in which case an actionable warning notice is
     *       attached to the snapshot.</li>
     * </ul>
     * When at least one configured entry exists on disk (or failed for a reason other than missing file),
     * strictly the configured playlist order is used without mixing in unconfigured files.
     */
    public static PlaylistSnapshot load(
            long generation,
            PluginConfig config,
            Path songsDir,
            List<String> configIssues,
            boolean allowAutoDiscover
    ) {
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(songsDir, "songsDir");
        List<String> safeIssues = (configIssues == null) ? List.of() : List.copyOf(configIssues);

        try {
            ensureSongsDirectory(songsDir);
        } catch (IOException ex) {
            List<TrackLoadResult> failures = new ArrayList<>();
            for (String entry : config.playlist()) {
                failures.add(TrackLoadResult.failure(
                        entry == null ? "<null>" : entry,
                        "Failed to initialize songs directory: " + ex.getMessage()
                ));
            }
            return new PlaylistSnapshot(generation, Instant.now(), config, List.of(), failures, List.of(), safeIssues, List.of());
        }

        Path normalizedRoot = songsDir.toAbsolutePath().normalize();
        Path realRoot;
        try {
            realRoot = normalizedRoot.toRealPath();
        } catch (IOException ex) {
            realRoot = normalizedRoot;
        }

        if (config.playlist().isEmpty()) {
            List<String> discovered = discoverAvailableNbsFiles(realRoot);
            if (allowAutoDiscover && config.autoDiscoverSongs() && !discovered.isEmpty()) {
                return loadDiscoveredPlaylist(generation, config, realRoot, safeIssues, discovered, "");
            }
            return new PlaylistSnapshot(
                    generation,
                    Instant.now(),
                    config,
                    List.of(),
                    List.of(),
                    List.of(),
                    safeIssues,
                    discovered,
                    false,
                    ""
            );
        }

        List<NbsSong> loadedSongs = new ArrayList<>();
        List<TrackLoadResult> results = new ArrayList<>();
        List<String> missingNames = new ArrayList<>();
        boolean allEntriesNotFound = true;
        // Strictly scoped to this single load() invocation to avoid re-parsing duplicate playlist entries;
        // discarded immediately on return so /pikinote reload never retains stale song bytes or objects.
        Map<Path, ParseOutcome> parsedInThisLoad = new HashMap<>();

        for (String rawEntry : config.playlist()) {
            String fileName = (rawEntry == null) ? "" : rawEntry.trim();
            if (fileName.isEmpty()) {
                allEntriesNotFound = false;
                results.add(TrackLoadResult.failure("<blank>", "Playlist entry is blank"));
                continue;
            }

            List<String> segments = parseSafeRelativeSegments(fileName);
            if (segments == null) {
                allEntriesNotFound = false;
                results.add(TrackLoadResult.failure(fileName, "Invalid song filename (path traversal is not allowed)"));
                continue;
            }
            if (segments.isEmpty()) {
                allEntriesNotFound = false;
                results.add(TrackLoadResult.failure(fileName, "Resolved path escapes plugins/PikiNote/songs/"));
                continue;
            }

            Resolution resolution = resolveWithinRoot(normalizedRoot, realRoot, segments);
            if (!resolution.found()) {
                String error = resolution.errorMessage();
                if (resolution.notFound()) {
                    missingNames.add(fileName);
                    if (segments.size() >= 2 && segments.get(0).equalsIgnoreCase("songs")) {
                        Resolution withoutPrefix = resolveWithinRoot(normalizedRoot, realRoot, segments.subList(1, segments.size()));
                        if (withoutPrefix.found()) {
                            error = "File not found in plugins/PikiNote/songs/ "
                                    + "(hint: remove the leading 'songs/' prefix in config.yml — "
                                    + "paths are already relative to plugins/PikiNote/songs/)";
                        }
                    }
                } else {
                    allEntriesNotFound = false;
                }
                results.add(TrackLoadResult.failure(fileName, error));
                continue;
            }

            allEntriesNotFound = false;
            Path realTarget = resolution.realPath();
            String relativeActual = resolution.relativeActual();
            if (!Files.isRegularFile(realTarget)) {
                results.add(TrackLoadResult.failure(fileName, "Path is not a regular file"));
                continue;
            }
            if (!relativeActual.toLowerCase(Locale.ROOT).endsWith(".nbs")) {
                results.add(TrackLoadResult.failure(fileName, "Unsupported file extension (expected .nbs)"));
                continue;
            }

            ParseOutcome outcome = parsedInThisLoad.computeIfAbsent(
                    realTarget,
                    p -> parseSingleFile(p, relativeActual, config.transposeOutOfRangeNotes())
            );

            if (outcome.song() != null) {
                List<String> warnings = new ArrayList<>();
                if (resolution.caseAdjusted()) {
                    warnings.add("Matched '" + relativeActual
                            + "' on disk case-insensitively (configured as '" + fileName + "')");
                }
                warnings.addAll(outcome.warnings());
                results.add(TrackLoadResult.success(fileName, outcome.song(), warnings));
                loadedSongs.add(outcome.song());
            } else {
                results.add(TrackLoadResult.failure(fileName, outcome.errorMessage()));
            }
        }

        if (allowAutoDiscover && config.autoDiscoverSongs() && allEntriesNotFound && !missingNames.isEmpty()) {
            List<String> discovered = discoverAvailableNbsFiles(realRoot);
            if (!discovered.isEmpty()) {
                String notice = buildStaleConfigNotice(missingNames, discovered.size());
                return loadDiscoveredPlaylist(generation, config, realRoot, safeIssues, discovered, notice);
            }
        }

        List<String> availableSongs = (loadedSongs.size() < results.size())
                ? discoverAvailableNbsFiles(realRoot)
                : List.of();

        return new PlaylistSnapshot(
                generation,
                Instant.now(),
                config,
                loadedSongs,
                results,
                List.of(),
                safeIssues,
                availableSongs,
                false,
                ""
        );
    }

    /**
     * Scans {@code songsDir} directly from disk and validates every discovered {@code .nbs} file
     * using the same security checks and parser rules as {@link #load}. Safe to call off the main thread.
     * Escaping symlinks and non-{@code .nbs} files are excluded; malformed {@code .nbs} files are returned
     * under {@link SongLibrary#invalidSongs()} with exact failure reasons.
     */
    public static SongLibrary scanLibrary(Path songsDir, boolean transposeOutOfRange) {
        Objects.requireNonNull(songsDir, "songsDir");
        try {
            ensureSongsDirectory(songsDir);
        } catch (IOException ex) {
            return new SongLibrary(
                    List.of(),
                    List.of(new SongLibrary.InvalidSong("<songs/>", "Failed to initialize songs directory: " + ex.getMessage()))
            );
        }

        Path normalizedRoot = songsDir.toAbsolutePath().normalize();
        Path realRoot;
        try {
            realRoot = normalizedRoot.toRealPath();
        } catch (IOException ex) {
            realRoot = normalizedRoot;
        }

        List<String> discovered = discoverAvailableNbsFiles(realRoot);
        List<SongLibrary.ValidSong> valid = new ArrayList<>();
        List<SongLibrary.InvalidSong> invalid = new ArrayList<>();

        for (String relativePath : discovered) {
            Path candidate = realRoot.resolve(relativePath);
            Path realTarget;
            try {
                realTarget = candidate.toRealPath();
            } catch (IOException ex) {
                invalid.add(new SongLibrary.InvalidSong(relativePath, "I/O error resolving file: " + ex.getMessage()));
                continue;
            }
            if (!realTarget.startsWith(realRoot) || realTarget.equals(realRoot)) {
                invalid.add(new SongLibrary.InvalidSong(relativePath, "Resolved path escapes plugins/PikiNote/songs/"));
                continue;
            }
            ParseOutcome outcome = parseSingleFile(realTarget, relativePath, transposeOutOfRange);
            if (outcome.song() != null) {
                valid.add(new SongLibrary.ValidSong(relativePath, outcome.song(), outcome.warnings()));
            } else {
                invalid.add(new SongLibrary.InvalidSong(relativePath, outcome.errorMessage()));
            }
        }

        return new SongLibrary(valid, invalid);
    }

    private static PlaylistSnapshot loadDiscoveredPlaylist(
            long generation,
            PluginConfig config,
            Path realRoot,
            List<String> safeIssues,
            List<String> discoveredFiles,
            String notice
    ) {
        List<NbsSong> loadedSongs = new ArrayList<>();
        List<TrackLoadResult> results = new ArrayList<>();

        for (String relativePath : discoveredFiles) {
            Path candidate = realRoot.resolve(relativePath);
            Path realTarget;
            try {
                realTarget = candidate.toRealPath();
            } catch (IOException ex) {
                results.add(TrackLoadResult.failure(relativePath, "I/O error resolving file: " + ex.getMessage()));
                continue;
            }
            if (!realTarget.startsWith(realRoot) || realTarget.equals(realRoot)) {
                results.add(TrackLoadResult.failure(relativePath, "Resolved path escapes plugins/PikiNote/songs/"));
                continue;
            }
            ParseOutcome outcome = parseSingleFile(realTarget, relativePath, config.transposeOutOfRangeNotes());
            if (outcome.song() != null) {
                results.add(TrackLoadResult.success(relativePath, outcome.song(), outcome.warnings()));
                loadedSongs.add(outcome.song());
            } else {
                results.add(TrackLoadResult.failure(relativePath, outcome.errorMessage()));
            }
        }

        return new PlaylistSnapshot(
                generation,
                Instant.now(),
                config,
                loadedSongs,
                results,
                List.of(),
                safeIssues,
                discoveredFiles,
                true,
                notice
        );
    }

    private static String buildStaleConfigNotice(List<String> missingNames, int discoveredCount) {
        final int maxListed = 5;
        String listed = (missingNames.size() <= maxListed)
                ? String.join(", ", missingNames)
                : String.join(", ", missingNames.subList(0, maxListed)) + " (+" + (missingNames.size() - maxListed) + " more)";
        return "None of the " + missingNames.size() + " configured playlist entry/entries in config.yml were found ("
                + listed + "); auto-loaded " + discoveredCount
                + " .nbs file(s) from plugins/PikiNote/songs/. "
                + "Set 'playlist: []' for automatic folder loading or update 'playlist:' in config.yml to set a custom order.";
    }

    /**
     * Parses a configured song path into relative path segments while allowing legitimate filenames
     * containing consecutive dots (such as {@code "Wait... What.nbs"}).
     *
     * @return {@code null} when the input attempts path traversal or uses an absolute/drive-qualified path,
     *         empty list when it reduces to the root directory itself, or the validated relative segments.
     */
    private static List<String> parseSafeRelativeSegments(String rawFileName) {
        if (rawFileName.indexOf('\0') >= 0) {
            return null;
        }
        String slashNormalized = rawFileName.replace('\\', '/');
        if (slashNormalized.startsWith("/") || hasWindowsDrivePrefix(slashNormalized)) {
            return null;
        }

        String[] rawParts = slashNormalized.split("/");
        List<String> segments = new ArrayList<>(rawParts.length);
        for (String part : rawParts) {
            if (part.isEmpty() || ".".equals(part)) {
                continue;
            }
            if ("..".equals(part)) {
                return null;
            }
            segments.add(part);
        }
        return segments;
    }

    private static boolean hasWindowsDrivePrefix(String path) {
        return path.length() >= 2
                && path.charAt(1) == ':'
                && ((path.charAt(0) >= 'A' && path.charAt(0) <= 'Z')
                || (path.charAt(0) >= 'a' && path.charAt(0) <= 'z'));
    }

    private static Resolution resolveWithinRoot(Path normalizedRoot, Path realRoot, List<String> segments) {
        Path current = normalizedRoot;
        boolean caseAdjusted = false;

        for (String segment : segments) {
            Path exact;
            try {
                exact = current.resolve(segment);
            } catch (InvalidPathException ex) {
                return Resolution.error("Invalid filename syntax: " + ex.getMessage());
            }

            if (!exact.normalize().startsWith(normalizedRoot)) {
                return Resolution.error("Resolved path escapes plugins/PikiNote/songs/");
            }

            if (Files.exists(exact)) {
                current = exact;
                continue;
            }

            if (!Files.isDirectory(current)) {
                return Resolution.notFoundResult();
            }

            List<Path> caseMatches = findCaseInsensitiveMatches(current, segment);
            if (caseMatches.isEmpty()) {
                return Resolution.notFoundResult();
            }
            if (caseMatches.size() > 1) {
                List<String> names = new ArrayList<>(caseMatches.size());
                for (Path match : caseMatches) {
                    names.add(match.getFileName().toString());
                }
                return Resolution.error("Ambiguous filename casing in plugins/PikiNote/songs/ (matches: "
                        + String.join(", ", names) + "); match exact case in config.yml");
            }
            current = caseMatches.get(0);
            caseAdjusted = true;
        }

        Path realTarget;
        try {
            realTarget = current.toRealPath();
        } catch (NoSuchFileException ex) {
            return Resolution.notFoundResult();
        } catch (IOException ex) {
            return Resolution.error("I/O error resolving file: " + ex.getMessage());
        }

        if (!realTarget.startsWith(realRoot) || realTarget.equals(realRoot)) {
            return Resolution.error("Resolved path escapes plugins/PikiNote/songs/");
        }

        String relativeActual = realRoot.relativize(realTarget).toString().replace('\\', '/');
        return Resolution.found(realTarget, relativeActual, caseAdjusted);
    }

    private static List<Path> findCaseInsensitiveMatches(Path directory, String targetSegment) {
        List<Path> matches = new ArrayList<>();
        try (Stream<Path> children = Files.list(directory)) {
            children.forEach(child -> {
                Path name = child.getFileName();
                if (name != null && name.toString().equalsIgnoreCase(targetSegment)) {
                    matches.add(child);
                }
            });
        } catch (IOException | SecurityException ignored) {
            return List.of();
        }
        matches.sort(Comparator.comparing(p -> p.getFileName().toString()));
        return matches;
    }

    private static ParseOutcome parseSingleFile(Path realPath, String displayFileName, boolean transposeOutOfRange) {
        try {
            NbsSong song = NbsParser.parse(realPath, displayFileName, transposeOutOfRange);
            List<String> warnings = new ArrayList<>();
            if (song.skippedUnsupportedNotes() > 0) {
                warnings.add("Skipped " + song.skippedUnsupportedNotes()
                        + " note(s) using custom or unsupported (>1.21.11) instruments");
            }
            if (song.playableNoteCount() == 0) {
                warnings.add("Song contains 0 audible vanilla notes");
            }
            return new ParseOutcome(song, warnings, null);
        } catch (NbsParseException ex) {
            return new ParseOutcome(null, List.of(), "Malformed or unsupported NBS file: " + ex.getMessage());
        } catch (IOException ex) {
            return new ParseOutcome(null, List.of(), "I/O error reading file: " + ex.getMessage());
        }
    }

    /**
     * Read-only diagnostic scan listing {@code .nbs} files currently present inside {@code songsDir}.
     * Never auto-loads or plays unconfigured files.
     */
    private static List<String> discoverAvailableNbsFiles(Path realRoot) {
        List<String> discovered = new ArrayList<>();
        collectNbsFiles(realRoot, realRoot, 0, discovered);
        discovered.sort(String.CASE_INSENSITIVE_ORDER.thenComparing(Comparator.naturalOrder()));
        return discovered;
    }

    private static void collectNbsFiles(Path realRoot, Path dir, int depth, List<String> out) {
        if (depth >= MAX_DISCOVERY_DEPTH) {
            return;
        }
        try (Stream<Path> children = Files.list(dir)) {
            List<Path> entries = children.toList();
            for (Path entry : entries) {
                Path realEntry;
                try {
                    realEntry = entry.toRealPath();
                } catch (IOException | SecurityException ignored) {
                    continue;
                }
                if (!realEntry.startsWith(realRoot) || realEntry.equals(realRoot)) {
                    continue;
                }
                if (Files.isRegularFile(realEntry)) {
                    String rel = realRoot.relativize(realEntry).toString().replace('\\', '/');
                    if (rel.toLowerCase(Locale.ROOT).endsWith(".nbs")) {
                        out.add(rel);
                    }
                } else if (Files.isDirectory(realEntry) && depth + 1 < MAX_DISCOVERY_DEPTH) {
                    collectNbsFiles(realRoot, realEntry, depth + 1, out);
                }
            }
        } catch (IOException | SecurityException ignored) {
            // Diagnostics are best-effort and must never fail playlist loading.
        }
    }

    private record ParseOutcome(NbsSong song, List<String> warnings, String errorMessage) {
    }

    private record Resolution(
            boolean found,
            boolean notFound,
            Path realPath,
            String relativeActual,
            boolean caseAdjusted,
            String errorMessage
    ) {
        static Resolution found(Path realPath, String relativeActual, boolean caseAdjusted) {
            return new Resolution(true, false, realPath, relativeActual, caseAdjusted, null);
        }

        static Resolution notFoundResult() {
            return new Resolution(false, true, null, null, false, "File not found in plugins/PikiNote/songs/");
        }

        static Resolution error(String message) {
            return new Resolution(false, false, null, null, false, message);
        }
    }
}
