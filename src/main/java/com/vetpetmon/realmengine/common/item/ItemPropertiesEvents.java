package com.vetpetmon.realmengine.common.item;

import com.vetpetmon.realmengine.common.armor.ArmorModUtils;
import com.vetpetmon.realmengine.common.armor.ArmorPropertiesReloadListener;
import com.vetpetmon.realmengine.common.attribute.IRandomizedGear;
import com.vetpetmon.realmengine.common.attribute.RealmEngineAttributeMod;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.event.ItemAttributeModifierEvent;
import net.minecraftforge.event.entity.living.LivingEquipmentChangeEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.registries.ForgeRegistries;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class ItemPropertiesEvents {

    @SubscribeEvent
    public void applyArmorEffects(LivingEquipmentChangeEvent event) {
        if (!(event.getEntity() instanceof Player player) || player.level().isClientSide) return;

        List<Item> equippedArmorItems = new ArrayList<>();
        for (ItemStack stack : player.getInventory().armor) {
            if (!stack.isEmpty()) equippedArmorItems.add(stack.getItem());
        }

        for (var namespaceMap : ArmorPropertiesReloadListener.ARMOR_PROPERTIES.values()) {
            for (ArmorPropertiesReloadListener.ArmorProperties properties : namespaceMap.values()) {
                boolean hasFullSet = properties.hasFullSet(equippedArmorItems);
                for (var effect : properties.getSetEffects().values()) {
                    for (RealmEngineAttributeMod mod : effect.getAttributeModifiers().values()) {
                        Attribute attribute = mod.getAttribute();
                        if (attribute == null && mod.getAttributeRegistryName() != null) {
                            attribute = RealmEngineAttributeMod.getAttributeFromString(mod.getAttributeRegistryName());
                        }
                        if (attribute == null) continue;

                        AttributeInstance instance = player.getAttribute(attribute);
                        if (instance == null) continue;
                        UUID derived = derivePlayerModifierUUID(mod, player, properties, effect);
                        String derivedName = derivePlayerModifierName(mod, player, properties, effect);

                        if (hasFullSet) {
                            AttributeModifier existing = instance.getModifier(derived);
                            if (existing == null
                                    || Double.compare(existing.getAmount(), mod.getAmount()) != 0
                                    || existing.getOperation() != mod.getOperation()) {
                                instance.removeModifier(derived);
                                instance.addTransientModifier(new AttributeModifier(
                                        derived, derivedName, mod.getAmount(), mod.getOperation()
                                ));
                                try {
                                    mod.onAttributeUpdate(player);
                                } catch (Exception ignored) {}
                            }
                        } else if (instance.getModifier(derived) != null) {
                            instance.removeModifier(derived);
                            try {
                                mod.onAttributeUpdate(player);
                            } catch (Exception ignored) {}
                        }
                    }
                }
            }
        }
    }


    /**
     * Apply individual armor mod effects using ItemAttributeModifierEvent
     * Reads from both:
     * - "gear_mods" NBT tag (randomized modifiers from modsets)
     * - "armor_mods" NBT tag (applied armor mod pieces)
     * This is called by Minecraft when calculating item attributes for equipped armor
     */
    @SubscribeEvent
    public void onItemAttributeModifier(ItemAttributeModifierEvent event) {
        ItemStack stack = event.getItemStack();

        // Only process armor items
        if (!(stack.getItem() instanceof ArmorItem armorItem)) return;

        // Only process if this is the correct slot for this armor piece
        if (event.getSlotType() != armorItem.getEquipmentSlot()) return;

        CompoundTag tag = stack.getTag();
        if (tag == null) return;
        ArmorPropertiesReloadListener.ApplicableArmorMod armorMod = null;
        if (tag.contains("modifiers")) {
            CompoundTag modifiers = tag.getCompound("modifiers");
            if (modifiers.contains("mod_item_id")) {
                armorMod = ArmorModUtils.findArmorModForItem(modifiers.getString("mod_item_id"), armorItem);
            }
        }

        // Apply randomized gear mods if present
        if (tag.contains("gear_mods")) {
            CompoundTag gearMods = tag.getCompound("gear_mods");
            for (String modName : gearMods.getAllKeys()) {
                double amount = gearMods.getDouble(modName);
                Attribute attribute = RealmEngineAttributeMod.getAttributeFromString(modName);
                if (attribute == null) continue;

                // Find the corresponding RealmfallAttributeMod to get operation type
                AttributeModifier.Operation operation = getOperationByName(modName, armorMod);
                UUID uuid = deriveItemModifierUUID(stack, event.getSlotType(), "gear_mods", modName, gearMods);
                event.addModifier(attribute, new AttributeModifier(uuid, "gear_mod_" + modName, amount, operation));
            }
        }

        // Part 2: Apply armor mod piece modifiers from armor_mods (legacy 1.x support)
        if (tag.contains("armor_mods")) {
            CompoundTag armorMods = tag.getCompound("armor_mods");
            for (String modName : armorMods.getAllKeys()) {
                double amount = armorMods.getDouble(modName);
                RealmEngineAttributeMod effectMod = armorMod == null
                        ? null
                        : armorMod.getModEffects().get(modName);
                Attribute attribute = effectMod != null
                        ? effectMod.getAttribute()
                        : RealmEngineAttributeMod.getAttributeFromString(modName);
                if (attribute == null) continue;
                AttributeModifier.Operation operation = effectMod != null
                        ? effectMod.getOperation()
                        : AttributeModifier.Operation.ADDITION;
                UUID uuid = deriveItemModifierUUID(stack, event.getSlotType(), "armor_mods", modName, armorMods);
                event.addModifier(attribute, new AttributeModifier(uuid, "armor_mod_" + modName, amount, operation));
            }
        }
    }

    private static AttributeModifier.Operation getOperationByName(
            String modName,
            ArmorPropertiesReloadListener.ApplicableArmorMod armorMod
    ) {
        if (armorMod != null) {
            RealmEngineAttributeMod mod = armorMod.getModEffects().get(modName);
            if (mod == null) {
                for (RealmEngineAttributeMod effectMod : armorMod.getModEffects().values()) {
                    if (modName.equals(effectMod.getAttributeRegistryName()) || modName.equals(effectMod.getModiName())) {
                        mod = effectMod;
                        break;
                    }
                }
            }
            if (mod != null) return mod.getOperation();
        }
        return AttributeModifier.Operation.ADDITION;
    }

    private static UUID deriveItemModifierUUID(
            ItemStack stack,
            EquipmentSlot slot,
            String category,
            String attributeName,
            CompoundTag modifierData
    ) {
        var itemKey = ForgeRegistries.ITEMS.getKey(stack.getItem());
        String base = (itemKey != null ? itemKey.toString() : stack.getItem().getDescriptionId())
                + "|" + (slot != null ? slot.name() : "NULL")
                + "|" + category
                + "|" + attributeName
                + "|" + (modifierData != null ? modifierData.toString() : "");
        return UUID.nameUUIDFromBytes(base.getBytes(StandardCharsets.UTF_8));
    }

    @SubscribeEvent
    public void gearAttributeMods(ItemAttributeModifierEvent event) {
        ItemStack stack = event.getItemStack();
        if (!(stack.getItem() instanceof IRandomizedGear gear)) return;
        EquipmentSlot slot = event.getSlotType();

        if (stack.getItem() instanceof ArmorItem armorItem) {
            if (slot != null && slot == armorItem.getEquipmentSlot()) {
                for (RealmEngineAttributeMod mod : gear.readModsFromStack(stack)) {
                    if (mod.getAttribute() == null) continue;
                    UUID derived = IRandomizedGear.deriveInstanceUUID(mod, stack, slot);
                    event.addModifier(mod.getAttribute(), new AttributeModifier(
                            derived, IRandomizedGear.deriveInstanceName(mod, stack, slot),
                            mod.getAmount(), mod.getOperation()
                    ));
                }
                for (RealmEngineAttributeMod mod : gear.readArmorModsForArmorItem(armorItem, stack)) {
                    if (mod.getAttribute() == null) continue;
                    UUID derived = IRandomizedGear.deriveInstanceUUID(mod, stack, slot);
                    event.addModifier(mod.getAttribute(), new AttributeModifier(
                            derived, IRandomizedGear.deriveInstanceName(mod, stack, slot),
                            mod.getAmount(), mod.getOperation()
                    ));
                }
            }
            return;
        }

        if (gear.isCurio()) {
            if (event.getSlotType() != null) return;
            for (RealmEngineAttributeMod mod : gear.readModsFromStack(stack)) {
                if (mod.getAttribute() == null) continue;
                UUID derived = IRandomizedGear.deriveInstanceUUID(mod, stack, null);
                event.addModifier(mod.getAttribute(), new AttributeModifier(
                        derived, IRandomizedGear.deriveInstanceName(mod, stack, null),
                        mod.getAmount(), mod.getOperation()
                ));
            }
            return;
        }

        if (slot == null || slot != gear.getGearEquipmentSlot()) return;
        CompoundTag gearMods = stack.getTag() != null && stack.getTag().contains(IRandomizedGear.MODS_TAG)
                ? stack.getTag().getCompound(IRandomizedGear.MODS_TAG)
                : null;
        for (RealmEngineAttributeMod mod : gear.readModsFromStack(stack)) {
            if (mod.getAttribute() == null) continue;
            UUID derived = deriveItemModifierUUID(stack, slot, IRandomizedGear.MODS_TAG, mod.getModiName(), gearMods);
            event.addModifier(mod.getAttribute(), new AttributeModifier(
                    derived, IRandomizedGear.deriveInstanceName(mod, stack, slot),
                    mod.getAmount(), mod.getOperation()
            ));
        }
    }

    private static UUID derivePlayerModifierUUID(
            RealmEngineAttributeMod mod,
            Player player,
            ArmorPropertiesReloadListener.ArmorProperties properties,
            ArmorPropertiesReloadListener.SetEffect effect
    ) {
        String base = player.getUUID() + "|" + mod.getModiId() + "|" + properties.id() + "|" + effect.name();
        return UUID.nameUUIDFromBytes(base.getBytes(StandardCharsets.UTF_8));
    }

    private static String derivePlayerModifierName(
            RealmEngineAttributeMod mod,
            Player player,
            ArmorPropertiesReloadListener.ArmorProperties properties,
            ArmorPropertiesReloadListener.SetEffect effect
    ) {
        return mod.getModiName() + "@" + properties.id() + ":" + effect.name() + "@" + player.getUUID();
    }



}
