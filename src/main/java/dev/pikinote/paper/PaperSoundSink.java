package dev.pikinote.paper;

import dev.pikinote.nbs.PitchConverter;
import dev.pikinote.nbs.PlayableNote;
import dev.pikinote.nbs.VanillaInstrument;
import dev.pikinote.playback.SoundSink;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.entity.Player;

import java.util.Objects;
import java.util.UUID;

/**
 * Strictly player-targeted {@link SoundSink} implementation backed by Paper's {@link Player#playSound}.
 * <p>
 * Sounds are NEVER broadcast globally or played through {@code World#playSound}.
 * Centered notes attach directly to the target player entity so audio follows smooth hub movement;
 * stereo-panned notes are offset laterally relative to the target player's eye location and yaw.
 */
public final class PaperSoundSink implements SoundSink {

    private final Player player;
    private final SoundCategory category;

    public PaperSoundSink(Player player, SoundCategory category) {
        this.player = Objects.requireNonNull(player, "player");
        this.category = Objects.requireNonNull(category, "category");
    }

    @Override
    public UUID playerId() {
        return player.getUniqueId();
    }

    @Override
    public boolean isOnline() {
        return player.isOnline();
    }

    @Override
    public void playNote(PlayableNote note, float masterVolume) {
        if (!player.isOnline()) {
            return;
        }
        float volume = PitchConverter.scaleVolume(note.baseGain(), masterVolume);
        if (volume <= 0.0f) {
            return;
        }

        Sound sound = PaperInstrumentMapper.toBukkitSound(note.instrument());
        if (note.isCentered()) {
            player.playSound(player, sound, category, volume, note.pitch());
        } else {
            Location eye = player.getEyeLocation();
            double[] delta = PitchConverter.horizontalStereoOffset(eye.getYaw(), note.panningBlockOffset());
            eye.add(delta[0], 0.0, delta[1]);
            player.playSound(eye, sound, category, volume, note.pitch());
        }
    }

    @Override
    public void stopPlayingSounds() {
        if (!player.isOnline()) {
            return;
        }
        for (VanillaInstrument instrument : VanillaInstrument.values()) {
            player.stopSound(PaperInstrumentMapper.toBukkitSound(instrument), category);
        }
    }
}
