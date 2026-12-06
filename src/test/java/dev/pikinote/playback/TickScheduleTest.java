package dev.pikinote.playback;

import dev.pikinote.nbs.NbsParser;
import dev.pikinote.nbs.NbsSong;
import dev.pikinote.testutil.NbsTestWriter;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class TickScheduleTest {

    private static Path repoRoot() {
        String configured = System.getProperty("pikinote.repoRoot");
        return configured != null ? Path.of(configured) : Path.of("").toAbsolutePath();
    }

    @Test
    void computesExactServerTicksForStandardTempos() {
        // 10.00 TPS (all 3 approved songs) => exactly 2 server ticks per NBS tick
        assertEquals(0L, TickSchedule.nbsTickToServerTick(0, 1000));
        assertEquals(8L, TickSchedule.nbsTickToServerTick(4, 1000));
        assertEquals(512L, TickSchedule.nbsTickToServerTick(256, 1000));
        assertEquals(100.0, TickSchedule.millisecondsPerNbsTick(1000), 1e-9);

        // 20.00 TPS => 1 server tick per NBS tick
        assertEquals(100L, TickSchedule.nbsTickToServerTick(100, 2000));
        assertEquals(50.0, TickSchedule.millisecondsPerNbsTick(2000), 1e-9);

        // 5.00 TPS => 4 server ticks per NBS tick
        assertEquals(40L, TickSchedule.nbsTickToServerTick(10, 500));

        // 2.50 TPS => 8 server ticks per NBS tick
        assertEquals(80L, TickSchedule.nbsTickToServerTick(10, 250));
    }

    @Test
    void preventsCumulativeDriftOnFractionalAndFastTempos() {
        // 12.25 TPS: after 1225 NBS ticks, exact elapsed time is 100.0 seconds == 2000 server ticks
        assertEquals(0L, TickSchedule.nbsTickToServerTick(0, 1225));
        assertEquals(2L, TickSchedule.nbsTickToServerTick(1, 1225));
        assertEquals(3L, TickSchedule.nbsTickToServerTick(2, 1225));
        assertEquals(5L, TickSchedule.nbsTickToServerTick(3, 1225));
        assertEquals(2000L, TickSchedule.nbsTickToServerTick(1225, 1225));

        // 25.00 TPS (faster than 20 TPS): after 250 NBS ticks => exact 10.0s == 200 server ticks
        assertEquals(200L, TickSchedule.nbsTickToServerTick(250, 2500));
    }

    @Test
    void computesSongEndServerTicksForApprovedSongsAndEmptySongs() throws Exception {
        Path root = repoRoot();
        NbsSong jingle = NbsParser.parse(root.resolve("jingle_bells_starlight.nbs"));
        NbsSong wish = NbsParser.parse(root.resolve("We-Wish-You-A-Merry-Christmas.nbs"));
        NbsSong deck = NbsParser.parse(root.resolve("Deck-The-Halls.nbs"));

        assertEquals(514L, TickSchedule.songEndServerTick(jingle, 0L));
        assertEquals(534L, TickSchedule.songEndServerTick(jingle, 20L));
        assertEquals(386L, TickSchedule.songEndServerTick(wish, 0L));
        assertEquals(530L, TickSchedule.songEndServerTick(deck, 0L));

        // Completely empty 0-tick ultra-fast song still yields >= 1 tick floor
        byte[] emptyData = new NbsTestWriter().songLength(0).tempoHundredths(10000).toBytes();
        NbsSong emptySong = NbsParser.parse("empty_valid.nbs", emptyData);
        assertEquals(0, emptySong.durationTicks());
        assertEquals(1L, TickSchedule.songEndServerTick(emptySong, 0L));
    }

    @Test
    void rejectsInvalidTickAndTempoArguments() {
        assertThrows(IllegalArgumentException.class, () -> TickSchedule.nbsTickToServerTick(-1, 1000));
        assertThrows(IllegalArgumentException.class, () -> TickSchedule.nbsTickToServerTick(0, 0));
        assertThrows(IllegalArgumentException.class, () -> TickSchedule.nbsTickToServerTick(0, -500));
        assertThrows(IllegalArgumentException.class, () -> TickSchedule.millisecondsPerNbsTick(0));
    }
}
