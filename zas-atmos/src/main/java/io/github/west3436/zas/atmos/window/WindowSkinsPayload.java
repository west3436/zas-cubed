package io.github.west3436.zas.atmos.window;

import io.github.west3436.zas.atmos.ZasAtmosMod;
import io.netty.buffer.ByteBuf;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * The server's window skins, sent to each client on join and on reload.
 *
 * @param skins each skinned window's id and its skin
 */
public record WindowSkinsPayload(Map<ResourceLocation, WindowSkin> skins) implements CustomPacketPayload {
    public static final Type<WindowSkinsPayload> TYPE = new Type<>(ZasAtmosMod.id("window_skins"));

    private static final StreamCodec<ByteBuf, Map<ResourceLocation, WindowSkin>> SKINS = ByteBufCodecs.map(
            size -> new HashMap<>(), ResourceLocation.STREAM_CODEC, ByteBufCodecs.fromCodec(WindowSkin.CODEC));

    public static final StreamCodec<ByteBuf, WindowSkinsPayload> STREAM_CODEC =
            SKINS.map(WindowSkinsPayload::new, WindowSkinsPayload::skins);

    public WindowSkinsPayload {
        skins = Map.copyOf(skins);
    }

    @Override
    public Type<WindowSkinsPayload> type() {
        return TYPE;
    }
}
