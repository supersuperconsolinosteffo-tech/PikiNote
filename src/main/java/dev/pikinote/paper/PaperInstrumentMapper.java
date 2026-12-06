package dev.pikinote.paper;

import dev.pikinote.nbs.VanillaInstrument;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;

import java.util.Locale;
import java.util.Objects;
import java.util.logging.Logger;

/**
 * Maps {@link VanillaInstrument} IDs (0-15) to exact Paper / Minecraft 1.21.11 {@link Sound} constants
 * and validates {@link SoundCategory} configuration names.
 */
public final class PaperInstrumentMapper {

    private PaperInstrumentMapper() {
    }

    /**
     * Exhaustive mapping from NBS vanilla instrument enum to Minecraft 1.21.11 vanilla Note Block sound events.
     */
    public static Sound toBukkitSound(VanillaInstrument instrument) {
        Objects.requireNonNull(instrument, "instrument");
        return switch (instrument) {
            case HARP -> Sound.BLOCK_NOTE_BLOCK_HARP;
            case BASS -> Sound.BLOCK_NOTE_BLOCK_BASS;
            case BASEDRUM -> Sound.BLOCK_NOTE_BLOCK_BASEDRUM;
            case SNARE -> Sound.BLOCK_NOTE_BLOCK_SNARE;
            case HAT -> Sound.BLOCK_NOTE_BLOCK_HAT;
            case GUITAR -> Sound.BLOCK_NOTE_BLOCK_GUITAR;
            case FLUTE -> Sound.BLOCK_NOTE_BLOCK_FLUTE;
            case BELL -> Sound.BLOCK_NOTE_BLOCK_BELL;
            case CHIME -> Sound.BLOCK_NOTE_BLOCK_CHIME;
            case XYLOPHONE -> Sound.BLOCK_NOTE_BLOCK_XYLOPHONE;
            case IRON_XYLOPHONE -> Sound.BLOCK_NOTE_BLOCK_IRON_XYLOPHONE;
            case COW_BELL -> Sound.BLOCK_NOTE_BLOCK_COW_BELL;
            case DIDGERIDOO -> Sound.BLOCK_NOTE_BLOCK_DIDGERIDOO;
            case BIT -> Sound.BLOCK_NOTE_BLOCK_BIT;
            case BANJO -> Sound.BLOCK_NOTE_BLOCK_BANJO;
            case PLING -> Sound.BLOCK_NOTE_BLOCK_PLING;
        };
    }

    /**
     * Resolves a configured sound category name, defaulting safely to {@link SoundCategory#RECORDS}
     * ("Jukebox/Note Blocks" slider in vanilla Minecraft) if unrecognized.
     */
    public static SoundCategory resolveSoundCategory(String rawName, Logger logger) {
        if (rawName == null || rawName.isBlank()) {
            return SoundCategory.RECORDS;
        }
        String normalized = rawName.trim().toUpperCase(Locale.ROOT);
        try {
            return SoundCategory.valueOf(normalized);
        } catch (IllegalArgumentException ex) {
            if (logger != null) {
                logger.warning("Invalid sound-category '" + rawName + "' in config.yml; falling back to RECORDS.");
            }
            return SoundCategory.RECORDS;
        }
    }
}
