package dev.pikinote.playback;

import dev.pikinote.nbs.PlayableNote;

import java.util.UUID;

/**
 * Private, strictly single-player audio output destination.
 * Implementations must never broadcast sounds globally or play world-wide sounds.
 */
public interface SoundSink {

    UUID playerId();

    boolean isOnline();

    void playNote(PlayableNote note, float masterVolume);

    /**
     * Immediately silences currently ringing note-block sounds for this single player only.
     */
    default void stopPlayingSounds() {
    }
}
