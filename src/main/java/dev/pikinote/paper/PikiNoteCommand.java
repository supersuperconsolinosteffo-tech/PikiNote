package dev.pikinote.paper;

import dev.pikinote.nbs.NbsSong;
import dev.pikinote.playback.PlaybackManager;
import dev.pikinote.playback.PlaylistSnapshot;
import dev.pikinote.playback.PluginConfig;
import dev.pikinote.playback.TrackLoadResult;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

/**
 * Handles the administrative {@code /pikinote} command with subcommands:
 * {@code /pikinote reload}, {@code /pikinote info}, {@code /pikinote stop}, and {@code /pikinote playlist}.
 * <p>
 * All subcommands and tab completions require {@code pikinote.admin} (default: OP only).
 */
public final class PikiNoteCommand implements CommandExecutor, TabCompleter {

    public static final String ADMIN_PERMISSION = "pikinote.admin";
    public static final String TARGET_MINECRAFT_VERSION = "1.21.11";
    private static final List<String> SUBCOMMANDS = List.of("reload", "info", "stop", "playlist");

    /**
     * Outcome delivered to the command sender once an asynchronous reload finishes.
     */
    public record ReloadReport(
            boolean applied,
            PlaylistSnapshot snapshot,
            long durationMillis,
            int activeSessionsAfter
    ) {
    }

    /**
     * Runtime metadata supplied to {@code /pikinote info}.
     */
    public record EnvironmentInfo(
            String pluginVersion,
            String apiVersion,
            String serverName,
            String serverMinecraftVersion,
            String javaVersion
    ) {
    }

    private final PlaybackManager playbackManager;
    private final EnvironmentInfo environment;
    private final IntSupplier onlinePlayerCountSupplier;
    private final Consumer<Consumer<ReloadReport>> asyncReloadTrigger;
    private final Consumer<Player> playlistGuiOpener;

    public PikiNoteCommand(
            PlaybackManager playbackManager,
            EnvironmentInfo environment,
            IntSupplier onlinePlayerCountSupplier,
            Consumer<Consumer<ReloadReport>> asyncReloadTrigger
    ) {
        this(playbackManager, environment, onlinePlayerCountSupplier, asyncReloadTrigger, null);
    }

    public PikiNoteCommand(
            PlaybackManager playbackManager,
            EnvironmentInfo environment,
            IntSupplier onlinePlayerCountSupplier,
            Consumer<Consumer<ReloadReport>> asyncReloadTrigger,
            @Nullable Consumer<Player> playlistGuiOpener
    ) {
        this.playbackManager = Objects.requireNonNull(playbackManager, "playbackManager");
        this.environment = Objects.requireNonNull(environment, "environment");
        this.onlinePlayerCountSupplier = Objects.requireNonNull(onlinePlayerCountSupplier, "onlinePlayerCountSupplier");
        this.asyncReloadTrigger = Objects.requireNonNull(asyncReloadTrigger, "asyncReloadTrigger");
        this.playlistGuiOpener = playlistGuiOpener;
    }

    @Override
    public boolean onCommand(
            @NotNull CommandSender sender,
            @NotNull Command command,
            @NotNull String label,
            @NotNull String @NotNull [] args
    ) {
        if (!sender.hasPermission(ADMIN_PERMISSION)) {
            sender.sendMessage(prefix()
                    .append(Component.text("You do not have permission to use this command. (", NamedTextColor.RED))
                    .append(Component.text(ADMIN_PERMISSION, NamedTextColor.YELLOW))
                    .append(Component.text(" required)", NamedTextColor.RED)));
            return true;
        }

        if (args.length != 1) {
            sendUsage(sender, label);
            return true;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "reload" -> handleReload(sender);
            case "info" -> handleInfo(sender);
            case "stop" -> handleStop(sender);
            case "playlist" -> handlePlaylist(sender);
            default -> sendUsage(sender, label);
        }
        return true;
    }

    @Override
    public @Nullable List<String> onTabComplete(
            @NotNull CommandSender sender,
            @NotNull Command command,
            @NotNull String label,
            @NotNull String @NotNull [] args
    ) {
        if (!sender.hasPermission(ADMIN_PERMISSION) || args.length != 1) {
            return List.of();
        }
        String typed = args[0].toLowerCase(Locale.ROOT);
        List<String> matches = new ArrayList<>();
        for (String sub : SUBCOMMANDS) {
            if (sub.startsWith(typed)) {
                matches.add(sub);
            }
        }
        return matches;
    }

