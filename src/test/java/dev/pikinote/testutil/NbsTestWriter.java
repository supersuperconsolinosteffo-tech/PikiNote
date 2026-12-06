package dev.pikinote.testutil;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Helper utility that synthesizes spec-compliant Classic (v0) and OpenNBS (v1-v6) binary files for tests.
 */
public final class NbsTestWriter {

    public record RawNote(int tick, int layer, int instrument, int key, int velocity, int panning, int pitchCents) {
        public static RawNote simple(int tick, int layer, int instrument, int key) {
            return new RawNote(tick, layer, instrument, key, 100, 100, 0);
        }
    }

    public record RawLayer(String name, int lock, int volume, int stereo) {
    }

    public record RawCustomInstrument(String name, String soundFile, int soundKey, boolean pressKey) {
    }

    private int version = 5;
    private int vanillaInstruments = 16;
    private int songLength = 0;
    private String name = "Test Song";
    private String author = "Tester";
    private String originalAuthor = "";
    private String description = "";
    private int tempoHundredths = 1000;
    private int timeSignature = 4;
    private boolean loopEnabled = false;
    private int maxLoopCount = 0;
    private int loopStartTick = 0;
    private boolean includeLayersSection = true;
    private boolean includeCustomSection = true;
    private final List<RawNote> notes = new ArrayList<>();
    private final List<RawLayer> layers = new ArrayList<>();
    private final List<RawCustomInstrument> customInstruments = new ArrayList<>();

    public NbsTestWriter version(int version) {
        this.version = version;
        return this;
    }

    public NbsTestWriter vanillaInstruments(int count) {
        this.vanillaInstruments = count;
        return this;
    }

    public NbsTestWriter songLength(int songLength) {
        this.songLength = songLength;
        return this;
    }

    public NbsTestWriter name(String name) {
        this.name = name;
        return this;
    }

    public NbsTestWriter author(String author) {
        this.author = author;
        return this;
    }

    public NbsTestWriter tempoHundredths(int tempoHundredths) {
        this.tempoHundredths = tempoHundredths;
        return this;
    }

    public NbsTestWriter timeSignature(int timeSignature) {
        this.timeSignature = timeSignature;
        return this;
    }

    public NbsTestWriter loop(boolean enabled, int maxCount, int startTick) {
        this.loopEnabled = enabled;
        this.maxLoopCount = maxCount;
        this.loopStartTick = startTick;
        return this;
    }

    public NbsTestWriter includeLayersSection(boolean include) {
        this.includeLayersSection = include;
        return this;
    }

    public NbsTestWriter includeCustomSection(boolean include) {
        this.includeCustomSection = include;
        return this;
    }

    public NbsTestWriter addNote(RawNote note) {
        this.notes.add(note);
        return this;
    }

    public NbsTestWriter addNote(int tick, int layer, int instrument, int key) {
        return addNote(RawNote.simple(tick, layer, instrument, key));
    }

    public NbsTestWriter addLayer(String name, int lock, int volume, int stereo) {
        this.layers.add(new RawLayer(name, lock, volume, stereo));
        return this;
    }

    public NbsTestWriter addCustomInstrument(String name, String soundFile, int soundKey, boolean pressKey) {
        this.customInstruments.add(new RawCustomInstrument(name, soundFile, soundKey, pressKey));
        return this;
    }

    public byte[] toBytes() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int declaredLayerCount = layers.size();
        if (declaredLayerCount == 0 && !notes.isEmpty()) {
            declaredLayerCount = notes.stream().mapToInt(RawNote::layer).max().orElse(0) + 1;
        }

        // Part 1: Header
        if (version == 0) {
            writeShort(out, Math.max(1, songLength));
        } else {
            writeShort(out, 0);
            writeByte(out, version);
            writeByte(out, vanillaInstruments);
            if (version >= 3) {
                writeShort(out, songLength);
            }
        }
        writeShort(out, includeLayersSection ? layers.size() : declaredLayerCount);
        writeString(out, name);
        writeString(out, author);
        writeString(out, originalAuthor);
        writeString(out, description);
        writeShort(out, tempoHundredths);
        writeByte(out, 0); // auto-save
        writeByte(out, 10); // auto-save duration
        writeByte(out, timeSignature);
        writeInt(out, 0); // minutes spent
        writeInt(out, 0); // left clicks
        writeInt(out, 0); // right clicks
        writeInt(out, notes.size());
        writeInt(out, 0); // notes removed
        writeString(out, ""); // midi filename
        if (version >= 4) {
            writeByte(out, loopEnabled ? 1 : 0);
            writeByte(out, maxLoopCount);
            writeShort(out, loopStartTick);
        }

        // Part 2: Notes
        Map<Integer, List<RawNote>> byTick = new TreeMap<>();
        for (RawNote note : notes) {
            byTick.computeIfAbsent(note.tick(), ignored -> new ArrayList<>()).add(note);
        }
        int prevTick = -1;
        for (Map.Entry<Integer, List<RawNote>> entry : byTick.entrySet()) {
            int tick = entry.getKey();
            writeShort(out, tick - prevTick);
            prevTick = tick;

            List<RawNote> row = entry.getValue();
            row.sort(Comparator.comparingInt(RawNote::layer));
            int prevLayer = -1;
            for (RawNote note : row) {
                writeShort(out, note.layer() - prevLayer);
                prevLayer = note.layer();
                writeByte(out, note.instrument());
                writeByte(out, note.key());
                if (version >= 4) {
                    writeByte(out, note.velocity());
                    writeByte(out, note.panning());
                    writeShort(out, note.pitchCents());
                }
            }
            writeShort(out, 0); // end tick
        }
        writeShort(out, 0); // end notes

        // Part 3: Layers (optional)
        if (includeLayersSection) {
            for (RawLayer layer : layers) {
                writeString(out, layer.name());
                if (version >= 4) {
                    writeByte(out, layer.lock());
                }
                writeByte(out, layer.volume());
                if (version >= 2) {
                    writeByte(out, layer.stereo());
                }
            }
            // Part 4: Custom instruments (optional, requires Part 3 to be present)
            if (includeCustomSection) {
                writeByte(out, customInstruments.size());
                for (RawCustomInstrument ci : customInstruments) {
                    writeString(out, ci.name());
                    writeString(out, ci.soundFile());
                    writeByte(out, ci.soundKey());
                    writeByte(out, ci.pressKey() ? 1 : 0);
                }
            }
        }

        return out.toByteArray();
    }

    public static void writeByte(ByteArrayOutputStream out, int value) {
        out.write(value & 0xFF);
    }

    public static void writeShort(ByteArrayOutputStream out, int value) {
        out.write(value & 0xFF);
        out.write((value >>> 8) & 0xFF);
    }

    public static void writeInt(ByteArrayOutputStream out, int value) {
        out.write(value & 0xFF);
        out.write((value >>> 8) & 0xFF);
        out.write((value >>> 16) & 0xFF);
        out.write((value >>> 24) & 0xFF);
    }

    public static void writeString(ByteArrayOutputStream out, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        writeInt(out, bytes.length);
        out.write(bytes, 0, bytes.length);
    }
}
