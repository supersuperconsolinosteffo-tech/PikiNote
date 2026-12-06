package dev.pikinote;

import dev.pikinote.nbs.NbsSong;
import dev.pikinote.paper.PaperConfigReader;
import dev.pikinote.paper.PaperEntityTaskScheduler;
import dev.pikinote.paper.PaperInstrumentMapper;
import dev.pikinote.paper.PaperSoundSink;
import dev.pikinote.paper.PikiNoteCommand;
import dev.pikinote.paper.PlayerConnectionListener;
import dev.pikinote.playback.PlaybackManager;
import dev.pikinote.playback.PlayerTarget;
import dev.pikinote.playback.PlaylistLoader;
import dev.pikinote.playback.PlaylistSnapshot;
import dev.pikinote.playback.PluginConfig;
import dev.pikinote.playback.TrackLoadResult;
import io.papermc.paper.plugin.configuration.PluginMeta;
import org.bukkit.SoundCategory;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Main entrypoint for PikiNote — a lightweight, standalone per-player Minecraft NBS music playlist plugin
 * built for Paper 1.21.11 using exclusively vanilla Note Block sound events.
 */
public final class PikiNotePlugin extends JavaPlugin {

    private PlaybackManager playbackManager;
    private volatile boolean shuttingDown = false;

    @Override
    public void onEnable() {
        shuttingDown = false;
        playbackManager = new PlaybackManager();

        // Register listener immediately; players joining after initial async load finishes begin automatically,
        // and any player already online when initial async load finishes is started inside applyReloadSnapshot.
        getServer().getPluginManager().registerEvents(
                new PlayerConnectionListener(playbackManager, this::createPlayerTarget),
                this
        );

        PluginMeta meta = getPluginMeta();
        PikiNoteCommand.EnvironmentInfo envInfo = new PikiNoteCommand.EnvironmentInfo(
                meta.getVersion(),
                meta.getAPIVersion() != null ? meta.getAPIVersion() : PikiNoteCommand.TARGET_MINECRAFT_VERSION,
                getServer().getName(),
                getServer().getMinecraftVersion(),
                System.getProperty("java.version", "unknown")
        );

        PikiNoteCommand commandHandler = new PikiNoteCommand(
                playbackManager,
                envInfo,
                () -> getServer().getOnlinePlayers().size(),
                this::reloadAsync
        );

        PluginCommand pluginCommand = getCommand("pikinote");
        if (pluginCommand != null) {
            pluginCommand.setExecutor(commandHandler);
            pluginCommand.setTabCompleter(commandHandler);
        } else {
            getLogger().severe("Command 'pikinote' is missing from plugin.yml; administrative commands will be unavailable.");
        }

        reloadAsync(null);
        getLogger().info("PikiNote " + meta.getVersion() + " enabled (loading configuration and NBS songs asynchronously).");
    }

    @Override
    public void onDisable() {
        shuttingDown = true;
        getServer().getAsyncScheduler().cancelTasks(this);
        getServer().getGlobalRegionScheduler().cancelTasks(this);
        if (playbackManager != null) {
            int stopped = playbackManager.activeSessionCount() + playbackManager.pausedSessionCount();
            playbackManager.stopAll();
            getLogger().info("PikiNote disabled cleanly (" + stopped + " session(s) stopped).");
        }
    }

