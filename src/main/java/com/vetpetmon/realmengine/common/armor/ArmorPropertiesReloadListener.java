package com.vetpetmon.realmengine.common.armor;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.Codec;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.vetpetmon.realmengine.RealmEngine;
import com.vetpetmon.realmengine.common.attribute.RealmEngineAttributeMod;
import com.vetpetmon.realmengine.common.networking.S2C.SyncArmorPropertiesPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimpleJsonResourceReloadListener;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.Item;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.server.ServerLifecycleHooks;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

public class ArmorPropertiesReloadListener extends SimpleJsonResourceReloadListener {
    public static final String ARMOR_PROPERTIES_RESOURCE_FOLDER = "armor_properties";
    public static final Map<String, Map<String, ArmorProperties>> ARMOR_PROPERTIES = new ConcurrentHashMap<>();

    public enum SlotName {
        HEAD, CHEST, LEGS, BOOTS;

        public static SlotName fromEquipmentSlot(EquipmentSlot slot) {
            return switch (slot) {
                case HEAD -> HEAD;
                case CHEST -> CHEST;
                case LEGS -> LEGS;
                case FEET -> BOOTS;
                default -> null;
            };
        }
    }

    public record ArmorItemEntry(String itemId, String modsetId) {}

    public record AttributeModifierData(
            String name,
            String attributeName,
            double value,
            String modifierOperation
    ) {
        public static final Codec<AttributeModifierData> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.STRING.optionalFieldOf("name", "").forGetter(AttributeModifierData::name),
                Codec.STRING.fieldOf("attribute_name").forGetter(AttributeModifierData::attributeName),
                Codec.DOUBLE.optionalFieldOf("value", 0.0).forGetter(AttributeModifierData::value),
                Codec.STRING.optionalFieldOf("modifier_operation", "addition").forGetter(AttributeModifierData::modifierOperation)
        ).apply(instance, AttributeModifierData::new));
    }

    public record ApplicableArmorMod(
            String id,
            boolean optional,
            List<SlotName> slots,
            List<AttributeModifierData> modEffects
    ) {
        public Item getModItem() {
            ResourceLocation location = ResourceLocation.tryParse(id);
            return location == null ? null : ForgeRegistries.ITEMS.getValue(location);
        }

        public String getItemID() {
            return id;
        }

        public List<Item> getApplicableItems() {return List.of();}

        public Map<String, RealmEngineAttributeMod> getModEffects() {
            return buildEffectMap(modEffects, optional);
        }
    }

    public record SetEffect(String name, String attributeName, double value, String modifierOperation) {
        public static final Codec<SetEffect> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.STRING.fieldOf("name").forGetter(SetEffect::name),
                Codec.STRING.fieldOf("attribute_name").forGetter(SetEffect::attributeName),
                Codec.DOUBLE.optionalFieldOf("value", 0.0).forGetter(SetEffect::value),
                Codec.STRING.optionalFieldOf("modifier_operation", "addition").forGetter(SetEffect::modifierOperation)
        ).apply(instance, SetEffect::new));

        public AttributeModifierData modifier() {
            return new AttributeModifierData(name, attributeName, value, modifierOperation);
        }

        public Map<String, RealmEngineAttributeMod> getAttributeModifiers() {
            AttributeModifierData modifier = modifier();
            RealmEngineAttributeMod mod = createAttributeModifier(modifier, false);
            return mod == null ? Map.of() : Map.of(modifier.attributeName(), mod);
        }
    }

    public record ArmorProperties(
            String id,
            boolean optional,
            List<ArmorItemEntry> armorItems,
            int randomModCount,
            List<ApplicableArmorMod> applicableMods,
            List<SetEffect> setEffects,
            boolean replace
    ) {
        private static final Codec<ArmorItemEntry> ARMOR_ITEM_CODEC =
                RecordCodecBuilder.create(instance -> instance.group(
                        Codec.STRING.fieldOf("item_id").forGetter(ArmorItemEntry::itemId),
                        Codec.STRING.optionalFieldOf("modset", "").forGetter(ArmorItemEntry::modsetId)
                ).apply(instance, ArmorItemEntry::new));

        private static final Codec<ApplicableArmorMod> APPLICABLE_MOD_CODEC =
                RecordCodecBuilder.create(instance -> instance.group(
                        Codec.STRING.fieldOf("id").forGetter(ApplicableArmorMod::id),
                        Codec.BOOL.optionalFieldOf("optional", false).forGetter(ApplicableArmorMod::optional),
                        Codec.STRING.listOf()
                                .xmap(
                                        strings -> {
                                            List<SlotName> slots = new ArrayList<>();
                                            for (String string : strings) {
                                                try {slots.add(SlotName.valueOf(string.toUpperCase()));}
                                                catch (IllegalArgumentException ignored) {}
                                            }
                                            return slots;
                                        },
                                        slots -> {
                                            List<String> strings = new ArrayList<>();
                                            for (SlotName slot : slots) strings.add(slot.name());
                                            return strings;
                                        }
                                )
                                .optionalFieldOf("slots", List.of())
                                .forGetter(ApplicableArmorMod::slots),
                        Codec.list(AttributeModifierData.CODEC)
                                .optionalFieldOf("mod_effects", List.of())
                                .forGetter(ApplicableArmorMod::modEffects)
                ).apply(instance, ApplicableArmorMod::new));

        public static final Codec<ArmorProperties> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.STRING.fieldOf("id").forGetter(ArmorProperties::id),
                Codec.BOOL.optionalFieldOf("optional", true).forGetter(ArmorProperties::optional),
                Codec.list(ARMOR_ITEM_CODEC).fieldOf("armor_items").forGetter(ArmorProperties::armorItems),
                Codec.INT.optionalFieldOf("random_mod_count", 1).forGetter(ArmorProperties::randomModCount),
                Codec.list(APPLICABLE_MOD_CODEC).optionalFieldOf("applicable_armor_mods", List.of()).forGetter(ArmorProperties::applicableMods),
                Codec.list(SetEffect.CODEC).optionalFieldOf("set_effects", List.of()).forGetter(ArmorProperties::setEffects),
                Codec.BOOL.optionalFieldOf("replace", false).forGetter(ArmorProperties::replace)
        ).apply(instance, ArmorProperties::new));

        public List<Item> getArmorItems() {
            List<Item> items = new ArrayList<>();
            for (ArmorItemEntry entry : armorItems) {
                ResourceLocation location = ResourceLocation.tryParse(entry.itemId());
                if (location != null) {
                    Item item = ForgeRegistries.ITEMS.getValue(location);
                    if (item != null) items.add(item);
                }
            }
            return items;
        }

        public List<ArmorItemEntry> armorItemEntries() {
            return armorItems;
        }

        public boolean hasFullSet(List<Item> equippedArmorItems) {
            if (equippedArmorItems == null || equippedArmorItems.isEmpty()) return false;
            for (Item item : getArmorItems()) if (!equippedArmorItems.contains(item)) return false;
            return true;
        }

        public String getModsetIdForItem(Item item) {
            ResourceLocation key = ForgeRegistries.ITEMS.getKey(item);
            if (key == null) return null;
            for (ArmorItemEntry entry : armorItems) if (key.toString().equals(entry.itemId())) return entry.modsetId();
            return null;
        }

        public boolean isModApplicable(Item modItem) {
            ResourceLocation key = ForgeRegistries.ITEMS.getKey(modItem);
            if (key == null) return false;
            for (ApplicableArmorMod mod : applicableMods) if (key.toString().equals(mod.id())) return true;
            return false;
        }

        public Map<String, SetEffect> getSetEffects() {
            Map<String, SetEffect> effects = new ConcurrentHashMap<>();
            for (SetEffect effect : setEffects) effects.put(effect.name(), effect);
            return effects;
        }

        public void addSetEffect(String name, SetEffect effect) {setEffects.add(effect);}
    }

    public ArmorPropertiesReloadListener() {
        super(new GsonBuilder().create(), ARMOR_PROPERTIES_RESOURCE_FOLDER);
    }

    @Override
    protected void apply(Map<ResourceLocation, JsonElement> resources, @NotNull ResourceManager resourceManager, @NotNull ProfilerFiller profiler) {
        for (Map.Entry<ResourceLocation, JsonElement> entry : resources.entrySet()) {
            ResourceLocation location = entry.getKey();
            try {
                JsonElement json = entry.getValue().deepCopy();
                if (json.isJsonObject()) {
                    JsonObject root = json.getAsJsonObject();
                    if (root.has("armor_items") && root.get("armor_items").isJsonArray()) {
                        var armorArray = root.getAsJsonArray("armor_items");
                        for (int i = 0; i < armorArray.size(); i++) {
                            JsonElement armorElement = armorArray.get(i);
                            if (armorElement.isJsonPrimitive()) {
                                JsonObject armorObject = new JsonObject();
                                armorObject.addProperty("item_id", armorElement.getAsString());
                                armorArray.set(i, armorObject);
                            }
                        }
                    }
                    if (root.has("applicable_armor_mods") && root.get("applicable_armor_mods").isJsonArray()) {
                        var modArray = root.getAsJsonArray("applicable_armor_mods");
                        for (int i = 0; i < modArray.size(); i++) {
                            JsonElement modElement = modArray.get(i);
                            if (!modElement.isJsonObject()) {
                                if (modElement.isJsonPrimitive()) {
                                    JsonObject modObject = new JsonObject();
                                    modObject.addProperty("id", modElement.getAsString());
                                    modArray.set(i, modObject);
                                }
                                continue;
                            }
                            JsonObject modObject = modElement.getAsJsonObject();
                            if (!modObject.has("mod_effects") && modObject.has("mod_effects:"))
                                modObject.add("mod_effects", modObject.remove("mod_effects:"));
                        }
                    }
                }
                var parsed = ArmorProperties.CODEC.parse(JsonOps.INSTANCE, json);
                if (parsed.result().isEmpty()) {
                    RealmEngine.LOGGER.error("Error parsing armor properties {}: {}", location, parsed.error().orElseThrow().message());
                    continue;
                }

                ArmorProperties properties = parsed.result().orElseThrow();
                if (properties.replace()) ARMOR_PROPERTIES.put(location.getNamespace(), new ConcurrentHashMap<>());
                ARMOR_PROPERTIES.computeIfAbsent(location.getNamespace(), key -> new ConcurrentHashMap<>()).put(properties.id(), properties);

                RealmEngine.LOGGER.debug(
                        "Loaded armor properties '{}' with {} armor items, {} applicable mods, and {} set effects from {}",
                        properties.id(), properties.armorItems().size(), properties.applicableMods().size(),
                        properties.setEffects().size(), location
                );
            }
            catch (Exception exception) {RealmEngine.LOGGER.error("Failed to parse armor properties from {}: {}", location, exception.getMessage());}
        }

        // After all armor properties are loaded, sync to all connected clients. Preserves hotswapping
        syncToAllPlayers();
    }

    static Map<String, RealmEngineAttributeMod> buildEffectMap(List<AttributeModifierData> effects, boolean optional) {
        if (effects == null || effects.isEmpty()) return Map.of();
        Map<String, RealmEngineAttributeMod> result = new ConcurrentHashMap<>();
        for (AttributeModifierData effect : effects) {
            RealmEngineAttributeMod mod = createAttributeModifier(effect, optional);
            if (mod != null) {
                String name = effect.name().isBlank() ? mod.getModiName() : effect.name();
                result.put(name, mod);
            }
        }
        return result;
    }

    static RealmEngineAttributeMod createAttributeModifier(AttributeModifierData effect, boolean optional) {
        if (effect == null || effect.attributeName() == null || effect.attributeName().isBlank()) return null;
        String attributeName = normalizeAttributeName(effect.attributeName());
        if (RealmEngineAttributeMod.getAttributeFromString(attributeName) == null) {
            if (!optional) RealmEngine.LOGGER.error("Unknown attribute '{}' for armor properties", effect.attributeName());
            return null;
        }

        String effectName = effect.name().isBlank() ? "mod_" + attributeName : effect.name();
        Supplier<UUID> uuidSupplier = () -> UUID.nameUUIDFromBytes((effectName + ":" + attributeName).getBytes());
        Supplier<String> nameSupplier = () -> effectName;
        Supplier<Double> valueSupplier = effect::value;
        String operation = effect.modifierOperation().toLowerCase();

        if (operation.contains("multiply") && operation.contains("base"))
            return RealmEngineAttributeMod.createMultiplierModByAttributeName(attributeName, uuidSupplier, nameSupplier, valueSupplier);
        if (operation.contains("multiply") && (operation.contains("total") || operation.contains("overall")))
            return RealmEngineAttributeMod.createTotalMultiplierModByAttributeName(attributeName, uuidSupplier, nameSupplier, valueSupplier);
        return RealmEngineAttributeMod.createFixedModByAttributeName(attributeName, uuidSupplier, nameSupplier, valueSupplier);
    }

    private static String normalizeAttributeName(String attributeName) {
        if (RealmEngineAttributeMod.getAttributeFromString(attributeName) != null) return attributeName;

        // Try common toughness alias: replace "toughness" with "armor_toughness" common mistake.
        if (attributeName.contains("toughness") && !attributeName.contains("armor_toughness")) {
            String candidate = attributeName.replace("toughness", "armor_toughness");
            if (RealmEngineAttributeMod.getAttributeFromString(candidate) != null) return candidate;
        }

        // If no namespace provided, try adding minecraft: prefix
        if (!attributeName.contains(":")) {
            String candidate = "minecraft:" + attributeName;
            if (RealmEngineAttributeMod.getAttributeFromString(candidate) != null) return candidate;
            if (attributeName.contains("toughness")) {
                String candidate2 = "minecraft:" + attributeName.replace("toughness", "armor_toughness");
                if (RealmEngineAttributeMod.getAttributeFromString(candidate2) != null) return candidate2;
            }
        }
        return attributeName;
    }

    /**
     * Sync armor properties data to all connected players
     */
    private void syncToAllPlayers() {
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server != null) {
            for (ServerPlayer player : server.getPlayerList().getPlayers())
                RealmEngine.PACKET_HANDLER.send(PacketDistributor.PLAYER.with(() -> player), new SyncArmorPropertiesPacket(ARMOR_PROPERTIES));
            RealmEngine.LOGGER.info("Synced armor properties to {} connected players", server.getPlayerList().getPlayerCount());
        }
    }
}
