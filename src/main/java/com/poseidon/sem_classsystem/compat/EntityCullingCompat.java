package com.poseidon.sem_classsystem.compat;

import com.poseidon.sem_classsystem.SemClassSystem;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.fml.ModList;
import net.nekoyuni.SimpleEnemyMod.client.system.ClientGlowManager;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.function.Function;

// Zero-compile-dep reflective soft-compat for EntityCulling (tr7zw).
// Whitelists selected / glowing units so EntityCulling does not hide highlighted squad members
// behind terrain or walls. Supports both 1.10+ (versionless.access.Cullable) and older builds.
public final class EntityCullingCompat {

    private static volatile boolean registered = false;

    private EntityCullingCompat() {}

    public static void registerClientWhitelist() {
        if (registered) return;
        if (ModList.get() == null || !ModList.get().isLoaded("entityculling")) return;
        registered = true;
        try {
            Class<?> baseCls = Class.forName("dev.tr7zw.entityculling.EntityCullingModBase");
            Field instField = baseCls.getField("instance");
            Object base = instField.get(null);
            if (base == null) {
                SemClassSystem.LOGGER.warn("[SEM-CS] EntityCulling loaded but instance not initialized yet");
                return;
            }
            Class<?> cullableCls = null;
            Method setCulledMethod = null;
            for (String cname : new String[]{
                    "dev.tr7zw.entityculling.versionless.access.Cullable",
                    "dev.tr7zw.entityculling.access.Cullable"}) {
                try {
                    cullableCls = Class.forName(cname);
                    setCulledMethod = cullableCls.getMethod("setCulled", boolean.class);
                    break;
                } catch (Throwable ignored) {
                }
            }
            final Class<?> finalCullable = cullableCls;
            final Method finalSetCulled = setCulledMethod;
            Function<Entity, Boolean> predicate = entity -> {
                if (!ClientGlowManager.shouldGlow(entity.getId())) return false;
                if (finalCullable != null && finalSetCulled != null && finalCullable.isInstance(entity)) {
                    try {
                        finalSetCulled.invoke(entity, Boolean.FALSE);
                    } catch (Throwable ignored) {
                    }
                }
                return true;
            };
            Method addWhitelist = baseCls.getMethod("addDynamicEntityWhitelist", Function.class);
            addWhitelist.invoke(base, predicate);
            SemClassSystem.LOGGER.info("[SEM-CS] EntityCulling detected: selected/glowing units whitelisted");
        } catch (Throwable t) {
            SemClassSystem.LOGGER.debug("[SEM-CS] EntityCulling whitelist registration skipped", t);
        }
    }
}
