package quoi.mixins;

import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import quoi.module.impl.dungeon.RsaAutoRoutes;
import quoi.module.impl.dungeon.autoclear.executor.ClearExecutor;
import quoi.module.impl.dungeon.autoclear.impl.AutoRoutes;

/**
 * The zero ping camera that took over from the no rotate NoRotateMixin pauses (its instant teleport view: the camera and
 * your model at where a warp will land) sits out while quoi routes. A route takes its warps' teleports itself, so the
 * camera never hears they landed and keeps showing spots the route has already left. Meanwhile it neither guesses where
 * a warp lands nor shows a guess. Nothing happens when that camera isn't installed.
 */
@Pseudo
@Mixin(targets = "com.github.noamm9.features.impl.misc.ZeroPingCamera", remap = false)
public abstract class ZeroPingCameraMixin {
    @Inject(method = "getPredictedPosition", at = @At("HEAD"), cancellable = true, require = 0)
    private void quoi$noViewWhileRouting(CallbackInfoReturnable<Vec3> cir) {
        if (quoi$routing()) cir.setReturnValue(null);
    }

    @Inject(method = "attemptTeleport", at = @At("HEAD"), cancellable = true, require = 0)
    private void quoi$noGuessWhileRouting(CallbackInfo ci) {
        if (quoi$routing()) ci.cancel();
    }

    @Unique
    private static boolean quoi$routing() {
        return RsaAutoRoutes.INSTANCE.getRouting() || AutoRoutes.INSTANCE.getRouting() || ClearExecutor.INSTANCE.getRouting();
    }
}
