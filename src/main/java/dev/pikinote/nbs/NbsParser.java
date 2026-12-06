package dev.pikinote.nbs;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Binary parser for Minecraft Note Block Studio ({@code .nbs}) files.
 * <p>
 * Supports Classic NBS (version 0) and OpenNBS versions 1 through 6 according to the Open Note Block Studio
 * binary specification (little-endian encoding). Optional layer and custom-instrument sections are parsed
 * when present and skipped cleanly when omitted.
 */
public final class NbsParser {

    /** Highest OpenNBS binary layout version understood by this parser. */
    public static final int MAX_SUPPORTED_VERSION = 6;

    /** Default vanilla instrument count in Classic NBS (version 0). */
    public static final int CLASSIC_VANILLA_INSTRUMENTS = 10;

    /** Hard file-size safety guard (16 MiB) to protect server memory against corrupt/oversized files. */
    public static final int MAX_FILE_SIZE_BYTES = 16 * 1024 * 1024;

    /** Hard safety cap on absolute tick index to prevent arithmetic overflow on malformed files. */
    public static final int MAX_TICK_INDEX = 10_000_000;

    private NbsParser() {
    }

    /**
     * Parses an NBS file from disk using default octave transposition for out-of-range keys.
     */
    public static NbsSong parse(Path path) throws IOException, NbsParseException {
        return parse(path, true);
    }

    /**
     * Parses an NBS file from disk.
     *
     * @param path                Path to the {@code .nbs} file.
     * @param transposeOutOfRange Whether keys outside 33-57 (F#3-F#5) are octave-folded into vanilla range.
     */
    public static NbsSong parse(Path path, boolean transposeOutOfRange) throws IOException, NbsParseException {
        String fileName = path.getFileName() != null ? path.getFileName().toString() : path.toString();
        return parse(path, fileName, transposeOutOfRange);
    }

    /**
     * Parses an NBS file from disk using an explicit display/relative filename on the returned {@link NbsSong}.
     *
     * @param path                Path to the {@code .nbs} file on disk.
     * @param displayFileName     Filename (or songs-relative path) recorded on the parsed {@link NbsSong}.
     * @param transposeOutOfRange Whether keys outside 33-57 (F#3-F#5) are octave-folded into vanilla range.
     */
    public static NbsSong parse(Path path, String displayFileName, boolean transposeOutOfRange)
            throws IOException, NbsParseException {
        String fileName = (displayFileName != null && !displayFileName.isBlank())
                ? displayFileName
                : (path.getFileName() != null ? path.getFileName().toString() : path.toString());
        long size = Files.size(path);
        if (size == 0) {
            throw new NbsParseException(fileName + ": file is empty (0 bytes)");
        }
        if (size > MAX_FILE_SIZE_BYTES) {
            throw new NbsParseException(fileName + ": file size " + size + " bytes exceeds maximum allowed " + MAX_FILE_SIZE_BYTES + " bytes");
        }
        byte[] bytes = Files.readAllBytes(path);
        return parse(fileName, bytes, transposeOutOfRange);
    }

    /**
     * Parses an NBS payload from memory using default octave transposition for out-of-range keys.
     */
    public static NbsSong parse(String fileName, byte[] data) throws NbsParseException {
        return parse(fileName, data, true);
    }