    /**
     * Ensures {@code plugins/PikiNote/config.yml} and {@code plugins/PikiNote/songs/} exist,
     * reads configuration, and parses all configured {@code .nbs} songs off the main server thread.
     * Results are atomically applied on the server thread with zero overlapping or duplicate sessions.
     */
    public void reloadAsync(Consumer<PikiNoteCommand.ReloadReport> callback) {
        long generation = playbackManager.nextReloadGeneration();
        long startNanos = System.nanoTime();
        Path dataDir = getDataPath();
        Path configPath = dataDir.resolve("config.yml");
        Path songsDir = dataDir.resolve("songs");

        getServer().getAsyncScheduler().runNow(this, ignored -> {
            if (shuttingDown) {
                return;
            }
            ensureDefaultConfigFile(dataDir, configPath);
            PaperConfigReader.ReadResult configResult = PaperConfigReader.readWithDiagnostics(configPath, getLogger());
            PluginConfig config = configResult.config();
            PlaylistSnapshot snapshot = PlaylistLoader.load(
                    generation,
                    config,
                    songsDir,
                    configResult.issues(),
                    !configResult.fatalError()
            );
            long durationMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);

            if (shuttingDown || !isEnabled()) {
                return;
            }

            getServer().getGlobalRegionScheduler().execute(this, () -> {
                if (shuttingDown || !isEnabled()) {
                    return;
                }
                SoundCategory category = PaperInstrumentMapper.resolveSoundCategory(config.soundCategory(), null);
                List<PlayerTarget> onlineTargets = new ArrayList<>();
                for (Player player : getServer().getOnlinePlayers()) {
                    onlineTargets.add(createPlayerTarget(player, category));
                }

                boolean applied = playbackManager.applyReloadSnapshot(snapshot, onlineTargets);
                int activeAfter = playbackManager.activeSessionCount();
                if (applied) {
                    logSnapshotSummary(snapshot, durationMillis, activeAfter);
                }
                if (callback != null) {
                    callback.accept(new PikiNoteCommand.ReloadReport(applied, snapshot, durationMillis, activeAfter));
                }
            });
        });
    }

    private PlayerTarget createPlayerTarget(Player player) {
        String categoryName = playbackManager.currentSnapshot()
                .map(s -> s.config().soundCategory())
                .orElse(PluginConfig.DEFAULT_SOUND_CATEGORY);
        SoundCategory category = PaperInstrumentMapper.resolveSoundCategory(categoryName, null);
        return createPlayerTarget(player, category);
    }

    private PlayerTarget createPlayerTarget(Player player, SoundCategory category) {
        return new PlayerTarget(
                player.getUniqueId(),
                new PaperSoundSink(player, category),
                new PaperEntityTaskScheduler(this, player)
        );
    }

    private void ensureDefaultConfigFile(Path dataDir, Path configPath) {
        try {
            Files.createDirectories(dataDir);
            if (Files.notExists(configPath)) {
                try (InputStream in = openBundledResource("config.yml")) {
                    if (in != null) {
                        Files.copy(in, configPath);
                        getLogger().info("Created default configuration at " + configPath);
                    } else {
                        getLogger().warning("Bundled default config.yml resource was not found inside the plugin JAR.");
                    }
                }
            }
        } catch (IOException ex) {
            getLogger().severe("Failed to create default config.yml: " + ex.getMessage());
        }
    }

    private InputStream openBundledResource(String resourcePath) {
        return getResource(resourcePath);
    }

    private void logSnapshotSummary(PlaylistSnapshot snapshot, long durationMillis, int activeSessions) {
        getLogger().info(String.format(
                Locale.ROOT,
                "Loaded %d/%d playlist track(s) in %d ms (%d failed). Active player sessions: %d.",
                snapshot.loadedCount(),
                snapshot.results().size(),
                durationMillis,
                snapshot.failedCount(),
                activeSessions
        ));

        if (!snapshot.autoDiscoveryNotice().isEmpty()) {
            getLogger().warning(snapshot.autoDiscoveryNotice());
        } else if (snapshot.autoDiscovered()) {
            getLogger().info("Auto-discovered " + snapshot.results().size()
                    + " .nbs file(s) from plugins/PikiNote/songs/ (playlist in config.yml is empty).");
        } else if (snapshot.results().isEmpty() && !snapshot.availableSongs().isEmpty()) {
            getLogger().info("Playlist is empty in config.yml, but found " + snapshot.availableSongs().size()
                    + " .nbs file(s) in plugins/PikiNote/songs/: " + String.join(", ", snapshot.availableSongs())
                    + ". Fix config.yml and run /pikinote reload.");
        }

        for (int i = 0; i < snapshot.results().size(); i++) {
            TrackLoadResult result = snapshot.results().get(i);
            if (result.loaded()) {
                NbsSong song = result.song();
                getLogger().info(String.format(
                        Locale.ROOT,
                        "  [%d] OK: %s ('%s', OpenNBS v%d, %.2f TPS, %d playable notes, %.1fs)",
                        i + 1,
                        result.fileName(),
                        song.displayName(),
                        song.header().formatVersion(),
                        song.header().tempoTicksPerSecond(),
                        song.playableNoteCount(),
                        song.durationSeconds()
                ));
                for (String warning : result.warnings()) {
                    getLogger().warning("      -> " + warning);
                }
            } else {
                getLogger().warning("  [" + (i + 1) + "] FAILED: " + result.fileName() + " — " + result.errorMessage());
            }
        }
    }
}
