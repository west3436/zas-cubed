package io.github.west3436.zas.atmos.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import io.github.west3436.ss13.client.tgui.Ui;
import io.github.west3436.zas.atmos.client.SkinnedWindows;
import io.github.west3436.zas.atmos.client.SkinnedWindows.Ground;
import io.github.west3436.zas.atmos.window.WindowSkin;
import io.github.west3436.zas.atmos.window.WindowSkin.Part;
import net.minecraft.client.gui.GuiGraphics;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Lets a datapack's {@linkplain WindowSkin window skin} stand in for the TGUI look: SS13 Framework's
 * {@link Ui} draws every device window in code, with no textures and no way to ask for any. Each part a
 * skin has a texture for is drawn with it instead, by {@link SkinnedWindows}, and plain text takes the
 * skin's colours. What a window does, and where, is unchanged.
 *
 * <p>None of these is required. The game may load a newer framework than ZAS³ nests, and if that one
 * draws differently, the windows look as TGUI draws them. {@code UiMixinTest} holds each to the
 * framework ZAS³ is built with.
 */
@Mixin(Ui.class)
abstract class UiMixin {
    @Shadow
    private GuiGraphics g;

    @Unique
    private @Nullable WindowSkin zas$skin;

    @Unique
    private Ground zas$ground;

    @Shadow
    private boolean hovered(int x, int y, int w, int h) {
        throw new AssertionError();
    }

    /** Each frame looks the window's skin up again, so a {@code /reload} shows at once. */
    @Inject(method = "begin", at = @At("TAIL"))
    private void zas$findSkin(CallbackInfo ci) {
        zas$skin = SkinnedWindows.current();
        zas$ground = Ground.WINDOW;
    }

    // ---- The window and its parts -----------------------------------------------------------

    /** The window's gradient, where the texture for the whole window goes. */
    @WrapOperation(
            method = "frame",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/GuiGraphics;fillGradient(IIIIII)V"))
    private void zas$window(
            GuiGraphics graphics,
            int left,
            int top,
            int right,
            int bottom,
            int from,
            int to,
            Operation<Void> original) {
        if (!SkinnedWindows.draw(zas$skin, Part.WINDOW, graphics, left, top, right - left, bottom - top, true)) {
            original.call(graphics, left, top, right, bottom, from, to);
        }
    }

    /** The window's edge and its title bar, which the texture holds. */
    @WrapWithCondition(
            method = "frame",
            at = @At(value = "INVOKE", target = "Lio/github/west3436/ss13/client/tgui/Ui;fill(IIIII)V"))
    private boolean zas$windowFills(Ui ui, int x, int y, int w, int h, int colour) {
        return !SkinnedWindows.has(zas$skin, Part.WINDOW);
    }

    /** The line under the title bar, which the texture holds. */
    @WrapWithCondition(
            method = "frame",
            at = @At(value = "INVOKE", target = "Lio/github/west3436/ss13/client/tgui/Ui;box(FFFFI)V"))
    private boolean zas$titleLine(Ui ui, float x, float y, float w, float h, int colour) {
        return !SkinnedWindows.has(zas$skin, Part.WINDOW);
    }

    /** A section's ground, the first thing it fills; the line under its title stays. */
    @WrapOperation(
            method = "section",
            at = @At(value = "INVOKE", target = "Lio/github/west3436/ss13/client/tgui/Ui;fill(IIIII)V", ordinal = 0))
    private void zas$section(Ui ui, int x, int y, int w, int h, int colour, Operation<Void> original) {
        if (!SkinnedWindows.draw(zas$skin, Part.SECTION, g, x, y, w, h, true)) {
            original.call(ui, x, y, w, h, colour);
        }
    }

    @Inject(method = "slot", at = @At("HEAD"), cancellable = true)
    private void zas$slot(int x, int y, CallbackInfo ci) {
        if (SkinnedWindows.draw(zas$skin, Part.SLOT, g, x - 1, y - 1, 18, 18, true)) {
            ci.cancel();
        }
    }

    @Inject(method = "lockedSlot", at = @At("HEAD"), cancellable = true)
    private void zas$lockedSlot(int x, int y, CallbackInfo ci) {
        if (SkinnedWindows.draw(zas$skin, Part.LOCKED_SLOT, g, x - 1, y - 1, 18, 18, true)) {
            ci.cancel();
        }
    }

    @WrapOperation(
            method = "button",
            at = @At(value = "INVOKE", target = "Lio/github/west3436/ss13/client/tgui/Ui;rounded(IIIII)V"))
    private void zas$button(
            Ui ui,
            int x,
            int y,
            int w,
            int h,
            int colour,
            Operation<Void> original,
            @Local(argsOnly = true) Ui.Tone tone,
            @Local(argsOnly = true) Runnable onClick) {
        boolean enabled = onClick != null;
        Part part = SkinnedWindows.button(tone, enabled && hovered(x, y, w, h));
        if (SkinnedWindows.draw(zas$skin, part, g, x, y, w, h, enabled)) {
            zas$ground = Ground.BUTTON;
        } else {
            original.call(ui, x, y, w, h, colour);
        }
    }

    // ---- Text -------------------------------------------------------------------------------

    @ModifyVariable(method = "draw", at = @At("HEAD"), argsOnly = true, ordinal = 2)
    private int zas$textColour(int colour, @Local(argsOnly = true) Ui.Face face) {
        return SkinnedWindows.textColour(zas$skin, colour, face, zas$ground);
    }

    /** These draw a ground of their own, dark or coloured, which TGUI's text colours are for. */
    @Inject(
            method = {"button", "split", "field", "drawTooltip"},
            at = @At("HEAD"))
    private void zas$ontoOwnGround(CallbackInfo ci) {
        zas$ground = Ground.TGUI;
    }

    @Inject(
            method = {"button", "split", "field", "drawTooltip"},
            at = @At("RETURN"))
    private void zas$offOwnGround(CallbackInfo ci) {
        zas$ground = Ground.WINDOW;
    }

    @Inject(method = "notice(IIIIILnet/minecraft/network/chat/Component;I)I", at = @At("HEAD"))
    private void zas$ontoNotice(CallbackInfoReturnable<Integer> ci) {
        zas$ground = Ground.TGUI;
    }

    @Inject(method = "notice(IIIIILnet/minecraft/network/chat/Component;I)I", at = @At("RETURN"))
    private void zas$offNotice(CallbackInfoReturnable<Integer> ci) {
        zas$ground = Ground.WINDOW;
    }
}
