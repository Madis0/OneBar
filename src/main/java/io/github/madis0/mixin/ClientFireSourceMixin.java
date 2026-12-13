package io.github.madis0.mixin;

import io.github.madis0.PlayerProperties;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.InsideBlockEffectApplier;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseFireBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Environment(EnvType.CLIENT)
@Mixin(BaseFireBlock.class)
public abstract class ClientFireSourceMixin {

    @Inject(method = "entityInside", at = @At("HEAD"))
    private void onebar$trackFireSourceContact(BlockState state, Level level, BlockPos pos, Entity entity,
                                                InsideBlockEffectApplier handler, boolean bl, CallbackInfo ci) {
        if (entity == Minecraft.getInstance().player && entity instanceof Player player) {
            PlayerProperties.markFireSourceContact(player, state.is(Blocks.SOUL_FIRE) ? 3 : 2);
        }
    }
}
