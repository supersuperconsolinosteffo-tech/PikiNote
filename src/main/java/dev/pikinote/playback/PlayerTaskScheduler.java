package dev.pikinote.playback;

/**
 * Per-player task scheduler abstraction backed by Paper's {@code EntityScheduler} at runtime.
 */
public interface PlayerTaskScheduler {

    /**
     * Schedules a one-shot callback for this player after {@code delayTicks} server ticks.
     * A delay of {@code 0} schedules execution for the next available entity tick.
     *
     * @param delayTicks Delay in Minecraft server ticks (>= 0).
     * @param task       Callback to execute on the player's owning thread.
     * @param onRetired  Callback invoked if the player entity is retired before {@code task} executes.
     * @return Handle for cancelling the task, or {@code null} if the player entity is already retired.
     */
    ScheduledHandle scheduleDelayed(long delayTicks, Runnable task, Runnable onRetired);
}
