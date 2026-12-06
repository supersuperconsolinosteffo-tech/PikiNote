package dev.pikinote.nbs;

import dev.pikinote.testutil.NbsTestWriter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class NbsParserTest {

    private static Path repoRoot() {
        String configured = System.getProperty("pikinote.repoRoot");
        return configured != null ? Path.of(configured) : Path.of("").toAbsolutePath();
    }

    private static String sha256(byte[] data) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        return HexFormat.of().formatHex(md.digest(data));
    }

    @Test
    void parsesAllThreeApprovedSongsPreservingExactMetadataAndChecksums() throws Exception {
        Path root = repoRoot();

        byte[] jingleBytes = Files.readAllBytes(root.resolve("jingle_bells_starlight.nbs"));
        byte[] wishBytes = Files.readAllBytes(root.resolve("We-Wish-You-A-Merry-Christmas.nbs"));
        byte[] deckBytes = Files.readAllBytes(root.resolve("Deck-The-Halls.nbs"));

        // Verify original repository assets were NOT modified.
        assertEquals("a9c1b0e849550d4c5ff16426e791eddb32febb60497868dcef58535785c08738", sha256(jingleBytes));
        assertEquals("7283355c000d749f778cd6ec29dd6a275b8012e3a0b72fd64bcc3f1618d4bf8b", sha256(wishBytes));
        assertEquals("e2f46d60747b69549f296261fa0e995fb1cd56f4e5bd169ccdfaf55d8d5f98e6", sha256(deckBytes));

        // Verify none of the three .nbs files are bundled inside plugin resources.
        for (String name : List.of(
                "jingle_bells_starlight.nbs",
                "We-Wish-You-A-Merry-Christmas.nbs",
                "Deck-The-Halls.nbs"
        )) {
            assertNull(getClass().getClassLoader().getResourceAsStream("songs/" + name),
                    "Plugin resources must not bundle songs/" + name);
            assertNull(getClass().getClassLoader().getResourceAsStream(name),
                    "Plugin resources must not bundle " + name);
        }

        NbsSong jingle = NbsParser.parse(root.resolve("jingle_bells_starlight.nbs"));
        assertEquals(5, jingle.header().formatVersion());
        assertEquals(16, jingle.header().vanillaInstrumentCount());
        assertEquals("Jingle Bells - Starlight", jingle.displayName());
        assertEquals("J. Pierpont", jingle.header().originalAuthor());
        assertEquals(1000, jingle.header().tempoHundredths());
        assertEquals(10.0, jingle.header().tempoTicksPerSecond(), 1e-9);
        assertEquals(4, jingle.header().timeSignature());
        assertEquals(150, jingle.rawNotes().size());
        assertEquals(150, jingle.playableNoteCount());
        assertEquals(69, jingle.frames().size());
        assertEquals(256, jingle.maxNoteTick());
        assertEquals(256, jingle.lastTickInclusive());
        assertEquals(257, jingle.durationTicks());
        assertEquals(25.7, jingle.durationSeconds(), 1e-6);
        assertEquals(16, jingle.layers().size());
        assertEquals(100, jingle.layers().get(0).volume());
        assertEquals(35, jingle.layers().get(1).volume());
        assertEquals(18, jingle.layers().get(2).volume());
        assertEquals(23, jingle.layers().get(3).volume());
        assertEquals(0, jingle.skippedUnsupportedNotes());
        assertEquals(0, jingle.mutedNotes());
        // Final tonic chord at tick 256 must be present (4 simultaneous notes)
        TickFrame jingleLast = jingle.frames().get(jingle.frames().size() - 1);
        assertEquals(256, jingleLast.tick());
        assertEquals(4, jingleLast.notes().size());

        // Check first frame of Jingle Bells (tick 0: layer 1 harp key 39 vel 80, layer 2 bass key 39 vel 80)
        TickFrame jingleFirst = jingle.frames().get(0);
        assertEquals(0, jingleFirst.tick());
        assertEquals(2, jingleFirst.notes().size());
        assertEquals(VanillaInstrument.HARP, jingleFirst.notes().get(0).instrument());
        assertEquals(0.35f * 0.80f, jingleFirst.notes().get(0).baseGain(), 1e-6f);
        assertEquals(VanillaInstrument.BASS, jingleFirst.notes().get(1).instrument());
        assertEquals(0.18f * 0.80f, jingleFirst.notes().get(1).baseGain(), 1e-6f);

        NbsSong wish = NbsParser.parse(root.resolve("We-Wish-You-A-Merry-Christmas.nbs"));
        assertEquals(5, wish.header().formatVersion());
        assertEquals("We Wish You a Merry Christmas", wish.displayName());
        assertEquals(1000, wish.header().tempoHundredths());
        assertEquals(3, wish.header().timeSignature());
        assertEquals(131, wish.playableNoteCount());
        assertEquals(57, wish.frames().size());
        assertEquals(192, wish.maxNoteTick());
        assertEquals(193, wish.durationTicks());
        assertEquals(19.3, wish.durationSeconds(), 1e-6);
        assertEquals(0, wish.skippedUnsupportedNotes());
        assertEquals(192, wish.frames().get(wish.frames().size() - 1).tick());
        assertEquals(4, wish.frames().get(wish.frames().size() - 1).notes().size());

        NbsSong deck = NbsParser.parse(root.resolve("Deck-The-Halls.nbs"));
        assertEquals(5, deck.header().formatVersion());
        assertEquals("Deck the Halls", deck.displayName());
        assertEquals(1000, deck.header().tempoHundredths());
        assertEquals(4, deck.header().timeSignature());
        assertEquals(177, deck.playableNoteCount());
        assertEquals(83, deck.frames().size());
        assertEquals(264, deck.maxNoteTick());
        assertEquals(265, deck.durationTicks());
        assertEquals(26.5, deck.durationSeconds(), 1e-6);
        assertEquals(0, deck.skippedUnsupportedNotes());
        assertEquals(264, deck.frames().get(deck.frames().size() - 1).tick());
        assertEquals(4, deck.frames().get(deck.frames().size() - 1).notes().size());
    }

    @Test
    void parsesClassicV0AndOpenNbsVersions1Through6() throws Exception {
        // Classic v0: first short is songLength, default 10 vanilla instruments
        byte[] v0 = new NbsTestWriter()
                .version(0)
                .songLength(12)
                .tempoHundredths(800)
                .name("Classic Track")
                .addNote(0, 0, 0, 45)
                .addNote(12, 0, 9, 57) // Xylophone (valid in v0: 0..9)
                .addNote(12, 1, 10, 45) // Index 10 is custom in classic v0!
                .addLayer("L0", 0, 80, 100)
                .addLayer("L1", 0, 100, 100)
                .toBytes();
        NbsSong s0 = NbsParser.parse("classic.nbs", v0);
        assertEquals(0, s0.header().formatVersion());
        assertEquals(10, s0.header().vanillaInstrumentCount());
        assertEquals(12, s0.header().headerSongLength());
        assertEquals(8.0, s0.header().tempoTicksPerSecond(), 1e-9);
        assertEquals(2, s0.playableNoteCount());
        assertEquals(1, s0.skippedUnsupportedNotes());

        // OpenNBS v1 (no header songLength, no stereo)
        byte[] v1 = new NbsTestWriter()
                .version(1)
                .vanillaInstruments(16)
                .tempoHundredths(1250)
                .addNote(5, 0, 15, 45)
                .addLayer("Lead", 0, 90, 100)
                .includeCustomSection(false)
                .toBytes();
        NbsSong s1 = NbsParser.parse("v1.nbs", v1);
        assertEquals(1, s1.header().formatVersion());
        assertEquals(0, s1.header().headerSongLength());
        assertEquals(5, s1.maxNoteTick());
        assertEquals(6, s1.durationTicks());
        assertEquals(1, s1.playableNoteCount());
        assertEquals(0.9f, s1.frames().get(0).notes().get(0).baseGain(), 1e-6f);

        // OpenNBS v2 (adds layer stereo, still no header songLength)
        byte[] v2 = new NbsTestWriter()
                .version(2)
                .vanillaInstruments(16)
                .addNote(2, 0, 7, 45)
                .addLayer("LeftBell", 0, 100, 0) // 0 = 2 blocks left; combined with default note pan 100 => 50 => -1.0 block
                .toBytes();
        NbsSong s2 = NbsParser.parse("v2.nbs", v2);
        assertEquals(2, s2.header().formatVersion());
        assertEquals(-1.0, s2.frames().get(0).notes().get(0).panningBlockOffset(), 1e-6);

        // OpenNBS v3 (re-adds header songLength)
        byte[] v3 = new NbsTestWriter()
                .version(3)
                .vanillaInstruments(16)
                .songLength(40)
                .addNote(0, 0, 6, 45)
                .includeLayersSection(false) // optional layers omitted
                .toBytes();
        NbsSong s3 = NbsParser.parse("v3.nbs", v3);
        assertEquals(3, s3.header().formatVersion());
        assertEquals(40, s3.header().headerSongLength());
        assertEquals(41, s3.durationTicks());
        assertTrue(s3.layers().isEmpty());
        assertEquals(1, s3.playableNoteCount());

        // OpenNBS v4 (loop fields, velocity, panning, fine pitch, layer lock)
        byte[] v4 = new NbsTestWriter()
                .version(4)
                .vanillaInstruments(16)
                .songLength(10)
                .loop(true, 3, 4)
                .addNote(new NbsTestWriter.RawNote(0, 0, 0, 45, 50, 200, 100)) // +100 cents = 1 semitone up
                .addLayer("Center", 0, 80, 100) // layer pan=100 => note pan=200 => +2.0 blocks right
                .toBytes();
        NbsSong s4 = NbsParser.parse("v4.nbs", v4);
        assertTrue(s4.header().loopEnabled());
        assertEquals(3, s4.header().maxLoopCount());
        assertEquals(4, s4.header().loopStartTick());
        PlayableNote n4 = s4.frames().get(0).notes().get(0);
        assertEquals(0.4f, n4.baseGain(), 1e-6f);
        assertEquals(2.0, n4.panningBlockOffset(), 1e-6);
        assertEquals((float) Math.pow(2.0, 1.0 / 12.0), n4.pitch(), 1e-6f);

        // OpenNBS v5 with custom instrument containing subfolder slash
        byte[] v5 = new NbsTestWriter()
                .version(5)
                .vanillaInstruments(16)
                .songLength(4)
                .addNote(0, 0, 0, 45)
                .addNote(0, 1, 16, 45) // custom instrument index 0
                .addLayer("Harp", 0, 100, 100)
                .addLayer("Custom", 0, 100, 100)
                .addCustomInstrument("Sleigh Bells", "holiday/sleigh.ogg", 45, true)
                .toBytes();
        NbsSong s5 = NbsParser.parse("v5.nbs", v5);
        assertEquals(1, s5.customInstruments().size());
        assertEquals("holiday/sleigh.ogg", s5.customInstruments().get(0).soundFile());
        assertEquals(1, s5.playableNoteCount());
        assertEquals(1, s5.skippedUnsupportedNotes());

        // OpenNBS v6 with 20 built-in instruments (IDs 16-19 trumpets unavailable in MC 1.21.11)
        byte[] v6 = new NbsTestWriter()
                .version(6)
                .vanillaInstruments(20)
                .songLength(4)
                .addNote(0, 0, 15, 45) // Pling (supported)
                .addNote(4, 0, 16, 45) // Copper trumpet (not in MC 1.21.11 -> skipped)
                .toBytes();
        NbsSong s6 = NbsParser.parse("v6.nbs", v6);
        assertEquals(6, s6.header().formatVersion());
        assertEquals(1, s6.playableNoteCount());
        assertEquals(1, s6.skippedUnsupportedNotes());
    }

    @Test
    void respectsLayerLockMutedAndSoloSemanticsAndZeroGain() throws Exception {
        byte[] mutedBytes = new NbsTestWriter()
                .version(5)
                .addNote(new NbsTestWriter.RawNote(0, 0, 0, 45, 100, 100, 0))
                .addNote(new NbsTestWriter.RawNote(0, 1, 1, 45, 100, 100, 0)) // muted layer
                .addNote(new NbsTestWriter.RawNote(0, 2, 7, 45, 0, 100, 0))   // zero velocity
                .addLayer("Audible", NbsLayer.LOCK_UNLOCKED, 100, 100)
                .addLayer("Muted", NbsLayer.LOCK_MUTED, 100, 100)
                .addLayer("SilentNote", NbsLayer.LOCK_UNLOCKED, 100, 100)
                .toBytes();
        NbsSong mutedSong = NbsParser.parse("muted.nbs", mutedBytes);
        assertEquals(1, mutedSong.playableNoteCount());
        assertEquals(2, mutedSong.mutedNotes());
        assertEquals(VanillaInstrument.HARP, mutedSong.frames().get(0).notes().get(0).instrument());

        byte[] soloBytes = new NbsTestWriter()
                .version(5)
                .addNote(0, 0, 0, 45)
                .addNote(0, 1, 7, 50) // solo layer
                .addNote(0, 2, 15, 52)
                .addLayer("Normal", NbsLayer.LOCK_UNLOCKED, 100, 100)
                .addLayer("SoloBell", NbsLayer.LOCK_SOLO, 100, 100)
                .addLayer("Muted", NbsLayer.LOCK_MUTED, 100, 100)
                .toBytes();
        NbsSong soloSong = NbsParser.parse("solo.nbs", soloBytes);
        assertEquals(1, soloSong.playableNoteCount());
        assertEquals(2, soloSong.mutedNotes());
        assertEquals(VanillaInstrument.BELL, soloSong.frames().get(0).notes().get(0).instrument());
    }

    @Test
    void fallsBackToFileNameWhenSongTitleIsBlank() throws Exception {
        byte[] data = new NbsTestWriter().name("   ").addNote(0, 0, 0, 45).toBytes();
        NbsSong song = NbsParser.parse("winter_theme.nbs", data);
        assertEquals("winter_theme.nbs", song.displayName());
    }

    @Test
    void rejectsMalformedTruncatedAndUnsupportedFiles(@TempDir Path tempDir) throws Exception {
        // Empty file
        Path empty = tempDir.resolve("empty.nbs");
        Files.write(empty, new byte[0]);
        assertThrows(NbsParseException.class, () -> NbsParser.parse(empty));

        // Plain ASCII text
        assertThrows(NbsParseException.class, () -> NbsParser.parse("fake.nbs", "not an nbs file".getBytes(StandardCharsets.UTF_8)));

        // Zero tempo
        byte[] zeroTempo = new NbsTestWriter().tempoHundredths(0).toBytes();
        NbsParseException tempoEx = assertThrows(NbsParseException.class, () -> NbsParser.parse("zero.nbs", zeroTempo));
        assertTrue(tempoEx.getMessage().contains("tempo"));

        // Unsupported OpenNBS version 99
        byte[] futureVersion = new byte[] {0, 0, 99, 16, 0, 0};
        NbsParseException verEx = assertThrows(NbsParseException.class, () -> NbsParser.parse("future.nbs", futureVersion));
        assertTrue(verEx.getMessage().contains("99"));

        // Truncated OpenNBS v5 payload
        byte[] valid = new NbsTestWriter()
                .addNote(0, 0, 0, 45)
                .addLayer("Lead", 0, 100, 100)
                .toBytes();
        byte[] truncatedHeader = Arrays.copyOf(valid, 10);
        assertThrows(NbsParseException.class, () -> NbsParser.parse("trunc_hdr.nbs", truncatedHeader));

        // Truncated inside layers section
        byte[] truncatedLayer = Arrays.copyOf(valid, valid.length - 3);
        assertThrows(NbsParseException.class, () -> NbsParser.parse("trunc_layer.nbs", truncatedLayer));

        // Negative string length
        ByteArrayOutputStream negStr = new ByteArrayOutputStream();
        NbsTestWriter.writeShort(negStr, 0);
        NbsTestWriter.writeByte(negStr, 5);
        NbsTestWriter.writeByte(negStr, 16);
        NbsTestWriter.writeShort(negStr, 0);
        NbsTestWriter.writeShort(negStr, 0);
        NbsTestWriter.writeInt(negStr, -42); // negative string length
        NbsParseException negEx = assertThrows(NbsParseException.class, () -> NbsParser.parse("neg.nbs", negStr.toByteArray()));
        assertTrue(negEx.getMessage().toLowerCase().contains("negative"));
    }

    @Test
    void acceptsOptionalLayerSectionEndingCleanlyAtEofBetweenLayers() throws Exception {
        // Header declares 3 layers while Part 3 writes only 1 complete layer before EOF.
        byte[] full = new NbsTestWriter()
                .version(5)
                .addNote(0, 0, 0, 45)
                .addNote(0, 2, 7, 49)
                .addLayer("OnlyWrittenLayer", 0, 80, 100)
                .includeCustomSection(false)
                .toBytes();
        // OpenNBS v5 header offsets: [0..1]=0, [2]=ver, [3]=vanillaInst, [4..5]=songLen, [6..7]=layerCount (LE).
        full[6] = 3;
        full[7] = 0;
        NbsSong parsed = NbsParser.parse("partial_layers.nbs", full);
        assertEquals(3, parsed.header().layerCount());
        assertEquals(1, parsed.layers().size());
        assertEquals(2, parsed.playableNoteCount());
    }
}
