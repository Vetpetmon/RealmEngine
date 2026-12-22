package com.vetpetmon.realmengine.common.networking.S2C;

import com.vetpetmon.realmengine.RealmEngine;
import com.vetpetmon.realmengine.common.attribute.ModsetReloadListener;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Packet to sync modset data from server to client.
 * This is needed so that tooltip calculations have access to modset definitions on dedicated servers.
 */
public class SyncModsetsPacket {
    private final Map<String, Map<String, ModsetReloadListener.Modset>> modsetData = new ConcurrentHashMap<>();

    public SyncModsetsPacket(Map<String, Map<String, ModsetReloadListener.Modset>> sourceData) {
        for (var namespaceEntry : sourceData.entrySet())
            modsetData.put(namespaceEntry.getKey(), new ConcurrentHashMap<>(namespaceEntry.getValue()));
    }

    private SyncModsetsPacket(){}

    public static void encode(SyncModsetsPacket pkt, FriendlyByteBuf buf) {
        buf.writeInt(pkt.modsetData.size());
        for (var namespaceEntry : pkt.modsetData.entrySet()) {
            buf.writeUtf(namespaceEntry.getKey());
            Map<String, ModsetReloadListener.Modset> modsetMap = namespaceEntry.getValue();
            buf.writeInt(modsetMap.size());
            for (ModsetReloadListener.Modset modset : modsetMap.values())
                buf.writeWithCodec(NbtOps.INSTANCE, ModsetReloadListener.Modset.CODEC, modset);
        }
    }

    public static SyncModsetsPacket decode(FriendlyByteBuf buf) {
        SyncModsetsPacket packet = new SyncModsetsPacket();
        int namespaceCount = buf.readInt();
        for (int i = 0; i < namespaceCount; i++) {
            String namespace = buf.readUtf();
            int modsetCount = buf.readInt();
            Map<String, ModsetReloadListener.Modset> modsetMap = new ConcurrentHashMap<>();
            for (int j = 0; j < modsetCount; j++) {
                ModsetReloadListener.Modset modset = buf.readWithCodec(NbtOps.INSTANCE, ModsetReloadListener.Modset.CODEC);
                modsetMap.put(modset.id(), modset);
            }
            packet.modsetData.put(namespace, modsetMap);
        }
        return packet;
    }

    public static void handle(SyncModsetsPacket pkt, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> {
            if (ctx.getDirection().getReceptionSide().isClient()) {
                ModsetReloadListener.MODSETS.clear();
                int entryCount = 0;
                for (var namespaceEntry : pkt.modsetData.entrySet()) {
                    String namespace = namespaceEntry.getKey();
                    Map<String, ModsetReloadListener.Modset> modsetMap = new ConcurrentHashMap<>(namespaceEntry.getValue());
                    ModsetReloadListener.MODSETS.put(namespace, modsetMap);
                    entryCount += modsetMap.size();
                }
                RealmEngine.LOGGER.info("Synced modsets data from server: {} entries", entryCount);
            }
        });
        ctx.setPacketHandled(true);
    }
}

