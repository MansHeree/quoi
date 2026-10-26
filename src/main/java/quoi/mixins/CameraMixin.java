package quoi.mixins;

import quoi.module.impl.general.Tweaks;
import net.minecraft.client.Camera;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import quoi.module.impl.dungeon.recorder.Recorders;

import static quoi.module.impl.render.RenderOptimiser.should;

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

    @Unique
    private boolean wasSneaking = false;

    @Shadow
    private float eyeHeight;

    @Shadow
    private Entity entity;

    @Shadow
    private float eyeHeightOld;

    @Redirect(
            method = "tick",
            at = @At(
                    value = "FIELD",
                    target = "Lnet/minecraft/client/Camera;eyeHeight:F",
                    opcode = Opcodes.PUTFIELD
            )
    )
    public void legacySneak(Camera obj, float value) {
        if (entity instanceof Player && should(Tweaks.getInstantSneak())) {
            if (entity.getPose() == Pose.CROUCHING) {
                wasSneaking = true;
                eyeHeightOld = eyeHeight = entity.getEyeHeight();
                return;
            } else if (wasSneaking) {
                wasSneaking = false;
                eyeHeightOld = eyeHeight = entity.getEyeHeight();
                return;
            }
        }
        this.eyeHeight = value;
    }
}
