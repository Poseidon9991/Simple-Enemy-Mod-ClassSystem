package com.poseidon.sem_classsystem.client;

import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.fml.ModList;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

// Client-only zero-compile-dep pose bridge for Interactive Animation (interactive_animation).
// Temporarily swaps SEM's bladed-stance initial limb pivots to vanilla HumanoidModel rest pivots
// for the single draw in which IA renders a unit climbing into a vehicle, then restores them.
public final class IaPoseBridgeCompat {

    private static final String[] LIMBS = {"head", "body", "rightArm", "leftArm", "rightLeg", "leftLeg"};
    private static final float[][] PIVOTS = {
            {0.0F, 0.0F, 0.0F}, {0.0F, 0.0F, 0.0F},
            {-5.0F, 2.0F, 0.0F}, {5.0F, 2.0F, 0.0F},
            {-1.9F, 12.0F, 0.0F}, {1.9F, 12.0F, 0.0F}
    };

    private static volatile boolean resolved = false;
    private static volatile boolean available = false;
    private static Method mCurrent;
    private static Method mRestoreAfterDraw;
    private static Method mActorVisual;
    private static Method mActorBlendWeight;

    private IaPoseBridgeCompat() {}

    private static boolean available() {
        if (resolved) return available;
        synchronized (IaPoseBridgeCompat.class) {
            if (resolved) return available;
            resolved = true;
            if (ModList.get() == null || !ModList.get().isLoaded("interactive_animation")) return false;
            try {
                Class<?> clsRenderer = Class.forName("com.kltyton.interactiveanimation.client.render.LegacyActorRenderer");
                Class<?> clsActor = Class.forName("com.kltyton.interactiveanimation.client.playback.ClientActor");
                mCurrent = clsRenderer.getMethod("current");
                mRestoreAfterDraw = clsRenderer.getMethod("restoreAfterDraw", Runnable.class);
                mActorVisual = clsActor.getMethod("visual");
                mActorBlendWeight = clsActor.getMethod("boneBlendWeight");
                available = true;
            } catch (Throwable ignored) {
                available = false;
            }
            return available;
        }
    }

    public static void applyIfSceneActor(Entity entity, ModelPart fakeRoot) {
        if (!available() || fakeRoot == null || !fakeRoot.hasChild("unit")) return;
        try {
            Object actor = mCurrent.invoke(null);
            if (actor == null || mActorVisual.invoke(actor) != entity) return;

            ModelPart unit = fakeRoot.getChild("unit");
            PartPose rootRest = fakeRoot.getInitialPose();
            PartPose unitRest = unit.getInitialPose();
            float ox = rootRest.x + unitRest.x;
            float oy = rootRest.y + unitRest.y;
            float oz = rootRest.z + unitRest.z;

            float w = Mth.clamp(((Number) mActorBlendWeight.invoke(actor)).floatValue(), 0.0F, 1.0F);
            straighten(fakeRoot, w);
            straighten(unit, w);

            List<Runnable> undo = new ArrayList<>(LIMBS.length);
            for (int i = 0; i < LIMBS.length; i++) {
                if (!unit.hasChild(LIMBS[i])) continue;
                ModelPart part = unit.getChild(LIMBS[i]);
                PartPose sem = part.getInitialPose();
                part.setInitialPose(PartPose.offset(PIVOTS[i][0] - ox, PIVOTS[i][1] - oy, PIVOTS[i][2] - oz));
                undo.add(() -> part.setInitialPose(sem));
            }
            Runnable restore = () -> {
                for (Runnable r : undo) r.run();
            };
            mRestoreAfterDraw.invoke(null, restore);
        } catch (Throwable ignored) {
        }
    }

    private static void straighten(ModelPart part, float w) {
        part.xRot = Mth.lerp(w, part.xRot, 0.0F);
        part.yRot = Mth.lerp(w, part.yRot, 0.0F);
        part.zRot = Mth.lerp(w, part.zRot, 0.0F);
    }
}
