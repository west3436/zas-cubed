package io.github.west3436.zas.compat.pneumaticcraft.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import io.github.west3436.zas.compat.pneumaticcraft.PncLeaks;
import me.desht.pneumaticcraft.api.tileentity.IAirHandlerMachine;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Counts the air a machine air handler leaks (COMPAT-012): what it holds before PneumaticCraft's own
 * leak less what it holds after. Named as text, since the class isn't in PneumaticCraft's API.
 */
@Mixin(targets = "me.desht.pneumaticcraft.common.capabilities.MachineAirHandler", remap = false)
abstract class LeakMixin {
    @WrapMethod(method = "handleAirLeak")
    private void zas$countTheLeak(BlockEntity owner, Direction side, Operation<Void> leak) {
        IAirHandlerMachine handler = (IAirHandlerMachine) this;
        int before = handler.getAir();
        leak.call(owner, side);
        PncLeaks.leaked(owner, side, before - handler.getAir());
    }
}
