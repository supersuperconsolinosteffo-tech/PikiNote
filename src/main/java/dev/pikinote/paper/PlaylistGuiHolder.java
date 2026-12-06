package dev.pikinote.paper;

import dev.pikinote.gui.PlaylistGuiState;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;
import java.util.UUID;

/**
 * Custom {@link InventoryHolder} tag uniquely identifying PikiNote's playlist management GUI.
 * Using an identity holder instead of title matching prevents players from spoofing menus via renamed chests.
 */
public final class PlaylistGuiHolder implements InventoryHolder {

    private final UUID viewerId;
    private final PlaylistGuiState state;
    private Inventory inventory;
    private String renderedTitleKey = "";
    private boolean transitioning = false;
    private boolean closedExplicitly = false;

    public PlaylistGuiHolder(UUID viewerId, PlaylistGuiState state) {
        this.viewerId = Objects.requireNonNull(viewerId, "viewerId");
        this.state = Objects.requireNonNull(state, "state");
    }

    public UUID viewerId() {
        return viewerId;
    }

    public PlaylistGuiState state() {
        return state;
    }

    @Override
    public @NotNull Inventory getInventory() {
        if (inventory == null) {
            throw new IllegalStateException("Inventory not attached to PlaylistGuiHolder yet");
        }
        return inventory;
    }

    void attachInventory(Inventory inventory, String titleKey) {
        this.inventory = Objects.requireNonNull(inventory, "inventory");
        this.renderedTitleKey = titleKey == null ? "" : titleKey;
    }

    String renderedTitleKey() {
        return renderedTitleKey;
    }

    boolean isTransitioning() {
        return transitioning;
    }

    void setTransitioning(boolean transitioning) {
        this.transitioning = transitioning;
    }

    boolean isClosedExplicitly() {
        return closedExplicitly;
    }

    void markClosedExplicitly() {
        this.closedExplicitly = true;
    }
}
