package dev.pikinote.gui;

import dev.pikinote.playback.PlaylistSnapshot;
import dev.pikinote.playback.SongLibrary;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Pure, testable state controller for the in-game global playlist management GUI.
 * <p>
 * Manages a mutable draft copy of the global playlist, never mutating disk or active playback
 * until the administrator explicitly clicks Save. Supports pagination for arbitrarily large
 * playlists and song libraries, reordering (up, down, top), adding only valid loadable
 * {@code .nbs} songs, removing songs (without deleting files from disk), filtering unadded songs,
 * and cancelling/discarding unsaved changes.
 */
public final class PlaylistGuiState {

    /** Total slots in a 6-row double-chest inventory. */
    public static final int INVENTORY_SIZE = 54;
    /** Number of song entries displayed per page (rows 0-4). */
    public static final int PAGE_SIZE = 45;

    /** Bottom control bar slots (row 5). */
    public static final int SLOT_PREV_PAGE = 45;
    public static final int SLOT_BORDER_LEFT = 46;
    public static final int SLOT_SWITCH_VIEW = 47;
    public static final int SLOT_SECONDARY = 48;
    public static final int SLOT_INFO = 49;
    public static final int SLOT_CANCEL = 50;
    public static final int SLOT_SAVE = 51;
    public static final int SLOT_BORDER_RIGHT = 52;
    public static final int SLOT_NEXT_PAGE = 53;
    /** Centered placeholder slot when a view has no entries to show. */
    public static final int SLOT_EMPTY_NOTICE = 22;

    public enum ViewMode {
        PLAYLIST,
        ADD_SONGS
    }

    public enum ClickAction {
        LEFT,
        RIGHT,
        SHIFT_LEFT,
        SHIFT_RIGHT,
        DROP,
        OTHER
    }

    public enum InteractionResult {
        NONE,
        REDRAW,
        SAVE_REQUESTED,
        CANCEL_REQUESTED
    }

    private final List<String> initialPlaylist;
    private final List<String> draftPlaylist;
    private final SongLibrary library;
    private final boolean startedFromAutoDiscovery;
    private final boolean globallyPaused;

    private ViewMode viewMode = ViewMode.PLAYLIST;
    private boolean hideAlreadyAdded = false;
    private int playlistPage = 0;
    private int libraryPage = 0;
    private boolean saving = false;
    private String lastFeedback = "";

    public PlaylistGuiState(
            List<String> initialPlaylist,
            SongLibrary library,
            boolean startedFromAutoDiscovery,
            boolean globallyPaused
    ) {
        Objects.requireNonNull(initialPlaylist, "initialPlaylist");
        this.library = Objects.requireNonNull(library, "library");
        this.initialPlaylist = List.copyOf(initialPlaylist);
        this.draftPlaylist = new ArrayList<>(this.initialPlaylist);
        this.startedFromAutoDiscovery = startedFromAutoDiscovery;
        this.globallyPaused = globallyPaused;
    }

    /**
     * Builds initial editor state from the currently active {@link PlaylistSnapshot} and a fresh
     * {@link SongLibrary} scan. If the active playlist was auto-discovered from {@code songs/},
     * initializes the draft with the exact active playback order so admins can immediately reorder it.
     */
    public static PlaylistGuiState fromSnapshot(
            PlaylistSnapshot snapshot,
            SongLibrary library,
            boolean globallyPaused
    ) {
        if (snapshot == null) {
            return new PlaylistGuiState(List.of(), library, false, globallyPaused);
        }
        List<String> initial = new ArrayList<>();
        if (snapshot.autoDiscovered()) {
            snapshot.loadedSongs().forEach(song -> initial.add(song.fileName()));
        } else {
            for (String entry : snapshot.config().playlist()) {
                if (entry != null) {
                    String trimmed = entry.trim();
                    if (!trimmed.isEmpty()) {
                        // Canonicalize exact casing if entry resolved unambiguously to a valid song on disk.
                        String canonical = library.findValid(trimmed)
                                .map(SongLibrary.ValidSong::fileName)
                                .orElse(trimmed);
                        initial.add(canonical);
                    }
                }
            }
        }
        return new PlaylistGuiState(initial, library, snapshot.autoDiscovered(), globallyPaused);
    }

