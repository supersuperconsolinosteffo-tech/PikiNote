package dev.pikinote.paper;

import dev.pikinote.nbs.PitchConverter;
import dev.pikinote.playback.PluginConfig;
import org.bukkit.SoundCategory;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.nio.charset.MalformedInputException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.logging.Logger;

/**
 * Reads and validates {@code plugins/PikiNote/config.yml} directly from disk into an immutable
 * {@link PluginConfig}, without caching across reloads. Safe to invoke asynchronously off the main server thread.
 */
public final class PaperConfigReader {

    /**
     * Outcome of reading {@code config.yml}, pairing the validated config with any
     * parse/schema diagnostics so {@code /pikinote reload} and {@code /pikinote info} can surface them.
     * {@code fatalError} is {@code true} only when the file could not be read/parsed or {@code playlist}
     * had an invalid non-list type.
     */
    public record ReadResult(PluginConfig config, List<String> issues, boolean fatalError) {
        public ReadResult {
            Objects.requireNonNull(config, "config");
            issues = List.copyOf(Objects.requireNonNull(issues, "issues"));
        }

        public ReadResult(PluginConfig config, List<String> issues) {
            this(config, issues, false);
        }
    }

    private PaperConfigReader() {
    }

    /**
     * Loads {@code configFile} from disk, falling back gracefully to empty-playlist defaults if unreadable or invalid YAML.
     */
    public static PluginConfig read(Path configFile, Logger logger) {
        return readWithDiagnostics(configFile, logger).config();
    }

    /**
     * Loads {@code configFile} directly from disk and returns both the validated {@link PluginConfig}
     * and any configuration errors or warnings encountered.
     */
    public static ReadResult readWithDiagnostics(Path configFile, Logger logger) {
        List<String> issues = new ArrayList<>();
        if (Files.notExists(configFile)) {
            String msg = "config.yml not found at " + configFile + "; using built-in defaults (empty playlist).";
            warn(logger, issues, msg);
            return new ReadResult(PluginConfig.defaults(), issues);
        }

        YamlConfiguration yaml = new YamlConfiguration();
        try {
            String content = Files.readString(configFile, StandardCharsets.UTF_8);
            if (content.startsWith("\uFEFF")) {
                content = content.substring(1);
            }
            yaml.loadFromString(content);
        } catch (MalformedInputException ex) {
            String msg = "config.yml is not valid UTF-8 (" + ex.getMessage()
                    + "); save config.yml with UTF-8 encoding and run /pikinote reload.";
            severe(logger, issues, msg);
            return new ReadResult(PluginConfig.defaults(), issues, true);
        } catch (InvalidConfigurationException ex) {
            String detail = summarizeYamlError(ex.getMessage());
            String msg = "Failed to parse config.yml YAML (" + detail
                    + "); check indentation (spaces, not tabs) and quote filenames containing special characters.";
            severe(logger, issues, msg);
            return new ReadResult(PluginConfig.defaults(), issues, true);
        } catch (IOException ex) {
            String msg = "Failed to read config.yml (" + ex.getMessage()
                    + "); using built-in defaults (empty playlist).";
            severe(logger, issues, msg);
            return new ReadResult(PluginConfig.defaults(), issues, true);
        }

        return fromYamlWithDiagnostics(yaml, logger, issues);
    }

    /**
     * Parses a loaded {@link YamlConfiguration} into a validated {@link PluginConfig}.
     */
    public static PluginConfig fromYaml(YamlConfiguration yaml, Logger logger) {
        return fromYamlWithDiagnostics(yaml, logger, new ArrayList<>()).config();
    }

