package io.github.west3436.zas.atmos.gametest;

import io.github.west3436.ss13.data.DatapackErrors;
import io.github.west3436.zas.atmos.ZasAtmosMod;
import io.github.west3436.zas.atmos.window.WindowSkin;
import io.github.west3436.zas.atmos.window.WindowSkin.Part;
import io.github.west3436.zas.atmos.window.WindowSkin.Text;
import io.github.west3436.zas.atmos.window.WindowSkins;
import io.github.west3436.zas.atmos.window.WindowSkinsPayload;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.util.List;
import java.util.Map;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * The window skins of a datapack: the test pack's files in {@code data/zas_atmos/zas/window}, which
 * name no real window.
 */
@GameTestHolder(ZasAtmosMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class WindowSkinTests {
    private WindowSkinTests() {}

    /** A valid file loads, one whose condition fails is left out, and an invalid one is reported (OPS-008). */
    @GameTest(template = "empty")
    public static void a_datapacks_window_skins_load(GameTestHelper h) {
        Map<ResourceLocation, WindowSkin> skins = WindowSkins.loaded();
        h.assertValueEqual(
                skins.get(ZasAtmosMod.id("test_window")),
                new WindowSkin(
                        Map.of(
                                Part.WINDOW,
                                ResourceLocation.parse("mypack:device/window"),
                                Part.BUTTON,
                                ResourceLocation.parse("mypack:device/button")),
                        Map.of(Text.TITLE, 0xFF404040)),
                "the skin");
        h.assertFalse(skins.containsKey(ZasAtmosMod.id("test_left_out")), "a file whose condition fails loaded");
        h.assertFalse(skins.containsKey(ZasAtmosMod.id("test_unknown_part")), "an invalid file loaded");
        List<String> problems = DatapackErrors.recent(WindowSkin.KIND).stream()
                .map(DatapackErrors.Problem::file)
                .toList();
        h.assertValueEqual(problems, List.of("data/zas_atmos/zas/window/test_unknown_part.json"), "the files reported");
        h.succeed();
    }

    /** What a client is sent is what the server loaded. */
    @GameTest(template = "empty")
    public static void window_skins_reach_a_client_as_they_are(GameTestHelper h) {
        WindowSkinsPayload sent = new WindowSkinsPayload(WindowSkins.loaded());
        h.assertFalse(sent.skins().isEmpty(), "no skins to send");
        ByteBuf buffer = Unpooled.buffer();
        WindowSkinsPayload.STREAM_CODEC.encode(buffer, sent);
        h.assertValueEqual(WindowSkinsPayload.STREAM_CODEC.decode(buffer), sent, "the payload");
        h.assertValueEqual(buffer.readableBytes(), 0, "bytes left over");
        h.succeed();
    }
}
