package quoi.mixins;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.component.SwingAnimation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import quoi.api.events.EntityEvent;
import quoi.utils.skyblock.player.container.task.ContainerManager;

@Mixin(Minecraft.class)
public class MinecraftMixin {
    @Inject(method = "continueAttack", at = @At("HEAD"), cancellable = true)
    private void quoi$replayMining(boolean attacking, CallbackInfo ci) {
        if (quoi.module.impl.dungeon.recorder.Recorders.replayMining()) ci.cancel();
    }

    @Inject(method = "handleKeybinds", at = @At("HEAD"))
    private void quoi$routeAttackInput(CallbackInfo ci) {
        quoi.module.impl.dungeon.LegitRoutes.updateMiningInput();
        quoi.module.impl.dungeon.RsaAutoRoutes.updateMiningInput();
    }

    @Unique
    private static boolean cancelSwing = false;

    @Redirect(
            method = "startAttack()Z",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/multiplayer/MultiPlayerGameMode;attack(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/entity/Entity;)V"
            )
    )
    private void redirectAttack(MultiPlayerGameMode gameMode, Player player, Entity entity) {
        if (new EntityEvent.Attack(entity).post()) {
            cancelSwing = true;
        } else {
            gameMode.attack(player, entity);
        }
    }

    @Redirect(
            method = "startAttack()Z",
            at = @At(
                    value = "INVOKE",
                    //? if <26.3 {
                    target = "Lnet/minecraft/client/player/LocalPlayer;swing(Lnet/minecraft/world/InteractionHand;)V"
                    //?} else {
                    /*target = "Lnet/minecraft/client/player/LocalPlayer;swing(Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/item/component/SwingAnimation;Z)Z"
                    *///?}
            )
    )
    //? if <26.3 {
    private void redirectSwing(LocalPlayer instance, InteractionHand hand) {
    //?} else {
    /*private boolean redirectSwing(LocalPlayer instance, InteractionHand hand, SwingAnimation animation, boolean sendToSwingingEntity) {
    *///?}
        if (cancelSwing) {
            cancelSwing = false;
            //? if >=26.3 {
            /*return false;
            *///?}
        } else {
            //? if <26.3 {
            instance.swing(hand);
            //?} else {
            /*return instance.swing(hand, animation, sendToSwingingEntity);
            *///?}
        }
    }
    //? if <26.2 {
    @Inject(
            method = "setScreen",
            at = @At("HEAD"),
            cancellable = true
    )
    private void quoi$onSetScreen(Screen screen, CallbackInfo ci) {
        if (ContainerManager.onSetScreen(screen)) ci.cancel();

    }
    //?}
}
