package dev.pikinote.paper;

import dev.pikinote.playback.PluginConfig;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.nio.charset.MalformedInputException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Safely persists the global {@code playlist} order to {@code plugins/PikiNote/config.yml}
 * while preserving {@code volume}, comments, and all unrelated configuration keys.
 * Uses an atomic sibling temp-file replacement so partial writes cannot corrupt {@code config.yml}.
 */
public final class PaperConfigWriter {

    public record SaveResult(boolean success, String errorMessage) {
        public static SaveResult ok() {
            return new SaveResult(true, null);
        }

        public static SaveResult failure(String message) {
            return new SaveResult(false, message == null || message.isBlank() ? "Unknown error saving config.yml" : message);
        }
    }

    private PaperConfigWriter() {
    }

    /**
     * Updates {@code playlist} in {@code configFile} to the exact given order.
     * <p>
     * Refuses to overwrite an existing file that contains invalid UTF-8 or malformed YAML so
     * manual settings are never silently lost. When saving an explicitly empty playlist ({@code []}),
     * sets {@code auto-discover-songs: false} so reloading does not resurrect removed songs; when
     * saving a non-empty playlist after an explicit empty save, restores {@code auto-discover-songs: true}.
     */
    public static SaveResult savePlaylist(Path configFile, List<String> playlist) {
        Objects.requireNonNull(configFile, "configFile");
        Objects.requireNonNull(playlist, "playlist");

        List<String> sanitized = new ArrayList<>(playlist.size());
        for (String entry : playlist) {
            if (entry != null) {
                String trimmed = entry.trim();
                if (!trimmed.isEmpty()) {
                    sanitized.add(trimmed);
                }
            }
        }

        YamlConfiguration yaml = new YamlConfiguration();
        try {
            Path parent = configFile.toAbsolutePath().normalize().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }

            if (Files.exists(configFile)) {
                String existing = Files.readString(configFile, StandardCharsets.UTF_8);
                if (existing.startsWith("\uFEFF")) {
                    existing = existing.substring(1);
                }
                yaml.loadFromString(existing);
            } else {
                yaml.set("auto-play-on-join", PluginConfig.DEFAULT_AUTO_PLAY_ON_JOIN);
                yaml.set("volume", (double) PluginConfig.DEFAULT_VOLUME);
                yaml.set("join-delay-ticks", PluginConfig.DEFAULT_JOIN_DELAY_TICKS);
                yaml.set("song-gap-ticks", PluginConfig.DEFAULT_SONG_GAP_TICKS);
                yaml.set("sound-category", PluginConfig.DEFAULT_SOUND_CATEGORY);
                yaml.set("transpose-out-of-range-notes", PluginConfig.DEFAULT_TRANSPOSE_OUT_OF_RANGE);
            }
        } catch (MalformedInputException ex) {
            return SaveResult.failure("Cannot save playlist because config.yml is not valid UTF-8 ("
                    + ex.getMessage() + "); fix encoding first to avoid losing settings.");
        } catch (InvalidConfigurationException ex) {
            return SaveResult.failure("Cannot save playlist because existing config.yml has invalid YAML ("
                    + compactMessage(ex.getMessage()) + "); fix config.yml first to avoid losing settings.");
        } catch (IOException ex) {
            return SaveResult.failure("Failed to read existing config.yml: " + ex.getMessage());
        }

        yaml.set("playlist", sanitized);
        if (sanitized.isEmpty()) {
            yaml.set("auto-discover-songs", false);
        } else if (yaml.contains("auto-discover-songs") && !yaml.getBoolean("auto-discover-songs", true)) {
            yaml.set("auto-discover-songs", true);
        }

        String serialized = yaml.saveToString();
        Path absConfig = configFile.toAbsolutePath().normalize();
        Path parentDir = absConfig.getParent();
        Path tempFile = null;
        try {
            tempFile = Files.createTempFile(parentDir, "config-", ".yml.tmp");
            Files.writeString(tempFile, serialized, StandardCharsets.UTF_8);
            try {
                Files.move(tempFile, absConfig, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tempFile, absConfig, StandardCopyOption.REPLACE_EXISTING);
            }
            tempFile = null;
            return SaveResult.ok();
        } catch (IOException ex) {
            return SaveResult.failure("Failed to write config.yml: " + ex.getMessage());
        } finally {
            if (tempFile != null) {
                try {
                    Files.deleteIfExists(tempFile);
                } catch (IOException ignored) {
                    // Best-effort temp cleanup.
                }
            }
        }
    }

    private static String compactMessage(String raw) {
        if (raw == null || raw.isBlank()) {
            return "invalid syntax";
        }
        String single = raw.replace('\r', ' ').replace('\n', ' ').replaceAll("\\s+", " ").trim();
        return single.length() > 140 ? single.substring(0, 137) + "..." : single;
    }
}
