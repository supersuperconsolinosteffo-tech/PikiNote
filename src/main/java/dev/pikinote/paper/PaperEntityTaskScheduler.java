package dev.pikinote.paper;

import dev.pikinote.playback.PlayerTaskScheduler;
import dev.pikinote.playback.ScheduledHandle;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.Objects;

/**
 * Per-player {@link PlayerTaskScheduler} delegating to Paper's {@link Player#getScheduler()} ({@code EntityScheduler}).
 * Automatically executes callbacks on the player's owning thread and invokes {@code onRetired} if the player
 * disconnects before a scheduled tick fires.
 */
public final class PaperEntityTaskScheduler implements PlayerTaskScheduler {

    private final Plugin plugin;
    private final Player player;

    public PaperEntityTaskScheduler(Plugin plugin, Player player) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.player = Objects.requireNonNull(player, "player");
    }

    @Override
    public ScheduledHandle scheduleDelayed(long delayTicks, Runnable task, Runnable onRetired) {
        Objects.requireNonNull(task, "task");
        ScheduledTask scheduled;
        if (delayTicks <= 0L) {
            scheduled = player.getScheduler().run(plugin, ignored -> task.run(), onRetired);
        } else {
            scheduled = player.getScheduler().runDelayed(plugin, ignored -> task.run(), onRetired, delayTicks);
        }
        if (scheduled == null) {
            return null;
        }
        return new PaperScheduledHandle(scheduled);
    }

    private record PaperScheduledHandle(ScheduledTask task) implements ScheduledHandle {
        @Override
        public void cancel() {
            task.cancel();
        }

        @Override
        public boolean isCancelled() {
            return task.isCancelled();
        }
    }
}
