package com.poseidon.sem_classsystem.mixin;

import net.minecraftforge.fml.loading.LoadingModList;

// Soft-compat gate for sem_classsystem.komodo.mixins.json: requires both Komodo and Superb Warfare.
public final class KomodoMixinPlugin extends AbstractSoftDepMixinPlugin {

    @Override
    protected String modId() {
        return "komodo";
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return super.shouldApplyMixin(targetClassName, mixinClassName)
                && LoadingModList.get().getModFileById("superbwarfare") != null;
    }
}
