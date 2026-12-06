package dev.pikinote.paper;

import dev.pikinote.gui.PlaylistGuiState;
import dev.pikinote.nbs.NbsSong;
import dev.pikinote.playback.PlaylistSnapshot;
import dev.pikinote.playback.SongLibrary;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Renders and handles interactions for PikiNote's in-game global playlist management GUI
 * ({@code /pikinote playlist}). Strictly guarded by {@code pikinote.admin} and identified by
 * {@link PlaylistGuiHolder} to prevent spoofing and item-movement exploits.
 */
public final class PlaylistGuiManager implements Listener {

    /**
     * Outcome returned asynchronously after saving the draft playlist to {@code config.yml}
     * and applying the reloaded snapshot to active playback.
     */
    public record SaveOutcome(
            boolean savedToDisk,
            boolean appliedToPlayback,
            boolean remainedGloballyPaused,
            String errorMessage,
            PlaylistSnapshot snapshot,
            long durationMillis,
            int activeSessionsAfter
    ) {
    }

    /** Pure, server-independent icon identifiers mapped to Paper {@link Material} constants at render time. */
    public enum Icon {
        PLAYLIST_SONG,
        UNAVAILABLE_SONG,
        AVAILABLE_SONG,
        ADDED_SONG,
        EMPTY_INFO,
        ALL_ADDED,
        NO_SONGS,
        PREV_PAGE,
        NEXT_PAGE,
        ADD_SONGS_TAB,
        PLAYLIST_TAB,
        CLEAR_ACTIVE,
        CLEAR_DISABLED,
        FILTER_TOGGLE,
        STATUS_BOOK,
        CANCEL,
        SAVE_DIRTY,
        SAVE_CLEAN,
        BORDER_DARK,
        BORDER_LIGHT
    }

    /** Pure slot visual descriptor enabling direct unit inspection without initializing CraftBukkit registries. */
    public record SlotSpec(
            Icon icon,
            int amount,
            boolean glint,
            Component name,
            List<Component> lore
    ) {
        public SlotSpec {
            Objects.requireNonNull(icon, "icon");
            amount = Math.max(1, Math.min(64, amount));
            Objects.requireNonNull(name, "name");
            lore = List.copyOf(Objects.requireNonNull(lore, "lore"));
        }
    }

    /** Abstraction around Bukkit inventory/item creation for clean Paper runtime and headless testing. */
    public interface GuiBackend {
        Inventory createInventory(PlaylistGuiHolder holder, int size, Component title);

        void renderSlots(Inventory inventory, Map<Integer, SlotSpec> slots);
    }

    private final GuiBackend backend;
    private final BiConsumer<List<String>, Consumer<SaveOutcome>> playlistSaver;
    private final BiConsumer<Player, Runnable> playerTaskRunner;
    private final Map<UUID, PlaylistGuiHolder> openSessions = new ConcurrentHashMap<>();

    public PlaylistGuiManager(
            Plugin plugin,
            BiConsumer<List<String>, Consumer<SaveOutcome>> playlistSaver
    ) {
        this(
                new PaperGuiBackend(Objects.requireNonNull(plugin, "plugin").getServer()),
                playlistSaver,
                (player, task) -> player.getScheduler().run(plugin, ignored -> task.run(), null)
        );
    }

    PlaylistGuiManager(
            GuiBackend backend,
            BiConsumer<List<String>, Consumer<SaveOutcome>> playlistSaver,
            BiConsumer<Player, Runnable> playerTaskRunner
    ) {
        this.backend = Objects.requireNonNull(backend, "backend");
        this.playlistSaver = Objects.requireNonNull(playlistSaver, "playlistSaver");
        this.playerTaskRunner = Objects.requireNonNull(playerTaskRunner, "playerTaskRunner");
    }

    /**
     * Opens a new playlist editing GUI session for {@code player} on their owning scheduler thread.
     * Re-checks {@link PikiNoteCommand#ADMIN_PERMISSION} before opening.
     */
    public void openSession(Player player, PlaylistGuiState state) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(state, "state");
        if (!player.isOnline()) {
            return;
        }
        if (!player.hasPermission(PikiNoteCommand.ADMIN_PERMISSION)) {
            sendNoPermission(player);
            return;
        }

        PlaylistGuiHolder previous = openSessions.remove(player.getUniqueId());
        if (previous != null) {
            previous.markClosedExplicitly();
        }

        PlaylistGuiHolder holder = new PlaylistGuiHolder(player.getUniqueId(), state);
        String titleKey = buildTitleKey(state);
        Inventory inventory = backend.createInventory(holder, PlaylistGuiState.INVENTORY_SIZE, buildTitle(state));
        backend.renderSlots(inventory, buildSlotSpecs(state));
        holder.attachInventory(inventory, titleKey);

