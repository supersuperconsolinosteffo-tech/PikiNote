package dev.pikinote.paper;

import dev.pikinote.gui.PlaylistGuiState;
import dev.pikinote.nbs.NbsParser;
import dev.pikinote.nbs.NbsSong;
import dev.pikinote.nbs.PlayableNote;
import dev.pikinote.nbs.VanillaInstrument;
import dev.pikinote.playback.PlaybackManager;
import dev.pikinote.playback.PlayerTarget;
import dev.pikinote.playback.PlaylistLoader;
import dev.pikinote.playback.PlaylistSnapshot;
import dev.pikinote.playback.PluginConfig;
import dev.pikinote.playback.ScheduledHandle;
import dev.pikinote.playback.SongLibrary;
import dev.pikinote.playback.SoundSink;
import dev.pikinote.testutil.NbsTestWriter;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class PlaylistGuiTest {

    private static String flatten(Component component) {
        if (component == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        if (component instanceof TextComponent tc) {
            sb.append(tc.content());
        }
        for (Component child : component.children()) {
            sb.append(flatten(child));
        }
        return sb.toString();
    }

    private static final class FakeInventoryBackend implements PlaylistGuiManager.GuiBackend {
        final Map<Inventory, Map<Integer, PlaylistGuiManager.SlotSpec>> rendered = new HashMap<>();
        final Map<Inventory, String> titles = new HashMap<>();

        @Override
        public Inventory createInventory(PlaylistGuiHolder holder, int size, Component title) {
            Inventory inv = (Inventory) Proxy.newProxyInstance(
                    Inventory.class.getClassLoader(),
                    new Class<?>[] {Inventory.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getHolder" -> holder;
                        case "getSize" -> size;
                        case "equals" -> args != null && args.length == 1 && proxy == args[0];
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "toString" -> "FakeGuiInventory(" + flatten(title) + ")";
                        default -> method.getReturnType() == boolean.class ? false : null;
                    }
            );
            titles.put(inv, flatten(title));
            return inv;
        }

        @Override
        public void renderSlots(Inventory inventory, Map<Integer, PlaylistGuiManager.SlotSpec> slots) {
            rendered.put(inventory, Map.copyOf(slots));
        }
    }

    private static Inventory plainChestInventory() {
        InventoryHolder otherHolder = () -> null;
        return (Inventory) Proxy.newProxyInstance(
                Inventory.class.getClassLoader(),
                new Class<?>[] {Inventory.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getHolder" -> otherHolder;
                    case "getSize" -> 27;
                    case "equals" -> args != null && args.length == 1 && proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    default -> method.getReturnType() == boolean.class ? false : null;
                }
        );
    }

    private static final class FakeGuiPlayer {
        final UUID id = UUID.randomUUID();
        final AtomicBoolean admin = new AtomicBoolean(true);
        final AtomicBoolean online = new AtomicBoolean(true);
        final List<String> messages = new ArrayList<>();
        final AtomicReference<Inventory> openTop = new AtomicReference<>();
        final AtomicInteger closeCalls = new AtomicInteger();
        final Inventory bottomInventory = plainChestInventory();
        final Player proxy;

        FakeGuiPlayer(boolean hasAdmin) {
            admin.set(hasAdmin);
            proxy = (Player) Proxy.newProxyInstance(
                    Player.class.getClassLoader(),
                    new Class<?>[] {Player.class},
                    (p, method, args) -> switch (method.getName()) {
                        case "getUniqueId" -> id;
                        case "isOnline" -> online.get();
                        case "hasPermission" -> args != null && args.length == 1
                                && admin.get() && PikiNoteCommand.ADMIN_PERMISSION.equals(args[0]);
                        case "sendMessage" -> {
                            if (args != null && args.length >= 1 && args[0] instanceof Component c) {
                                messages.add(flatten(c));
                            }
                            yield null;
                        }
                        case "openInventory" -> {
                            if (args != null && args.length == 1 && args[0] instanceof Inventory inv) {
                                openTop.set(inv);
                                yield viewFor(inv);
                            }
                            yield null;
                        }
                        case "getOpenInventory" -> openTop.get() != null ? viewFor(openTop.get()) : null;
                        case "closeInventory" -> {
                            closeCalls.incrementAndGet();
                            openTop.set(null);
                            yield null;
                        }
                        case "equals" -> args != null && args.length == 1 && p == args[0];
                        case "hashCode" -> id.hashCode();
                        default -> method.getReturnType() == boolean.class ? false : null;
                    }
            );
        }

        InventoryView viewFor(Inventory top) {
            return (InventoryView) Proxy.newProxyInstance(
                    InventoryView.class.getClassLoader(),
                    new Class<?>[] {InventoryView.class},
                    (v, method, args) -> switch (method.getName()) {
                        case "getTopInventory" -> top;
                        case "getBottomInventory" -> bottomInventory;
                        case "getPlayer" -> proxy;
                        case "getInventory" -> {
                            int raw = (Integer) args[0];
                            if (raw < 0) {
                                yield null;
                            }
                            yield raw < top.getSize() ? top : bottomInventory;
                        }
                        case "convertSlot" -> {
                            int raw = (Integer) args[0];
                            yield raw < top.getSize() ? raw : raw - top.getSize();
                        }
                        case "countSlots" -> top.getSize() + bottomInventory.getSize();
                        default -> method.getReturnType() == boolean.class ? false : null;
                    }
            );
        }
    }

    private static SongLibrary makeLibrary(int count) throws Exception {
        List<SongLibrary.ValidSong> valid = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            String file = String.format("track_%03d.nbs", i);
            NbsSong song = NbsParser.parse(file, new NbsTestWriter()
                    .name("Song " + i)
                    .tempoHundredths(1000)
                    .songLength(4)
                    .addNote(0, 0, i % 16, 45)
                    .toBytes());
            valid.add(new SongLibrary.ValidSong(file, song, List.of()));
        }
        return new SongLibrary(valid, List.of());
    }

    @Test
    void displaysPlaylistInExactOrderSupportsReorderAddRemoveFilterAndExcludesInvalidSongs(@TempDir Path tempDir) throws Exception {
        Path songsDir = tempDir.resolve("songs");
        Files.createDirectories(songsDir);

        Files.write(songsDir.resolve("alpha.nbs"), new NbsTestWriter().name("Alpha Theme").addNote(0, 0, 0, 45).toBytes());
        Files.write(songsDir.resolve("beta.nbs"), new NbsTestWriter().name("Beta Groove").addNote(0, 0, 5, 47).toBytes());
        Files.write(songsDir.resolve("gamma (1).nbs"), new NbsTestWriter().name("Gamma Bell").addNote(0, 0, 7, 49).toBytes());
        Files.writeString(songsDir.resolve("broken.nbs"), "corrupt bytes", StandardCharsets.UTF_8);
        Files.writeString(songsDir.resolve("readme.txt"), "not a song", StandardCharsets.UTF_8);

        SongLibrary library = PlaylistLoader.scanLibrary(songsDir, true);
        assertEquals(3, library.validSongs().size(), "Only valid loadable .nbs files may appear as addable songs");
        assertEquals(1, library.invalidSongs().size(), "Malformed .nbs file must be captured as invalid diagnostic");
        assertEquals("broken.nbs", library.invalidSongs().get(0).fileName());

        PlaylistGuiState state = new PlaylistGuiState(List.of("beta.nbs", "alpha.nbs", "missing.nbs"), library, false, false);
        assertFalse(state.hasUnsavedChanges());

        // Inspect rendered playlist icons, 1-based positions, and unavailable marker
        Map<Integer, PlaylistGuiManager.SlotSpec> specs = PlaylistGuiManager.buildSlotSpecs(state);
        assertEquals(PlaylistGuiManager.Icon.PLAYLIST_SONG, specs.get(0).icon());
        assertEquals(1, specs.get(0).amount());
        assertTrue(flatten(specs.get(0).name()).contains("#1. Beta Groove"));
        assertEquals(PlaylistGuiManager.Icon.PLAYLIST_SONG, specs.get(1).icon());
        assertEquals(2, specs.get(1).amount());
        assertTrue(flatten(specs.get(1).name()).contains("#2. Alpha Theme"));
        assertEquals(PlaylistGuiManager.Icon.UNAVAILABLE_SONG, specs.get(2).icon());
        assertTrue(flatten(specs.get(2).name()).contains("#3. missing.nbs [Unavailable]"));

        // Info book surfaces invalid file reason
        String infoLore = String.join("\n", specs.get(PlaylistGuiState.SLOT_INFO).lore().stream().map(PlaylistGuiTest::flatten).toList());
        assertTrue(infoLore.contains("broken.nbs"));

        // Boundary no-ops
        assertEquals(PlaylistGuiState.InteractionResult.NONE, state.handleSlotClick(0, PlaylistGuiState.ClickAction.LEFT));
        assertEquals(PlaylistGuiState.InteractionResult.NONE, state.handleSlotClick(2, PlaylistGuiState.ClickAction.RIGHT));

        // Move #2 (alpha.nbs) up -> becomes #1
        assertEquals(PlaylistGuiState.InteractionResult.REDRAW, state.handleSlotClick(1, PlaylistGuiState.ClickAction.LEFT));
        assertEquals(List.of("alpha.nbs", "beta.nbs", "missing.nbs"), state.draftPlaylist());
        assertTrue(state.hasUnsavedChanges());

        // Move #1 (alpha.nbs) down -> becomes #2
        assertEquals(PlaylistGuiState.InteractionResult.REDRAW, state.handleSlotClick(0, PlaylistGuiState.ClickAction.RIGHT));
        assertEquals(List.of("beta.nbs", "alpha.nbs", "missing.nbs"), state.draftPlaylist());

        // Remove #3 (missing.nbs) via Shift-Right-Click; remove #1 (beta.nbs) via DROP (Q)
        assertEquals(PlaylistGuiState.InteractionResult.REDRAW, state.handleSlotClick(2, PlaylistGuiState.ClickAction.SHIFT_RIGHT));
        assertEquals(List.of("beta.nbs", "alpha.nbs"), state.draftPlaylist());
        assertEquals(PlaylistGuiState.InteractionResult.REDRAW, state.handleSlotClick(0, PlaylistGuiState.ClickAction.DROP));
        assertEquals(List.of("alpha.nbs"), state.draftPlaylist());
        assertTrue(Files.exists(songsDir.resolve("beta.nbs")), "Removing from playlist must NEVER delete .nbs file from disk");

        // Reject adding invalid/unknown song names directly
        assertFalse(state.addToEnd("broken.nbs"));
        assertFalse(state.addToTop("../escape.nbs"));

        // Switch to Add Songs tab -> clearly distinguish already-in-playlist vs available songs
        assertEquals(PlaylistGuiState.InteractionResult.REDRAW, state.handleSlotClick(PlaylistGuiState.SLOT_SWITCH_VIEW, PlaylistGuiState.ClickAction.LEFT));
        assertEquals(PlaylistGuiState.ViewMode.ADD_SONGS, state.viewMode());

        Map<Integer, PlaylistGuiManager.SlotSpec> libSpecs = PlaylistGuiManager.buildSlotSpecs(state);
        // alpha.nbs (slot 0) is already in playlist -> glowing ADDED_SONG
        assertEquals(PlaylistGuiManager.Icon.ADDED_SONG, libSpecs.get(0).icon());
        assertTrue(libSpecs.get(0).glint());
        assertTrue(flatten(libSpecs.get(0).name()).contains("[In Playlist]"));
        // beta.nbs (slot 1) & gamma (1).nbs (slot 2) are NOT in playlist -> un-glowing AVAILABLE_SONG
        assertEquals(PlaylistGuiManager.Icon.AVAILABLE_SONG, libSpecs.get(1).icon());
        assertFalse(libSpecs.get(1).glint());
        assertEquals(PlaylistGuiManager.Icon.AVAILABLE_SONG, libSpecs.get(2).icon());

        // Add gamma (1).nbs to top (#1) via Shift-Left-Click, add beta.nbs to end via Left-Click
        assertEquals(PlaylistGuiState.InteractionResult.REDRAW, state.handleSlotClick(2, PlaylistGuiState.ClickAction.SHIFT_LEFT));
        assertEquals(PlaylistGuiState.InteractionResult.REDRAW, state.handleSlotClick(1, PlaylistGuiState.ClickAction.LEFT));
        assertEquals(List.of("gamma (1).nbs", "alpha.nbs", "beta.nbs"), state.draftPlaylist());

        // Toggle filter -> "Only Unadded": all 3 are now in playlist -> shows ALL_ADDED feedback icon
        assertEquals(PlaylistGuiState.InteractionResult.REDRAW, state.handleSlotClick(PlaylistGuiState.SLOT_SECONDARY, PlaylistGuiState.ClickAction.LEFT));
        assertTrue(state.isHideAlreadyAdded());
        Map<Integer, PlaylistGuiManager.SlotSpec> allAddedSpecs = PlaylistGuiManager.buildSlotSpecs(state);
        assertEquals(PlaylistGuiManager.Icon.ALL_ADDED, allAddedSpecs.get(PlaylistGuiState.SLOT_EMPTY_NOTICE).icon());

        // Turn filter off and right-click alpha.nbs to remove it from playlist quickly
        state.handleSlotClick(PlaylistGuiState.SLOT_SECONDARY, PlaylistGuiState.ClickAction.LEFT);
        state.handleSlotClick(0, PlaylistGuiState.ClickAction.RIGHT);
        assertEquals(List.of("gamma (1).nbs", "beta.nbs"), state.draftPlaylist());

        // Switch back to playlist and Shift-Left-Click #2 (beta.nbs) to move it to #1
        state.handleSlotClick(PlaylistGuiState.SLOT_SWITCH_VIEW, PlaylistGuiState.ClickAction.LEFT);
        state.handleSlotClick(1, PlaylistGuiState.ClickAction.SHIFT_LEFT);
        assertEquals(List.of("beta.nbs", "gamma (1).nbs"), state.draftPlaylist());

        // Clear draft -> shows EMPTY_INFO notice without deleting files on disk
        state.handleSlotClick(PlaylistGuiState.SLOT_SECONDARY, PlaylistGuiState.ClickAction.LEFT);
        assertTrue(state.draftPlaylist().isEmpty());
        assertEquals(PlaylistGuiManager.Icon.EMPTY_INFO, PlaylistGuiManager.buildSlotSpecs(state).get(PlaylistGuiState.SLOT_EMPTY_NOTICE).icon());
        assertTrue(Files.exists(songsDir.resolve("alpha.nbs")));
        assertTrue(Files.exists(songsDir.resolve("beta.nbs")));
        assertTrue(Files.exists(songsDir.resolve("gamma (1).nbs")));
    }

    @Test
    void handlesEmptySongsFolderAndLargePlaylistPaginationCleanly() throws Exception {
        // Completely empty library & empty playlist
        PlaylistGuiState empty = new PlaylistGuiState(List.of(), SongLibrary.empty(), false, false);
        assertEquals(1, empty.playlistPageCount());
        assertEquals(1, empty.libraryPageCount());
        assertEquals(PlaylistGuiManager.Icon.EMPTY_INFO,
                PlaylistGuiManager.buildSlotSpecs(empty).get(PlaylistGuiState.SLOT_EMPTY_NOTICE).icon());
        empty.switchView(PlaylistGuiState.ViewMode.ADD_SONGS);
        assertEquals(PlaylistGuiManager.Icon.NO_SONGS,
                PlaylistGuiManager.buildSlotSpecs(empty).get(PlaylistGuiState.SLOT_EMPTY_NOTICE).icon());

        // 100 valid songs -> 3 pages (45, 45, 10)
        SongLibrary bigLib = makeLibrary(100);
        List<String> all100 = bigLib.validSongs().stream().map(SongLibrary.ValidSong::fileName).toList();
        PlaylistGuiState big = new PlaylistGuiState(all100, bigLib, false, false);
        assertEquals(3, big.playlistPageCount());
        assertEquals(0, big.playlistPage());

        Map<Integer, PlaylistGuiManager.SlotSpec> p1 = PlaylistGuiManager.buildSlotSpecs(big);
        assertEquals(PlaylistGuiManager.Icon.BORDER_LIGHT, p1.get(PlaylistGuiState.SLOT_PREV_PAGE).icon());
        assertEquals(PlaylistGuiManager.Icon.NEXT_PAGE, p1.get(PlaylistGuiState.SLOT_NEXT_PAGE).icon());
        assertEquals(45, p1.get(44).amount());

        // Page 2 (#46..#90): verify stack amount caps safely (positions > 64 show count 1)
        assertEquals(PlaylistGuiState.InteractionResult.REDRAW, big.handleSlotClick(PlaylistGuiState.SLOT_NEXT_PAGE, PlaylistGuiState.ClickAction.LEFT));
        assertEquals(1, big.playlistPage());
        Map<Integer, PlaylistGuiManager.SlotSpec> p2 = PlaylistGuiManager.buildSlotSpecs(big);
        assertEquals(PlaylistGuiManager.Icon.PREV_PAGE, p2.get(PlaylistGuiState.SLOT_PREV_PAGE).icon());
        assertEquals(PlaylistGuiManager.Icon.NEXT_PAGE, p2.get(PlaylistGuiState.SLOT_NEXT_PAGE).icon());
        assertTrue(flatten(p2.get(0).name()).contains("#46."));
        assertEquals(1, p2.get(44).amount(), "Track #90 badge stack size must stay valid in [1, 64]");

        // Moving #46 up crosses page boundary -> swaps with #45 and navigates to page 0
        big.handleSlotClick(0, PlaylistGuiState.ClickAction.LEFT);
        assertEquals(0, big.playlistPage());
        assertEquals("track_046.nbs", big.draftPlaylist().get(44));
        assertEquals("track_045.nbs", big.draftPlaylist().get(45));

        // Moving #45 down crosses back to page 1
        big.handleSlotClick(44, PlaylistGuiState.ClickAction.RIGHT);
        assertEquals(1, big.playlistPage());
        assertEquals("track_045.nbs", big.draftPlaylist().get(44));

        // Navigate to page 3 (10 items: #91..#100) and remove all 10 -> page auto-clamps to page 2
        big.handleSlotClick(PlaylistGuiState.SLOT_NEXT_PAGE, PlaylistGuiState.ClickAction.LEFT);
        assertEquals(2, big.playlistPage());
        assertEquals(PlaylistGuiManager.Icon.BORDER_LIGHT,
                PlaylistGuiManager.buildSlotSpecs(big).get(PlaylistGuiState.SLOT_NEXT_PAGE).icon());
        for (int i = 0; i < 10; i++) {
            big.handleSlotClick(0, PlaylistGuiState.ClickAction.SHIFT_RIGHT);
        }
        assertEquals(90, big.draftPlaylist().size());
        assertEquals(2, big.playlistPageCount());
        assertEquals(1, big.playlistPage());

        // Library pagination also spans 3 pages
        big.switchView(PlaylistGuiState.ViewMode.ADD_SONGS);
        assertEquals(3, big.libraryPageCount());
        assertTrue(big.nextPage());
        assertTrue(big.nextPage());
        assertFalse(big.nextPage());
        assertTrue(big.previousPage());
    }

    @Test
    void enforcesPermissionsPreventsInventoryExploitsAndSupportsSaveAndCancel() throws Exception {
        SongLibrary library = makeLibrary(3);
        FakeInventoryBackend backend = new FakeInventoryBackend();
        List<List<String>> savedBatches = new ArrayList<>();
        AtomicBoolean failNextSave = new AtomicBoolean(false);

        PlaylistGuiManager gui = new PlaylistGuiManager(
                backend,
                (playlist, cb) -> {
                    savedBatches.add(playlist);
                    if (failNextSave.get()) {
                        cb.accept(new PlaylistGuiManager.SaveOutcome(false, false, false, "Disk read-only", null, 1L, 0));
                    } else {
                        cb.accept(new PlaylistGuiManager.SaveOutcome(true, true, false, null, null, 2L, 1));
                    }
                },
                (player, task) -> task.run()
        );

        // Unauthorized player cannot open GUI
        FakeGuiPlayer regular = new FakeGuiPlayer(false);
        gui.openSession(regular.proxy, new PlaylistGuiState(List.of("track_001.nbs"), library, false, false));
        assertEquals(0, gui.openSessionCount());
        assertNull(regular.openTop.get());
        assertTrue(regular.messages.stream().anyMatch(m -> m.contains("pikinote.admin")));

        // Authorized admin opens GUI
        FakeGuiPlayer admin = new FakeGuiPlayer(true);
        PlaylistGuiState state = new PlaylistGuiState(List.of("track_001.nbs", "track_002.nbs"), library, false, false);
        gui.openSession(admin.proxy, state);
        assertEquals(1, gui.openSessionCount());
        Inventory top = admin.openTop.get();
        assertNotNull(top);
        InventoryView view = admin.viewFor(top);

        // Exploit clicks MUST all be cancelled and leave draft unchanged
        List<ClickType> blockedClicks = List.of(
                ClickType.NUMBER_KEY,
                ClickType.SWAP_OFFHAND,
                ClickType.DOUBLE_CLICK,
                ClickType.MIDDLE,
                ClickType.CREATIVE
        );
        for (ClickType ct : blockedClicks) {
            InventoryClickEvent ev = new InventoryClickEvent(view, InventoryType.SlotType.CONTAINER, 0, ct, InventoryAction.HOTBAR_SWAP);
            gui.onInventoryClick(ev);
            assertTrue(ev.isCancelled(), "Click type " + ct + " must be cancelled");
        }
        // Bottom player inventory shift-click exploit
        InventoryClickEvent bottomShift = new InventoryClickEvent(
                view, InventoryType.SlotType.CONTAINER, 60, ClickType.SHIFT_LEFT, InventoryAction.MOVE_TO_OTHER_INVENTORY
        );
        gui.onInventoryClick(bottomShift);
        assertTrue(bottomShift.isCancelled());
        // Outside window click
        InventoryClickEvent outside = new InventoryClickEvent(
                view, InventoryType.SlotType.OUTSIDE, -999, ClickType.LEFT, InventoryAction.DROP_ALL_CURSOR
        );
        gui.onInventoryClick(outside);
        assertTrue(outside.isCancelled());
        // Dragging items into GUI
        InventoryDragEvent drag = new InventoryDragEvent(view, null, null, false, Map.of());
        gui.onInventoryDrag(drag);
        assertTrue(drag.isCancelled());
        assertEquals(List.of("track_001.nbs", "track_002.nbs"), state.draftPlaylist());

        // Normal unrelated chest inventory MUST NOT be cancelled
        Inventory plain = plainChestInventory();
        InventoryView plainView = admin.viewFor(plain);
        InventoryClickEvent plainClick = new InventoryClickEvent(
                plainView, InventoryType.SlotType.CONTAINER, 0, ClickType.LEFT, InventoryAction.PICKUP_ALL
        );
        gui.onInventoryClick(plainClick);
        assertFalse(plainClick.isCancelled(), "Unrelated chest inventories must remain untouched");

        // Reorder track_002 up to #1 -> click is still cancelled, draft mutates, title updates with '*'
        InventoryClickEvent moveUp = new InventoryClickEvent(
                view, InventoryType.SlotType.CONTAINER, 1, ClickType.LEFT, InventoryAction.PICKUP_ALL
        );
        gui.onInventoryClick(moveUp);
        assertTrue(moveUp.isCancelled());
        assertEquals(List.of("track_002.nbs", "track_001.nbs"), state.draftPlaylist());
        Inventory updatedTop = admin.openTop.get();
        assertTrue(backend.titles.get(updatedTop).contains("*"));

        // Click Cancel -> closes without saving
        InventoryClickEvent cancelClick = new InventoryClickEvent(
                admin.viewFor(updatedTop), InventoryType.SlotType.CONTAINER,
                PlaylistGuiState.SLOT_CANCEL, ClickType.LEFT, InventoryAction.PICKUP_ALL
        );
        gui.onInventoryClick(cancelClick);
        assertTrue(cancelClick.isCancelled());
        assertTrue(savedBatches.isEmpty(), "Cancel must never persist draft changes");
        assertEquals(0, gui.openSessionCount());
        assertNull(admin.openTop.get());

        // Reopen, edit, simulate failed save -> keeps menu open & unlocks saving so edits are NOT lost
        PlaylistGuiState state2 = new PlaylistGuiState(List.of("track_001.nbs", "track_002.nbs"), library, false, false);
        gui.openSession(admin.proxy, state2);
        state2.moveUp(1);
        failNextSave.set(true);
        InventoryClickEvent saveFail = new InventoryClickEvent(
                admin.viewFor(admin.openTop.get()), InventoryType.SlotType.CONTAINER,
                PlaylistGuiState.SLOT_SAVE, ClickType.LEFT, InventoryAction.PICKUP_ALL
        );
        gui.onInventoryClick(saveFail);
        assertFalse(state2.isSaving(), "Failed save must unlock saving state for retry");
        assertEquals(1, gui.openSessionCount(), "Failed save must keep GUI open so edits are not lost");
        assertTrue(admin.messages.stream().anyMatch(m -> m.contains("Disk read-only")));

        // Retry save succeeding -> persists exact order and closes GUI
        failNextSave.set(false);
        InventoryClickEvent saveOk = new InventoryClickEvent(
                admin.viewFor(admin.openTop.get()), InventoryType.SlotType.CONTAINER,
                PlaylistGuiState.SLOT_SAVE, ClickType.LEFT, InventoryAction.PICKUP_ALL
        );
        gui.onInventoryClick(saveOk);
        assertEquals(List.of("track_002.nbs", "track_001.nbs"), savedBatches.get(savedBatches.size() - 1));
        assertEquals(0, gui.openSessionCount());

        // Pressing Esc (InventoryCloseEvent) discards unsaved edits cleanly
        PlaylistGuiState state3 = new PlaylistGuiState(List.of("track_001.nbs", "track_002.nbs"), library, false, false);
        gui.openSession(admin.proxy, state3);
        state3.removeAt(0);
        admin.messages.clear();
        gui.onInventoryClose(new InventoryCloseEvent(admin.viewFor(admin.openTop.get())));
        assertEquals(0, gui.openSessionCount());
        assertTrue(admin.messages.stream().anyMatch(m -> m.contains("discarded")));

        // Revoking permission mid-session closes GUI on next click without mutating draft
        PlaylistGuiState state4 = new PlaylistGuiState(List.of("track_001.nbs", "track_002.nbs"), library, false, false);
        gui.openSession(admin.proxy, state4);
        admin.admin.set(false);
        InventoryClickEvent revokedClick = new InventoryClickEvent(
                admin.viewFor(admin.openTop.get()), InventoryType.SlotType.CONTAINER,
                1, ClickType.LEFT, InventoryAction.PICKUP_ALL
        );
        gui.onInventoryClick(revokedClick);
        assertTrue(revokedClick.isCancelled());
        assertEquals(List.of("track_001.nbs", "track_002.nbs"), state4.draftPlaylist());
        assertEquals(0, gui.openSessionCount());
    }

    @Test
    void persistsExactOrderPreservingUnrelatedSettingsEmptyPlaylistAndGlobalPausePlayback(@TempDir Path tempDir) throws Exception {
        Path configPath = tempDir.resolve("config.yml");
        Path songsDir = tempDir.resolve("songs");
        Files.createDirectories(songsDir);

        // Create 3 distinct valid songs (each length 3 -> 4 NBS ticks = 8 server ticks at 10 TPS)
        Files.write(songsDir.resolve("alpha.nbs"), new NbsTestWriter()
                .name("Alpha").tempoHundredths(1000).songLength(3)
                .addNote(0, 0, VanillaInstrument.HARP.nbsId(), 45)
                .addNote(2, 0, VanillaInstrument.HARP.nbsId(), 49)
                .toBytes());
        Files.write(songsDir.resolve("Artist: Beta (1).nbs"), new NbsTestWriter()
                .name("Beta").tempoHundredths(1000).songLength(3)
                .addNote(0, 0, VanillaInstrument.FLUTE.nbsId(), 47)
                .addNote(2, 0, VanillaInstrument.FLUTE.nbsId(), 51)
                .toBytes());
        Files.write(songsDir.resolve("gamma... #3.nbs"), new NbsTestWriter()
                .name("Gamma").tempoHundredths(1000).songLength(3)
                .addNote(0, 0, VanillaInstrument.BELL.nbsId(), 52)
                .addNote(2, 0, VanillaInstrument.BELL.nbsId(), 55)
                .toBytes());

        Files.writeString(configPath, """
                # Custom server header comment
                auto-play-on-join: true
                volume: 0.65
                join-delay-ticks: 0
                song-gap-ticks: 0
                sound-category: MUSIC
                transpose-out-of-range-notes: false
                custom-unrelated-key: keep-me
                playlist:
                  - alpha.nbs
                """, StandardCharsets.UTF_8);

        // Save new reordered list containing special YAML characters (': ', '(', ')', '...', '#')
        List<String> desiredOrder = List.of("gamma... #3.nbs", "Artist: Beta (1).nbs", "alpha.nbs");
        PaperConfigWriter.SaveResult save1 = PaperConfigWriter.savePlaylist(configPath, desiredOrder);
        assertTrue(save1.success(), "Save failed: " + save1.errorMessage());

        // Verify ALL unrelated settings and custom keys were preserved
        PaperConfigReader.ReadResult read1 = PaperConfigReader.readWithDiagnostics(configPath, null);
        assertTrue(read1.issues().isEmpty(), "Unexpected issues: " + read1.issues());
        assertEquals(0.65f, read1.config().volume(), 1e-6f);
        assertEquals(0L, read1.config().joinDelayTicks());
        assertEquals("MUSIC", read1.config().soundCategory());
        assertFalse(read1.config().transposeOutOfRangeNotes());
        assertEquals(desiredOrder, read1.config().playlist());
        String savedYamlText = Files.readString(configPath, StandardCharsets.UTF_8);
        assertTrue(savedYamlText.contains("Custom server header comment"), "Comments in config.yml must be preserved");
        YamlConfiguration rawYaml = new YamlConfiguration();
        rawYaml.loadFromString(savedYamlText);
        assertEquals("keep-me", rawYaml.getString("custom-unrelated-key"));

        // Verify playback immediately plays and loops the newly saved order at preserved volume 0.65f
        SimpleClock clock = new SimpleClock();
        PlaybackManager manager = new PlaybackManager();
        PlaylistSnapshot snap1 = PlaylistLoader.load(
                manager.nextReloadGeneration(), read1.config(), songsDir, read1.issues(), !read1.fatalError()
        );
        assertEquals(3, snap1.loadedCount());
        assertFalse(snap1.autoDiscovered());
        assertTrue(manager.applyReloadSnapshot(snap1, List.of(), false));

        SimplePlayer alice = new SimplePlayer(clock);
        assertTrue(manager.handlePlayerJoin(alice.target()));
        clock.advanceTo(0L);
        assertEquals("gamma... #3.nbs", manager.sessionStatus(alice.id).orElseThrow().songFileName());
        assertEquals(VanillaInstrument.BELL, alice.lastNote().instrument());
        assertEquals(0.65f, alice.lastVolume(), 1e-6f);

        clock.advanceTo(8L);
        assertEquals("Artist: Beta (1).nbs", manager.sessionStatus(alice.id).orElseThrow().songFileName());
        assertEquals(VanillaInstrument.FLUTE, alice.lastNote().instrument());

        clock.advanceTo(16L);
        assertEquals("alpha.nbs", manager.sessionStatus(alice.id).orElseThrow().songFileName());
        assertEquals(VanillaInstrument.HARP, alice.lastNote().instrument());

        // Loops back to track #1 (gamma... #3.nbs)
        clock.advanceTo(24L);
        assertEquals("gamma... #3.nbs", manager.sessionStatus(alice.id).orElseThrow().songFileName());

        // Global pause (/pikinote stop): saving a new playlist order via GUI MUST keep playback paused!
        assertEquals(1, manager.pauseAll());
        assertTrue(manager.isGloballyPaused());
        int aliceEventsAtPause = alice.notes.size();

        List<String> pausedReorder = List.of("Artist: Beta (1).nbs", "gamma... #3.nbs");
        assertTrue(PaperConfigWriter.savePlaylist(configPath, pausedReorder).success());
        PaperConfigReader.ReadResult read2 = PaperConfigReader.readWithDiagnostics(configPath, null);
        PlaylistSnapshot snap2 = PlaylistLoader.load(
                manager.nextReloadGeneration(), read2.config(), songsDir, read2.issues(), !read2.fatalError()
        );
        assertTrue(manager.applyReloadSnapshot(snap2, List.of(alice.target()), false));
        assertTrue(manager.isGloballyPaused(), "GUI save must NOT clear active /pikinote stop global pause");
        assertEquals(0, manager.activeSessionCount());
        assertEquals(1, manager.pausedSessionCount(), "Alice's paused cursor on gamma should remain preserved");
        assertEquals(0, clock.pendingCount());

        // Player joining while paused after GUI save still hears NOTHING
        SimplePlayer bob = new SimplePlayer(clock);
        assertFalse(manager.handlePlayerJoin(bob.target()));
        clock.advanceTo(40L);
        assertEquals(aliceEventsAtPause, alice.notes.size());
        assertTrue(bob.notes.isEmpty());

        // /pikinote reload clears global pause: Alice resumes preserved gamma (note at tick 2 = key 55),
        // Bob starts fresh at new track #1 (Artist: Beta (1).nbs).
        PlaylistSnapshot reloadSnap = PlaylistLoader.load(
                manager.nextReloadGeneration(), read2.config(), songsDir, read2.issues(), !read2.fatalError()
        );
        assertTrue(manager.applyReloadSnapshot(reloadSnap, List.of(alice.target(), bob.target())));
        assertFalse(manager.isGloballyPaused());
        clock.advanceTo(44L);
        assertEquals("gamma... #3.nbs", manager.sessionStatus(alice.id).orElseThrow().songFileName());
        assertTrue(alice.notes.size() > aliceEventsAtPause);
        assertEquals("Artist: Beta (1).nbs", manager.sessionStatus(bob.id).orElseThrow().songFileName());
        assertEquals(VanillaInstrument.FLUTE, bob.notes.get(0).instrument());

        // Saving an EXPLICIT EMPTY playlist stops playback and does NOT auto-discover files back on reload!
        assertTrue(PaperConfigWriter.savePlaylist(configPath, List.of()).success());
        PaperConfigReader.ReadResult emptyRead = PaperConfigReader.readWithDiagnostics(configPath, null);
        assertFalse(emptyRead.config().autoDiscoverSongs());
        assertTrue(emptyRead.config().playlist().isEmpty());
        PlaylistSnapshot emptySnap = PlaylistLoader.load(
                manager.nextReloadGeneration(), emptyRead.config(), songsDir, emptyRead.issues(), !emptyRead.fatalError()
        );
        assertEquals(0, emptySnap.loadedCount());
        assertFalse(emptySnap.autoDiscovered(), "Explicit empty GUI save must stay empty on reload");
        assertTrue(manager.applyReloadSnapshot(emptySnap, List.of(alice.target(), bob.target()), false));
        assertEquals(0, manager.activeSessionCount());
        // All .nbs files remain untouched on disk
        assertTrue(Files.exists(songsDir.resolve("alpha.nbs")));
        assertTrue(Files.exists(songsDir.resolve("Artist: Beta (1).nbs")));
        assertTrue(Files.exists(songsDir.resolve("gamma... #3.nbs")));

        // Corrupt config.yml is NEVER silently overwritten by PaperConfigWriter
        Path badCfg = tempDir.resolve("broken.yml");
        String corruptContent = "playlist: [unclosed\n  :\n";
        Files.writeString(badCfg, corruptContent, StandardCharsets.UTF_8);
        PaperConfigWriter.SaveResult badSave = PaperConfigWriter.savePlaylist(badCfg, List.of("alpha.nbs"));
        assertFalse(badSave.success());
        assertTrue(badSave.errorMessage().contains("invalid YAML"));
        assertEquals(corruptContent, Files.readString(badCfg, StandardCharsets.UTF_8));
    }

    @Test
    void initializesFromAutoDiscoveredSnapshotAndBlocksConcurrentSaveClicks(@TempDir Path tempDir) throws Exception {
        Path songsDir = tempDir.resolve("songs");
        Files.createDirectories(songsDir);
        Files.write(songsDir.resolve("A_First.nbs"), new NbsTestWriter().name("First").addNote(0, 0, 0, 45).toBytes());
        Files.write(songsDir.resolve("B_Second.nbs"), new NbsTestWriter().name("Second").addNote(0, 0, 1, 47).toBytes());

        PlaylistSnapshot autoSnap = PlaylistLoader.load(1L, PluginConfig.defaults(), songsDir, List.of(), true);
        assertTrue(autoSnap.autoDiscovered());

        SongLibrary library = PlaylistLoader.scanLibrary(songsDir, true);
        PlaylistGuiState state = PlaylistGuiState.fromSnapshot(autoSnap, library, true);
        assertTrue(state.startedFromAutoDiscovery());
        assertTrue(state.isGloballyPaused());
        assertEquals(List.of("A_First.nbs", "B_Second.nbs"), state.draftPlaylist());
        // Save button is highlighted even before reordering so admin can lock auto-discovered order into config.yml
        assertEquals(PlaylistGuiManager.Icon.SAVE_DIRTY,
                PlaylistGuiManager.buildSlotSpecs(state).get(PlaylistGuiState.SLOT_SAVE).icon());

        // Concurrent save clicks are blocked while a save is still in flight
        AtomicInteger saveCalls = new AtomicInteger();
        FakeInventoryBackend backend = new FakeInventoryBackend();
        AtomicReference<java.util.function.Consumer<PlaylistGuiManager.SaveOutcome>> pendingCallback = new AtomicReference<>();
        PlaylistGuiManager gui = new PlaylistGuiManager(
                backend,
                (list, cb) -> {
                    saveCalls.incrementAndGet();
                    pendingCallback.set(cb);
                },
                (player, task) -> task.run()
        );
        FakeGuiPlayer admin = new FakeGuiPlayer(true);
        gui.openSession(admin.proxy, state);
        InventoryView view = admin.viewFor(admin.openTop.get());

        gui.onInventoryClick(new InventoryClickEvent(view, InventoryType.SlotType.CONTAINER,
                PlaylistGuiState.SLOT_SAVE, ClickType.LEFT, InventoryAction.PICKUP_ALL));
        gui.onInventoryClick(new InventoryClickEvent(view, InventoryType.SlotType.CONTAINER,
                PlaylistGuiState.SLOT_SAVE, ClickType.LEFT, InventoryAction.PICKUP_ALL));
        assertEquals(1, saveCalls.get(), "Second save click while in-flight must be ignored");
        assertTrue(state.isSaving());

        // Complete pending save reporting remainedGloballyPaused=true
        pendingCallback.get().accept(new PlaylistGuiManager.SaveOutcome(true, true, true, null, autoSnap, 4L, 0));
        assertEquals(0, gui.openSessionCount());
        assertTrue(admin.messages.stream().anyMatch(m -> m.contains("globally paused")));
    }

    private static final class SimpleClock {
        private long now = 0L;
        private final AtomicLong seq = new AtomicLong();
        private final PriorityQueue<Task> queue = new PriorityQueue<>(
                Comparator.comparingLong((Task t) -> t.at).thenComparingLong(t -> t.id)
        );

        static final class Task implements ScheduledHandle {
            final long id;
            final long at;
            final Runnable run;
            boolean cancelled;
            boolean ran;

            Task(long id, long at, Runnable run) {
                this.id = id;
                this.at = at;
                this.run = run;
            }

            @Override
            public void cancel() {
                cancelled = true;
            }

            @Override
            public boolean isCancelled() {
                return cancelled;
            }
        }

        ScheduledHandle schedule(long delay, Runnable run) {
            Task t = new Task(seq.incrementAndGet(), now + Math.max(0L, delay), run);
            queue.add(t);
            return t;
        }

        void advanceTo(long tick) {
            while (!queue.isEmpty() && queue.peek().at <= tick) {
                Task next = queue.poll();
                if (!next.cancelled) {
                    now = next.at;
                    next.ran = true;
                    next.run.run();
                }
            }
            now = tick;
        }

        int pendingCount() {
            int n = 0;
            for (Task t : queue) {
                if (!t.cancelled && !t.ran) {
                    n++;
                }
            }
            return n;
        }
    }

    private static final class SimplePlayer {
        final UUID id = UUID.randomUUID();
        final SimpleClock clock;
        final List<PlayableNote> notes = new ArrayList<>();
        final List<Float> volumes = new ArrayList<>();

        SimplePlayer(SimpleClock clock) {
            this.clock = clock;
        }

        PlayerTarget target() {
            return new PlayerTarget(
                    id,
                    new SoundSink() {
                        @Override
                        public UUID playerId() {
                            return id;
                        }

                        @Override
                        public boolean isOnline() {
                            return true;
                        }

                        @Override
                        public void playNote(PlayableNote note, float masterVolume) {
                            notes.add(note);
                            volumes.add(masterVolume);
                        }
                    },
                    (delay, task, onRetired) -> clock.schedule(delay, task)
            );
        }

        PlayableNote lastNote() {
            return notes.get(notes.size() - 1);
        }

        float lastVolume() {
            return volumes.get(volumes.size() - 1);
        }
    }
}
