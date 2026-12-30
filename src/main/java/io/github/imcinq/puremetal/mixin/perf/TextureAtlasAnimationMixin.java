package io.github.imcinq.puremetal.mixin.perf;

import io.github.imcinq.puremetal.perf.TextureAnimations;
import net.minecraft.client.renderer.texture.TextureAtlas;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The per-tick step of an atlas's animated textures. The first frames are drawn by upload(), which does not come through here. */
@Mixin(TextureAtlas.class)
public abstract class TextureAtlasAnimationMixin {
    @Inject(method = "cycleAnimationFrames", at = @At("HEAD"), cancellable = true)
    private void puremetal$holdFrames(final CallbackInfo ci) {
        if (!TextureAnimations.enabled()) {
            ci.cancel();
        }
    }
}