        openSessions.put(player.getUniqueId(), holder);
        player.openInventory(inventory);
    }

    /**
     * Returns the number of currently tracked open playlist editor sessions.
     */
    public int openSessionCount() {
        return openSessions.size();
    }

    /**
     * Returns the active {@link PlaylistGuiHolder} for {@code playerId}, if open.
     */
    public PlaylistGuiHolder getOpenSession(UUID playerId) {
        return openSessions.get(playerId);
    }

    /**
     * Safely closes every open PikiNote playlist GUI (invoked during {@code onDisable}).
     */
    public void closeAll(Iterable<? extends Player> onlinePlayers) {
        for (PlaylistGuiHolder holder : List.copyOf(openSessions.values())) {
            holder.markClosedExplicitly();
        }
        openSessions.clear();
        if (onlinePlayers == null) {
            return;
        }
        for (Player player : onlinePlayers) {
            if (player != null && player.isOnline()) {
                InventoryView view = player.getOpenInventory();
                if (isProtectedView(view)) {
                    player.closeInventory(InventoryCloseEvent.Reason.PLUGIN);
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInventoryClick(InventoryClickEvent event) {
        Inventory top = event.getView().getTopInventory();
        if (!(top.getHolder(false) instanceof PlaylistGuiHolder holder)) {
            return;
        }

        // Unconditionally block every item pick-up, shift-transfer, hotbar swap, offhand swap,
        // double-click collect, drop, middle-click clone, or bottom-inventory manipulation.
        event.setCancelled(true);

        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (!player.hasPermission(PikiNoteCommand.ADMIN_PERMISSION)) {
            holder.markClosedExplicitly();
            openSessions.remove(player.getUniqueId(), holder);
            sendNoPermission(player);
            playerTaskRunner.accept(player, () -> {
                if (player.isOnline()) {
                    player.closeInventory(InventoryCloseEvent.Reason.PLUGIN);
                }
            });
            return;
        }
        if (holder.isTransitioning() || holder.isClosedExplicitly() || holder.state().isSaving()) {
            return;
        }

        int rawSlot = event.getRawSlot();
        Inventory clicked = event.getClickedInventory();
        if (rawSlot < 0 || rawSlot >= PlaylistGuiState.INVENTORY_SIZE || clicked == null || !clicked.equals(top)) {
            return;
        }

        PlaylistGuiState.ClickAction action = mapClickType(event.getClick());
        if (action == PlaylistGuiState.ClickAction.OTHER) {
            return;
        }

        PlaylistGuiState state = holder.state();
        PlaylistGuiState.InteractionResult result = state.handleSlotClick(rawSlot, action);
        switch (result) {
            case NONE -> {
            }
            case REDRAW -> refreshInventory(player, holder);
            case CANCEL_REQUESTED -> {
                boolean hadChanges = state.hasUnsavedChanges();
                holder.markClosedExplicitly();
                openSessions.remove(player.getUniqueId(), holder);
                playerTaskRunner.accept(player, () -> {
                    if (player.isOnline()) {
                        player.closeInventory(InventoryCloseEvent.Reason.PLUGIN);
                    }
                });
                player.sendMessage(prefix().append(Component.text(
                        hadChanges
                                ? "Discarded unsaved playlist changes. Active playlist was not modified."
                                : "Closed playlist editor (no changes made).",
                        hadChanges ? NamedTextColor.YELLOW : NamedTextColor.GRAY
                )));
            }
            case SAVE_REQUESTED -> triggerSave(player, holder);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInventoryDrag(InventoryDragEvent event) {
        if (isProtectedView(event.getView())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onInventoryClose(InventoryCloseEvent event) {
        Inventory top = event.getView().getTopInventory();
        if (!(top.getHolder(false) instanceof PlaylistGuiHolder holder)) {
            return;
        }
        if (holder.isTransitioning()) {
            return;
        }
        openSessions.remove(holder.viewerId(), holder);
        if (!holder.isClosedExplicitly() && !holder.state().isSaving() && holder.state().hasUnsavedChanges()
                && event.getPlayer() instanceof Player player && player.isOnline()) {
            player.sendMessage(prefix().append(Component.text(
                    "Closed playlist editor without saving (unsaved changes discarded).",
                    NamedTextColor.GRAY
            )));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        PlaylistGuiHolder holder = openSessions.remove(event.getPlayer().getUniqueId());
        if (holder != null) {
            holder.markClosedExplicitly();
        }
    }

    private void triggerSave(Player player, PlaylistGuiHolder holder) {
        PlaylistGuiState state = holder.state();
        List<String> toSave = state.draftPlaylist();
        // Immediately reflect "Saving..." state inside the GUI.
        backend.renderSlots(holder.getInventory(), buildSlotSpecs(state));
        player.sendMessage(prefix().append(Component.text(
                "Saving global playlist (" + toSave.size() + " track" + (toSave.size() == 1 ? "" : "s")
                        + ") to config.yml...",
                NamedTextColor.GRAY
        )));

        playlistSaver.accept(toSave, outcome -> playerTaskRunner.accept(player, () -> {
            if (!outcome.savedToDisk()) {
                state.setSaving(false);
                state.setLastFeedback("Save failed — see chat");
                if (player.isOnline()) {
                    player.sendMessage(prefix().append(Component.text(
                            "Failed to save playlist: " + outcome.errorMessage(),
                            NamedTextColor.RED
                    )));
                    if (openSessions.get(player.getUniqueId()) == holder) {
                        backend.renderSlots(holder.getInventory(), buildSlotSpecs(state));
                    }
                }
                return;
            }

            holder.markClosedExplicitly();
            openSessions.remove(player.getUniqueId(), holder);
            if (!player.isOnline()) {
                return;
            }
            if (isProtectedView(player.getOpenInventory())) {
                player.closeInventory(InventoryCloseEvent.Reason.PLUGIN);
            }

            if (!outcome.appliedToPlayback()) {
                player.sendMessage(prefix().append(Component.text(
                        "Saved " + toSave.size() + " track(s) to config.yml, but live reload was superseded by a newer reload or /pikinote stop. Run /pikinote reload to apply.",
                        NamedTextColor.YELLOW
                )));
                return;
            }

            PlaylistSnapshot snap = outcome.snapshot();
            int loaded = snap != null ? snap.loadedCount() : 0;
            int failed = snap != null ? snap.failedCount() : 0;
            int total = toSave.size();

            if (total == 0) {
                player.sendMessage(prefix().append(Component.text(
                        "Saved empty global playlist (0 tracks) in " + outcome.durationMillis()
                                + " ms. Music playback stopped; .nbs files remain in plugins/PikiNote/songs/.",
                        NamedTextColor.GREEN
                )));
            } else {
                NamedTextColor color = failed == 0 ? NamedTextColor.GREEN : NamedTextColor.YELLOW;
                player.sendMessage(prefix()
                        .append(Component.text("Saved global playlist in " + outcome.durationMillis() + " ms: ", NamedTextColor.WHITE))
                        .append(Component.text(loaded + "/" + total + " track(s) loaded", color))
                        .append(failed > 0
                                ? Component.text(" (" + failed + " failed — run /pikinote info for details)", NamedTextColor.RED)
                                : Component.empty()));
            }

            if (outcome.remainedGloballyPaused()) {
                player.sendMessage(Component.text(
                        "  Playback remains globally paused (/pikinote stop). Run /pikinote reload when ready to resume.",
                        NamedTextColor.YELLOW
                ));
            } else if (total > 0 && loaded > 0) {
                player.sendMessage(Component.text(
                        "  Updated active playback for " + outcome.activeSessionsAfter()
                                + " online player" + (outcome.activeSessionsAfter() == 1 ? "" : "s") + ".",
                        NamedTextColor.GRAY
                ));
            }
        }));
    }

    private void refreshInventory(Player player, PlaylistGuiHolder holder) {
        PlaylistGuiState state = holder.state();
        String desiredTitleKey = buildTitleKey(state);
        Map<Integer, SlotSpec> specs = buildSlotSpecs(state);

        if (desiredTitleKey.equals(holder.renderedTitleKey())) {
            backend.renderSlots(holder.getInventory(), specs);
            return;
        }

        // Title changed (page, tab, or unsaved indicator): open a fresh inventory with transitioning guard.
        holder.setTransitioning(true);
        Inventory newInv = backend.createInventory(holder, PlaylistGuiState.INVENTORY_SIZE, buildTitle(state));
        backend.renderSlots(newInv, specs);
        holder.attachInventory(newInv, desiredTitleKey);
        playerTaskRunner.accept(player, () -> {
            if (!player.isOnline() || holder.isClosedExplicitly()) {
                holder.setTransitioning(false);
                openSessions.remove(player.getUniqueId(), holder);
                return;
            }
            try {
                player.openInventory(newInv);
            } finally {
                holder.setTransitioning(false);
            }
        });
    }

    static boolean isProtectedView(InventoryView view) {
        return view != null && view.getTopInventory().getHolder(false) instanceof PlaylistGuiHolder;
    }

    static PlaylistGuiState.ClickAction mapClickType(ClickType clickType) {
        if (clickType == null) {
            return PlaylistGuiState.ClickAction.OTHER;
        }
        return switch (clickType) {
            case LEFT -> PlaylistGuiState.ClickAction.LEFT;
            case RIGHT -> PlaylistGuiState.ClickAction.RIGHT;
            case SHIFT_LEFT -> PlaylistGuiState.ClickAction.SHIFT_LEFT;
            case SHIFT_RIGHT -> PlaylistGuiState.ClickAction.SHIFT_RIGHT;
            case DROP, CONTROL_DROP -> PlaylistGuiState.ClickAction.DROP;
            default -> PlaylistGuiState.ClickAction.OTHER;
        };
    }

    public static String buildTitleKey(PlaylistGuiState state) {
        int pageNum = state.currentPage() + 1;
        int totalPages = state.currentPageCount();
        String dirty = state.hasUnsavedChanges() ? "*" : "";
        if (state.viewMode() == PlaylistGuiState.ViewMode.PLAYLIST) {
            return "PikiNote Playlist" + dirty + " (" + pageNum + "/" + totalPages + ")";
        }
        return "Add Songs" + dirty + " (" + pageNum + "/" + totalPages + ")";
    }

    public static Component buildTitle(PlaylistGuiState state) {
        int pageNum = state.currentPage() + 1;
        int totalPages = state.currentPageCount();
        Component base = (state.viewMode() == PlaylistGuiState.ViewMode.PLAYLIST)
                ? Component.text("PikiNote Playlist", NamedTextColor.DARK_GRAY, TextDecoration.BOLD)
                : Component.text("Add Songs", NamedTextColor.DARK_GREEN, TextDecoration.BOLD);
        if (state.hasUnsavedChanges()) {
            base = base.append(Component.text(" *", NamedTextColor.GOLD, TextDecoration.BOLD));
        }
        return base.append(Component.text(" (" + pageNum + "/" + totalPages + ")", NamedTextColor.GRAY));
    }

    /**
     * Computes the exact 54-slot visual layout for {@code state}.
     */
    public static Map<Integer, SlotSpec> buildSlotSpecs(PlaylistGuiState state) {
        Map<Integer, SlotSpec> slots = new LinkedHashMap<>();

        if (state.viewMode() == PlaylistGuiState.ViewMode.PLAYLIST) {
            populatePlaylistView(state, slots);
        } else {
            populateLibraryView(state, slots);
        }
        populateControlBar(state, slots);
        return slots;
    }

    private static void populatePlaylistView(PlaylistGuiState state, Map<Integer, SlotSpec> slots) {
        List<String> draft = state.draftPlaylist();
        if (draft.isEmpty()) {
            List<Component> lore = new ArrayList<>();
            lore.add(line("No songs are currently in the playlist.", NamedTextColor.GRAY));
            lore.add(Component.empty());
            int validCount = state.library().validSongs().size();
            if (validCount > 0) {
                lore.add(line(validCount + " valid .nbs song" + (validCount == 1 ? "" : "s") + " available in songs/.", NamedTextColor.GREEN));
                lore.add(line("Click \"Add Songs\" below to add tracks.", NamedTextColor.YELLOW));
            } else {
                lore.add(line("No valid .nbs files found in plugins/PikiNote/songs/.", NamedTextColor.RED));
                lore.add(line("Upload .nbs files, then reopen /pikinote playlist.", NamedTextColor.GRAY));
            }
            lore.add(Component.empty());
            lore.add(line("Saving an empty playlist stops music cleanly.", NamedTextColor.DARK_GRAY));
            slots.put(PlaylistGuiState.SLOT_EMPTY_NOTICE, new SlotSpec(
                    Icon.EMPTY_INFO,
                    1,
                    false,
                    line("Playlist is Empty", NamedTextColor.YELLOW, TextDecoration.BOLD),
                    lore
            ));
            return;
        }

        int start = state.playlistPage() * PlaylistGuiState.PAGE_SIZE;
        int end = Math.min(draft.size(), start + PlaylistGuiState.PAGE_SIZE);
        for (int idx = start; idx < end; idx++) {
            int slot = idx - start;
            int position = idx + 1;
            String fileName = draft.get(idx);
            var validOpt = state.library().findValid(fileName);
            int badgeAmount = position <= 64 ? position : 1;

            List<Component> lore = new ArrayList<>();
            if (validOpt.isPresent()) {
                SongLibrary.ValidSong valid = validOpt.get();
                NbsSong song = valid.song();
                lore.add(line("Position: #" + position + " of " + draft.size(), NamedTextColor.GOLD));
                lore.add(line("File: " + valid.fileName(), NamedTextColor.GRAY));
                lore.add(line(String.format(
                        Locale.ROOT,
                        "%.2f TPS | %s | %d notes",
                        song.header().tempoTicksPerSecond(),
                        formatDuration(song.durationSeconds()),
                        song.playableNoteCount()
                ), NamedTextColor.AQUA));
                if (!valid.warnings().isEmpty()) {
                    lore.add(line("Note: " + valid.warnings().get(0), NamedTextColor.YELLOW));
                }
                addPlaylistControlsLore(lore, idx, draft.size());

                Component title = Component.text("#" + position + ". ", NamedTextColor.GOLD, TextDecoration.BOLD)
                        .append(Component.text(song.displayName(), NamedTextColor.GREEN))
                        .decoration(TextDecoration.ITALIC, false);
                slots.put(slot, new SlotSpec(Icon.PLAYLIST_SONG, badgeAmount, false, title, lore));
            } else {
                var invalidOpt = state.library().findInvalid(fileName);
                String reason = invalidOpt.isPresent()
                        ? invalidOpt.get().reason()
                        : "File not found in plugins/PikiNote/songs/";
                lore.add(line("Position: #" + position + " of " + draft.size(), NamedTextColor.GOLD));
                lore.add(line("File: " + fileName, NamedTextColor.GRAY));
                lore.add(line("Status: Unavailable / Invalid", NamedTextColor.RED));
                lore.add(line(truncate(reason, 60), NamedTextColor.RED));
                addPlaylistControlsLore(lore, idx, draft.size());

                Component title = Component.text("#" + position + ". ", NamedTextColor.GOLD, TextDecoration.BOLD)
                        .append(Component.text(fileName + " [Unavailable]", NamedTextColor.RED))
                        .decoration(TextDecoration.ITALIC, false);
                slots.put(slot, new SlotSpec(Icon.UNAVAILABLE_SONG, badgeAmount, false, title, lore));
            }
        }
    }

    private static void addPlaylistControlsLore(List<Component> lore, int idx, int total) {
        lore.add(Component.empty());
        lore.add(idx > 0
                ? line("Left-Click: Move Up (#" + idx + ")", NamedTextColor.YELLOW)
                : line("Left-Click: Already first", NamedTextColor.DARK_GRAY));
        lore.add(idx < total - 1
                ? line("Right-Click: Move Down (#" + (idx + 2) + ")", NamedTextColor.YELLOW)
                : line("Right-Click: Already last", NamedTextColor.DARK_GRAY));
        if (idx > 0) {
            lore.add(line("Shift + Left-Click: Move to Top (#1)", NamedTextColor.GOLD));
        }
        lore.add(line("Shift + Right-Click / Q: Remove from Playlist", NamedTextColor.RED));
        lore.add(line("(Does not delete the .nbs file from disk)", NamedTextColor.DARK_GRAY));
    }

    private static void populateLibraryView(PlaylistGuiState state, Map<Integer, SlotSpec> slots) {
        List<SongLibrary.ValidSong> allValid = state.library().validSongs();
        List<SongLibrary.ValidSong> visible = state.visibleLibrarySongs();

        if (allValid.isEmpty()) {
            List<Component> lore = new ArrayList<>();
            lore.add(line("No valid loadable .nbs files were found", NamedTextColor.GRAY));
            lore.add(line("inside plugins/PikiNote/songs/.", NamedTextColor.GRAY));
            int badCount = state.library().invalidSongs().size();
            if (badCount > 0) {
                lore.add(Component.empty());
                lore.add(line(badCount + " invalid .nbs file" + (badCount == 1 ? " was" : "s were") + " skipped.", NamedTextColor.RED));
                lore.add(line("Hover the Library Info book below for details.", NamedTextColor.YELLOW));
            }
            slots.put(PlaylistGuiState.SLOT_EMPTY_NOTICE, new SlotSpec(
                    Icon.NO_SONGS,
                    1,
                    false,
                    line("No Valid Songs Available", NamedTextColor.RED, TextDecoration.BOLD),
                    lore
            ));
            return;
        }

        if (visible.isEmpty()) {
            List<Component> lore = new ArrayList<>();
            lore.add(line("Every valid song in plugins/PikiNote/songs/", NamedTextColor.GRAY));
            lore.add(line("is already included in the draft playlist.", NamedTextColor.GRAY));
            lore.add(Component.empty());
            lore.add(line("Click the Filter toggle below to show all songs", NamedTextColor.YELLOW));
            lore.add(line("(for duplicates or quick removal).", NamedTextColor.YELLOW));
            slots.put(PlaylistGuiState.SLOT_EMPTY_NOTICE, new SlotSpec(
                    Icon.ALL_ADDED,
                    1,
                    false,
                    line("All Songs Already in Playlist", NamedTextColor.GREEN, TextDecoration.BOLD),
                    lore
            ));
            return;
        }

        int start = state.libraryPage() * PlaylistGuiState.PAGE_SIZE;
        int end = Math.min(visible.size(), start + PlaylistGuiState.PAGE_SIZE);
        for (int idx = start; idx < end; idx++) {
            int slot = idx - start;
            SongLibrary.ValidSong entry = visible.get(idx);
            NbsSong song = entry.song();
            List<Integer> positions = state.positionsOf(entry.fileName());
            boolean inPlaylist = !positions.isEmpty();

            List<Component> lore = new ArrayList<>();
            lore.add(line("File: " + entry.fileName(), NamedTextColor.GRAY));
            lore.add(line(String.format(
                    Locale.ROOT,
                    "%.2f TPS | %s | %d notes",
                    song.header().tempoTicksPerSecond(),
                    formatDuration(song.durationSeconds()),
                    song.playableNoteCount()
            ), NamedTextColor.AQUA));
            if (!entry.warnings().isEmpty()) {
                lore.add(line("Note: " + entry.warnings().get(0), NamedTextColor.YELLOW));
            }
            lore.add(Component.empty());
            if (inPlaylist) {
                lore.add(line("Status: In Playlist (" + formatPositions(positions) + ")", NamedTextColor.GOLD));
                lore.add(line("Left-Click: Add another copy to end", NamedTextColor.GREEN));
                lore.add(line("Shift + Left-Click: Add copy at #1", NamedTextColor.GREEN));
                lore.add(line("Right-Click / Q: Remove from Playlist", NamedTextColor.RED));
            } else {
                lore.add(line("Status: Available (not in playlist)", NamedTextColor.GREEN));
                lore.add(line("Left-Click: Add to end of playlist", NamedTextColor.YELLOW));
                lore.add(line("Shift + Left-Click: Add to top (#1)", NamedTextColor.GOLD));
            }

            Component title = inPlaylist
                    ? Component.text(song.displayName(), NamedTextColor.GOLD)
                            .append(Component.text(" [In Playlist]", NamedTextColor.YELLOW, TextDecoration.BOLD))
                            .decoration(TextDecoration.ITALIC, false)
                    : Component.text("+ ", NamedTextColor.GREEN, TextDecoration.BOLD)
                            .append(Component.text(song.displayName(), NamedTextColor.WHITE))
                            .decoration(TextDecoration.ITALIC, false);

            slots.put(slot, new SlotSpec(
                    inPlaylist ? Icon.ADDED_SONG : Icon.AVAILABLE_SONG,
                    1,
                    inPlaylist,
                    title,
                    lore
            ));
        }
    }

    private static void populateControlBar(PlaylistGuiState state, Map<Integer, SlotSpec> slots) {
        SlotSpec darkBorder = new SlotSpec(Icon.BORDER_DARK, 1, false, line(" ", NamedTextColor.DARK_GRAY), List.of());
        SlotSpec lightBorder = new SlotSpec(Icon.BORDER_LIGHT, 1, false, line(" ", NamedTextColor.DARK_GRAY), List.of());

        int page = state.currentPage();
        int totalPages = state.currentPageCount();

        // Slot 45: Previous Page
        if (page > 0) {
            slots.put(PlaylistGuiState.SLOT_PREV_PAGE, new SlotSpec(
                    Icon.PREV_PAGE,
                    1,
                    false,
                    line("Previous Page (" + page + "/" + totalPages + ")", NamedTextColor.YELLOW, TextDecoration.BOLD),
                    List.of(line("Click to view page " + page, NamedTextColor.GRAY))
            ));
        } else {
            slots.put(PlaylistGuiState.SLOT_PREV_PAGE, lightBorder);
        }

        slots.put(PlaylistGuiState.SLOT_BORDER_LEFT, darkBorder);

        // Slot 47: Switch View (Add Songs <-> Back to Playlist)
        if (state.viewMode() == PlaylistGuiState.ViewMode.PLAYLIST) {
            int totalValid = state.library().validSongs().size();
            int unadded = state.unaddedSongCount();
            List<Component> lore = new ArrayList<>();
            lore.add(line("Browse valid .nbs files in plugins/PikiNote/songs/.", NamedTextColor.GRAY));
            lore.add(line(unadded + " not in playlist | " + totalValid + " valid total",
                    unadded > 0 ? NamedTextColor.GREEN : NamedTextColor.YELLOW));
            int badCount = state.library().invalidSongs().size();
            if (badCount > 0) {
                lore.add(line(badCount + " invalid file(s) excluded", NamedTextColor.RED));
            }
            lore.add(Component.empty());
            lore.add(line("Click to open Add Songs browser", NamedTextColor.YELLOW));
            slots.put(PlaylistGuiState.SLOT_SWITCH_VIEW, new SlotSpec(
                    Icon.ADD_SONGS_TAB,
                    1,
                    false,
                    line("Add Songs (" + unadded + " new)", NamedTextColor.GREEN, TextDecoration.BOLD),
                    lore
            ));
        } else {
            int count = state.draftPlaylist().size();
            slots.put(PlaylistGuiState.SLOT_SWITCH_VIEW, new SlotSpec(
                    Icon.PLAYLIST_TAB,
                    1,
                    false,
                    line("Back to Playlist (" + count + ")", NamedTextColor.GOLD, TextDecoration.BOLD),
                    List.of(
                            line("Return to reorder or remove playlist tracks.", NamedTextColor.GRAY),
                            line("Draft changes are kept until you Save or Cancel.", NamedTextColor.YELLOW)
                    )
            ));
        }

        // Slot 48: Secondary button (Clear Playlist in PLAYLIST mode | Filter Toggle in ADD_SONGS mode)
        if (state.viewMode() == PlaylistGuiState.ViewMode.PLAYLIST) {
            boolean hasTracks = !state.draftPlaylist().isEmpty();
            slots.put(PlaylistGuiState.SLOT_SECONDARY, new SlotSpec(
                    hasTracks ? Icon.CLEAR_ACTIVE : Icon.CLEAR_DISABLED,
                    1,
                    false,
                    line("Clear Draft Playlist", hasTracks ? NamedTextColor.GOLD : NamedTextColor.DARK_GRAY, TextDecoration.BOLD),
                    hasTracks
                            ? List.of(
                                    line("Removes all tracks from the draft playlist.", NamedTextColor.GRAY),
                                    line("Does NOT delete any .nbs files from disk.", NamedTextColor.GRAY),
                                    line("Click Cancel if you change your mind.", NamedTextColor.YELLOW)
                            )
                            : List.of(line("Playlist is already empty.", NamedTextColor.DARK_GRAY))
            ));
        } else {
            boolean hiding = state.isHideAlreadyAdded();
            slots.put(PlaylistGuiState.SLOT_SECONDARY, new SlotSpec(
                    Icon.FILTER_TOGGLE,
                    1,
                    hiding,
                    line(hiding ? "Filter: Only Unadded" : "Filter: All Valid Songs", NamedTextColor.AQUA, TextDecoration.BOLD),
                    List.of(
                            line(hiding
                                    ? "Showing only songs not yet in the playlist."
                                    : "Showing all valid songs in plugins/PikiNote/songs/.", NamedTextColor.GRAY),
                            line("Click to toggle filter.", NamedTextColor.YELLOW)
                    )
            ));
        }

        // Slot 49: Status / Library Info
        List<Component> infoLore = new ArrayList<>();
        infoLore.add(line("Draft tracks: " + state.draftPlaylist().size()
                + " (" + formatDuration(state.totalDraftDurationSeconds()) + " total)", NamedTextColor.WHITE));
        infoLore.add(line("Valid files in songs/: " + state.library().validSongs().size()
                + " (" + state.unaddedSongCount() + " not added)", NamedTextColor.AQUA));
        if (state.hasUnsavedChanges()) {
            infoLore.add(line("State: Unsaved changes", NamedTextColor.GOLD));
        } else if (state.startedFromAutoDiscovery()) {
            infoLore.add(line("State: Auto-discovered (Save to lock order)", NamedTextColor.AQUA));
        } else {
            infoLore.add(line("State: Up to date with config.yml", NamedTextColor.GREEN));
        }
        if (state.isGloballyPaused()) {
            infoLore.add(line("Playback: PAUSED (/pikinote stop)", NamedTextColor.YELLOW));
            infoLore.add(line("Saving keeps playback paused until reload.", NamedTextColor.GRAY));
        }
        if (!state.lastFeedback().isEmpty()) {
            infoLore.add(Component.empty());
            infoLore.add(line("Last: " + state.lastFeedback(), NamedTextColor.YELLOW));
        }
        List<SongLibrary.InvalidSong> invalid = state.library().invalidSongs();
        if (!invalid.isEmpty()) {
            infoLore.add(Component.empty());
            infoLore.add(line("Skipped invalid .nbs file(s): " + invalid.size(), NamedTextColor.RED));
            int shown = Math.min(5, invalid.size());
            for (int i = 0; i < shown; i++) {
                SongLibrary.InvalidSong bad = invalid.get(i);
                infoLore.add(line(" - " + bad.fileName() + ": " + truncate(bad.reason(), 42), NamedTextColor.RED));
            }
            if (invalid.size() > shown) {
                infoLore.add(line(" (+" + (invalid.size() - shown) + " more)", NamedTextColor.DARK_RED));
            }
        }
        slots.put(PlaylistGuiState.SLOT_INFO, new SlotSpec(
                Icon.STATUS_BOOK,
                1,
                false,
                line("Global Playlist Info", NamedTextColor.GOLD, TextDecoration.BOLD),
                infoLore
        ));

        // Slot 50: Cancel / Discard
        slots.put(PlaylistGuiState.SLOT_CANCEL, new SlotSpec(
                Icon.CANCEL,
                1,
                false,
                line(state.hasUnsavedChanges() ? "Cancel & Discard Changes" : "Close Menu",
                        NamedTextColor.RED, TextDecoration.BOLD),
                List.of(
                        line(state.hasUnsavedChanges()
                                ? "Closes without saving your draft edits."
                                : "Closes the playlist editor.", NamedTextColor.GRAY),
                        line("Active config.yml and playback remain unchanged.", NamedTextColor.GRAY)
                )
        ));

        // Slot 51: Save Playlist
        boolean dirty = state.hasUnsavedChanges() || state.startedFromAutoDiscovery();
        List<Component> saveLore = new ArrayList<>();
        if (state.isSaving()) {
            saveLore.add(line("Writing config.yml and updating playback...", NamedTextColor.YELLOW));
        } else {
            saveLore.add(line("Writes exact order (" + state.draftPlaylist().size()
                    + " track" + (state.draftPlaylist().size() == 1 ? "" : "s") + ") to config.yml", NamedTextColor.GRAY));
            saveLore.add(line("and updates global playback without restart.", NamedTextColor.GRAY));
            saveLore.add(line("Preserves volume and all other settings.", NamedTextColor.DARK_GRAY));
            if (state.isGloballyPaused()) {
                saveLore.add(line("Keeps global pause active until /pikinote reload.", NamedTextColor.YELLOW));
            }
            saveLore.add(Component.empty());
            saveLore.add(line("Click to Save", NamedTextColor.GREEN));
        }
        slots.put(PlaylistGuiState.SLOT_SAVE, new SlotSpec(
                dirty ? Icon.SAVE_DIRTY : Icon.SAVE_CLEAN,
                1,
                dirty && !state.isSaving(),
                line(state.isSaving() ? "Saving..." : "Save Global Playlist", NamedTextColor.GREEN, TextDecoration.BOLD),
                saveLore
        ));

        slots.put(PlaylistGuiState.SLOT_BORDER_RIGHT, darkBorder);

        // Slot 53: Next Page
        if (page + 1 < totalPages) {
            int nextNum = page + 2;
            slots.put(PlaylistGuiState.SLOT_NEXT_PAGE, new SlotSpec(
                    Icon.NEXT_PAGE,
                    1,
                    false,
                    line("Next Page (" + nextNum + "/" + totalPages + ")", NamedTextColor.YELLOW, TextDecoration.BOLD),
                    List.of(line("Click to view page " + nextNum, NamedTextColor.GRAY))
            ));
        } else {
            slots.put(PlaylistGuiState.SLOT_NEXT_PAGE, lightBorder);
        }
    }

    private static String formatPositions(List<Integer> positions) {
        final int maxShown = 4;
        StringBuilder sb = new StringBuilder();
        int shown = Math.min(maxShown, positions.size());
        for (int i = 0; i < shown; i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append('#').append(positions.get(i));
        }
        if (positions.size() > maxShown) {
            sb.append(" +").append(positions.size() - maxShown).append(" more");
        }
        return sb.toString();
    }

    private static String formatDuration(double seconds) {
        if (!Double.isFinite(seconds) || seconds <= 0.0) {
            return "0.0s";
        }
        if (seconds < 60.0) {
            return String.format(Locale.ROOT, "%.1fs", seconds);
        }
        long totalSec = Math.round(seconds);
        long mins = totalSec / 60L;
        long rem = totalSec % 60L;
        return mins + "m " + rem + "s";
    }

    private static String truncate(String value, int maxLen) {
        if (value == null) {
            return "";
        }
        return value.length() <= maxLen ? value : value.substring(0, Math.max(0, maxLen - 3)) + "...";
    }

    private static Component line(String text, NamedTextColor color, TextDecoration... decorations) {
        Component c = Component.text(text, color, decorations);
        return c.decoration(TextDecoration.ITALIC, false);
    }

    private static Component prefix() {
        return Component.text("[PikiNote] ", NamedTextColor.GOLD, TextDecoration.BOLD);
    }

    private static void sendNoPermission(Player player) {
        player.sendMessage(prefix()
                .append(Component.text("You do not have permission to use this menu. (", NamedTextColor.RED))
                .append(Component.text(PikiNoteCommand.ADMIN_PERMISSION, NamedTextColor.YELLOW))
                .append(Component.text(" required)", NamedTextColor.RED)));
    }

    /** Production Paper 1.21.11 backend using non-deprecated Adventure/Paper APIs. */
    private static final class PaperGuiBackend implements GuiBackend {
        private final Server server;

        PaperGuiBackend(Server server) {
            this.server = server;
        }

        @Override
        public Inventory createInventory(PlaylistGuiHolder holder, int size, Component title) {
            return server.createInventory(holder, size, title);
        }

        @Override
        public void renderSlots(Inventory inventory, Map<Integer, SlotSpec> slots) {
            inventory.clear();
            for (Map.Entry<Integer, SlotSpec> entry : slots.entrySet()) {
                int slot = entry.getKey();
                if (slot >= 0 && slot < inventory.getSize()) {
                    inventory.setItem(slot, toItemStack(entry.getValue()));
                }
            }
        }

        private static ItemStack toItemStack(SlotSpec spec) {
            ItemStack item = ItemStack.of(toMaterial(spec.icon()), spec.amount());
            item.editMeta(meta -> {
                meta.customName(spec.name());
                if (!spec.lore().isEmpty()) {
                    meta.lore(spec.lore());
                }
                if (spec.glint()) {
                    meta.setEnchantmentGlintOverride(Boolean.TRUE);
                }
            });
            return item;
        }

        private static Material toMaterial(Icon icon) {
            return switch (icon) {
                case PLAYLIST_SONG, PLAYLIST_TAB -> Material.NOTE_BLOCK;
                case UNAVAILABLE_SONG, NO_SONGS -> Material.BARRIER;
                case AVAILABLE_SONG -> Material.PAPER;
                case ADDED_SONG, EMPTY_INFO, STATUS_BOOK -> Material.BOOK;
                case ALL_ADDED -> Material.LIME_DYE;
                case PREV_PAGE, NEXT_PAGE -> Material.ARROW;
                case ADD_SONGS_TAB -> Material.CHEST;
                case CLEAR_ACTIVE -> Material.ORANGE_DYE;
                case CLEAR_DISABLED -> Material.GRAY_DYE;
                case FILTER_TOGGLE -> Material.COMPARATOR;
                case CANCEL -> Material.RED_CONCRETE;
                case SAVE_DIRTY -> Material.EMERALD_BLOCK;
                case SAVE_CLEAN -> Material.LIME_CONCRETE;
                case BORDER_DARK -> Material.BLACK_STAINED_GLASS_PANE;
                case BORDER_LIGHT -> Material.GRAY_STAINED_GLASS_PANE;
            };
        }
    }
}
