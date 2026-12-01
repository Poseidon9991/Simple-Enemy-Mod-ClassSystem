package com.poseidon.sem_classsystem.mixin.client;

import com.poseidon.sem_classsystem.client.xaero.SemcsMinimapClaimHighlighter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import xaero.common.minimap.highlight.AbstractHighlighter;
import xaero.common.minimap.highlight.HighlighterRegistry;

// Registers SEM's claimed-chunk territory highlighter on Xaero's Minimap right
// before Xaero seals the registry into an unmodifiable list.
@Mixin(value = HighlighterRegistry.class, remap = false)
public abstract class MixinSemcsMinimapHighlighters {

    @Shadow
    public abstract void register(AbstractHighlighter highlighter);

    @Inject(method = "end", at = @At("HEAD"))
    private void semcs$registerMinimapClaims(CallbackInfo ci) {
        this.register(SemcsMinimapClaimHighlighter.INSTANCE);
    }
}
