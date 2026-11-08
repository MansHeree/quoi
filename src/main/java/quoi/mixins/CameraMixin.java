package quoi.mixins;

import net.minecraft.client.Camera;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import quoi.module.impl.dungeon.recorder.Recorders;

@Mixin(Camera.class)
public abstract class CameraMixin {
    @Shadow
    protected abstract void setRotation(float yaw, float pitch);

    @Inject(method = "alignWithEntity", at = @At("TAIL"))
    private void recorderCamera(float partialTick, CallbackInfo ci) {
        Camera camera = (Camera) (Object) this;
        float[] rotation = Recorders.cameraFrame(partialTick, camera.yRot(), camera.xRot());
        if (rotation != null) setRotation(rotation[0], rotation[1]);
    }
}
