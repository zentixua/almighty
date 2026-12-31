package ua.zentix.almighty.neoforge;

import com.electronwill.nightconfig.core.io.ParsingException;
import com.electronwill.nightconfig.toml.TomlParser;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.ModConfigSpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmConfig;
import ua.zentix.almighty.platform.Setting;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** {@link GmConfig} as a NeoForge {@link ModConfigSpec} ({@code config/almighty-common.toml}). */
final class NeoForgeConfig {
    private NeoForgeConfig() {}

    private static final Logger LOG = LoggerFactory.getLogger("almighty");

    static ModConfigSpec build() {
        return build(ua.zentix.almighty.voice.VoiceConfig.with(GmConfig.ALL), "common");
    }

    /** The settings of {@code config/almighty-<type>.toml} as one spec; keys of the file that are none of them are named first. */
    static ModConfigSpec build(List<Setting<?>> settings, String type) {
        nameUnused(FMLPaths.CONFIGDIR.get().resolve(Almighty.ID + "-" + type + ".toml"), settings);
        return build(settings);
    }

    /** NeoForge takes such a key out of the file as it loads, and its log says only that the file was "not correct". */
    private static void nameUnused(Path file, List<Setting<?>> settings) {
        if (!Files.isRegularFile(file)) return;
        try (java.io.Reader in = Files.newBufferedReader(file)) {
            for (String unused : Setting.unused(new TomlParser().parse(in), settings)) {
                LOG.warn("config/{}: {} is not used and goes from the file: this version has no such setting", file.getFileName(), unused);
            }
        } catch (IOException | ParsingException e) {
            LOG.debug("config/{} not read ahead of NeoForge, which says what is wrong with it: {}", file.getFileName(), e.getClass().getSimpleName());
        }
    }

    /** Any declared settings as one spec (the common file; the client part's {@code almighty-client.toml}). */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static ModConfigSpec build(List<Setting<?>> settings) {
        ModConfigSpec.Builder b = new ModConfigSpec.Builder();
        String open = "";
        for (Setting<?> s : settings) {
            if (!s.section().equals(open)) {
                if (!open.isEmpty()) b.pop();
                if (!s.section().isEmpty()) b.push(s.section());
                open = s.section();
            }
            b.comment(s.comment().toArray(new String[0]));
            switch (s.kind()) {
                case BOOLEAN -> {
                    ModConfigSpec.BooleanValue v = b.define(s.key(), (boolean) (Boolean) s.fallback());
                    ((Setting<Boolean>) s).bind(v, v::set);
                }
                case STRING -> {
                    ModConfigSpec.ConfigValue<String> v = b.define(s.key(), (String) s.fallback());
                    ((Setting<String>) s).bind(v, v::set);
                }
                case INT -> {
                    ModConfigSpec.IntValue v = b.defineInRange(s.key(), (Integer) s.fallback(), s.min().intValue(), s.max().intValue());
                    ((Setting<Integer>) s).bind(v, v::set);
                }
                case DOUBLE -> {
                    ModConfigSpec.DoubleValue v = b.defineInRange(s.key(), (Double) s.fallback(), s.min().doubleValue(), s.max().doubleValue());
                    ((Setting<Double>) s).bind(v, v::set);
                }
                case STRING_LIST -> {
                    String fresh = s.newElement();
                    ModConfigSpec.ConfigValue<List<? extends String>> v = b.defineListAllowEmpty(s.key(),
                            (List<? extends String>) s.fallback(), () -> fresh, s.element());
                    ((Setting) s).bind(v, (java.util.function.Consumer<List<? extends String>>) v::set);
                }
            }
        }
        if (!open.isEmpty()) b.pop();
        return b.build();
    }
}
