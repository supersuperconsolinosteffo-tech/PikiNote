package dev.pikinote.paper;

import dev.pikinote.nbs.NbsParser;
import dev.pikinote.nbs.NbsSong;
import dev.pikinote.playback.PlaybackManager;
import dev.pikinote.playback.PlayerTarget;
import dev.pikinote.playback.PlaylistSnapshot;
import dev.pikinote.playback.PluginConfig;
import dev.pikinote.playback.ScheduledHandle;
import dev.pikinote.playback.SoundSink;
import dev.pikinote.playback.TrackLoadResult;
import dev.pikinote.nbs.PlayableNote;
import dev.pikinote.testutil.NbsTestWriter;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class PikiNoteCommandTest {

    private static final Command DUMMY_COMMAND = new Command("pikinote") {
        @Override
        public boolean execute(@NotNull CommandSender sender, @NotNull String label, @NotNull String @NotNull [] args) {
            return true;
        }
    };

    private static String flatten(Component component) {
        StringBuilder sb = new StringBuilder();
        if (component instanceof TextComponent tc) {
            sb.append(tc.content());
        }
        for (Component child : component.children()) {
            sb.append(flatten(child));
        }
        return sb.toString();
    }

    private static CommandSender mockSender(boolean hasAdminPerm, List<String> capturedMessages) {
        return (CommandSender) Proxy.newProxyInstance(
                CommandSender.class.getClassLoader(),
                new Class<?>[] {CommandSender.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if (name.equals("hasPermission") && args != null && args.length == 1) {
                        return hasAdminPerm && PikiNoteCommand.ADMIN_PERMISSION.equals(args[0]);
                    }
                    if (name.equals("sendMessage") && args != null && args.length >= 1) {
                        if (args[0] instanceof Component component) {
                            capturedMessages.add(flatten(component));
                        } else if (args[0] instanceof String s) {
                            capturedMessages.add(s);
                        }
                        return null;
                    }
                    if (name.equals("getName")) {
                        return hasAdminPerm ? "Admin" : "Player";
                    }
                    if (method.getReturnType() == boolean.class) {
                        return false;
                    }
                    return null;
                }
        );
    }

    @Test
    void enforcesAdminPermissionOnCommandsAndTabCompletion() {
        PlaybackManager manager = new PlaybackManager();
        AtomicBoolean reloadCalled = new AtomicBoolean(false);
        PikiNoteCommand cmd = new PikiNoteCommand(
                manager,
                new PikiNoteCommand.EnvironmentInfo("1.0.0", "1.21.11", "Paper", "1.21.11", "21"),
                () -> 0,
                cb -> reloadCalled.set(true)
        );

        List<String> messages = new ArrayList<>();
        CommandSender regularPlayer = mockSender(false, messages);

        cmd.onCommand(regularPlayer, DUMMY_COMMAND, "pikinote", new String[] {"reload"});
        cmd.onCommand(regularPlayer, DUMMY_COMMAND, "pikinote", new String[] {"info"});
        cmd.onCommand(regularPlayer, DUMMY_COMMAND, "pikinote", new String[] {"stop"});
        cmd.onCommand(regularPlayer, DUMMY_COMMAND, "pikinote", new String[] {"playlist"});
        cmd.onCommand(regularPlayer, DUMMY_COMMAND, "pikinote", new String[0]);

        assertFalse(reloadCalled.get(), "Unauthorized player must never trigger reload");
        assertFalse(manager.isGloballyPaused(), "Unauthorized player must never trigger global pause");
        assertEquals(5, messages.size());
        for (String msg : messages) {
            assertTrue(msg.contains("permission") && msg.contains("pikinote.admin"), "Unexpected error: " + msg);
        }

        assertEquals(List.of(), cmd.onTabComplete(regularPlayer, DUMMY_COMMAND, "pikinote", new String[] {""}));
        assertEquals(List.of(), cmd.onTabComplete(regularPlayer, DUMMY_COMMAND, "pikinote", new String[] {"s"}));
        assertEquals(List.of(), cmd.onTabComplete(regularPlayer, DUMMY_COMMAND, "pikinote", new String[] {"p"}));
    }

    @Test
    void exposesReloadInfoStopAndPlaylistSubcommands() throws Exception {
        PlaybackManager manager = new PlaybackManager();
        NbsSong okSong = NbsParser.parse("ok.nbs", new NbsTestWriter().name("Holiday Song").addNote(0, 0, 7, 45).toBytes());
        PlaylistSnapshot snapshot = new PlaylistSnapshot(
                manager.nextReloadGeneration(),
                Instant.now(),
                PluginConfig.defaults(),
                List.of(okSong),
                List.of(
                        TrackLoadResult.success("ok.nbs", okSong, List.of("Sample warning")),
                        TrackLoadResult.failure("broken.nbs", "File not found in plugins/PikiNote/songs/")
                ),
                List.of()
        );
        manager.applyReloadSnapshot(snapshot, List.of());

        AtomicBoolean guiOpened = new AtomicBoolean(false);
        PikiNoteCommand cmd = new PikiNoteCommand(
                manager,
                new PikiNoteCommand.EnvironmentInfo("1.0.0", "1.21.11", "Paper", "1.21.11", "21.0.8"),
                () -> 3,
                cb -> cb.accept(new PikiNoteCommand.ReloadReport(true, snapshot, 7L, 3)),
                player -> guiOpened.set(true)
        );

        List<String> adminMessages = new ArrayList<>();
        CommandSender admin = mockSender(true, adminMessages);

        // Tab completion exposes reload, info, stop, and playlist
        assertEquals(List.of("reload", "info", "stop", "playlist"), cmd.onTabComplete(admin, DUMMY_COMMAND, "pikinote", new String[] {""}));
        assertEquals(List.of("reload"), cmd.onTabComplete(admin, DUMMY_COMMAND, "pikinote", new String[] {"r"}));
        assertEquals(List.of("info"), cmd.onTabComplete(admin, DUMMY_COMMAND, "pikinote", new String[] {"i"}));
        assertEquals(List.of("stop"), cmd.onTabComplete(admin, DUMMY_COMMAND, "pikinote", new String[] {"s"}));
        assertEquals(List.of("playlist"), cmd.onTabComplete(admin, DUMMY_COMMAND, "pikinote", new String[] {"p"}));
        assertEquals(List.of(), cmd.onTabComplete(admin, DUMMY_COMMAND, "pikinote", new String[] {"skip"}));
        assertEquals(List.of(), cmd.onTabComplete(admin, DUMMY_COMMAND, "pikinote", new String[] {"info", "extra"}));

        // Unknown subcommand prints usage
        cmd.onCommand(admin, DUMMY_COMMAND, "pikinote", new String[] {"skip"});
        assertTrue(adminMessages.get(0).contains("/pikinote <reload|info|stop|playlist>"));

        // Non-player sender (console) receives player-only message for /pikinote playlist
        adminMessages.clear();
        cmd.onCommand(admin, DUMMY_COMMAND, "pikinote", new String[] {"playlist"});
        assertFalse(guiOpened.get());
        assertTrue(adminMessages.get(0).contains("in-game player"));

        // Authorized in-game Player opens playlist GUI
        List<String> playerMsgs = new ArrayList<>();
        Player adminPlayer = (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if (name.equals("hasPermission") && args != null && args.length == 1) {
                        return PikiNoteCommand.ADMIN_PERMISSION.equals(args[0]);
                    }
                    if (name.equals("sendMessage") && args != null && args.length >= 1 && args[0] instanceof Component c) {
                        playerMsgs.add(flatten(c));
                    }
                    return method.getReturnType() == boolean.class ? false : null;
                }
        );
        cmd.onCommand(adminPlayer, DUMMY_COMMAND, "pikinote", new String[] {"playlist"});
        assertTrue(guiOpened.get());

        // Unauthorized in-game Player cannot open playlist GUI
        guiOpened.set(false);
        Player regularPlayer = (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("sendMessage") && args != null && args.length >= 1 && args[0] instanceof Component c) {
                        playerMsgs.add(flatten(c));
                    }
                    return method.getReturnType() == boolean.class ? false : null;
                }
        );
        cmd.onCommand(regularPlayer, DUMMY_COMMAND, "pikinote", new String[] {"playlist"});
        assertFalse(guiOpened.get());
        assertTrue(playerMsgs.stream().anyMatch(m -> m.contains("pikinote.admin")));

        // /pikinote info displays required fields
        adminMessages.clear();
        cmd.onCommand(admin, DUMMY_COMMAND, "pikinote", new String[] {"info"});
        String infoText = String.join("\n", adminMessages);
        assertTrue(infoText.contains("1.0.0"));
        assertTrue(infoText.contains("1.21.11"));
        assertTrue(infoText.contains("1 loaded (1 failed)"));
        assertTrue(infoText.contains("Holiday Song"));
        assertTrue(infoText.contains("0 active (3 online players)"));
        assertTrue(infoText.contains("Playback Status"));

        // /pikinote reload reports loaded, warnings, failed, and active sessions
        adminMessages.clear();
        cmd.onCommand(admin, DUMMY_COMMAND, "pikinote", new String[] {"reload"});
        String reloadText = String.join("\n", adminMessages);
        assertTrue(reloadText.contains("1/2 track(s) loaded"));
        assertTrue(reloadText.contains("[OK] ok.nbs"));
        assertTrue(reloadText.contains("[WARN] Sample warning"));
        assertTrue(reloadText.contains("[FAIL] broken.nbs"));
        assertTrue(reloadText.contains("Active player sessions: 3"));
    }

    @Test
    void authorizedAdminCanExecuteStopToGloballyPauseWithoutRemovingPlaylist() throws Exception {
        PlaybackManager manager = new PlaybackManager();
        NbsSong song = NbsParser.parse("track.nbs", new NbsTestWriter().name("Lobby Theme").addNote(0, 0, 7, 45).toBytes());
        PlaylistSnapshot snapshot = new PlaylistSnapshot(
                manager.nextReloadGeneration(),
                Instant.now(),
                PluginConfig.defaults(),
                List.of(song),
                List.of(TrackLoadResult.success("track.nbs", song, List.of())),
                List.of()
        );
        manager.applyReloadSnapshot(snapshot, List.of());

        UUID playerId = UUID.randomUUID();
        AtomicBoolean taskCancelled = new AtomicBoolean(false);
        AtomicBoolean soundsStopped = new AtomicBoolean(false);
        PlayerTarget onlinePlayer = new PlayerTarget(
                playerId,
                new SoundSink() {
                    @Override
                    public UUID playerId() {
                        return playerId;
                    }

                    @Override
                    public boolean isOnline() {
                        return true;
                    }

                    @Override
                    public void playNote(PlayableNote note, float masterVolume) {
                    }

                    @Override
                    public void stopPlayingSounds() {
                        soundsStopped.set(true);
                    }
                },
                (delay, task, retired) -> new ScheduledHandle() {
                    @Override
                    public void cancel() {
                        taskCancelled.set(true);
                    }

                    @Override
                    public boolean isCancelled() {
                        return taskCancelled.get();
                    }
                }
        );
        assertTrue(manager.handlePlayerJoin(onlinePlayer));
        assertEquals(1, manager.activeSessionCount());

        PikiNoteCommand cmd = new PikiNoteCommand(
                manager,
                new PikiNoteCommand.EnvironmentInfo("1.0.0", "1.21.11", "Paper", "1.21.11", "21.0.8"),
                () -> 1,
                cb -> {
                    PlaylistSnapshot reloaded = new PlaylistSnapshot(
                            manager.nextReloadGeneration(),
                            Instant.now(),
                            PluginConfig.defaults(),
                            List.of(song),
                            List.of(TrackLoadResult.success("track.nbs", song, List.of())),
                            List.of()
                    );
                    boolean applied = manager.applyReloadSnapshot(reloaded, List.of(onlinePlayer));
                    cb.accept(new PikiNoteCommand.ReloadReport(applied, reloaded, 2L, manager.activeSessionCount()));
                }
        );

        List<String> messages = new ArrayList<>();
        CommandSender admin = mockSender(true, messages);

        cmd.onCommand(admin, DUMMY_COMMAND, "pikinote", new String[] {"stop"});
        assertTrue(manager.isGloballyPaused());
        assertTrue(taskCancelled.get());
        assertTrue(soundsStopped.get());
        assertEquals(0, manager.activeSessionCount());
        assertEquals(1, manager.pausedSessionCount());
        assertEquals(1, manager.currentSnapshot().orElseThrow().loadedCount(), "Playlist entries must remain intact");
        assertTrue(String.join("\n", messages).contains("paused globally"));
        assertTrue(String.join("\n", messages).contains("/pikinote reload"));

        // Running /pikinote stop again is idempotent and reports already paused
        messages.clear();
        cmd.onCommand(admin, DUMMY_COMMAND, "pikinote", new String[] {"stop"});
        assertTrue(String.join("\n", messages).contains("already globally paused"));
        assertEquals(1, manager.pausedSessionCount());

        // /pikinote info reflects global paused state and preserved sessions
        messages.clear();
        cmd.onCommand(admin, DUMMY_COMMAND, "pikinote", new String[] {"info"});
        String infoText = String.join("\n", messages);
        assertTrue(infoText.contains("Paused globally"));
        assertTrue(infoText.contains("0 active, 1 paused (1 online player)"));

        // /pikinote reload clears global pause and restores active playback
        messages.clear();
        cmd.onCommand(admin, DUMMY_COMMAND, "pikinote", new String[] {"reload"});
        assertFalse(manager.isGloballyPaused());
        assertEquals(1, manager.activeSessionCount());
        assertEquals(0, manager.pausedSessionCount());
    }

    @Test
    void surfacesConfigIssuesAndAvailableSongsHintInReloadAndInfo() throws Exception {
        PlaybackManager manager = new PlaybackManager();
        PlaylistSnapshot diagnosticSnapshot = new PlaylistSnapshot(
                manager.nextReloadGeneration(),
                Instant.now(),
                PluginConfig.defaults(),
                List.of(),
                List.of(),
                List.of(),
                List.of("Failed to parse config.yml YAML (invalid syntax)."),
                List.of("custom_a.nbs", "custom_b.nbs")
        );
        manager.applyReloadSnapshot(diagnosticSnapshot, List.of());

        PikiNoteCommand cmd = new PikiNoteCommand(
                manager,
                new PikiNoteCommand.EnvironmentInfo("1.0.0", "1.21.11", "Paper", "1.21.11", "21.0.8"),
                () -> 0,
                cb -> cb.accept(new PikiNoteCommand.ReloadReport(true, diagnosticSnapshot, 3L, 0))
        );

        List<String> messages = new ArrayList<>();
        CommandSender admin = mockSender(true, messages);

        cmd.onCommand(admin, DUMMY_COMMAND, "pikinote", new String[] {"reload"});
        String reloadOut = String.join("\n", messages);
        assertTrue(reloadOut.contains("[CONFIG] Failed to parse config.yml YAML"));
        assertTrue(reloadOut.contains("custom_a.nbs, custom_b.nbs"));

        messages.clear();
        cmd.onCommand(admin, DUMMY_COMMAND, "pikinote", new String[] {"info"});
        String infoOut = String.join("\n", messages);
        assertEquals("Config Issues", infoOut.contains("Config Issues") ? "Config Issues" : infoOut);
        assertTrue(infoOut.contains("Failed to parse config.yml YAML"));
        assertTrue(infoOut.contains("custom_a.nbs, custom_b.nbs"));

        // Auto-discovery label and stale-config notice appear clearly in both reload and info
        NbsSong discoveredSong = NbsParser.parse("new_track (1).nbs", new NbsTestWriter().name("New Track").addNote(0, 0, 7, 45).toBytes());
        PlaylistSnapshot autoSnap = new PlaylistSnapshot(
                manager.nextReloadGeneration(),
                Instant.now(),
                PluginConfig.defaults(),
                List.of(discoveredSong),
                List.of(TrackLoadResult.success("new_track (1).nbs", discoveredSong, List.of())),
                List.of(),
                List.of(),
                List.of("new_track (1).nbs"),
                true,
                "None of the 3 configured playlist entry/entries in config.yml were found; auto-loaded 1 .nbs file(s)."
        );
        manager.applyReloadSnapshot(autoSnap, List.of());
        PikiNoteCommand autoCmd = new PikiNoteCommand(
                manager,
                new PikiNoteCommand.EnvironmentInfo("1.0.0", "1.21.11", "Paper", "1.21.11", "21.0.8"),
                () -> 1,
                cb -> cb.accept(new PikiNoteCommand.ReloadReport(true, autoSnap, 2L, 1))
        );

        messages.clear();
        autoCmd.onCommand(admin, DUMMY_COMMAND, "pikinote", new String[] {"reload"});
        String autoReloadOut = String.join("\n", messages);
        assertTrue(autoReloadOut.contains("auto-discovered from songs/"));
        assertTrue(autoReloadOut.contains("[WARN] None of the 3 configured playlist"));
        assertTrue(autoReloadOut.contains("[OK] new_track (1).nbs"));

        messages.clear();
        autoCmd.onCommand(admin, DUMMY_COMMAND, "pikinote", new String[] {"info"});
        String autoInfoOut = String.join("\n", messages);
        assertTrue(autoInfoOut.contains("auto-discovered from songs/"));
        assertTrue(autoInfoOut.contains("Notice: None of the 3 configured playlist"));
    }
}
