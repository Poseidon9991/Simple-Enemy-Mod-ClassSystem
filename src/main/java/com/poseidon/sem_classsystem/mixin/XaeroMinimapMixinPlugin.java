package com.poseidon.sem_classsystem.mixin;

// Soft-compat gate for sem_classsystem.xaerominimap.mixins.json - only loads when
// Xaero's Minimap ("xaerominimap") is installed.
public final class XaeroMinimapMixinPlugin extends AbstractSoftDepMixinPlugin {

    @Override
    protected String modId() {
        return "xaerominimap";
    }
}
