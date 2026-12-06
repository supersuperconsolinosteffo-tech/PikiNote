package dev.pikinote.paper;

import dev.pikinote.nbs.NbsParser;
import dev.pikinote.nbs.NbsSong;
import dev.pikinote.playback.PlaybackManager;
import dev.pikinote.playback.PlaylistSnapshot;
import dev.pikinote.playback.PluginConfig;
import dev.pikinote.playback.TrackLoadResult;
import dev.pikinote.testutil.NbsTestWriter;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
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
        cmd.onCommand(regularPlayer, DUMMY_COMMAND, "pikinote", new String[0]);

        assertFalse(reloadCalled.get(), "Unauthorized player must never trigger reload");
        assertEquals(3, messages.size());
        for (String msg : messages) {
            assertTrue(msg.contains("permission") && msg.contains("pikinote.admin"), "Unexpected error: " + msg);
        }

        assertEquals(List.of(), cmd.onTabComplete(regularPlayer, DUMMY_COMMAND, "pikinote", new String[] {""}));
    }

    @Test
    void exposesOnlyReloadAndInfoSubcommands() throws Exception {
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

        PikiNoteCommand cmd = new PikiNoteCommand(
                manager,
                new PikiNoteCommand.EnvironmentInfo("1.0.0", "1.21.11", "Paper", "1.21.11", "21.0.8"),
                () -> 3,
                cb -> cb.accept(new PikiNoteCommand.ReloadReport(true, snapshot, 7L, 3))
        );

        List<String> adminMessages = new ArrayList<>();
        CommandSender admin = mockSender(true, adminMessages);

        // Tab completion exposes strictly reload and info
        assertEquals(List.of("reload", "info"), cmd.onTabComplete(admin, DUMMY_COMMAND, "pikinote", new String[] {""}));
        assertEquals(List.of("reload"), cmd.onTabComplete(admin, DUMMY_COMMAND, "pikinote", new String[] {"r"}));
        assertEquals(List.of("info"), cmd.onTabComplete(admin, DUMMY_COMMAND, "pikinote", new String[] {"i"}));
        assertEquals(List.of(), cmd.onTabComplete(admin, DUMMY_COMMAND, "pikinote", new String[] {"skip"}));
        assertEquals(List.of(), cmd.onTabComplete(admin, DUMMY_COMMAND, "pikinote", new String[] {"info", "extra"}));

        // Unknown subcommand prints usage
        cmd.onCommand(admin, DUMMY_COMMAND, "pikinote", new String[] {"skip"});
        assertTrue(adminMessages.get(0).contains("/pikinote <reload|info>"));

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
}