    public List<String> initialPlaylist() {
        return initialPlaylist;
    }

    public List<String> draftPlaylist() {
        return List.copyOf(draftPlaylist);
    }

    public SongLibrary library() {
        return library;
    }

    public boolean startedFromAutoDiscovery() {
        return startedFromAutoDiscovery;
    }

    public boolean isGloballyPaused() {
        return globallyPaused;
    }

    public ViewMode viewMode() {
        return viewMode;
    }

    public boolean isHideAlreadyAdded() {
        return hideAlreadyAdded;
    }

    public int playlistPage() {
        return playlistPage;
    }

    public int libraryPage() {
        return libraryPage;
    }

    public int currentPage() {
        return viewMode == ViewMode.PLAYLIST ? playlistPage : libraryPage;
    }

    public int playlistPageCount() {
        return Math.max(1, (draftPlaylist.size() + PAGE_SIZE - 1) / PAGE_SIZE);
    }

    public int libraryPageCount() {
        int count = visibleLibrarySongs().size();
        return Math.max(1, (count + PAGE_SIZE - 1) / PAGE_SIZE);
    }

    public int currentPageCount() {
        return viewMode == ViewMode.PLAYLIST ? playlistPageCount() : libraryPageCount();
    }

    public boolean hasUnsavedChanges() {
        return !draftPlaylist.equals(initialPlaylist);
    }

    public boolean isSaving() {
        return saving;
    }

    public void setSaving(boolean saving) {
        this.saving = saving;
    }

    public String lastFeedback() {
        return lastFeedback;
    }

    public void setLastFeedback(String feedback) {
        this.lastFeedback = feedback == null ? "" : feedback;
    }

    /**
     * Returns all 1-based playlist positions where {@code fileName} currently appears in the draft.
     */
    public List<Integer> positionsOf(String fileName) {
        String key = SongLibrary.normalizeKey(fileName);
        if (key.isEmpty()) {
            return List.of();
        }
        List<Integer> positions = new ArrayList<>();
        for (int i = 0; i < draftPlaylist.size(); i++) {
            if (SongLibrary.normalizeKey(draftPlaylist.get(i)).equals(key)) {
                positions.add(i + 1);
            }
        }
        return positions;
    }

