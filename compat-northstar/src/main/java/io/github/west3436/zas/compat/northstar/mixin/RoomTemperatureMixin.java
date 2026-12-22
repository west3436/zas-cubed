package io.github.west3436.zas.compat.northstar.mixin;

import com.lightning.northstar.world.temperature.NorthstarTemperature;
import io.github.west3436.zas.compat.northstar.ZoneClimate;
import java.util.Set;
import net.minecraft.core.Vec3i;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Has a zone alone say how warm it is (SPACE-011). Northstar averages all its regulators that cover a
 * spot, and the zones are one of them, so a temperature regulator in a room would halve the
 * difference between the room and itself. Where a zone answers, its temperature is now the answer;
 * elsewhere a regulator works as Northstar has it.
 */
@Mixin(value = NorthstarTemperature.class, remap = false)
abstract class RoomTemperatureMixin {
    @Shadow
    @Final
    private Set<NorthstarTemperature.Provider> providers;

    @Inject(method = "getTemperature(Lnet/minecraft/core/Vec3i;Z)F", at = @At("HEAD"), cancellable = true)
    private void zas$theRoomsAtBlock(Vec3i pos, boolean orPlanets, CallbackInfoReturnable<Float> cir) {
        ZoneClimate zones = ZoneClimate.amongOthers(providers);
        if (zones != null && zones.isSealed(pos)) {
            cir.setReturnValue(zones.getTemperature());
        }
    }

    @Inject(method = "getTemperatureDirect", at = @At("HEAD"), cancellable = true)
    private void zas$theRoomsAtPoint(Vec3 pos, boolean orPlanets, CallbackInfoReturnable<Float> cir) {
        ZoneClimate zones = ZoneClimate.amongOthers(providers);
        if (zones != null && zones.isSealed(pos)) {
            cir.setReturnValue(zones.getTemperature());
        }
    }
}
