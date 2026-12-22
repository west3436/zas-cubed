package io.github.west3436.zas.example;

import io.github.west3436.zas.api.life.ExtraSlotKind;
import io.github.west3436.zas.api.life.ExtraSlots;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.items.ItemStackHandler;

/**
 * An equipment slot of the addon's own, on an entity's back, which ZAS³ can't see by itself: an {@link
 * ExampleLifeSupport.OxygenTank} in it is breathed from (LIFE-028). The slot is a data attachment, saved
 * with the entity. How an item gets into it, such as by a screen, is ordinary modding and isn't shown.
 * Without ZAS³ nothing asks what it holds.
 */
public final class BackSlot {
    /** The provider's id. */
    public static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath(ExampleAddonMod.MOD_ID, "back");

    private BackSlot() {}

    static void register() {
        ExtraSlots.register(ID, (entity, visitor) -> {
            // The stack in the slot, not a copy: a tank breathed from changes it.
            ItemStackHandler slot = entity.getExistingDataOrNull(ExampleContent.BACK_SLOT);
            if (slot != null) {
                visitor.visit(slot.getStackInSlot(0), ExtraSlotKind.OTHER);
            }
        });
    }

    /** Puts an item on an entity's back, in place of what was there. */
    public static void set(LivingEntity entity, ItemStack stack) {
        entity.getData(ExampleContent.BACK_SLOT).setStackInSlot(0, stack);
    }
}
