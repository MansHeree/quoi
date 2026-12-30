package quoi.mixins;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.mojang.authlib.GameProfile;

import java.util.function.Predicate;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import quoi.module.impl.dungeon.recorder.Recorders;
import quoi.api.events.EntityEvent;
import quoi.api.events.PlayerEvent;
import quoi.api.world.Direction;
import quoi.module.impl.render.ItemAnimations;
import quoi.utils.skyblock.player.RotationUtils;

@Mixin(LocalPlayer.class)
public class LocalPlayerMixin extends AbstractClientPlayer {
    @Inject(method = "canStartSprinting", at = @At("HEAD"), cancellable = true)
    private void quoi$alignmentSprint(CallbackInfoReturnable<Boolean> ci) {
        if (Recorders.preventAlignmentSprint()) ci.setReturnValue(false);
    }

    @Inject(method = "applyInput", at = @At("HEAD"))
    private void quoi$alignmentWalkSpeed(CallbackInfo ci) {
        if (Recorders.preventAlignmentSprint()) setSprinting(false);
    }

    public LocalPlayerMixin(ClientLevel world, GameProfile profile) {
        super(world, profile);
    }

    // (26.3+ drops through MultiPlayerGameMode.dropItem instead: see MultiPlayerGameModeMixin)
    //? if <26.3 {
    @Inject(method = "drop", at = @At("HEAD"), cancellable = true)
    private void quoi$onDrop(boolean all, CallbackInfoReturnable<Boolean> cir) {
        if (new PlayerEvent.Drop(all).post()) cir.setReturnValue(false);
    }
    //?}

    //? if <26.3 {
    @Inject(
            method = "swing",
            at = @At("HEAD")
    )
    private void quoi$onSwing(InteractionHand hand, CallbackInfo ci) {
        ItemAnimations.onSwing();
    }
    //?}

    @ModifyExpressionValue(
            //~ if >=26.3 '"tick"' -> '"sendChanges"'
            method = {"sendPosition", "tick"},
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/player/LocalPlayer;getYRot()F"
            )
    )
    private float silentRotationYaw(float original) {
        Direction dir = RotationUtils.getServerDirection();
        if (dir == null) return original;
        return dir.getYaw();
    }

    @ModifyExpressionValue(
            //~ if >=26.3 '"tick"' -> '"sendChanges"'
            method = {"sendPosition", "tick"},
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/player/LocalPlayer;getXRot()F"
            )
    )
    private float silentRotationPitch(float original) {
        Direction dir = RotationUtils.getServerDirection();
        if (dir == null) return original;
        return dir.getPitch();
    }

    @ModifyExpressionValue(
            method = "raycastHitResult",
            at = @At(
                    value = "FIELD",
                    target = "Lnet/minecraft/world/entity/EntitySelector;CAN_BE_PICKED:Ljava/util/function/Predicate;"
            )
    )
    private Predicate<Entity> filterAttackRangePick(Predicate<Entity> original) {
        return filterPickableEntities(original);
    }

    @ModifyExpressionValue(
            method = "pick",
            at = @At(
                    value = "FIELD",
                    target = "Lnet/minecraft/world/entity/EntitySelector;CAN_BE_PICKED:Ljava/util/function/Predicate;"
            )
    )
    private static Predicate<Entity> filterStandardPick(Predicate<Entity> original) {
        return filterPickableEntities(original);
    }

    @Unique
    private static Predicate<Entity> filterPickableEntities(Predicate<Entity> original) {
        return entity -> original.test(entity) && !new EntityEvent.Pick(entity).post();
    }
}
