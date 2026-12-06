package dev.pikinote.paper;

import dev.pikinote.nbs.PitchConverter;
import dev.pikinote.playback.PluginConfig;
import org.bukkit.SoundCategory;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;

/**
 * Reads and validates {@code plugins/PikiNote/config.yml} into an immutable {@link PluginConfig}.
 * Safe to invoke asynchronously off the main server thread.
 */
public final class PaperConfigReader {

    private PaperConfigReader() {
    }

    /**
     * Loads {@code configFile} from disk, falling back gracefully to defaults if unreadable or invalid YAML.
     */
    public static PluginConfig read(Path configFile, Logger logger) {
        if (Files.notExists(configFile)) {
            if (logger != null) {
                logger.warning("config.yml not found at " + configFile + "; using built-in defaults.");
            }
            return PluginConfig.defaults();
        }

        YamlConfiguration yaml = new YamlConfiguration();
        try {
            String content = Files.readString(configFile, StandardCharsets.UTF_8);
            yaml.loadFromString(content);
        } catch (IOException | InvalidConfigurationException ex) {
            if (logger != null) {
                logger.severe("Failed to parse config.yml (" + ex.getMessage() + "); using built-in defaults.");
            }
            return PluginConfig.defaults();
        }
        return fromYaml(yaml, logger);
    }

    /**
     * Parses a loaded {@link YamlConfiguration} into a validated {@link PluginConfig}.
     */
    public static PluginConfig fromYaml(YamlConfiguration yaml, Logger logger) {
        boolean autoPlay = yaml.getBoolean("auto-play-on-join", PluginConfig.DEFAULT_AUTO_PLAY_ON_JOIN);

        double rawVolume = yaml.getDouble("volume", PluginConfig.DEFAULT_VOLUME);
        float volume;
        if (!Double.isFinite(rawVolume)) {
            warn(logger, "Invalid non-finite 'volume' in config.yml; using default " + PluginConfig.DEFAULT_VOLUME + ".");
            volume = PluginConfig.DEFAULT_VOLUME;
        } else if (rawVolume < 0.0) {
            warn(logger, "Configured 'volume' (" + rawVolume + ") is below 0.0; clamping to 0.0.");
            volume = 0.0f;
        } else if (rawVolume > PitchConverter.MAX_MASTER_VOLUME) {
            warn(logger, "Configured 'volume' (" + rawVolume + ") exceeds " + PitchConverter.MAX_MASTER_VOLUME
                    + "; clamping to " + PitchConverter.MAX_MASTER_VOLUME + ".");
            volume = PitchConverter.MAX_MASTER_VOLUME;
        } else {
            volume = (float) rawVolume;
        }

        long rawJoinDelay = yaml.getLong("join-delay-ticks", PluginConfig.DEFAULT_JOIN_DELAY_TICKS);
        long joinDelayTicks = Math.max(0L, rawJoinDelay);
        if (rawJoinDelay < 0L) {
            warn(logger, "Configured 'join-delay-ticks' (" + rawJoinDelay + ") is negative; clamping to 0.");
        }

        long rawSongGap = yaml.getLong("song-gap-ticks", PluginConfig.DEFAULT_SONG_GAP_TICKS);
        long songGapTicks = Math.max(0L, rawSongGap);
        if (rawSongGap < 0L) {
            warn(logger, "Configured 'song-gap-ticks' (" + rawSongGap + ") is negative; clamping to 0.");
        }

        String rawCategory = yaml.getString("sound-category", PluginConfig.DEFAULT_SOUND_CATEGORY);
        SoundCategory category = PaperInstrumentMapper.resolveSoundCategory(rawCategory, logger);

        boolean transposeOutOfRange = yaml.getBoolean(
                "transpose-out-of-range-notes",
                PluginConfig.DEFAULT_TRANSPOSE_OUT_OF_RANGE
        );

        List<String> playlist;
        if (yaml.isList("playlist")) {
            List<?> rawList = yaml.getList("playlist");
            playlist = new ArrayList<>();
            if (rawList != null) {
                for (Object item : rawList) {
                    playlist.add(item == null ? "" : String.valueOf(item));
                }
            }
        } else if (yaml.contains("playlist")) {
            warn(logger, "Configured 'playlist' is not a YAML list; using default Christmas playlist.");
            playlist = PluginConfig.DEFAULT_PLAYLIST;
        } else {
            playlist = PluginConfig.DEFAULT_PLAYLIST;
        }

        return new PluginConfig(
                autoPlay,
                volume,
                joinDelayTicks,
                songGapTicks,
                category.name(),
                transposeOutOfRange,
                playlist
        );
    }

    private static void warn(Logger logger, String message) {
        if (logger != null) {
            logger.warning(message);
        }
    }
}