    /**
     * Parses an NBS payload from memory.
     */
    public static NbsSong parse(String fileName, byte[] data, boolean transposeOutOfRange) throws NbsParseException {
        if (data == null || data.length == 0) {
            throw new NbsParseException(fileName + ": empty NBS data");
        }
        if (data.length > MAX_FILE_SIZE_BYTES) {
            throw new NbsParseException(fileName + ": payload size " + data.length + " bytes exceeds maximum allowed " + MAX_FILE_SIZE_BYTES + " bytes");
        }

        LittleEndianReader reader = new LittleEndianReader(fileName, data);

        // Part 1: Header
        int firstShort = reader.readUnsignedShort("header prefix / song length");
        final int formatVersion;
        final int vanillaInstrumentCount;
        final int headerSongLength;

        if (firstShort == 0) {
            formatVersion = reader.readUnsignedByte("NBS format version");
            if (formatVersion < 1 || formatVersion > MAX_SUPPORTED_VERSION) {
                throw new NbsParseException(fileName + ": unsupported OpenNBS format version " + formatVersion
                        + " (supported: 0-" + MAX_SUPPORTED_VERSION + ")");
            }
            vanillaInstrumentCount = reader.readUnsignedByte("vanilla instrument count");
            headerSongLength = (formatVersion >= 3) ? reader.readUnsignedShort("song length") : 0;
        } else {
            formatVersion = 0;
            vanillaInstrumentCount = CLASSIC_VANILLA_INSTRUMENTS;
            headerSongLength = firstShort;
        }

        int layerCount = reader.readUnsignedShort("layer count");
        String name = reader.readString("song name");
        String author = reader.readString("song author");
        String originalAuthor = reader.readString("song original author");
        String description = reader.readString("song description");
        int tempoHundredths = reader.readUnsignedShort("song tempo");
        if (tempoHundredths <= 0) {
            throw new NbsParseException(fileName + ": invalid song tempo " + tempoHundredths + " (must be > 0)");
        }
        boolean autoSaveEnabled = reader.readUnsignedByte("auto-saving flag") != 0;
        int autoSaveDuration = reader.readUnsignedByte("auto-saving duration");
        int timeSignature = reader.readUnsignedByte("time signature");
        int minutesSpent = reader.readInt("minutes spent");
        int leftClicks = reader.readInt("left clicks");
        int rightClicks = reader.readInt("right clicks");
        int notesAdded = reader.readInt("note blocks added");
        int notesRemoved = reader.readInt("note blocks removed");
        String midiFileName = reader.readString("MIDI/schematic file name");

        boolean loopEnabled = false;
        int maxLoopCount = 0;
        int loopStartTick = 0;
        if (formatVersion >= 4) {
            loopEnabled = reader.readUnsignedByte("loop on/off") != 0;
            maxLoopCount = reader.readUnsignedByte("max loop count");
            loopStartTick = reader.readUnsignedShort("loop start tick");
        }

        NbsHeader header = new NbsHeader(
                formatVersion,
                vanillaInstrumentCount,
                headerSongLength,
                layerCount,
                name,
                author,
                originalAuthor,
                description,
                tempoHundredths,
                autoSaveEnabled,
                autoSaveDuration,
                timeSignature,
                minutesSpent,
                leftClicks,
                rightClicks,
                notesAdded,
                notesRemoved,
                midiFileName,
                loopEnabled,
                maxLoopCount,
                loopStartTick
        );

        // Part 2: Note blocks (mandatory)
        List<NbsNote> rawNotes = new ArrayList<>();
        int tick = -1;
        int maxNoteTick = -1;

        while (true) {
            int tickJump = reader.readUnsignedShort("tick jump");
            if (tickJump == 0) {
                break;
            }
            long nextTick = (long) tick + tickJump;
            if (nextTick > MAX_TICK_INDEX) {
                throw new NbsParseException(fileName + ": note tick index " + nextTick + " exceeds safety limit " + MAX_TICK_INDEX);
            }
            tick = (int) nextTick;
            maxNoteTick = Math.max(maxNoteTick, tick);

            int layer = -1;
            while (true) {
                int layerJump = reader.readUnsignedShort("layer jump");
                if (layerJump == 0) {
                    break;
                }
                long nextLayer = (long) layer + layerJump;
                if (nextLayer > MAX_TICK_INDEX) {
                    throw new NbsParseException(fileName + ": note layer index " + nextLayer + " exceeds safety limit");
                }
                layer = (int) nextLayer;

                int instrument = reader.readUnsignedByte("note instrument");
                int key = reader.readUnsignedByte("note key");
                int velocity = 100;
                int panning = PitchConverter.CENTER_PANNING;
                int pitchCents = 0;
                if (formatVersion >= 4) {
                    velocity = reader.readUnsignedByte("note velocity");
                    panning = reader.readUnsignedByte("note panning");
                    pitchCents = reader.readSignedShort("note fine pitch");
                }
                rawNotes.add(new NbsNote(tick, layer, instrument, key, velocity, panning, pitchCents));
            }
        }

        // Part 3: Layers (optional — EOF right before this section or cleanly between layers is valid)
        List<NbsLayer> layers = new ArrayList<>(reader.hasRemaining() ? Math.min(layerCount, 256) : 0);
        if (reader.hasRemaining()) {
            for (int i = 0; i < layerCount; i++) {
                if (!reader.hasRemaining()) {
                    break;
                }
                String layerName = reader.readString("layer[" + i + "] name");
                int lock = (formatVersion >= 4) ? reader.readUnsignedByte("layer[" + i + "] lock") : NbsLayer.LOCK_UNLOCKED;
                int volume = reader.readUnsignedByte("layer[" + i + "] volume");
                int stereo = (formatVersion >= 2) ? reader.readUnsignedByte("layer[" + i + "] stereo") : NbsLayer.DEFAULT_STEREO;
                layers.add(new NbsLayer(i, layerName, lock, volume, stereo));
            }
        }

        // Part 4: Custom instruments (optional — EOF right before this section is valid)
        List<NbsCustomInstrument> customInstruments = new ArrayList<>();
        if (reader.hasRemaining()) {
            int customCount = reader.readUnsignedByte("custom instrument count");
            for (int i = 0; i < customCount; i++) {
                String instName = reader.readString("customInstrument[" + i + "] name");
                String soundFile = reader.readString("customInstrument[" + i + "] soundFile");
                int soundKey = reader.readUnsignedByte("customInstrument[" + i + "] soundKey");
                boolean pressKey = reader.readUnsignedByte("customInstrument[" + i + "] pressKey") != 0;
                customInstruments.add(new NbsCustomInstrument(i, instName, soundFile, soundKey, pressKey));
            }
        }

        // Bake compact sorted tick frames for zero-allocation playback
        boolean anySoloLayer = layers.stream().anyMatch(NbsLayer::isSolo);
        Map<Integer, List<PlayableNote>> grouped = new TreeMap<>();
        int skippedUnsupportedNotes = 0;
        int mutedNotes = 0;
        int playableNoteCount = 0;

        for (NbsNote note : rawNotes) {
            NbsLayer layer = (note.layer() < layers.size()) ? layers.get(note.layer()) : null;
            if (isLayerAudible(layer, anySoloLayer)) {
                int layerVol = (layer != null) ? layer.volume() : NbsLayer.DEFAULT_VOLUME;
                int layerStereo = (layer != null) ? layer.stereo() : NbsLayer.DEFAULT_STEREO;
                float baseGain = PitchConverter.computeBaseGain(layerVol, note.velocity());
                if (baseGain <= 0.0f) {
                    mutedNotes++;
                    continue;
                }

                Optional<VanillaInstrument> instrument = VanillaInstrument.resolve(note.instrument(), vanillaInstrumentCount);
                if (instrument.isEmpty()) {
                    skippedUnsupportedNotes++;
                    continue;
                }

                float pitch = PitchConverter.toMinecraftPitch(note.key(), note.pitchCents(), transposeOutOfRange);
                double effectivePanning = PitchConverter.combinePanning(layerStereo, note.panning());
                double panningOffset = PitchConverter.panningToBlockOffset(effectivePanning);

                grouped.computeIfAbsent(note.tick(), ignored -> new ArrayList<>())
                        .add(new PlayableNote(instrument.get(), baseGain, pitch, panningOffset));
                playableNoteCount++;
            } else {
                mutedNotes++;
            }
        }

        List<TickFrame> frames = new ArrayList<>(grouped.size());
        for (Map.Entry<Integer, List<PlayableNote>> entry : grouped.entrySet()) {
            frames.add(new TickFrame(entry.getKey(), entry.getValue()));
        }

        return new NbsSong(
                fileName,
                header,
                rawNotes,
                layers,
                customInstruments,
                frames,
                maxNoteTick,
                skippedUnsupportedNotes,
                mutedNotes,
                playableNoteCount
        );
    }