    public boolean isInPlaylist(String fileName) {
        String key = SongLibrary.normalizeKey(fileName);
        if (key.isEmpty()) {
            return false;
        }
        for (String entry : draftPlaylist) {
            if (SongLibrary.normalizeKey(entry).equals(key)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Count of valid songs in {@code plugins/PikiNote/songs/} not currently included in the draft playlist.
     */
    public int unaddedSongCount() {
        int count = 0;
        for (SongLibrary.ValidSong song : library.validSongs()) {
            if (!isInPlaylist(song.fileName())) {
                count++;
            }
        }
        return count;
    }

    /**
     * Valid library songs visible in {@link ViewMode#ADD_SONGS} after applying the active filter.
     */
    public List<SongLibrary.ValidSong> visibleLibrarySongs() {
        if (!hideAlreadyAdded) {
            return library.validSongs();
        }
        List<SongLibrary.ValidSong> filtered = new ArrayList<>();
        for (SongLibrary.ValidSong song : library.validSongs()) {
            if (!isInPlaylist(song.fileName())) {
                filtered.add(song);
            }
        }
        return filtered;
    }

    /**
     * Total duration in seconds of all valid songs currently in the draft playlist.
     */
    public double totalDraftDurationSeconds() {
        double total = 0.0;
        for (String entry : draftPlaylist) {
            var valid = library.findValid(entry);
            if (valid.isPresent()) {
                total += valid.get().song().durationSeconds();
            }
        }
        return total;
    }

    public boolean moveUp(int index) {
        if (index <= 0 || index >= draftPlaylist.size()) {
            return false;
        }
        String item = draftPlaylist.get(index);
        draftPlaylist.set(index, draftPlaylist.get(index - 1));
        draftPlaylist.set(index - 1, item);
        playlistPage = (index - 1) / PAGE_SIZE;
        lastFeedback = "Moved " + item + " to #" + index;
        return true;
    }

    public boolean moveDown(int index) {
        if (index < 0 || index >= draftPlaylist.size() - 1) {
            return false;
        }
        String item = draftPlaylist.get(index);
        draftPlaylist.set(index, draftPlaylist.get(index + 1));
        draftPlaylist.set(index + 1, item);
        playlistPage = (index + 1) / PAGE_SIZE;
        lastFeedback = "Moved " + item + " to #" + (index + 2);
        return true;
    }

    public boolean moveToTop(int index) {
        if (index <= 0 || index >= draftPlaylist.size()) {
            return false;
        }
        String item = draftPlaylist.remove(index);
        draftPlaylist.add(0, item);
        playlistPage = 0;
        lastFeedback = "Moved " + item + " to #1";
        return true;
    }

    public boolean removeAt(int index) {
        if (index < 0 || index >= draftPlaylist.size()) {
            return false;
        }
        String removed = draftPlaylist.remove(index);
        clampPages();
        lastFeedback = "Removed " + removed + " (file kept on disk)";
        return true;
    }

    public boolean removeAllByFileName(String fileName) {
        String key = SongLibrary.normalizeKey(fileName);
        if (key.isEmpty()) {
            return false;
        }
        boolean removed = draftPlaylist.removeIf(entry -> SongLibrary.normalizeKey(entry).equals(key));
        if (removed) {
            clampPages();
            lastFeedback = "Removed " + fileName + " from playlist";
        }
        return removed;
    }

    /**
     * Adds a valid, loadable song from {@link #library()} to the end of the draft playlist.
     * Rejects invalid, missing, or unknown filenames.
     */
    public boolean addToEnd(String fileName) {
        var valid = library.findValid(fileName);
        if (valid.isEmpty()) {
            return false;
        }
        String canonical = valid.get().fileName();
        draftPlaylist.add(canonical);
        clampPages();
        lastFeedback = "Added " + canonical + " at #" + draftPlaylist.size();
        return true;
    }

    /**
     * Inserts a valid, loadable song from {@link #library()} at position #1 of the draft playlist.
     * Rejects invalid, missing, or unknown filenames.
     */
    public boolean addToTop(String fileName) {
        var valid = library.findValid(fileName);
        if (valid.isEmpty()) {
            return false;
        }
        String canonical = valid.get().fileName();
        draftPlaylist.add(0, canonical);
        clampPages();
        lastFeedback = "Added " + canonical + " at #1";
        return true;
    }

    public boolean clearPlaylist() {
        if (draftPlaylist.isEmpty()) {
            return false;
        }
        draftPlaylist.clear();
        playlistPage = 0;
        clampPages();
        lastFeedback = "Cleared draft playlist (files kept on disk)";
        return true;
    }

    public void switchView(ViewMode target) {
        Objects.requireNonNull(target, "target");
        this.viewMode = target;
        clampPages();
    }

    public void toggleHideAlreadyAdded() {
        this.hideAlreadyAdded = !this.hideAlreadyAdded;
        this.libraryPage = 0;
        clampPages();
        lastFeedback = hideAlreadyAdded ? "Filter: only songs not in playlist" : "Filter: all valid songs";
    }

    public boolean previousPage() {
        if (viewMode == ViewMode.PLAYLIST) {
            if (playlistPage > 0) {
                playlistPage--;
                return true;
            }
            return false;
        }
        if (libraryPage > 0) {
            libraryPage--;
            return true;
        }
        return false;
    }

    public boolean nextPage() {
        if (viewMode == ViewMode.PLAYLIST) {
            if (playlistPage + 1 < playlistPageCount()) {
                playlistPage++;
                return true;
            }
            return false;
        }
        if (libraryPage + 1 < libraryPageCount()) {
            libraryPage++;
            return true;
        }
        return false;
    }

    /**
     * Handles a click strictly inside the top 54-slot GUI inventory.
     * Out-of-bounds slots, unsupported click types, or clicks while a save is in progress return {@link InteractionResult#NONE}.
     */
    public InteractionResult handleSlotClick(int rawSlot, ClickAction action) {
        if (saving || action == null || action == ClickAction.OTHER) {
            return InteractionResult.NONE;
        }
        if (rawSlot < 0 || rawSlot >= INVENTORY_SIZE) {
            return InteractionResult.NONE;
        }

        if (rawSlot >= PAGE_SIZE) {
            return handleControlBarClick(rawSlot);
        }

        if (viewMode == ViewMode.PLAYLIST) {
            int index = playlistPage * PAGE_SIZE + rawSlot;
            if (index < 0 || index >= draftPlaylist.size()) {
                return InteractionResult.NONE;
            }
            boolean changed = switch (action) {
                case LEFT -> moveUp(index);
                case RIGHT -> moveDown(index);
                case SHIFT_LEFT -> moveToTop(index);
                case SHIFT_RIGHT, DROP -> removeAt(index);
                case OTHER -> false;
            };
            return changed ? InteractionResult.REDRAW : InteractionResult.NONE;
        }

        List<SongLibrary.ValidSong> visible = visibleLibrarySongs();
        int index = libraryPage * PAGE_SIZE + rawSlot;
        if (index < 0 || index >= visible.size()) {
            return InteractionResult.NONE;
        }
        String fileName = visible.get(index).fileName();
        boolean changed = switch (action) {
            case LEFT -> addToEnd(fileName);
            case SHIFT_LEFT -> addToTop(fileName);
            case RIGHT, SHIFT_RIGHT, DROP -> removeAllByFileName(fileName);
            case OTHER -> false;
        };
        return changed ? InteractionResult.REDRAW : InteractionResult.NONE;
    }

    private InteractionResult handleControlBarClick(int rawSlot) {
        return switch (rawSlot) {
            case SLOT_PREV_PAGE -> previousPage() ? InteractionResult.REDRAW : InteractionResult.NONE;
            case SLOT_NEXT_PAGE -> nextPage() ? InteractionResult.REDRAW : InteractionResult.NONE;
            case SLOT_SWITCH_VIEW -> {
                switchView(viewMode == ViewMode.PLAYLIST ? ViewMode.ADD_SONGS : ViewMode.PLAYLIST);
                yield InteractionResult.REDRAW;
            }
            case SLOT_SECONDARY -> {
                if (viewMode == ViewMode.PLAYLIST) {
                    yield clearPlaylist() ? InteractionResult.REDRAW : InteractionResult.NONE;
                }
                toggleHideAlreadyAdded();
                yield InteractionResult.REDRAW;
            }
            case SLOT_CANCEL -> InteractionResult.CANCEL_REQUESTED;
            case SLOT_SAVE -> {
                saving = true;
                yield InteractionResult.SAVE_REQUESTED;
            }
            default -> InteractionResult.NONE;
        };
    }

    private void clampPages() {
        int maxPlaylistPage = playlistPageCount() - 1;
        if (playlistPage > maxPlaylistPage) {
            playlistPage = maxPlaylistPage;
        }
        if (playlistPage < 0) {
            playlistPage = 0;
        }
        int maxLibraryPage = libraryPageCount() - 1;
        if (libraryPage > maxLibraryPage) {
            libraryPage = maxLibraryPage;
        }
        if (libraryPage < 0) {
            libraryPage = 0;
        }
    }
}