    private void handlePlaylist(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(prefix()
                    .append(Component.text("/pikinote playlist can only be opened by an in-game player.", NamedTextColor.RED)));
            return;
        }
        if (playlistGuiOpener == null) {
            sender.sendMessage(prefix()
                    .append(Component.text("Playlist GUI is not available.", NamedTextColor.RED)));
            return;
        }
        playlistGuiOpener.accept(player);
    }

    private void handleStop(CommandSender sender) {
        boolean alreadyPaused = playbackManager.isGloballyPaused();
        int newlyPaused = playbackManager.pauseAll();
        int totalPaused = playbackManager.pausedSessionCount();

        if (alreadyPaused && newlyPaused == 0) {
            sender.sendMessage(prefix()
                    .append(Component.text("Music playback is already globally paused (", NamedTextColor.YELLOW))
                    .append(Component.text(totalPaused + (totalPaused == 1 ? " session preserved" : " sessions preserved"), NamedTextColor.WHITE))
                    .append(Component.text("). Run /pikinote reload to resume.", NamedTextColor.YELLOW)));
            return;
        }

        sender.sendMessage(prefix()
                .append(Component.text("Music playback paused globally (", NamedTextColor.GREEN))
                .append(Component.text(totalPaused + (totalPaused == 1 ? " player session paused" : " player sessions paused"), NamedTextColor.WHITE))
                .append(Component.text(" with progress preserved). Joining and reconnecting players will not hear music until /pikinote reload is executed.", NamedTextColor.GREEN)));
    }

    private void handleReload(CommandSender sender) {
        sender.sendMessage(prefix()
                .append(Component.text("Reloading configuration and NBS playlist asynchronously...", NamedTextColor.GRAY)));

        asyncReloadTrigger.accept(report -> sendReloadReport(sender, report));
    }

    private void sendReloadReport(CommandSender sender, ReloadReport report) {
        if (!report.applied()) {
            sender.sendMessage(prefix()
                    .append(Component.text("Reload was superseded by a newer reload request.", NamedTextColor.YELLOW)));
            return;
        }

        PlaylistSnapshot snapshot = report.snapshot();
        int totalEntries = snapshot.results().size();
        int loaded = snapshot.loadedCount();
        int failed = snapshot.failedCount();
        boolean hasConfigIssues = !snapshot.configIssues().isEmpty();

        NamedTextColor summaryColor = (!hasConfigIssues && failed == 0 && loaded > 0)
                ? NamedTextColor.GREEN
                : ((loaded > 0 || (totalEntries == 0 && !hasConfigIssues)) ? NamedTextColor.YELLOW : NamedTextColor.RED);

        sender.sendMessage(prefix()
                .append(Component.text("Reload complete in " + report.durationMillis() + " ms: ", NamedTextColor.WHITE))
                .append(Component.text(loaded + "/" + totalEntries + " track(s) loaded", summaryColor))
                .append(failed > 0
                        ? Component.text(" (" + failed + " failed)", NamedTextColor.RED)
                        : Component.empty())
                .append(snapshot.autoDiscovered()
                        ? Component.text(" (auto-discovered from songs/)", NamedTextColor.AQUA)
                        : Component.empty()));

        for (String issue : snapshot.configIssues()) {
            sender.sendMessage(Component.text("  [CONFIG] " + issue, NamedTextColor.RED));
        }

        if (!snapshot.autoDiscoveryNotice().isEmpty()) {
            sender.sendMessage(Component.text("  [WARN] " + snapshot.autoDiscoveryNotice(), NamedTextColor.YELLOW));
        }

        if (!snapshot.installedDefaults().isEmpty()) {
            sender.sendMessage(Component.text("  Installed default song(s): "
                    + String.join(", ", snapshot.installedDefaults()), NamedTextColor.AQUA));
        }

        if (snapshot.results().isEmpty()) {
            if (!snapshot.availableSongs().isEmpty()) {
                sender.sendMessage(Component.text("  Playlist is empty in config.yml.", NamedTextColor.YELLOW));
                sender.sendMessage(Component.text(
                        "  Found " + snapshot.availableSongs().size()
                                + " .nbs file(s) in plugins/PikiNote/songs/: "
                                + formatSongList(snapshot.availableSongs())
                                + " — fix config.yml (or set 'playlist: []') and run /pikinote reload.",
                        NamedTextColor.AQUA
                ));
            } else {
                sender.sendMessage(Component.text(
                        "  No .nbs files found in plugins/PikiNote/songs/. Upload .nbs files and run /pikinote reload.",
                        NamedTextColor.YELLOW
                ));
            }
        } else {
            for (int i = 0; i < snapshot.results().size(); i++) {
                TrackLoadResult result = snapshot.results().get(i);
                int number = i + 1;
                if (result.loaded()) {
                    NbsSong song = result.song();
                    String detail = String.format(
                            Locale.ROOT,
                            " %d. [OK] %s — %s (%.2f TPS, %d notes, %.1fs)",
                            number,
                            result.fileName(),
                            song.displayName(),
                            song.header().tempoTicksPerSecond(),
                            song.playableNoteCount(),
                            song.durationSeconds()
                    );
                    sender.sendMessage(Component.text(detail, NamedTextColor.GREEN));
                    for (String warning : result.warnings()) {
                        sender.sendMessage(Component.text("      [WARN] " + warning, NamedTextColor.YELLOW));
                    }
                } else {
                    sender.sendMessage(Component.text(
                            " " + number + ". [FAIL] " + result.fileName() + " — " + result.errorMessage(),
                            NamedTextColor.RED
                    ));
                }
            }
            if (failed > 0 && !snapshot.autoDiscovered() && !snapshot.availableSongs().isEmpty()) {
                sender.sendMessage(Component.text(
                        "  Available .nbs file(s) in plugins/PikiNote/songs/: "
                                + formatSongList(snapshot.availableSongs()),
                        NamedTextColor.GRAY
                ));
            }
        }

        String sessionNote;
        if (!snapshot.config().autoPlayOnJoin()) {
            sessionNote = "Active player sessions: 0 (auto-play-on-join disabled; previous sessions stopped)";
        } else if (!snapshot.hasSongs()) {
            sessionNote = "Active player sessions: 0 (no valid songs loaded; previous sessions stopped)";
        } else {
            sessionNote = "Active player sessions: " + report.activeSessionsAfter() + " (restarted cleanly)";
        }
        sender.sendMessage(Component.text("  " + sessionNote, NamedTextColor.GRAY));
    }

    private void handleInfo(CommandSender sender) {
        Optional<PlaylistSnapshot> optionalSnapshot = playbackManager.currentSnapshot();
        int activeSessions = playbackManager.activeSessionCount();
        int pausedSessions = playbackManager.pausedSessionCount();
        int onlinePlayers = onlinePlayerCountSupplier.getAsInt();

        sender.sendMessage(Component.text("=== PikiNote Info ===", NamedTextColor.GOLD, TextDecoration.BOLD));
        sender.sendMessage(labelValue("Version", "PikiNote " + environment.pluginVersion(), NamedTextColor.WHITE));
        sender.sendMessage(labelValue(
                "Compatibility",
                "Target Paper " + TARGET_MINECRAFT_VERSION + " (api-version " + environment.apiVersion() + ")"
                        + " | Running " + environment.serverName() + " " + environment.serverMinecraftVersion()
                        + " | Java " + environment.javaVersion(),
                NamedTextColor.AQUA
        ));
        sender.sendMessage(labelValue(
                "Playback Status",
                playbackManager.playbackStatusSummary(),
                playbackManager.isGloballyPaused() ? NamedTextColor.YELLOW : NamedTextColor.GREEN
        ));
        String sessionValue = (pausedSessions > 0)
                ? activeSessions + " active, " + pausedSessions + " paused (" + onlinePlayers + " online player" + (onlinePlayers == 1 ? "" : "s") + ")"
                : activeSessions + " active (" + onlinePlayers + " online player" + (onlinePlayers == 1 ? "" : "s") + ")";
        sender.sendMessage(labelValue("Active Sessions", sessionValue, NamedTextColor.WHITE));

        if (optionalSnapshot.isEmpty()) {
            sender.sendMessage(labelValue("Loaded Songs", "Loading...", NamedTextColor.YELLOW));
            return;
        }

        PlaylistSnapshot snapshot = optionalSnapshot.get();
        PluginConfig cfg = snapshot.config();
        String songsSummary = snapshot.loadedCount() + " loaded"
                + (snapshot.failedCount() > 0 ? " (" + snapshot.failedCount() + " failed)" : "")
                + (snapshot.autoDiscovered() ? " [auto-discovered from songs/]" : "");
        sender.sendMessage(labelValue(
                "Loaded Songs",
                songsSummary,
                snapshot.hasSongs() ? NamedTextColor.GREEN : NamedTextColor.RED
        ));
        sender.sendMessage(labelValue(
                "Settings",
                String.format(
                        Locale.ROOT,
                        "auto-play=%s, volume=%.2f, category=%s, join-delay=%dt, song-gap=%dt",
                        cfg.autoPlayOnJoin(),
                        cfg.volume(),
                        cfg.soundCategory(),
                        cfg.joinDelayTicks(),
                        cfg.songGapTicks()
                ),
                NamedTextColor.GRAY
        ));

        sender.sendMessage(Component.text("Playlist Order (loops indefinitely per player):", NamedTextColor.GRAY));
        if (snapshot.loadedSongs().isEmpty()) {
            sender.sendMessage(Component.text("  (none loaded)", NamedTextColor.RED));
        } else {
            List<NbsSong> songs = snapshot.loadedSongs();
            for (int i = 0; i < songs.size(); i++) {
                NbsSong song = songs.get(i);
                String line = String.format(
                        Locale.ROOT,
                        "  %d. %s (%s — %.2f TPS, %.1fs, %d notes)",
                        i + 1,
                        song.displayName(),
                        song.fileName(),
                        song.header().tempoTicksPerSecond(),
                        song.durationSeconds(),
                        song.playableNoteCount()
                );
                sender.sendMessage(Component.text(line, NamedTextColor.WHITE));
            }
        }

        if (!snapshot.autoDiscoveryNotice().isEmpty()) {
            sender.sendMessage(Component.text("Notice: " + snapshot.autoDiscoveryNotice(), NamedTextColor.YELLOW));
        }

        if (!snapshot.configIssues().isEmpty()) {
            sender.sendMessage(Component.text("Config Issues:", NamedTextColor.RED));
            for (String issue : snapshot.configIssues()) {
                sender.sendMessage(Component.text("  - " + issue, NamedTextColor.RED));
            }
        }

        if (snapshot.loadedSongs().isEmpty() && !snapshot.availableSongs().isEmpty()) {
            sender.sendMessage(labelValue(
                    "Songs Folder",
                    formatSongList(snapshot.availableSongs()) + " (add under 'playlist:' in config.yml)",
                    NamedTextColor.AQUA
            ));
        }

        if (snapshot.failedCount() > 0) {
            sender.sendMessage(Component.text("Failed Entries:", NamedTextColor.RED));
            for (TrackLoadResult result : snapshot.results()) {
                if (!result.loaded()) {
                    sender.sendMessage(Component.text(
                            "  - " + result.fileName() + ": " + result.errorMessage(),
                            NamedTextColor.RED
                    ));
                }
            }
        }
    }

    private static String formatSongList(List<String> files) {
        final int maxShown = 10;
        if (files.size() <= maxShown) {
            return String.join(", ", files);
        }
        return String.join(", ", files.subList(0, maxShown)) + " (+" + (files.size() - maxShown) + " more)";
    }

    private void sendUsage(CommandSender sender, String label) {
        sender.sendMessage(prefix()
                .append(Component.text("Usage: /" + label + " <reload|info|stop|playlist>", NamedTextColor.YELLOW)));
    }

    private static Component prefix() {
        return Component.text("[PikiNote] ", NamedTextColor.GOLD, TextDecoration.BOLD);
    }

    private static Component labelValue(String label, String value, NamedTextColor valueColor) {
        return Component.text(label + ": ", NamedTextColor.GRAY)
                .append(Component.text(value, valueColor));
    }
}
