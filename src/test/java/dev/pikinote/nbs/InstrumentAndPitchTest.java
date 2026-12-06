package dev.pikinote.nbs;

import dev.pikinote.paper.PaperInstrumentMapper;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class InstrumentAndPitchTest {

    @Test
    void mapsAllSixteenVanillaNbsInstrumentsToExactMinecraft12111SoundEvents() throws Exception {
        Map<Integer, String> expectedKeys = Map.ofEntries(
                Map.entry(0, "minecraft:block.note_block.harp"),
                Map.entry(1, "minecraft:block.note_block.bass"),
                Map.entry(2, "minecraft:block.note_block.basedrum"),
                Map.entry(3, "minecraft:block.note_block.snare"),
                Map.entry(4, "minecraft:block.note_block.hat"),
                Map.entry(5, "minecraft:block.note_block.guitar"),
                Map.entry(6, "minecraft:block.note_block.flute"),
                Map.entry(7, "minecraft:block.note_block.bell"),
                Map.entry(8, "minecraft:block.note_block.chime"),
                Map.entry(9, "minecraft:block.note_block.xylophone"),
                Map.entry(10, "minecraft:block.note_block.iron_xylophone"),
                Map.entry(11, "minecraft:block.note_block.cow_bell"),
                Map.entry(12, "minecraft:block.note_block.didgeridoo"),
                Map.entry(13, "minecraft:block.note_block.bit"),
                Map.entry(14, "minecraft:block.note_block.banjo"),
                Map.entry(15, "minecraft:block.note_block.pling")
        );

        assertEquals(16, VanillaInstrument.values().length);
        for (Map.Entry<Integer, String> entry : expectedKeys.entrySet()) {
            VanillaInstrument instrument = VanillaInstrument.fromNbsId(entry.getKey()).orElseThrow();
            assertEquals(entry.getValue(), instrument.soundKey());

            // Verify corresponding Paper 1.21.11 org.bukkit.Sound constant exists (without initializing Registry).
            Field field = Sound.class.getField(instrument.bukkitFieldName());
            int mods = field.getModifiers();
            assertTrue(Modifier.isPublic(mods) && Modifier.isStatic(mods) && Modifier.isFinal(mods));
            assertEquals(Sound.class, field.getType());
        }

        assertEquals(Optional.empty(), VanillaInstrument.fromNbsId(-1));
        assertEquals(Optional.empty(), VanillaInstrument.fromNbsId(16));
        assertEquals(Optional.empty(), VanillaInstrument.fromNbsId(255));
        assertEquals(Optional.empty(), VanillaInstrument.resolve(10, 10)); // Classic v0 custom boundary
        assertEquals(Optional.empty(), VanillaInstrument.resolve(16, 20)); // OpenNBS v6 copper trumpet
        assertEquals(Optional.of(VanillaInstrument.PLING), VanillaInstrument.resolve(15, 20));
    }

    @Test
    void resolvesSoundCategoriesWithSafeFallback() {
        assertEquals(SoundCategory.RECORDS, PaperInstrumentMapper.resolveSoundCategory("RECORDS", null));
        assertEquals(SoundCategory.MUSIC, PaperInstrumentMapper.resolveSoundCategory("music", null));
        assertEquals(SoundCategory.MASTER, PaperInstrumentMapper.resolveSoundCategory(" Master ", null));
        assertEquals(SoundCategory.RECORDS, PaperInstrumentMapper.resolveSoundCategory(null, null));
        assertEquals(SoundCategory.RECORDS, PaperInstrumentMapper.resolveSoundCategory("   ", null));
        assertEquals(SoundCategory.RECORDS, PaperInstrumentMapper.resolveSoundCategory("NOT_A_CATEGORY", null));
    }

    @Test
    void convertsVanillaTwoOctaveKeysMatchingMinecraftNoteBlockFormula() {
        assertEquals(0.5f, PitchConverter.toMinecraftPitch(33, 0, true), 1e-6f);
        assertEquals(1.0f, PitchConverter.toMinecraftPitch(45, 0, true), 1e-6f);
        assertEquals(2.0f, PitchConverter.toMinecraftPitch(57, 0, true), 1e-6f);

        for (int key = 33; key <= 57; key++) {
            int mcClick = key - 33;
            float expectedVanilla = (float) Math.pow(2.0, (mcClick - 12) / 12.0);
            assertEquals(expectedVanilla, PitchConverter.toMinecraftPitch(key, 0, true), 1e-6f);
            assertEquals(expectedVanilla, PitchConverter.toMinecraftPitchClamped(key, 0), 1e-6f);
            assertTrue(PitchConverter.isWithinVanillaRange(key, 0));
        }
    }

    @Test
    void handlesFinePitchCentsAndOutOfRangeKeys() {
        assertEquals((float) Math.pow(2.0, 1.0 / 12.0), PitchConverter.toMinecraftPitch(45, 100, true), 1e-6f);
        assertEquals((float) Math.pow(2.0, -1.0 / 12.0), PitchConverter.toMinecraftPitch(45, -100, true), 1e-6f);
        assertEquals(0.5f, PitchConverter.toMinecraftPitch(45, -1200, true), 1e-6f);
        assertEquals(2.0f, PitchConverter.toMinecraftPitch(45, 1200, true), 1e-6f);

        // Key 32 (F3, 1 semitone below F#3)
        assertFalse(PitchConverter.isWithinVanillaRange(32, 0));
        assertEquals(0.5f, PitchConverter.toMinecraftPitchClamped(32, 0), 1e-6f);
        // Transposed up one octave -> key 44 (F4, 1 semitone below F#4)
        assertEquals((float) Math.pow(2.0, -1.0 / 12.0), PitchConverter.toMinecraftPitch(32, 0, true), 1e-6f);

        // Key 60 (A5, 3 semitones above F#5)
        assertEquals(2.0f, PitchConverter.toMinecraftPitchClamped(60, 0), 1e-6f);
        // Transposed down one octave -> key 48 (A4, 3 semitones above F#4)
        assertEquals((float) Math.pow(2.0, 3.0 / 12.0), PitchConverter.toMinecraftPitch(60, 0, true), 1e-6f);

        // Extreme keys still remain inside [0.5f, 2.0f]
        for (int key = 0; key <= 87; key++) {
            float p = PitchConverter.toMinecraftPitch(key, 0, true);
            assertTrue(p >= 0.5f && p <= 2.0f, "Pitch out of bounds for key " + key + ": " + p);
        }
    }

    @Test
    void calculatesVolumeAndStereoPanningPerOpenNbsSpec() {
        assertEquals(0.28f, PitchConverter.computeBaseGain(35, 80), 1e-6f);
        assertEquals(0.0f, PitchConverter.computeBaseGain(0, 80), 1e-6f);
        assertEquals(1.0f, PitchConverter.computeBaseGain(150, 150), 1e-6f);

        assertEquals(0.14f, PitchConverter.scaleVolume(0.28f, 0.5f), 1e-6f);
        assertEquals(0.0f, PitchConverter.scaleVolume(0.5f, 0.0f), 1e-6f);
        assertEquals(0.0f, PitchConverter.scaleVolume(0.5f, Float.NaN), 1e-6f);
        assertEquals(2.0f, PitchConverter.scaleVolume(1.0f, 5.0f), 1e-6f);

        // Centered layer preserves note panning directly
        assertEquals(0.0, PitchConverter.combinePanning(100, 0), 1e-9);
        assertEquals(100.0, PitchConverter.combinePanning(100, 100), 1e-9);
        assertEquals(200.0, PitchConverter.combinePanning(100, 200), 1e-9);
        // Non-centered layer averages with note panning
        assertEquals(50.0, PitchConverter.combinePanning(0, 100), 1e-9);
        assertEquals(150.0, PitchConverter.combinePanning(200, 100), 1e-9);

        assertEquals(-2.0, PitchConverter.panningToBlockOffset(0.0), 1e-9);
        assertEquals(0.0, PitchConverter.panningToBlockOffset(100.0), 1e-9);
        assertEquals(2.0, PitchConverter.panningToBlockOffset(200.0), 1e-9);

        // Facing South (yaw 0, +Z): right is West (-X)
        double[] southRight = PitchConverter.horizontalStereoOffset(0f, 2.0);
        assertEquals(-2.0, southRight[0], 1e-9);
        assertEquals(0.0, southRight[1], 1e-9);

        // Facing West (yaw 90, -X): right is North (-Z)
        double[] westRight = PitchConverter.horizontalStereoOffset(90f, 2.0);
        assertEquals(0.0, westRight[0], 1e-9);
        assertEquals(-2.0, westRight[1], 1e-9);

        // Facing North (yaw 180, -Z): right is East (+X)
        double[] northRight = PitchConverter.horizontalStereoOffset(180f, 2.0);
        assertEquals(2.0, northRight[0], 1e-9);
        assertEquals(0.0, northRight[1], 1e-9);

        // Facing East (yaw -90, +X): right is South (+Z)
        double[] eastRight = PitchConverter.horizontalStereoOffset(-90f, 2.0);
        assertEquals(0.0, eastRight[0], 1e-9);
        assertEquals(2.0, eastRight[1], 1e-9);
    }
}