    private static ReadResult fromYamlWithDiagnostics(
            YamlConfiguration yaml,
            Logger logger,
            List<String> issues
    ) {
        boolean autoPlay = yaml.getBoolean("auto-play-on-join", PluginConfig.DEFAULT_AUTO_PLAY_ON_JOIN);

        double rawVolume = yaml.getDouble("volume", PluginConfig.DEFAULT_VOLUME);
        float volume;
        if (!Double.isFinite(rawVolume)) {
            warn(logger, issues, "Invalid non-finite 'volume' in config.yml; using default " + PluginConfig.DEFAULT_VOLUME + ".");
            volume = PluginConfig.DEFAULT_VOLUME;
        } else if (rawVolume < 0.0) {
            warn(logger, issues, "Configured 'volume' (" + rawVolume + ") is below 0.0; clamping to 0.0.");
            volume = 0.0f;
        } else if (rawVolume > PitchConverter.MAX_MASTER_VOLUME) {
            warn(logger, issues, "Configured 'volume' (" + rawVolume + ") exceeds " + PitchConverter.MAX_MASTER_VOLUME
                    + "; clamping to " + PitchConverter.MAX_MASTER_VOLUME + ".");
            volume = PitchConverter.MAX_MASTER_VOLUME;
        } else {
            volume = (float) rawVolume;
        }

        long rawJoinDelay = yaml.getLong("join-delay-ticks", PluginConfig.DEFAULT_JOIN_DELAY_TICKS);
        long joinDelayTicks = Math.max(0L, rawJoinDelay);
        if (rawJoinDelay < 0L) {
            warn(logger, issues, "Configured 'join-delay-ticks' (" + rawJoinDelay + ") is negative; clamping to 0.");
        }

        long rawSongGap = yaml.getLong("song-gap-ticks", PluginConfig.DEFAULT_SONG_GAP_TICKS);
        long songGapTicks = Math.max(0L, rawSongGap);
        if (rawSongGap < 0L) {
            warn(logger, issues, "Configured 'song-gap-ticks' (" + rawSongGap + ") is negative; clamping to 0.");
        }

        String rawCategory = yaml.getString("sound-category", PluginConfig.DEFAULT_SOUND_CATEGORY);
        SoundCategory category = PaperInstrumentMapper.resolveSoundCategory(rawCategory, logger);

        boolean transposeOutOfRange = yaml.getBoolean(
                "transpose-out-of-range-notes",
                PluginConfig.DEFAULT_TRANSPOSE_OUT_OF_RANGE
        );

        boolean fatalPlaylistError = false;
        List<String> playlist;
        if (yaml.isList("playlist")) {
            List<?> rawList = yaml.getList("playlist");
            playlist = new ArrayList<>();
            if (rawList != null) {
                for (int i = 0; i < rawList.size(); i++) {
                    Object item = rawList.get(i);
                    if (item instanceof Map<?, ?> || item instanceof Collection<?>) {
                        warn(logger, issues, "playlist entry #" + (i + 1)
                                + " was parsed as a YAML structure (" + item
                                + "); wrap filenames containing ': ' or brackets in double quotes.");
                        playlist.add(String.valueOf(item));
                    } else {
                        playlist.add(item == null ? "" : String.valueOf(item));
                    }
                }
            }
        } else if (yaml.get("playlist") != null) {
            warn(logger, issues, "Configured 'playlist' in config.yml is not a YAML list; "
                    + "use '- filename.nbs' entries under 'playlist:'. Treating playlist as empty.");
            playlist = List.of();
            fatalPlaylistError = true;
        } else {
            playlist = PluginConfig.DEFAULT_PLAYLIST;
        }

        boolean autoDiscoverSongs = yaml.getBoolean(
                "auto-discover-songs",
                PluginConfig.DEFAULT_AUTO_DISCOVER_SONGS
        );

        PluginConfig config = new PluginConfig(
                autoPlay,
                volume,
                joinDelayTicks,
                songGapTicks,
                category.name(),
                transposeOutOfRange,
                playlist,
                autoDiscoverSongs
        );
        return new ReadResult(config, issues, fatalPlaylistError);
    }

    private static String summarizeYamlError(String raw) {
        if (raw == null || raw.isBlank()) {
            return "invalid syntax";
        }
        String singleLine = raw.replace('\r', ' ').replace('\n', ' ').replaceAll("\\s+", " ").trim();
        return singleLine.length() > 180 ? singleLine.substring(0, 177) + "..." : singleLine;
    }

    private static void warn(Logger logger, List<String> issues, String message) {
        issues.add(message);
        if (logger != null) {
            logger.warning(message);
        }
    }

    private static void severe(Logger logger, List<String> issues, String message) {
        issues.add(message);
        if (logger != null) {
            logger.severe(message);
        }
    }
}
