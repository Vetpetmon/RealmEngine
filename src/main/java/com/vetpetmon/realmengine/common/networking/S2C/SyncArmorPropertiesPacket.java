package com.vetpetmon.realmengine.common.networking.S2C;

import com.vetpetmon.realmengine.RealmEngine;
import com.vetpetmon.realmengine.common.armor.ArmorPropertiesReloadListener;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

public class SyncArmorPropertiesPacket {
    private final Map<String, Map<String, ArmorPropertiesReloadListener.ArmorProperties>> data;

    public SyncArmorPropertiesPacket(Map<String, Map<String, ArmorPropertiesReloadListener.ArmorProperties>> source) {
        this.data = new HashMap<>();
        source.forEach((namespace, properties) -> this.data.put(namespace, new HashMap<>(properties)));
    }

    public static void encode(SyncArmorPropertiesPacket packet, FriendlyByteBuf buf) {
        buf.writeInt(packet.data.size());
        for (var namespace : packet.data.entrySet()) {
            buf.writeUtf(namespace.getKey());
            buf.writeInt(namespace.getValue().size());
            for (ArmorPropertiesReloadListener.ArmorProperties properties : namespace.getValue().values())
                buf.writeWithCodec(NbtOps.INSTANCE, ArmorPropertiesReloadListener.ArmorProperties.CODEC, properties);
        }
    }

    public static SyncArmorPropertiesPacket decode(FriendlyByteBuf buf) {
        Map<String, Map<String, ArmorPropertiesReloadListener.ArmorProperties>> data = new HashMap<>();
        int namespaceCount = buf.readInt();
        for (int i = 0; i < namespaceCount; i++) {
            String namespace = buf.readUtf();
            int propertyCount = buf.readInt();
            Map<String, ArmorPropertiesReloadListener.ArmorProperties> properties = new ConcurrentHashMap<>();
            for (int j = 0; j < propertyCount; j++) {
                ArmorPropertiesReloadListener.ArmorProperties decoded = buf.readWithCodec(NbtOps.INSTANCE, ArmorPropertiesReloadListener.ArmorProperties.CODEC);
                properties.put(decoded.id(), decoded);
            }
            data.put(namespace, properties);
        }
        return new SyncArmorPropertiesPacket(data);
    }

    public static void handle(SyncArmorPropertiesPacket packet, Supplier<NetworkEvent.Context> contextSupplier) {
        NetworkEvent.Context context = contextSupplier.get();
        context.enqueueWork(() -> {
            if (context.getDirection().getReceptionSide().isClient()) {
                ArmorPropertiesReloadListener.ARMOR_PROPERTIES.clear();
                packet.data.forEach((namespace, properties) -> ArmorPropertiesReloadListener.ARMOR_PROPERTIES.put(namespace, new ConcurrentHashMap<>(properties)));
                int propertyCount = packet.data.values().stream().mapToInt(Map::size).sum();
                RealmEngine.LOGGER.info("Synced armor properties data from server: {} entries", propertyCount);
            }
        });
        context.setPacketHandled(true);
    }
}
