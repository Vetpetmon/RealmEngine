package com.vetpetmon.realmengine.common.item;

import com.google.gson.*;
import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Codec;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.vetpetmon.realmengine.RealmEngine;
import com.vetpetmon.realmengine.common.networking.SyncItemPropertiesPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimpleJsonResourceReloadListener;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.Item;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.server.ServerLifecycleHooks;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import static com.vetpetmon.realmengine.common.item.ItemPropertiesData.ITEM_PROPERTIES;

/**
 * Loads Item Property JSON files from the following path:
 * <pre>
 * {@code
 *     data/[modid]/item_properties/*.json
 * }
 * </pre>
 * Used by the random gear modifiers generator.
 */
public class ItemPropertiesReloadListener extends SimpleJsonResourceReloadListener {
    /**
     * Codec for packets and more that use ItemProperties.
     * <br>
     * Refer to Item Properties in random gear modifier documentation for syntax.
     */
    public record ItemPropertiesCodec(String id, boolean optional, List<Pair<String, String>> items, int randomModCount, boolean replace) {
        private static final Codec<Pair<String,String>> ITEM_PAIR = RecordCodecBuilder.create((instance) -> instance.group(
                Codec.STRING.fieldOf("item_id").forGetter(Pair::getFirst),
                Codec.STRING.fieldOf("modset").forGetter(Pair::getSecond)
        ).apply(instance, Pair::of));
        public static final Codec<ItemPropertiesCodec> CODEC = RecordCodecBuilder.create((instance) -> instance.group(
                Codec.STRING.fieldOf("id").forGetter(ItemPropertiesCodec::id), // good practice: should be same as filename.
                Codec.BOOL.optionalFieldOf("optional", true).forGetter(ItemPropertiesCodec::optional), // If error logging is wanted or not.
                // True by default but set to false if error messages about missing or wrong ids is important.
                Codec.list(ITEM_PAIR).fieldOf("items").forGetter(ItemPropertiesCodec::items), // List of items and their modsets to pull from.
                // Note: if an item_id resolves to an ArmorItem it will be rejected, PLEASE use ArmorProperties instead. thank you.
                Codec.INT.optionalFieldOf("random_mod_count", 1).forGetter(ItemPropertiesCodec::randomModCount), // Number of modifiers to add onto the item(s) defined above.
                // NEW: defaults to 1. Always assume it will default to 1 if not specified. This used to be 0 but what's the point of the object then?
                Codec.BOOL.optionalFieldOf("replace", false).forGetter(ItemPropertiesCodec::replace) // Replace existing lists instead of adding onto them.
                // Override with true to override a mod. NEVER use this in your mod's core datapack ever, only as datapacks manually added to the world save.
                // i will be very sad if you do the former.
        ).apply(instance, ItemPropertiesCodec::new));
    }


    // String identifier for item properties in datapacks
    public static final String ITEM_PROPERTIES_RESOURCE_FOLDER = "item_properties";

    public ItemPropertiesReloadListener() {super(new GsonBuilder().create(), ITEM_PROPERTIES_RESOURCE_FOLDER);}

    @Override
    protected void apply(Map<ResourceLocation, JsonElement> objectIn, @NotNull ResourceManager resourceManager, @NotNull ProfilerFiller profiler) {
        for (Map.Entry<ResourceLocation, JsonElement> entry : objectIn.entrySet()) {
            ResourceLocation rl = entry.getKey();
            try {
                JsonElement json = entry.getValue();
                var parsed = ItemPropertiesCodec.CODEC.parse(JsonOps.INSTANCE, json).result();
                if (parsed.isEmpty()) {
                    RealmEngine.LOGGER.error("Error parsing item properties {}: failed to decode, skipped", rl); continue;
                }
                ItemPropertiesCodec itemPropertiesCodec = parsed.get();
                String id = itemPropertiesCodec.id();

                ItemPropertiesData.ItemProperties props = new ItemPropertiesData.ItemProperties(id);
                props.randomModCount = itemPropertiesCodec.randomModCount();

                // Convert list of pairs to list of ItemEntry objects
                List<ItemPropertiesData.ItemEntry> itemEntries = new ArrayList<>();
                for (Pair<String, String> pair : itemPropertiesCodec.items()) {
                    String itemId = pair.getFirst(), modsetId = pair.getSecond();
                    // Validate item ids. worry about modset ids laterrrr
                    ResourceLocation itemRl = ResourceLocation.tryParse(itemId);
                    if (itemRl != null) {
                        Item item = ForgeRegistries.ITEMS.getValue(itemRl); // Check if the item exists in the registry
                        if (item != null) {
                            if (item instanceof ArmorItem) {
                                RealmEngine.LOGGER.warn("ItemProperties: armor item '{}' is not allowed in {}; skipping, please use armor properties instead", itemId, rl); continue;
                            }
                            props.items.add(item);
                            itemEntries.add(new ItemPropertiesData.ItemEntry(item, modsetId));
                        } else if (!itemPropertiesCodec.optional()) RealmEngine.LOGGER.error("ItemProperties: unknown item '{}' in {}", itemId, rl);
                    }
                }
                props.itemEntries = itemEntries;

                if (itemPropertiesCodec.replace()) ITEM_PROPERTIES.put(rl.getNamespace(), new ConcurrentHashMap<>());                 // Store into newItemProperties under the namespace (mod id)
                ITEM_PROPERTIES.computeIfAbsent(rl.getNamespace(), k -> new ConcurrentHashMap<>()).put(props.id, props);
            } catch (Exception ex) {
                RealmEngine.LOGGER.error("Failed to parse item properties from {}: {}", entry.getKey(), ex.getMessage());
            }
        }
        syncToAllPlayers(); // Resync item properties to all connected players after reloading, important if we want these to be hotswappable.
    }

    /**
     * Sync item properties data to all connected players
     */
    private void syncToAllPlayers() {
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server != null) {
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                RealmEngine.PACKET_HANDLER.send(
                        PacketDistributor.PLAYER.with(() -> player),
                        new SyncItemPropertiesPacket(ITEM_PROPERTIES)
                );
            }
            RealmEngine.LOGGER.info("Synced item properties to {} connected players", server.getPlayerList().getPlayerCount());
        }
    }
}

