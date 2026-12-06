package dev.pikinote.paper;

import dev.pikinote.playback.PlaybackManager;
import dev.pikinote.playback.PlayerTarget;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.Objects;
import java.util.function.Function;

/**
 * Starts an independent playlist session when a player joins and tears it down immediately on disconnect.
 */
public final class PlayerConnectionListener implements Listener {

    private final PlaybackManager playbackManager;
    private final Function<Player, PlayerTarget> targetFactory;

    public PlayerConnectionListener(PlaybackManager playbackManager, Function<Player, PlayerTarget> targetFactory) {
        this.playbackManager = Objects.requireNonNull(playbackManager, "playbackManager");
        this.targetFactory = Objects.requireNonNull(targetFactory, "targetFactory");
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        playbackManager.handlePlayerJoin(targetFactory.apply(player));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        playbackManager.handlePlayerQuit(event.getPlayer().getUniqueId());
    }
}
