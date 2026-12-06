package dev.pikinote.playback;

import dev.pikinote.nbs.PitchConverter;

import java.util.List;
import java.util.Objects;

/**
 * Immutable, validated runtime configuration for PikiNote.
 */
public record PluginConfig(
        boolean autoPlayOnJoin,
        float volume,
        long joinDelayTicks,
        long songGapTicks,
        String soundCategory,
        boolean transposeOutOfRangeNotes,
        List<String> playlist
) {
    /** Approved default Christmas playlist order shipped verbatim inside PikiNote. */
    public static final List<String> DEFAULT_PLAYLIST = List.of(
            "jingle_bells_starlight.nbs",
            "We-Wish-You-A-Merry-Christmas.nbs",
            "Deck-The-Halls.nbs"
    );

    public static final boolean DEFAULT_AUTO_PLAY_ON_JOIN = true;
    public static final float DEFAULT_VOLUME = 1.0f;
    public static final long DEFAULT_JOIN_DELAY_TICKS = 10L;
    public static final long DEFAULT_SONG_GAP_TICKS = 0L;
    public static final String DEFAULT_SOUND_CATEGORY = "RECORDS";
    public static final boolean DEFAULT_TRANSPOSE_OUT_OF_RANGE = true;

    public PluginConfig {
        if (!Float.isFinite(volume) || volume < 0.0f || volume > PitchConverter.MAX_MASTER_VOLUME) {
            throw new IllegalArgumentException("volume must be in [0.0, " + PitchConverter.MAX_MASTER_VOLUME + "]: " + volume);
        }
        if (joinDelayTicks < 0L) {
            throw new IllegalArgumentException("joinDelayTicks must be >= 0: " + joinDelayTicks);
        }
        if (songGapTicks < 0L) {
            throw new IllegalArgumentException("songGapTicks must be >= 0: " + songGapTicks);
        }
        Objects.requireNonNull(soundCategory, "soundCategory");
        playlist = List.copyOf(Objects.requireNonNull(playlist, "playlist"));
    }

    public static PluginConfig defaults() {
        return new PluginConfig(
                DEFAULT_AUTO_PLAY_ON_JOIN,
                DEFAULT_VOLUME,
                DEFAULT_JOIN_DELAY_TICKS,
                DEFAULT_SONG_GAP_TICKS,
                DEFAULT_SOUND_CATEGORY,
                DEFAULT_TRANSPOSE_OUT_OF_RANGE,
                DEFAULT_PLAYLIST
        );
    }
}
