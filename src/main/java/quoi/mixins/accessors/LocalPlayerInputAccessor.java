package quoi.mixins.accessors;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.Vec2;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(LocalPlayer.class)
public interface LocalPlayerInputAccessor {
    @Invoker("modifyInput")
    Vec2 quoi$modifyInput(Vec2 input);
}
