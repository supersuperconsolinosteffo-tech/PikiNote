package dev.pikinote.paper;

import dev.pikinote.nbs.PlayableNote;
import dev.pikinote.nbs.VanillaInstrument;
import org.bukkit.SoundCategory;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class PaperSoundSinkTest {

    private static Player proxyPlayer(UUID id, boolean online, AtomicInteger playSoundCalls) {
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "isOnline" -> online;
                    case "playSound", "stopSound" -> {
                        playSoundCalls.incrementAndGet();
                        yield null;
                    }
                    default -> method.getReturnType() == boolean.class ? false : null;
                }
        );
    }

    @Test
    void skipsSendingPacketsWhenOfflineOrZeroVolume() {
        UUID offlineId = UUID.randomUUID();
        AtomicInteger offlineCalls = new AtomicInteger();
        PaperSoundSink offlineSink = new PaperSoundSink(proxyPlayer(offlineId, false, offlineCalls), SoundCategory.RECORDS);
        assertEquals(offlineId, offlineSink.playerId());
        assertFalse(offlineSink.isOnline());
        offlineSink.playNote(new PlayableNote(VanillaInstrument.HARP, 1.0f, 1.0f, 0.0), 1.0f);
        offlineSink.stopPlayingSounds();
        assertEquals(0, offlineCalls.get());

        UUID onlineId = UUID.randomUUID();
        AtomicInteger onlineCalls = new AtomicInteger();
        PaperSoundSink mutedSink = new PaperSoundSink(proxyPlayer(onlineId, true, onlineCalls), SoundCategory.RECORDS);
        assertTrue(mutedSink.isOnline());
        mutedSink.playNote(new PlayableNote(VanillaInstrument.BELL, 0.8f, 1.0f, 0.0), 0.0f);
        mutedSink.playNote(new PlayableNote(VanillaInstrument.BELL, 0.0f, 1.0f, 0.0), 1.0f);
        assertEquals(0, onlineCalls.get());
    }
}