    private static boolean isLayerAudible(NbsLayer layer, boolean anySoloLayer) {
        if (anySoloLayer) {
            return layer != null && layer.isSolo();
        }
        return layer == null || !layer.isMuted();
    }

    private static final class LittleEndianReader {
        private final String fileName;
        private final byte[] data;
        private int pos;

        LittleEndianReader(String fileName, byte[] data) {
            this.fileName = fileName;
            this.data = data;
            this.pos = 0;
        }

        boolean hasRemaining() {
            return pos < data.length;
        }

        private void require(int count, String field) throws NbsParseException {
            if (count < 0 || pos > data.length - count) {
                throw new NbsParseException(fileName + ": unexpected end of file while reading " + field
                        + " at byte offset " + pos + " (needed " + count + " bytes, remaining " + (data.length - pos) + ")");
            }
        }

        int readUnsignedByte(String field) throws NbsParseException {
            require(1, field);
            return data[pos++] & 0xFF;
        }

        int readUnsignedShort(String field) throws NbsParseException {
            require(2, field);
            int b0 = data[pos++] & 0xFF;
            int b1 = data[pos++] & 0xFF;
            return b0 | (b1 << 8);
        }

        short readSignedShort(String field) throws NbsParseException {
            return (short) readUnsignedShort(field);
        }

        int readInt(String field) throws NbsParseException {
            require(4, field);
            int b0 = data[pos++] & 0xFF;
            int b1 = data[pos++] & 0xFF;
            int b2 = data[pos++] & 0xFF;
            int b3 = data[pos++] & 0xFF;
            return b0 | (b1 << 8) | (b2 << 16) | (b3 << 24);
        }

        String readString(String field) throws NbsParseException {
            int offset = pos;
            int length = readInt(field + " length");
            if (length < 0) {
                throw new NbsParseException(fileName + ": negative string length (" + length + ") for "
                        + field + " at byte offset " + offset);
            }
            require(length, field + " content");
            String value = new String(data, pos, length, StandardCharsets.UTF_8);
            pos += length;
            return value;
        }
    }
}
