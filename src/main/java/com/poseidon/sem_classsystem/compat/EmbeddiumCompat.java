package com.poseidon.sem_classsystem.compat;

import com.poseidon.sem_classsystem.SemClassSystem;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.fml.ModList;

import java.lang.reflect.Method;

// Zero-compile-dep reflective soft-compat for Embeddium / Sodium occlusion culling.
// SBW's VehicleRenderer overrides shouldRender() without calling super, so Embeddium's
// entity occlusion pass never runs on vehicles unless queried explicitly.
public final class EmbeddiumCompat {

    private static volatile boolean resolved = false;
    private static volatile boolean available = false;
    private static Method mInstanceNullable;
    private static Method mIsEntityVisible;

    private EmbeddiumCompat() {}

    public static boolean available() {
        if (resolved) return available;
        synchronized (EmbeddiumCompat.class) {
            if (resolved) return available;
            boolean modPresent = ModList.get() != null
                    && (ModList.get().isLoaded("embeddium") || ModList.get().isLoaded("rubidium"));
            if (!modPresent) {
                resolved = true;
                available = false;
                return false;
            }
            try {
                Class<?> cls = Class.forName("me.jellysquid.mods.sodium.client.render.SodiumWorldRenderer");
                mInstanceNullable = cls.getMethod("instanceNullable");
                mIsEntityVisible = cls.getMethod("isEntityVisible", Entity.class);
                available = true;
                SemClassSystem.LOGGER.info("[SEM-CS] Embeddium detected: SBW vehicle occlusion culling active");
            } catch (Throwable t) {
                available = false;
                SemClassSystem.LOGGER.debug("[SEM-CS] Embeddium renderer API not matched; skipping occlusion hook", t);
            }
            resolved = true;
            return available;
        }
    }

    public static boolean isEntityVisible(Entity entity) {
        if (!available()) return true;
        try {
            Object renderer = mInstanceNullable.invoke(null);
            if (renderer == null) return true;
            return Boolean.TRUE.equals(mIsEntityVisible.invoke(renderer, entity));
        } catch (Throwable ignored) {
            return true;
        }
    }
}
