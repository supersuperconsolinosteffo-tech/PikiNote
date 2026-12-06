package dev.pikinote.nbs;

import java.util.Optional;

/**
 * Complete mapping of OpenNBS vanilla instrument IDs (0-15) to Minecraft 1.21.11 vanilla Note Block sound events.
 */
public enum VanillaInstrument {
    HARP(0, "minecraft:block.note_block.harp", "BLOCK_NOTE_BLOCK_HARP", "Harp / Piano"),
    BASS(1, "minecraft:block.note_block.bass", "BLOCK_NOTE_BLOCK_BASS", "Double Bass"),
    BASEDRUM(2, "minecraft:block.note_block.basedrum", "BLOCK_NOTE_BLOCK_BASEDRUM", "Bass Drum"),
    SNARE(3, "minecraft:block.note_block.snare", "BLOCK_NOTE_BLOCK_SNARE", "Snare Drum"),
    HAT(4, "minecraft:block.note_block.hat", "BLOCK_NOTE_BLOCK_HAT", "Click / Sticks"),
    GUITAR(5, "minecraft:block.note_block.guitar", "BLOCK_NOTE_BLOCK_GUITAR", "Guitar"),
    FLUTE(6, "minecraft:block.note_block.flute", "BLOCK_NOTE_BLOCK_FLUTE", "Flute"),
    BELL(7, "minecraft:block.note_block.bell", "BLOCK_NOTE_BLOCK_BELL", "Bell"),
    CHIME(8, "minecraft:block.note_block.chime", "BLOCK_NOTE_BLOCK_CHIME", "Chime"),
    XYLOPHONE(9, "minecraft:block.note_block.xylophone", "BLOCK_NOTE_BLOCK_XYLOPHONE", "Xylophone"),
    IRON_XYLOPHONE(10, "minecraft:block.note_block.iron_xylophone", "BLOCK_NOTE_BLOCK_IRON_XYLOPHONE", "Iron Xylophone"),
    COW_BELL(11, "minecraft:block.note_block.cow_bell", "BLOCK_NOTE_BLOCK_COW_BELL", "Cow Bell"),
    DIDGERIDOO(12, "minecraft:block.note_block.didgeridoo", "BLOCK_NOTE_BLOCK_DIDGERIDOO", "Didgeridoo"),
    BIT(13, "minecraft:block.note_block.bit", "BLOCK_NOTE_BLOCK_BIT", "Bit"),
    BANJO(14, "minecraft:block.note_block.banjo", "BLOCK_NOTE_BLOCK_BANJO", "Banjo"),
    PLING(15, "minecraft:block.note_block.pling", "BLOCK_NOTE_BLOCK_PLING", "Pling");

    /**
     * Number of vanilla Note Block melodic/percussive instruments present in Minecraft 1.21.11.
     */
    public static final int COUNT = 16;

    private static final VanillaInstrument[] BY_ID = new VanillaInstrument[COUNT];

    static {
        for (VanillaInstrument instrument : values()) {
            BY_ID[instrument.nbsId] = instrument;
        }
    }

    private final int nbsId;
    private final String soundKey;
    private final String bukkitFieldName;
    private final String displayName;

    VanillaInstrument(int nbsId, String soundKey, String bukkitFieldName, String displayName) {
        this.nbsId = nbsId;
        this.soundKey = soundKey;
        this.bukkitFieldName = bukkitFieldName;
        this.displayName = displayName;
    }

    public int nbsId() {
        return nbsId;
    }

    public String soundKey() {
        return soundKey;
    }

    public String bukkitFieldName() {
        return bukkitFieldName;
    }

    public String displayName() {
        return displayName;
    }

    /**
     * Resolves an NBS instrument ID against Minecraft 1.21.11 vanilla Note Block instruments.
     *
     * @param nbsId                  The raw unsigned instrument ID from the note event.
     * @param vanillaInstrumentCount The song header's declared vanilla instrument count (marks where custom instruments start).
     * @return The matching vanilla instrument, or empty if the ID refers to a custom or newer-version instrument.
     */
    public static Optional<VanillaInstrument> resolve(int nbsId, int vanillaInstrumentCount) {
        if (nbsId < 0 || nbsId >= vanillaInstrumentCount || nbsId >= COUNT) {
            return Optional.empty();
        }
        return Optional.of(BY_ID[nbsId]);
    }

    /**
     * Resolves a standard OpenNBS v5 vanilla instrument ID (0-15).
     */
    public static Optional<VanillaInstrument> fromNbsId(int nbsId) {
        if (nbsId < 0 || nbsId >= COUNT) {
            return Optional.empty();
        }
        return Optional.of(BY_ID[nbsId]);
    }
}
