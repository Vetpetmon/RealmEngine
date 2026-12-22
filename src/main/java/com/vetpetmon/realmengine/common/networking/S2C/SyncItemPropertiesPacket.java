package com.vetpetmon.realmengine.common.networking.S2C;

import com.vetpetmon.realmengine.RealmEngine;
import com.vetpetmon.realmengine.common.item.ItemPropertiesReloadListener;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.nbt.NbtOps;
import net.minecraftforge.network.NetworkEvent;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Packet to sync item properties data from server to client.
 */
public class SyncItemPropertiesPacket {

    private final Map<String, Map<String, ItemPropertiesReloadListener.ItemProperties>> propsData = new ConcurrentHashMap<>();

    public SyncItemPropertiesPacket(Map<String, Map<String, ItemPropertiesReloadListener.ItemProperties>> sourceData) {
        for (var namespaceEntry : sourceData.entrySet()) {
            propsData.put(namespaceEntry.getKey(), new ConcurrentHashMap<>(namespaceEntry.getValue()));
        }
    }

    private SyncItemPropertiesPacket() {
    }

    public static void encode(SyncItemPropertiesPacket pkt, FriendlyByteBuf buf) {
        buf.writeInt(pkt.propsData.size());
        for (var namespaceEntry : pkt.propsData.entrySet()) {
            buf.writeUtf(namespaceEntry.getKey());
            Map<String, ItemPropertiesReloadListener.ItemProperties> propsMap = namespaceEntry.getValue();
            buf.writeInt(propsMap.size());
            for (ItemPropertiesReloadListener.ItemProperties codec : propsMap.values()) buf.writeWithCodec(NbtOps.INSTANCE, ItemPropertiesReloadListener.ItemProperties.CODEC, codec);
        }
    }

    public static SyncItemPropertiesPacket decode(FriendlyByteBuf buf) {
        SyncItemPropertiesPacket packet = new SyncItemPropertiesPacket();
        int namespaceCount = buf.readInt();
        for (int i = 0; i < namespaceCount; i++) {
            String namespace = buf.readUtf();
            int propsCount = buf.readInt();
            Map<String, ItemPropertiesReloadListener.ItemProperties> propsMap = new ConcurrentHashMap<>();
            for (int j = 0; j < propsCount; j++) {
                ItemPropertiesReloadListener.ItemProperties codec = buf.readWithCodec(NbtOps.INSTANCE, ItemPropertiesReloadListener.ItemProperties.CODEC);
                propsMap.put(codec.id(), codec);
            }
            packet.propsData.put(namespace, propsMap);
        }
        return packet;
    }

    public static void handle(SyncItemPropertiesPacket pkt, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> {
            if (ctx.getDirection().getReceptionSide().isClient()) {
                ItemPropertiesReloadListener.ITEM_PROPERTIES.clear();
                int entryCount = 0;
                for (var namespaceEntry : pkt.propsData.entrySet()) {
                    Map<String, ItemPropertiesReloadListener.ItemProperties> clientPropsMap = new ConcurrentHashMap<>(namespaceEntry.getValue());
                    entryCount += clientPropsMap.size();
                    ItemPropertiesReloadListener.ITEM_PROPERTIES.put(namespaceEntry.getKey(), clientPropsMap);
                }
                RealmEngine.LOGGER.info("Synced item properties data from server: {} entries", entryCount);
            }
        });
        ctx.setPacketHandled(true);
    }
}