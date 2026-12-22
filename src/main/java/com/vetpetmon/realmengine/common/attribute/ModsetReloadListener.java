package com.vetpetmon.realmengine.common.attribute;

import com.google.gson.*;
import com.mojang.serialization.Codec;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.vetpetmon.realmengine.RealmEngine;
import com.vetpetmon.realmengine.common.networking.S2C.SyncModsetsPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimpleJsonResourceReloadListener;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.server.ServerLifecycleHooks;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

public class ModsetReloadListener extends SimpleJsonResourceReloadListener {

    // Global storage: namespace -> modset_id -> Modset
    public static final Map<String, Map<String, Modset>> MODSETS = new ConcurrentHashMap<>();

    public ModsetReloadListener() {
        super(new GsonBuilder().create(), "modsets");
    }

    public record ModifierDefinition(String name, String attributeName, double valueMin, double valueMax, String modifierOperation) {
        public static final Codec<ModifierDefinition> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.STRING.fieldOf("name").forGetter(ModifierDefinition::name),
                Codec.STRING.fieldOf("attribute_name").forGetter(ModifierDefinition::attributeName),
                Codec.DOUBLE.optionalFieldOf("min_value",0.0).forGetter(ModifierDefinition::valueMin),
                Codec.DOUBLE.optionalFieldOf("max_value",1.0).forGetter(ModifierDefinition::valueMax),
                Codec.STRING.optionalFieldOf("modifier_operation","addition").forGetter(ModifierDefinition::modifierOperation)
        ).apply(instance, ModifierDefinition::new));

        public AttributeModifier.Operation getOperation() {
            return switch (modifierOperation.toLowerCase()) {
                case "addition" -> AttributeModifier.Operation.ADDITION;
                case "multiply_base" -> AttributeModifier.Operation.MULTIPLY_BASE;
                case "multiply_total" -> AttributeModifier.Operation.MULTIPLY_TOTAL;
                default -> throw new IllegalArgumentException("Unknown modifier operation: " + modifierOperation);
            };
        }
        /**
         * Create a RealmfallAttributeMod with a random value between min and max.
         * Uses suppliers so the value is captured at creation time but UUID/name are stable.
         */
        public RealmEngineAttributeMod createRandomMod() {
            double randomValue = randomDoubleInRange(valueMin, valueMax);

            // Create suppliers that return consistent values
            Supplier<UUID> uuidSupplier = () -> java.util.UUID.nameUUIDFromBytes((name + ":" + attributeName).getBytes());
            Supplier<String> nameSupplier = () -> name;
            Supplier<Double> valueSupplier = () -> randomValue;

            // Create the appropriate modifier type based on operation
            return switch (getOperation()) {
                case MULTIPLY_BASE -> RealmEngineAttributeMod.createMultiplierModByAttributeName(attributeName, uuidSupplier, nameSupplier, valueSupplier);
                case MULTIPLY_TOTAL -> RealmEngineAttributeMod.createTotalMultiplierModByAttributeName(attributeName, uuidSupplier, nameSupplier, valueSupplier);
                default -> RealmEngineAttributeMod.createFixedModByAttributeName(attributeName, uuidSupplier, nameSupplier, valueSupplier);
            };
        }
        /**
         * Generate a random double within the specified range
         */
        private static double randomDoubleInRange(double min, double max) {return min + (Math.random() * (max - min));}
    }
    public record Modset(String id, RealmEngine.Weekday boostedStatDay, double boostedStatRate, List<ModifierDefinition> modifiers) {
        public static Codec<Modset> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.STRING.fieldOf("id").forGetter(Modset::id),
                Codec.STRING.optionalFieldOf("boosted_stat_day", RealmEngine.Weekday.NONE.name()).forGetter(modset -> modset.boostedStatDay.name()),
                Codec.DOUBLE.optionalFieldOf("boosted_stat_rate", 1.0).forGetter(Modset::boostedStatRate),
                Codec.list(ModifierDefinition.CODEC).fieldOf("modifiers").forGetter(Modset::modifiers)
        ).apply(instance, (id, boostedStatDayStr, boostedStatRate, modifiers) -> {
            RealmEngine.Weekday boostedStatDay;
            try {
                boostedStatDay = RealmEngine.Weekday.valueOf(boostedStatDayStr.toUpperCase());
            } catch (IllegalArgumentException e) {
                boostedStatDay = RealmEngine.Weekday.NONE;
            }
            return new Modset(id, boostedStatDay, boostedStatRate, modifiers);
        }));
        /**
         * Get boosted stat day, defaulting to NONE if null
         */
        public RealmEngine.Weekday getBoostedStatDay() {
            // convert string to enum, defaulting to NONE if invalid
            return boostedStatDay != null ? boostedStatDay : RealmEngine.Weekday.NONE;
        }

        /**
         * Create RealmfallAttributeMod instances with randomized values for all modifiers in this set.
         * Each call will generate new random values within the defined ranges.
         */
        public List<RealmEngineAttributeMod> generateRandomMods() {
            return modifiers.stream()
                    .map(ModifierDefinition::createRandomMod)
                    .toList();
        }
    }

    /**
     * Lookup a modset by ResourceLocation string (e.g., "bisccel:helmet_set")
     */
    public static Modset getModset(String modsetId) {
        if (modsetId == null || modsetId.isEmpty()) return null;
        ResourceLocation rl = ResourceLocation.tryParse(modsetId);
        if (rl == null) return null;
        Map<String, Modset> namespaceMap = MODSETS.get(rl.getNamespace());
        if (namespaceMap == null) return null;
        return namespaceMap.get(rl.getPath());
    }
    /**
     * Clear modsets for a specific namespace & path
     */
    public static void clearEntry(ResourceLocation resourceLocation) {MODSETS.remove(resourceLocation.toString());}


    @Override
    protected void apply(@NotNull Map<ResourceLocation, JsonElement> resourceLocationJsonElementMap, @NotNull ResourceManager resourceManager, @NotNull ProfilerFiller profilerFiller) {
        // Clear existing modsets or prepare for reload
        for (Map.Entry<ResourceLocation, JsonElement> entry : resourceLocationJsonElementMap.entrySet()) {
            ResourceLocation resourceLocation = entry.getKey();
            JsonElement jsonElement = entry.getValue();

            try {
                if (!jsonElement.isJsonObject()) {
                    RealmEngine.LOGGER.warn("Modset file {} is not a valid JSON object, skipping", resourceLocation);
                    continue;
                }

                JsonObject root = jsonElement.getAsJsonObject();

                // Read the modset ID
                String modsetId = root.has("id") ? root.get("id").getAsString() : resourceLocation.getPath();

                // Check for "replace" flag - if true, clear existing entry for this modset ID before loading new one
                boolean replace = root.has("replace") && root.get("replace").isJsonPrimitive() && root.get("replace").getAsBoolean();

                String namespace = resourceLocation.getNamespace();
                if (replace) clearEntry(resourceLocation); // used to override existing data with same ID across multiple files

                // Deserialize the modset using Codec
                var parsedResult = Modset.CODEC.parse(JsonOps.INSTANCE, root).result();
                if (parsedResult.isEmpty()) {
                    RealmEngine.LOGGER.error("Error parsing modset {}: failed to decode, skipped", resourceLocation);
                    continue;
                }
                Modset modset = parsedResult.get();

                // Store the modset
                Map<String, Modset> namespaceMap = MODSETS.computeIfAbsent(namespace, k -> new ConcurrentHashMap<>());
                namespaceMap.put(modsetId, modset);

                RealmEngine.LOGGER.debug("Loaded modset '{}' with {} modifiers from {}", modsetId, modset.modifiers().size(), resourceLocation);

            }
            catch (Exception ex) {RealmEngine.LOGGER.error("Failed to parse modset from {}: {}", resourceLocation, ex.getMessage(), ex);}
        }

        // After all modsets are loaded, sync to all connected clients
        syncToAllPlayers();
    }

    /**
     * Sync modset data to all connected players
     */
    private void syncToAllPlayers() {
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server != null) {
            for (ServerPlayer player : server.getPlayerList().getPlayers())
                RealmEngine.PACKET_HANDLER.send(PacketDistributor.PLAYER.with(() -> player), new SyncModsetsPacket(MODSETS));
            RealmEngine.LOGGER.info("Synced modsets to {} connected players", server.getPlayerList().getPlayerCount());
        }
    }
}
