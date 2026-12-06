package dev.pikinote.paper;

import dev.pikinote.PikiNotePlugin;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class PluginMetadataTest {

    @Test
    void pluginYmlIsValidExpandedAndStandalone() throws Exception {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("plugin.yml")) {
            assertNotNull(in, "plugin.yml must exist on runtime classpath");
            YamlConfiguration yml = new YamlConfiguration();
            // Avoid splitting dotted permission node names like "pikinote.admin"
            yml.options().pathSeparator('/');
            yml.load(new InputStreamReader(in, StandardCharsets.UTF_8));

            assertEquals("PikiNote", yml.getString("name"));
            String version = yml.getString("version");
            assertNotNull(version);
            assertFalse(version.contains("${"), "version placeholder must be expanded by Gradle: " + version);
            assertEquals("1.0.0", version);

            assertEquals(PikiNotePlugin.class.getName(), yml.getString("main"));
            assertEquals("1.21.11", yml.getString("api-version"));

            // Strictly no external music plugin dependencies
            assertTrue(yml.getStringList("depend").isEmpty());
            assertTrue(yml.getStringList("softdepend").isEmpty());

            // Only /pikinote command registered, guarded by pikinote.admin (default: op)
            assertNotNull(yml.getConfigurationSection("commands"));
            assertEquals(Set.of("pikinote"), yml.getConfigurationSection("commands").getKeys(false));
            assertEquals("pikinote.admin", yml.getString("commands/pikinote/permission"));
            assertEquals("/pikinote <reload|info|stop|playlist>", yml.getString("commands/pikinote/usage"));

            assertNotNull(yml.getConfigurationSection("permissions"));
            assertEquals(Set.of("pikinote.admin"), yml.getConfigurationSection("permissions").getKeys(false));
            assertEquals("op", yml.getString("permissions/pikinote.admin/default"));
        }
    }
}
