// Client-only - renders the 3D pixelated Minecraft-style Type-95 Spherical
// Hexagonal Mana Barrier, Youjo Senki-style multi-ring runic Explosion Formula
// casting mandala, impact shockwave domes, HUD indicator, and client bullet sync.
package com.poseidon.sem_classsystem.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.poseidon.sem_classsystem.SemClassSystem;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import com.poseidon.sem_classsystem.event.TanyaFlightEvents;
import com.poseidon.sem_classsystem.event.TanyaMagicCombatEvents;
import com.tacz.guns.entity.EntityKineticBullet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RenderGuiOverlayEvent;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.client.event.ViewportEvent;
import net.minecraftforge.client.gui.overlay.VanillaGuiOverlay;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

@Mod.EventBusSubscriber(modid = SemClassSystem.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class TanyaBarrierRenderer {

    public static final ResourceLocation BARRIER_TEX = ResourceLocation.fromNamespaceAndPath(
            SemClassSystem.MODID, "textures/entity/tanya_mana_barrier.png");
    public static final ResourceLocation CIRCLE_MAIN_TEX = ResourceLocation.fromNamespaceAndPath(
            SemClassSystem.MODID, "textures/entity/tanya_circle_main.png");
    public static final ResourceLocation CIRCLE_OUTER_TEX = ResourceLocation.fromNamespaceAndPath(
            SemClassSystem.MODID, "textures/entity/tanya_circle_outer.png");
    public static final ResourceLocation CIRCLE_RETICLE_TEX = ResourceLocation.fromNamespaceAndPath(
            SemClassSystem.MODID, "textures/entity/tanya_circle_sub_reticle.png");
    public static final ResourceLocation CIRCLE_TRI_TEX = ResourceLocation.fromNamespaceAndPath(
            SemClassSystem.MODID, "textures/entity/tanya_circle_sub_tri.png");
    public static final ResourceLocation FLASH_BEAM_TEX = ResourceLocation.fromNamespaceAndPath(
            SemClassSystem.MODID, "textures/entity/tanya_flash_beam.png");
    public static final ResourceLocation FLASH_STAR_TEX = ResourceLocation.fromNamespaceAndPath(
            SemClassSystem.MODID, "textures/entity/tanya_flash_star.png");
    public static final ResourceLocation BLAST_FIREBALL_TEX = ResourceLocation.fromNamespaceAndPath(
            SemClassSystem.MODID, "textures/entity/tanya_blast_fireball.png");
    public static final ResourceLocation BLAST_RING_TEX = ResourceLocation.fromNamespaceAndPath(
            SemClassSystem.MODID, "textures/entity/tanya_blast_ring.png");
    public static final ResourceLocation BLAST_CORE_TEX = ResourceLocation.fromNamespaceAndPath(
            SemClassSystem.MODID, "textures/entity/tanya_blast_core.png");

    private static final long BLAST_EFFECT_DURATION_MS = 3200L;

    // 32 uniformly spaced unit directions for blast domes;
    // 62 high-density geodesic directions for localized hit-sector hex barriers.
    private static final Vector3f[] SPHERE_DIRS = buildGeodesicDirs(false);
    private static final Vector3f[] BARRIER_HEX_DIRS = buildGeodesicDirs(true);

    private static final class ArtilleryBlastEffect {
        final double x, y, z;
        final float radius;
        final long startMs;

        ArtilleryBlastEffect(double x, double y, double z, float radius, long startMs) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.radius = radius;
            this.startMs = startMs;
        }
    }

    private static final class SpellFlashEffect {
        final int shooterId;
        final double sx, sy, sz;
        final double ex, ey, ez;
        final boolean artillery;
        final boolean impactOnly;
        final long startMs;

        SpellFlashEffect(int shooterId, double sx, double sy, double sz,
                         double ex, double ey, double ez,
                         boolean artillery, boolean impactOnly, long startMs) {
            this.shooterId = shooterId;
            this.sx = sx;
            this.sy = sy;
            this.sz = sz;
            this.ex = ex;
            this.ey = ey;
            this.ez = ez;
            this.artillery = artillery;
            this.impactOnly = impactOnly;
            this.startMs = startMs;
        }
    }

    private static final List<ArtilleryBlastEffect> BLAST_EFFECTS = new CopyOnWriteArrayList<>();
    private static final List<SpellFlashEffect> SPELL_FLASHES = new CopyOnWriteArrayList<>();

    public static void addArtilleryBlast(double x, double y, double z, float radius) {
        BLAST_EFFECTS.add(new ArtilleryBlastEffect(x, y, z, radius, System.currentTimeMillis()));
    }

    public static void addSpellFlash(int shooterId, double sx, double sy, double sz,
                                     double ex, double ey, double ez,
                                     boolean artillery, boolean impactOnly) {
        double rx = sx;
        double ry = sy;
        double rz = sz;
        if (!impactOnly) {
            Vec3 muzzle = TanyaMuzzleTracker.resolveShotMuzzle(
                    shooterId,
                    new Vec3(sx, sy, sz),
                    new Vec3(ex, ey, ez),
                    Minecraft.getInstance().getFrameTime());
            rx = muzzle.x;
            ry = muzzle.y;
            rz = muzzle.z;
        }
        SPELL_FLASHES.add(new SpellFlashEffect(
                shooterId, rx, ry, rz, ex, ey, ez, artillery, impactOnly, System.currentTimeMillis()));
    }

    @SubscribeEvent
    public static void onClientLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        BLAST_EFFECTS.clear();
        SPELL_FLASHES.clear();
        TanyaMuzzleTracker.clear();
    }

    private static Vector3f[] buildGeodesicDirs(boolean includeEdgeMidpoints) {
        float phi = (1.0F + Mth.sqrt(5.0F)) * 0.5F;
        Vector3f[] verts = new Vector3f[]{
                new Vector3f(-1, phi, 0).normalize(), new Vector3f(1, phi, 0).normalize(),
                new Vector3f(-1, -phi, 0).normalize(), new Vector3f(1, -phi, 0).normalize(),
                new Vector3f(0, -1, phi).normalize(), new Vector3f(0, 1, phi).normalize(),
                new Vector3f(0, -1, -phi).normalize(), new Vector3f(0, 1, -phi).normalize(),
                new Vector3f(phi, 0, -1).normalize(), new Vector3f(phi, 0, 1).normalize(),
                new Vector3f(-phi, 0, -1).normalize(), new Vector3f(-phi, 0, 1).normalize()
        };
        List<Vector3f> dirs = new ArrayList<>(includeEdgeMidpoints ? 62 : 32);
        for (Vector3f v : verts) {
            dirs.add(new Vector3f(v));
        }
        // Adjacent icosahedron vertices have dot product ~ 0.4472; non-adjacent <= -0.4472
        for (int i = 0; i < verts.length; i++) {
            for (int j = i + 1; j < verts.length; j++) {
                if (verts[i].dot(verts[j]) < 0.35F) {
                    continue;
                }
                if (includeEdgeMidpoints) {
                    dirs.add(new Vector3f(verts[i]).add(verts[j]).normalize());
                }
                for (int k = j + 1; k < verts.length; k++) {
                    if (verts[i].dot(verts[k]) > 0.35F && verts[j].dot(verts[k]) > 0.35F) {
                        dirs.add(new Vector3f(verts[i]).add(verts[j]).add(verts[k]).normalize());
                    }
                }
            }
        }
        return dirs.toArray(new Vector3f[0]);
    }

    private TanyaBarrierRenderer() {
    }

    // ---- 1. Client-side Spell Bullet Tracer Sync Fallback -------------------
    @SubscribeEvent
    public static void onClientBulletSpawn(EntityJoinLevelEvent event) {
        if (!ClientTanyaState.hasAnyState()
                || !event.getLevel().isClientSide()
                || !(event.getEntity() instanceof EntityKineticBullet bullet)) {
            return;
        }
        if (bullet.getOwner() instanceof LivingEntity owner) {
            ClientTanyaState.Entry state = ClientTanyaState.get(owner.getId());
            if (state != null && state.infusionActive
                    && state.manaTicks >= ClassSystemConfig.tanyaSpellBulletManaCost()) {
                CompoundTag bTag = bullet.getPersistentData();
                if (!bTag.getBoolean(TanyaMagicCombatEvents.NBT_MANA_BULLET)) {
                    bTag.putBoolean(TanyaMagicCombatEvents.NBT_MANA_BULLET, true);
                    bTag.putIntArray(EntityKineticBullet.TRACER_COLOR_OVERRIDER_KEY, new int[]{110, 255, 250});
                    bTag.putFloat(EntityKineticBullet.TRACER_SIZE_OVERRIDER_KEY, 3.4F);
                }
            }
        }
    }

    private static final java.util.Map<ResourceLocation, RenderType> EMISSIVE_RT_CACHE =
            new java.util.concurrent.ConcurrentHashMap<>();

    private static RenderType cachedEmissive(ResourceLocation tex) {
        return EMISSIVE_RT_CACHE.computeIfAbsent(tex, RenderType::entityTranslucentEmissive);
    }

    // ---- 2. Spherical Hex Shield + Multi-Ring Runic Casting Mandala --------
    @SubscribeEvent
    public static void onRenderWorld(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) {
            return;
        }
        long nowMs = System.currentTimeMillis();
        boolean hasTanyaVisual = ClientTanyaState.hasAnyWorldVisual(nowMs);
        if (!hasTanyaVisual && BLAST_EFFECTS.isEmpty() && SPELL_FLASHES.isEmpty()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return;
        }

        PoseStack poseStack = event.getPoseStack();
        Vec3 camPos = event.getCamera().getPosition();
        float partialTick = event.getPartialTick();
        MultiBufferSource.BufferSource buffers = mc.renderBuffers().bufferSource();

        // A. Spherical Hexagonal Barriers
        RenderType barrierType = cachedEmissive(BARRIER_TEX);
        VertexConsumer barrierVc = null;

        List<LivingEntity> mandalaCasters = null;
        List<LivingEntity> hitBarrierEntities = null;
        List<EntityKineticBullet> manaBullets = null;

        if (hasTanyaVisual) {
            boolean checkManaBullets = ClientTanyaState.hasAnyActiveCaster();
            for (Entity entity : mc.level.entitiesForRendering()) {
                if (entity instanceof EntityKineticBullet bullet && bullet.isAlive()) {
                    if (checkManaBullets) {
                        CompoundTag pdata = bullet.getPersistentData();
                        if (pdata.getBoolean(TanyaMagicCombatEvents.NBT_MANA_BULLET)
                                || pdata.getBoolean(TanyaMagicCombatEvents.NBT_ARTILLERY_BULLET)) {
                            if (manaBullets == null) {
                                manaBullets = new ArrayList<>(8);
                            }
                            manaBullets.add(bullet);
                        }
                    }
                    continue;
                }
                if (!(entity instanceof LivingEntity living) || !living.isAlive() || living.isSpectator()) {
                    continue;
                }
                ClientTanyaState.Entry state = ClientTanyaState.get(living.getId());
                if (state == null) {
                    continue;
                }
                if (state.barrierActive && state.manaTicks > 0 && !state.barrierImpacts.isEmpty()) {
                    state.barrierImpacts.removeIf(imp -> nowMs - imp.startMs > 650L);
                    if (!state.barrierImpacts.isEmpty()) {
                        if (barrierVc == null) {
                            barrierVc = buffers.getBuffer(barrierType);
                        }
                        boolean firstPersonLocal = (living == mc.player && mc.options.getCameraType().isFirstPerson());
                        renderLocalizedHitBarrier(poseStack, barrierVc, camPos, living, state, partialTick, nowMs, firstPersonLocal);
                        if (hitBarrierEntities == null) {
                            hitBarrierEntities = new ArrayList<>(4);
                        }
                        hitBarrierEntities.add(living);
                    }
                }
                if (state.artilleryCastTicks > 0 || state.artilleryArmed) {
                    if (mandalaCasters == null) {
                        mandalaCasters = new ArrayList<>(4);
                    }
                    mandalaCasters.add(living);
                }
            }
        }

        // B. Expanding shockwave domes for active Explosion Formula blasts
        if (!BLAST_EFFECTS.isEmpty()) {
            Iterator<ArtilleryBlastEffect> it = BLAST_EFFECTS.iterator();
            while (it.hasNext()) {
                ArtilleryBlastEffect blast = it.next();
                long age = nowMs - blast.startMs;
                if (age < 0L || age > BLAST_EFFECT_DURATION_MS) {
                    BLAST_EFFECTS.remove(blast);
                    continue;
                }
                if (barrierVc == null) {
                    barrierVc = buffers.getBuffer(barrierType);
                }
                renderArtilleryShockwaveDome(poseStack, barrierVc, camPos, blast, age / (float) BLAST_EFFECT_DURATION_MS);
            }
        }

        if (barrierVc != null) {
            buffers.endBatch(barrierType);
        }

        // B2. Tangential deflection sigils & impact flash stars on hit barrier sectors
        if (hitBarrierEntities != null) {
            for (LivingEntity defender : hitBarrierEntities) {
                ClientTanyaState.Entry state = ClientTanyaState.get(defender.getId());
                if (state != null && !state.barrierImpacts.isEmpty()) {
                    boolean fpLocal = (defender == mc.player && mc.options.getCameraType().isFirstPerson());
                    renderBarrierImpactSigils(poseStack, buffers, camPos, defender, state, partialTick, nowMs, fpLocal);
                }
            }
        }

        // C. Multi-Ring Runic Casting Mandalas & Blast Ground Sigils
        if (mandalaCasters != null) {
            for (LivingEntity caster : mandalaCasters) {
                ClientTanyaState.Entry state = ClientTanyaState.get(caster.getId());
                if (state != null) {
                    boolean firstPersonLocal = (caster == mc.player && mc.options.getCameraType().isFirstPerson());
                    renderArtilleryMandala(poseStack, buffers, camPos, caster, state, partialTick, nowMs, firstPersonLocal);
                }
            }
        }

        if (!BLAST_EFFECTS.isEmpty()) {
            renderBlastGroundMandala(poseStack, buffers, camPos, nowMs);
        }

        // D. Pure 3D Optical Flashes (spell shot flash lances, impact bursts, active bullet flash cores)
        if (!SPELL_FLASHES.isEmpty() || manaBullets != null) {
            renderSpellFlashes(poseStack, buffers, camPos, partialTick, nowMs, manaBullets);
        }
    }

    private static void renderArtilleryMandala(PoseStack poseStack,
                                               MultiBufferSource.BufferSource buffers,
                                               Vec3 camPos,
                                               LivingEntity caster,
                                               ClientTanyaState.Entry state,
                                               float partialTick,
                                               long nowMs,
                                               boolean firstPersonLocal) {
        boolean casting = state.artilleryCastTicks > 0;
        boolean armed = state.artilleryArmed;
        if (!casting && !armed) {
            return;
        }

        float timeSec = (nowMs % 100000L) / 1000.0F;
        float progress;
        if (casting) {
            float elapsedTicks = Math.max(0.0F, (nowMs - state.lastSyncTimeMs) / 50.0F);
            float rem = Math.max(0.0F, state.artilleryCastTicks - elapsedTicks);
            float rawProgress = Mth.clamp(1.0F - (rem / Math.max(1.0F, state.artilleryCastMax)), 0.04F, 1.0F);
            progress = Math.max(state.lastCastProgress, rawProgress);
            state.lastCastProgress = progress;
        } else {
            progress = 1.0F;
        }
        float inv = 1.0F - progress;
        float ease = 1.0F - inv * inv * inv;
        float spinPhase = timeSec * (1.15F + 2.15F * progress * progress);

        // Imperial Type-95 palette:
        //   Outer formula & gyro rings: radiant Imperial Gold -> blazing white-gold at full charge
        //   Inner sight & convergence arcs: electric Arcane Cyan -> incandescent white-cyan
        float gR = 1.00F;
        float gG = Mth.lerp(progress, 0.74F, 0.94F);
        float gB = Mth.lerp(progress, 0.18F, 0.68F);

        float cR = Mth.lerp(progress, 0.36F, 0.92F);
        float cG = Mth.lerp(progress, 0.94F, 1.00F);
        float cB = 1.00F;

        float lockFlash = 0.0F;
        if (!casting && state.lastArmedTimeMs > 0L) {
            long lockAge = nowMs - state.lastArmedTimeMs;
            if (lockAge >= 0L && lockAge < 420L) {
                lockFlash = 1.0F - (lockAge / 420.0F);
            }
        }

        poseStack.pushPose();
        Matrix4f mat = poseStack.last().pose();
        Matrix3f nMat = poseStack.last().normal();

        if (firstPersonLocal) {
            Minecraft mc = Minecraft.getInstance();
            float yawRad = (float) Math.toRadians(mc.gameRenderer.getMainCamera().getYRot());
            float pitchRad = (float) Math.toRadians(mc.gameRenderer.getMainCamera().getXRot());
            Vector3f fwd = new Vector3f(
                    -Mth.sin(yawRad) * Mth.cos(pitchRad),
                    -Mth.sin(pitchRad),
                    Mth.cos(yawRad) * Mth.cos(pitchRad)).normalize();
            Vector3f right = new Vector3f(-Mth.cos(yawRad), 0.0F, -Mth.sin(yawRad)).normalize();
            Vector3f up = new Vector3f(right).cross(fwd).normalize();
            Vector3f backNorm = new Vector3f(fwd).negate();

            if (casting) {
                // Clean open-center optical rangefinder framing the crosshair without blinding the player
                float frameScale = 1.18F - 0.24F * ease;
                float outerAlpha = Mth.clamp(0.22F + 0.26F * progress, 0.18F, 0.48F);
                float innerAlpha = Mth.clamp(0.18F + 0.22F * progress, 0.14F, 0.40F);

                drawMandalaQuad(buffers, CIRCLE_OUTER_TEX, mat, nMat,
                        new Vector3f(fwd).mul(1.42F), right, up, backNorm,
                        0.98F * frameScale, 0.98F * frameScale, -spinPhase * 0.72F, gR, gG, gB, outerAlpha);
                drawMandalaQuad(buffers, CIRCLE_MAIN_TEX, mat, nMat,
                        new Vector3f(fwd).mul(1.50F), right, up, backNorm,
                        0.76F * frameScale, 0.76F * frameScale, spinPhase * 1.10F, cR, cG, cB, innerAlpha);

                // Flanking peripheral hexagram stabilizers
                if (progress > 0.15F) {
                    float sFade = Mth.clamp((progress - 0.15F) / 0.25F, 0.0F, 1.0F);
                    for (int side = -1; side <= 1; side += 2) {
                        Vector3f sidePos = new Vector3f(fwd).mul(1.26F)
                                .fma(side * 0.88F, right).fma(-0.04F, up);
                        drawMandalaQuad(buffers, CIRCLE_TRI_TEX, mat, nMat,
                                sidePos, right, up, backNorm,
                                0.26F * sFade, 0.26F * sFade, spinPhase * 1.45F * side, gR, gG, gB, outerAlpha * 0.85F * sFade);
                        if (progress > 0.42F) {
                            drawMandalaQuad(buffers, CIRCLE_RETICLE_TEX, mat, nMat,
                                    new Vector3f(sidePos).fma(0.04F, fwd), right, up, backNorm,
                                    0.17F * sFade, 0.17F * sFade, -spinPhase * 2.1F * side, cR, cG, cB, innerAlpha * 0.95F * sFade);
                        }
                    }
                }

                // Subtle golden-cyan energy streams converging toward weapon side (keeps crosshair crisp)
                Vector3f weaponFocus = new Vector3f(fwd).mul(1.36F).fma(0.26F, right).fma(-0.18F, up);
                renderConvergingStreams(buffers, mat, nMat,
                        weaponFocus, right, up,
                        0.68F, 0.10F, progress, timeSec, gR, gG, gB, cR, cG, cB, 0.36F * progress, 6);
                if (progress > 0.35F) {
                    float coreP = (progress - 0.35F) / 0.65F;
                    float corePulse = 0.88F + 0.12F * Mth.sin(timeSec * 14.0F);
                    drawBillboardStar(buffers, mat, nMat, weaponFocus,
                            (0.09F + 0.12F * coreP) * corePulse, gR, gG, gB, 0.55F * coreP);
                }
            } else {
                // Armed reticle: crisp golden-cyan precision sight + lock-in shock ring
                float pulse = 0.96F + 0.04F * Mth.sin(timeSec * 6.5F);
                drawMandalaQuad(buffers, CIRCLE_OUTER_TEX, mat, nMat,
                        new Vector3f(fwd).mul(1.48F), right, up, backNorm,
                        0.62F * pulse, 0.62F * pulse, -timeSec * 0.72F, gR, gG, gB, 0.32F + lockFlash * 0.28F);
                drawMandalaQuad(buffers, CIRCLE_MAIN_TEX, mat, nMat,
                        new Vector3f(fwd).mul(1.52F), right, up, backNorm,
                        0.48F * pulse, 0.48F * pulse, timeSec * 1.05F, cR, cG, cB, 0.24F + lockFlash * 0.22F);
                for (int side = -1; side <= 1; side += 2) {
                    Vector3f sidePos = new Vector3f(fwd).mul(1.36F)
                            .fma(side * 0.78F, right).fma(-0.08F, up);
                    drawMandalaQuad(buffers, CIRCLE_RETICLE_TEX, mat, nMat,
                            sidePos, right, up, backNorm,
                            0.18F, 0.18F, timeSec * 1.4F * side, gR, gG, gB, 0.34F);
                }
                if (lockFlash > 0.01F) {
                    float fRad = 0.50F + (1.0F - lockFlash) * 0.85F;
                    drawMandalaQuad(buffers, CIRCLE_OUTER_TEX, mat, nMat,
                            new Vector3f(fwd).mul(1.40F), right, up, backNorm,
                            fRad, fRad, timeSec * 2.4F, 1.0F, 0.95F, 0.75F, lockFlash * 0.55F);
                }
            }
            poseStack.popPose();
            return;
        }

        // Third-person (Players & Units): 3D aim-aligned coaxial Type-95 barrel formula tunnel + gyroscopic halo!
        double ex = Mth.lerp(partialTick, caster.xo, caster.getX());
        double ey = Mth.lerp(partialTick, caster.yo, caster.getY()) + caster.getBbHeight() * 0.58D;
        double ez = Mth.lerp(partialTick, caster.zo, caster.getZ());

        Vector3f bodyCenter = new Vector3f(
                (float) (ex - camPos.x),
                (float) (ey - camPos.y),
                (float) (ez - camPos.z)
        );
        // Use angle-wrapped rotLerp (never raw lerp, which whips 360 deg across +/-180)
        // plus exponential smoothing so the mandala stays rock-steady on casting units.
        float yawDeg = Mth.rotLerp(partialTick, caster.yHeadRotO, caster.yHeadRot);
        float pitchDeg = Mth.clamp(Mth.lerp(partialTick, caster.xRotO, caster.getXRot()), -65.0F, 65.0F);
        float yawRad = (float) Math.toRadians(yawDeg);
        float pitchRad = (float) Math.toRadians(pitchDeg);

        Vector3f rawFwd = new Vector3f(
                -Mth.sin(yawRad) * Mth.cos(pitchRad),
                -Mth.sin(pitchRad),
                Mth.cos(yawRad) * Mth.cos(pitchRad)).normalize();

        Vector3f fwd;
        if (!state.hasSmoothFwd) {
            state.smoothFwdX = rawFwd.x;
            state.smoothFwdY = rawFwd.y;
            state.smoothFwdZ = rawFwd.z;
            state.hasSmoothFwd = true;
            state.lastRenderMs = nowMs;
            fwd = rawFwd;
        } else {
            float dt = Mth.clamp((nowMs - state.lastRenderMs) / 1000.0F, 0.0F, 0.08F);
            state.lastRenderMs = nowMs;
            float blend = 1.0F - (float) Math.exp(-dt * 11.0D);
            state.smoothFwdX = Mth.lerp(blend, state.smoothFwdX, rawFwd.x);
            state.smoothFwdY = Mth.lerp(blend, state.smoothFwdY, rawFwd.y);
            state.smoothFwdZ = Mth.lerp(blend, state.smoothFwdZ, rawFwd.z);
            fwd = new Vector3f(state.smoothFwdX, state.smoothFwdY, state.smoothFwdZ);
            if (fwd.lengthSquared() < 1.0E-4F) {
                fwd.set(rawFwd);
            } else {
                fwd.normalize();
            }
        }
        Vector3f worldUp = new Vector3f(0.0F, 1.0F, 0.0F);
        Vector3f right = new Vector3f(fwd).cross(worldUp);
        if (right.lengthSquared() < 1.0E-4F) {
            right.set(Mth.cos(yawRad), 0.0F, Mth.sin(yawRad));
        }
        right.normalize();
        Vector3f up = new Vector3f(right).cross(fwd).normalize();
        Vector3f axisX = new Vector3f(1.0F, 0.0F, 0.0F);
        Vector3f axisZ = new Vector3f(0.0F, 0.0F, 1.0F);

        if (casting) {
            float scale = 0.42F + 0.58F * ease;
            float baseAlpha = Mth.clamp(0.55F + 0.43F * progress, 0.45F, 0.98F);

            // 1. Rear Anchor Formula Circle (wide Imperial Gold outer + Arcane Cyan main octagram)
            Vector3f ring0 = new Vector3f(bodyCenter).fma(0.72F, fwd);
            drawMandalaQuad(buffers, CIRCLE_OUTER_TEX, mat, nMat,
                    ring0, right, up, fwd,
                    1.38F * scale, 1.38F * scale, -spinPhase * 0.80F, gR, gG, gB, baseAlpha * 0.95F);
            drawMandalaQuad(buffers, CIRCLE_MAIN_TEX, mat, nMat,
                    new Vector3f(bodyCenter).fma(0.76F, fwd), right, up, fwd,
                    1.14F * scale, 1.14F * scale, spinPhase * 1.15F, cR, cG, cB, baseAlpha * 0.92F);

            // 2. Mid-Barrel Hexagram & Calibration Ring (staggered along true 3D aim tunnel)
            if (progress > 0.14F) {
                float mFade = Mth.clamp((progress - 0.14F) / 0.24F, 0.0F, 1.0F);
                Vector3f ring1 = new Vector3f(bodyCenter).fma(1.24F + 0.16F * ease, fwd);
                drawMandalaQuad(buffers, CIRCLE_TRI_TEX, mat, nMat,
                        ring1, right, up, fwd,
                        0.84F * mFade, 0.84F * mFade, -spinPhase * 1.55F, gR, gG, gB, baseAlpha * 0.92F * mFade);
                drawMandalaQuad(buffers, CIRCLE_RETICLE_TEX, mat, nMat,
                        new Vector3f(ring1).fma(0.05F, fwd), right, up, fwd,
                        0.68F * mFade, 0.68F * mFade, spinPhase * 2.10F, cR, cG, cB, baseAlpha * 0.86F * mFade);
            }

            // 3. Telescoping Muzzle Lock-On Ring (advances & tightens toward focal tip)
            float focalDist = 1.65F + 0.65F * ease;
            Vector3f focalPos = new Vector3f(bodyCenter).fma(focalDist, fwd);
            if (progress > 0.32F) {
                float fFade = Mth.clamp((progress - 0.32F) / 0.28F, 0.0F, 1.0F);
                float tighten = 0.62F - 0.18F * progress;
                drawMandalaQuad(buffers, CIRCLE_MAIN_TEX, mat, nMat,
                        focalPos, right, up, fwd,
                        tighten * fFade, tighten * fFade, spinPhase * 2.45F, 1.0F, 0.94F, 0.72F, baseAlpha * 0.95F * fFade);
                drawMandalaQuad(buffers, CIRCLE_RETICLE_TEX, mat, nMat,
                        new Vector3f(focalPos).fma(0.08F, fwd), right, up, fwd,
                        tighten * 0.68F * fFade, tighten * 0.68F * fFade, -spinPhase * 3.1F, cR, cG, cB, baseAlpha * 0.92F * fFade);
            }

            // 4. Pulsing Incandescent Focal Core Starburst gathering at the barrel tip
            if (progress > 0.20F) {
                float coreT = (progress - 0.20F) / 0.80F;
                float pulse = 0.86F + 0.14F * Mth.sin(timeSec * (10.0F + 12.0F * coreT));
                float coreSize = (0.22F + 0.42F * coreT) * pulse;
                drawBillboardTex(buffers, BLAST_CORE_TEX, mat, nMat,
                        focalPos, coreSize * 1.25F, gR, gG, gB, 0.72F * coreT);
                drawBillboardStar(buffers, mat, nMat,
                        focalPos, coreSize, 1.0F, 0.98F, 0.88F, 0.92F * coreT);
            }

            // 5. Twin 3D Tilted Gyroscopic Halo Rings orbiting the caster's core
            if (progress > 0.18F) {
                float hFade = Mth.clamp((progress - 0.18F) / 0.26F, 0.0F, 1.0F);
                float gyroRad = 1.22F * (0.75F + 0.25F * ease);
                for (int g = -1; g <= 1; g += 2) {
                    float tilt = g * 0.56F;
                    float ct = Mth.cos(tilt);
                    float st = Mth.sin(tilt);
                    Vector3f gAxis1 = new Vector3f(right).mul(ct).fma(st, worldUp).normalize();
                    Vector3f gAxis2 = new Vector3f(fwd);
                    Vector3f gNorm = new Vector3f(gAxis1).cross(gAxis2).normalize();
                    drawMandalaQuad(buffers, CIRCLE_OUTER_TEX, mat, nMat,
                            bodyCenter, gAxis1, gAxis2, gNorm,
                            gyroRad, gyroRad, spinPhase * 1.15F * g, gR, gG, gB, baseAlpha * 0.58F * hFade);
                }
            }

            // 6. 3D Spiraling Dual-Tone Converging Energy Helix along the barrel tunnel into focalPos
            renderConvergingHelix(buffers, mat, nMat,
                    ring0, focalPos, right, up,
                    1.32F * scale, 0.12F, progress, timeSec,
                    gR, gG, gB, cR, cG, cB, 0.82F * progress);

            // 7. Ground / Hover Projection Sigil beneath caster's feet
            Vector3f floorCenter = new Vector3f(bodyCenter).fma(-caster.getBbHeight() * 0.54F, worldUp);
            float floorRad = 1.10F + 0.55F * ease;
            drawMandalaQuad(buffers, CIRCLE_OUTER_TEX, mat, nMat,
                    floorCenter, axisX, axisZ, worldUp,
                    floorRad, floorRad, -spinPhase * 0.85F, gR, gG, gB, baseAlpha * 0.64F);
            drawMandalaQuad(buffers, CIRCLE_TRI_TEX, mat, nMat,
                    new Vector3f(floorCenter).fma(0.03F, worldUp), axisX, axisZ, worldUp,
                    floorRad * 0.78F, floorRad * 0.78F, spinPhase * 1.25F, cR, cG, cB, baseAlpha * 0.54F);
        } else {
            // Armed stance: compressed blazing golden-cyan muzzle computation sight + lock-in burst
            float pulse = 0.94F + 0.06F * Mth.sin(timeSec * 7.0F);
            Vector3f mainCenter = new Vector3f(bodyCenter).fma(1.18F, fwd);
            Vector3f tipCenter = new Vector3f(bodyCenter).fma(1.88F, fwd);

            drawMandalaQuad(buffers, CIRCLE_OUTER_TEX, mat, nMat,
                    mainCenter, right, up, fwd,
                    0.92F * pulse, 0.92F * pulse, -timeSec * 0.95F, gR, gG, gB, 0.92F);
            drawMandalaQuad(buffers, CIRCLE_MAIN_TEX, mat, nMat,
                    new Vector3f(mainCenter).fma(0.05F, fwd), right, up, fwd,
                    0.74F * pulse, 0.74F * pulse, timeSec * 1.35F, cR, cG, cB, 0.88F);
            drawMandalaQuad(buffers, CIRCLE_RETICLE_TEX, mat, nMat,
                    tipCenter, right, up, fwd,
                    0.40F * pulse, 0.40F * pulse, timeSec * 2.2F, 1.0F, 0.95F, 0.76F, 0.92F);
            drawBillboardStar(buffers, mat, nMat, tipCenter, 0.34F * pulse, 1.0F, 0.98F, 0.88F, 0.92F);

            if (lockFlash > 0.01F) {
                float burstRad = 0.85F + (1.0F - lockFlash) * 1.95F;
                drawMandalaQuad(buffers, CIRCLE_OUTER_TEX, mat, nMat,
                        tipCenter, right, up, fwd,
                        burstRad, burstRad, timeSec * 2.8F, 1.0F, 0.94F, 0.72F, lockFlash * 0.95F);
                drawBillboardTex(buffers, BLAST_CORE_TEX, mat, nMat,
                        tipCenter, 1.35F * lockFlash, 1.0F, 0.94F, 0.75F, lockFlash * 0.90F);
                drawBillboardStar(buffers, mat, nMat,
                        tipCenter, 1.25F * lockFlash, 1.0F, 1.0F, 0.95F, lockFlash * 0.98F);
            }
        }

        poseStack.popPose();
    }

    private static void renderConvergingHelix(MultiBufferSource.BufferSource buffers,
                                              Matrix4f mat, Matrix3f nMat,
                                              Vector3f startCenter, Vector3f endCenter,
                                              Vector3f right, Vector3f up,
                                              float startRadius, float endRadius,
                                              float progress, float timeSec,
                                              float gR, float gG, float gB,
                                              float cR, float cG, float cB, float alpha) {
        if (alpha <= 0.03F) {
            return;
        }
        RenderType rt = cachedEmissive(FLASH_BEAM_TEX);
        VertexConsumer vc = buffers.getBuffer(rt);
        int strands = 4;
        int segs = 12;
        float turns = 1.65F + 0.85F * progress;
        float speed = 3.2F + 4.0F * progress;
        Vector3f delta = new Vector3f(endCenter).sub(startCenter);
        Vector3f prev = new Vector3f();
        Vector3f curr = new Vector3f();
        Vector3f segDir = new Vector3f();
        Vector3f side = new Vector3f();

        for (int s = 0; s < strands; s++) {
            boolean gold = (s & 1) == 0;
            float r = gold ? gR : cR;
            float g = gold ? gG : cG;
            float b = gold ? gB : cB;
            float baseAngle = s * ((float) (Math.PI * 2.0D) / strands) + timeSec * speed;

            for (int i = 0; i <= segs; i++) {
                float u = i / (float) segs;
                float rad = Mth.lerp(u * u, startRadius, endRadius);
                float ang = baseAngle + u * turns * (float) (Math.PI * 2.0D) * (gold ? 1.0F : -1.0F);
                float ca = Mth.cos(ang);
                float sa = Mth.sin(ang);
                curr.set(startCenter).fma(u, delta).fma(rad * ca, right).fma(rad * sa, up);
                if (i > 0) {
                    segDir.set(curr).sub(prev);
                    float len = segDir.length();
                    if (len > 1.0E-4F) {
                        segDir.mul(1.0F / len);
                        side.set(right).mul(-sa).fma(ca, up).normalize();
                        float env = Mth.sin(u * (float) Math.PI);
                        float w = (0.032F + 0.036F * (1.0F - u)) * (0.65F + 0.35F * progress);
                        drawRibbonSegment(mat, nMat, vc, prev, curr, segDir, side, w, r, g, b, alpha * env);
                    }
                }
                prev.set(curr);
            }
        }
        buffers.endBatch(rt);
    }

    private static void renderConvergingStreams(MultiBufferSource.BufferSource buffers,
                                                Matrix4f mat, Matrix3f nMat,
                                                Vector3f center, Vector3f right, Vector3f up,
                                                float outerRadius, float innerRadius,
                                                float progress, float timeSec,
                                                float gR, float gG, float gB,
                                                float cR, float cG, float cB,
                                                float alpha, int count) {
        if (alpha <= 0.02F) {
            return;
        }
        RenderType rt = cachedEmissive(FLASH_BEAM_TEX);
        VertexConsumer vc = buffers.getBuffer(rt);
        float speed = 1.7F + 2.6F * progress;
        for (int i = 0; i < count; i++) {
            boolean gold = (i & 1) == 0;
            float r = gold ? gR : cR;
            float g = gold ? gG : cG;
            float b = gold ? gB : cB;
            float phase = (timeSec * speed + i / (float) count) % 1.0F;
            float ang = i * ((float) (Math.PI * 2.0D) / count) + timeSec * 0.75F;
            float ca = Mth.cos(ang);
            float sa = Mth.sin(ang);
            Vector3f radial = new Vector3f(right).mul(ca).fma(sa, up);
            Vector3f tangent = new Vector3f(right).mul(-sa).fma(ca, up);
            float headR = Mth.lerp(phase, outerRadius, innerRadius);
            float tailR = Math.min(outerRadius, headR + (outerRadius - innerRadius) * 0.32F);
            Vector3f p0 = new Vector3f(center).fma(tailR, radial);
            Vector3f p1 = new Vector3f(center).fma(headR, radial);
            float fade = alpha * Mth.sin(phase * (float) Math.PI);
            float halfW = outerRadius * 0.028F;
            drawRibbonSegment(mat, nMat, vc, p0, p1, radial, tangent, halfW, r, g, b, fade);
        }
        buffers.endBatch(rt);
    }

    private static void renderArtilleryShockwaveDome(PoseStack poseStack,
                                                     VertexConsumer vc,
                                                     Vec3 camPos,
                                                     ArtilleryBlastEffect blast,
                                                     float t) {
        float ease = 1.0F - (1.0F - t) * (1.0F - t);
        float outerRadius = Math.max(1.8F, blast.radius * 1.32F * ease);
        float outerAlpha = Mth.clamp((1.0F - t) * (1.0F - 0.35F * t) * 0.88F, 0.0F, 0.88F);
        float outerHalf = outerRadius * 0.39F;

        // Transitions smoothly from blinding white-gold -> radiant amber-cyan -> deep aqua
        float oR = Mth.lerp(Mth.clamp(t * 1.6F, 0.0F, 1.0F), 1.00F, 0.56F);
        float oG = Mth.lerp(Mth.clamp(t * 1.4F, 0.0F, 1.0F), 0.96F, 1.00F);
        float oB = Mth.lerp(Mth.clamp(t * 1.6F, 0.0F, 1.0F), 0.84F, 0.94F);

        Vector3f center = new Vector3f(
                (float) (blast.x - camPos.x),
                (float) (blast.y - camPos.y),
                (float) (blast.z - camPos.z)
        );
        poseStack.pushPose();
        Matrix4f mat = poseStack.last().pose();
        Matrix3f nMat = poseStack.last().normal();

        Vector3f refAxis = new Vector3f();
        Vector3f tileRight = new Vector3f();
        Vector3f tileUp = new Vector3f();
        Vector3f tileCenter = new Vector3f();

        for (Vector3f dir : SPHERE_DIRS) {
            if (Math.abs(dir.y) < 0.92F) {
                refAxis.set(0.0F, 1.0F, 0.0F);
            } else {
                refAxis.set(1.0F, 0.0F, 0.0F);
            }
            refAxis.cross(dir, tileRight).normalize();
            dir.cross(tileRight, tileUp).normalize();
            tileCenter.set(center).fma(outerRadius, dir);

            drawSingleFace(mat, nMat, vc, tileCenter, tileRight, tileUp, dir, outerHalf,
                    oR, oG, oB, outerAlpha, false);
        }

        // Inner blazing golden-white shockwave shell during first 45% of blast
        if (t < 0.45F) {
            float it = t / 0.45F;
            float iEase = 1.0F - (1.0F - it) * (1.0F - it) * (1.0F - it);
            float innerRadius = Math.max(1.2F, blast.radius * 0.82F * iEase);
            float innerAlpha = Mth.clamp((1.0F - it) * 0.95F, 0.0F, 0.95F);
            float innerHalf = innerRadius * 0.41F;
            for (Vector3f dir : SPHERE_DIRS) {
                if (Math.abs(dir.y) < 0.92F) {
                    refAxis.set(0.0F, 1.0F, 0.0F);
                } else {
                    refAxis.set(1.0F, 0.0F, 0.0F);
                }
                refAxis.cross(dir, tileRight).normalize();
                dir.cross(tileRight, tileUp).normalize();
                tileCenter.set(center).fma(innerRadius, dir);
                drawSingleFace(mat, nMat, vc, tileCenter, tileRight, tileUp, dir, innerHalf,
                        1.0F, Mth.lerp(it, 0.98F, 0.78F), Mth.lerp(it, 0.92F, 0.38F), innerAlpha, false);
            }
        }
        poseStack.popPose();
    }

    private static void renderBlastGroundMandala(PoseStack poseStack,
                                                 MultiBufferSource.BufferSource buffers,
                                                 Vec3 camPos,
                                                 long nowMs) {
        poseStack.pushPose();
        Matrix4f mat = poseStack.last().pose();
        Matrix3f nMat = poseStack.last().normal();

        Vector3f axisX = new Vector3f(1.0F, 0.0F, 0.0F);
        Vector3f axisZ = new Vector3f(0.0F, 0.0F, 1.0F);
        Vector3f upNorm = new Vector3f(0.0F, 1.0F, 0.0F);

        Vector3f refAxis = new Vector3f();
        Vector3f tileRight = new Vector3f();
        Vector3f tileUp = new Vector3f();
        Vector3f tileCenter = new Vector3f();

        for (ArtilleryBlastEffect blast : BLAST_EFFECTS) {
            long age = nowMs - blast.startMs;
            if (age < 0L || age > BLAST_EFFECT_DURATION_MS) {
                continue;
            }
            float t = age / (float) BLAST_EFFECT_DURATION_MS;
            float ease = 1.0F - (1.0F - t) * (1.0F - t);
            float rad = blast.radius * (0.28F + 1.15F * ease);
            float alpha = Mth.clamp((1.0F - t) * 0.95F, 0.0F, 0.95F);

            Vector3f center = new Vector3f(
                    (float) (blast.x - camPos.x),
                    (float) (blast.y - camPos.y) + 0.16F,
                    (float) (blast.z - camPos.z)
            );

            // 1. Giant rotating golden-cyan ground computation mandala seals
            float gR = Mth.lerp(Mth.clamp(t * 1.4F, 0.0F, 1.0F), 1.00F, 0.62F);
            float gG = Mth.lerp(Mth.clamp(t * 1.4F, 0.0F, 1.0F), 0.92F, 1.00F);
            float gB = Mth.lerp(Mth.clamp(t * 1.4F, 0.0F, 1.0F), 0.65F, 0.92F);
            drawMandalaQuad(buffers, CIRCLE_MAIN_TEX, mat, nMat,
                    center, axisX, axisZ, upNorm,
                    rad, rad, t * 2.8F, gR, gG, gB, alpha * 0.92F);
            drawMandalaQuad(buffers, CIRCLE_OUTER_TEX, mat, nMat,
                    new Vector3f(center).add(0.0F, 0.08F, 0.0F), axisX, axisZ, upNorm,
                    rad * 1.28F, rad * 1.28F, -t * 2.1F, gR, gG, gB, alpha * 0.85F);
            drawMandalaQuad(buffers, CIRCLE_TRI_TEX, mat, nMat,
                    new Vector3f(center).add(0.0F, 0.14F, 0.0F), axisX, axisZ, upNorm,
                    rad * 0.72F, rad * 0.72F, t * 3.8F, 1.0F, 0.98F, 0.86F, alpha * 0.80F);

            // 2. Supersonic Horizontal Mach Condensation Shockwave Ring racing outward across terrain
            if (t < 0.72F) {
                float rt = t / 0.72F;
                float rEase = 1.0F - (1.0F - rt) * (1.0F - rt) * (1.0F - rt);
                float machRad = blast.radius * (0.25F + 1.75F * rEase);
                float machAlpha = Mth.clamp((1.0F - rt) * (1.0F - 0.3F * rt) * 0.92F, 0.0F, 0.92F);
                drawMandalaQuad(buffers, BLAST_RING_TEX, mat, nMat,
                        new Vector3f(center).add(0.0F, 0.65F + rt * 1.6F, 0.0F), axisX, axisZ, upNorm,
                        machRad, machRad, rt * 0.8F, 1.0F, 0.96F, 0.85F, machAlpha);
                // Elevated secondary condensation collar climbing the blast stem
                if (t > 0.08F && t < 0.62F) {
                    float ct = (t - 0.08F) / 0.54F;
                    float collarRad = blast.radius * (0.22F + 0.82F * ct);
                    float collarY = blast.radius * (0.18F + 0.58F * ct);
                    float collarAlpha = Mth.clamp(Mth.sin(ct * (float) Math.PI) * 0.78F, 0.0F, 0.78F);
                    drawMandalaQuad(buffers, BLAST_RING_TEX, mat, nMat,
                            new Vector3f(center).add(0.0F, collarY, 0.0F), axisX, axisZ, upNorm,
                            collarRad, collarRad, -ct * 1.1F, 0.92F, 0.98F, 1.0F, collarAlpha);
                }
            }

            // 3. Incandescent Fiery Plasma Fireball Dome expanding violently inside the shockwave
            if (t < 0.68F) {
                float ft = t / 0.68F;
                float fEase = 1.0F - (1.0F - ft) * (1.0F - ft);
                float fireR = Math.max(1.2F, blast.radius * 0.72F * fEase);
                float fireAlpha = Mth.clamp((1.0F - ft * ft) * 0.90F, 0.0F, 0.90F);
                float fireHalf = fireR * 0.48F;
                RenderType fireRt = cachedEmissive(BLAST_FIREBALL_TEX);
                VertexConsumer fireVc = buffers.getBuffer(fireRt);
                float fR = 1.0F;
                float fG = Mth.lerp(ft, 0.96F, 0.42F);
                float fB = Mth.lerp(ft, 0.82F, 0.10F);
                for (Vector3f dir : SPHERE_DIRS) {
                    if (dir.y < -0.35F) {
                        continue; // Keep dome anchored above crater floor
                    }
                    if (Math.abs(dir.y) < 0.92F) {
                        refAxis.set(0.0F, 1.0F, 0.0F);
                    } else {
                        refAxis.set(1.0F, 0.0F, 0.0F);
                    }
                    refAxis.cross(dir, tileRight).normalize();
                    dir.cross(tileRight, tileUp).normalize();
                    tileCenter.set(center).fma(fireR, dir);
                    drawSingleFace(mat, nMat, fireVc, tileCenter, tileRight, tileUp, dir, fireHalf,
                            fR, fG, fB, fireAlpha, false);
                }
                buffers.endBatch(fireRt);
            }

            // 4. Sky-Piercing Golden-Cyan Mana Pillar + Blinding Detonation Flash Core
            if (t < 0.56F) {
                float pt = t / 0.56F;
                float pAlpha = Mth.clamp((1.0F - pt) * (1.0F - 0.25F * pt) * 0.96F, 0.0F, 0.96F);
                float pillarH = blast.radius * (1.6F + 1.4F * pt);
                float pillarW = Math.max(1.4F, blast.radius * 0.28F * (1.0F - 0.52F * pt));
                float coreW = pillarW * 0.46F;
                RenderType beamRt = cachedEmissive(FLASH_BEAM_TEX);
                VertexConsumer beamVc = buffers.getBuffer(beamRt);
                Vector3f p0 = new Vector3f(center).add(0.0F, -1.0F, 0.0F);
                Vector3f p1 = new Vector3f(center).add(0.0F, pillarH, 0.0F);
                Vector3f dir = new Vector3f(0.0F, 1.0F, 0.0F);
                // Outer golden-cyan halo + inner white-hot beam core
                drawRibbonSegment(mat, nMat, beamVc, p0, p1, dir, axisX, pillarW, 0.96F, 0.92F, 0.72F, pAlpha * 0.85F);
                drawRibbonSegment(mat, nMat, beamVc, p0, p1, dir, axisZ, pillarW, 0.96F, 0.92F, 0.72F, pAlpha * 0.85F);
                drawRibbonSegment(mat, nMat, beamVc, p0, p1, dir, axisX, coreW, 0.96F, 1.0F, 1.0F, pAlpha);
                drawRibbonSegment(mat, nMat, beamVc, p0, p1, dir, axisZ, coreW, 0.96F, 1.0F, 1.0F, pAlpha);
                buffers.endBatch(beamRt);

                // Blinding initial flash core halo & starburst
                if (t < 0.26F) {
                    float ct = t / 0.26F;
                    float coreAlpha = Mth.clamp((1.0F - ct) * 0.98F, 0.0F, 0.98F);
                    drawBillboardTex(buffers, BLAST_CORE_TEX, mat, nMat,
                            new Vector3f(center).add(0.0F, blast.radius * 0.16F, 0.0F),
                            blast.radius * (0.65F + 0.95F * ct),
                            1.0F, 0.98F, 0.88F, coreAlpha);
                    drawBillboardStar(buffers, mat, nMat,
                            new Vector3f(center).add(0.0F, blast.radius * 0.14F, 0.0F),
                            blast.radius * (0.95F + 0.75F * ct),
                            1.0F, 0.98F, 0.92F, coreAlpha);
                }
            }

            // 5. Colossal Rising Mushroom Fireball Stem & Blooming Fiery Cloud Cap (0.06 .. 0.96)
            if (t > 0.05F && t < 0.96F) {
                float mt = (t - 0.05F) / 0.91F;
                float mEase = 1.0F - (1.0F - mt) * (1.0F - mt);
                float capHeight = blast.radius * (0.25F + 0.95F * mEase);
                float capSpread = blast.radius * (0.20F + 0.42F * mEase);
                float mAlpha = Mth.clamp(Math.min(mt * 5.0F, 1.0F) * (1.0F - mt) * 0.92F, 0.0F, 0.92F);
                float cR = Mth.lerp(mt, 1.0F, 0.82F);
                float cG = Mth.lerp(mt, 0.78F, 0.30F);
                float cB = Mth.lerp(mt, 0.35F, 0.08F);

                // Rising incandescent stem puffs
                for (int s = 0; s < 3; s++) {
                    float frac = (s + 0.5F) / 3.2F;
                    Vector3f stemPos = new Vector3f(center).add(0.0F, capHeight * frac, 0.0F);
                    float stemRad = blast.radius * (0.22F + 0.12F * frac) * (0.75F + 0.35F * mEase);
                    drawBillboardTex(buffers, BLAST_FIREBALL_TEX, mat, nMat, stemPos, stemRad,
                            cR, cG, cB, mAlpha * 0.78F);
                }
                // Blooming top mushroom fireball crown (center + 4 billowing lobes)
                Vector3f capCenter = new Vector3f(center).add(0.0F, capHeight, 0.0F);
                drawBillboardTex(buffers, BLAST_FIREBALL_TEX, mat, nMat, capCenter,
                        blast.radius * (0.34F + 0.30F * mEase),
                        1.0F, Mth.lerp(mt, 0.88F, 0.36F), Mth.lerp(mt, 0.50F, 0.10F), mAlpha);
                for (int k = 0; k < 4; k++) {
                    float ang = k * ((float) Math.PI * 0.5F) + mt * 0.55F;
                    Vector3f lobe = new Vector3f(capCenter)
                            .add(Mth.cos(ang) * capSpread, -blast.radius * 0.08F, Mth.sin(ang) * capSpread);
                    drawBillboardTex(buffers, BLAST_FIREBALL_TEX, mat, nMat, lobe,
                            blast.radius * (0.26F + 0.24F * mEase),
                            cR, cG, cB, mAlpha * 0.85F);
                }
            }
        }
        poseStack.popPose();
    }

    // ---- 2b. Speed-of-Sound Delayed Concussion Camera Shake ----------------
    @SubscribeEvent
    public static void onComputeCameraAngles(ViewportEvent.ComputeCameraAngles event) {
        if (BLAST_EFFECTS.isEmpty()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.isPaused()) {
            return;
        }
        Vec3 camPos = event.getCamera().getPosition();
        long nowMs = System.currentTimeMillis();
        float totalAmp = 0.0F;
        double phaseSeed = 0.0D;

        for (ArtilleryBlastEffect blast : BLAST_EFFECTS) {
            long age = nowMs - blast.startMs;
            if (age < 0L || age > BLAST_EFFECT_DURATION_MS) {
                continue;
            }
            double dist = camPos.distanceTo(new Vec3(blast.x, blast.y, blast.z));
            double maxDist = Math.max(76.0D, blast.radius * 3.8D);
            if (dist >= maxDist) {
                continue;
            }
            // Supersonic shockwave front travels outward (~200 blocks/s)
            long delayMs = (long) (dist * 5.0D);
            long waveAge = age - delayMs;
            if (waveAge < 0L || waveAge > 1650L) {
                continue;
            }
            float wt = waveAge / 1650.0F;
            float prox = (float) (1.0D - dist / maxDist);
            float env = (1.0F - wt) * (1.0F - wt);
            totalAmp += prox * prox * env * 4.8F;
            phaseSeed += waveAge * 0.068D;
        }

        if (totalAmp > 0.02F) {
            float clamped = Math.min(5.2F, totalAmp);
            float yawShake = (float) (Math.sin(phaseSeed * 1.15D) * Math.cos(phaseSeed * 0.43D)) * clamped;
            float pitchShake = (float) (Math.cos(phaseSeed * 1.37D) * Math.sin(phaseSeed * 0.61D)) * clamped * 0.85F;
            float rollShake = (float) Math.sin(phaseSeed * 0.92D) * clamped * 0.65F;
            event.setYaw(event.getYaw() + yawShake);
            event.setPitch(event.getPitch() + pitchShake);
            event.setRoll(event.getRoll() + rollShake);
        }
    }

    private static void renderSpellFlashes(PoseStack poseStack,
                                           MultiBufferSource.BufferSource buffers,
                                           Vec3 camPos,
                                           float partialTick,
                                           long nowMs,
                                           List<EntityKineticBullet> manaBullets) {
        Minecraft mc = Minecraft.getInstance();
        boolean firstPerson = mc.options.getCameraType().isFirstPerson();
        int localId = (mc.player != null) ? mc.player.getId() : -1;

        poseStack.pushPose();
        Matrix4f mat = poseStack.last().pose();
        Matrix3f nMat = poseStack.last().normal();

        RenderType beamRt = cachedEmissive(FLASH_BEAM_TEX);
        VertexConsumer beamVc = null;

        // 1. Brief tapered optical shot flash lance (crisp slim railgun trace, not a blocky plank)
        if (!SPELL_FLASHES.isEmpty()) {
            Iterator<SpellFlashEffect> it = SPELL_FLASHES.iterator();
            while (it.hasNext()) {
                SpellFlashEffect f = it.next();
                long maxLife = f.impactOnly ? 170L : (f.artillery ? 185L : 105L);
                long age = nowMs - f.startMs;
                if (age < 0L || age > maxLife) {
                    SPELL_FLASHES.remove(f);
                    continue;
                }
                if (f.impactOnly) {
                    continue;
                }
                float t = age / (float) maxLife;
                float fade = (1.0F - t) * (1.0F - t);

                Vector3f p0 = new Vector3f(
                        (float) (f.sx - camPos.x),
                        (float) (f.sy - camPos.y),
                        (float) (f.sz - camPos.z));
                Vector3f p1 = new Vector3f(
                        (float) (f.ex - camPos.x),
                        (float) (f.ey - camPos.y),
                        (float) (f.ez - camPos.z));

                Vector3f delta = new Vector3f(p1).sub(p0);
                float len = delta.length();
                if (len < 0.35F) {
                    continue;
                }
                Vector3f dir = new Vector3f(delta).mul(1.0F / len);
                // Advance tail slightly along the beam as it dissipates for a sleek high-velocity zip
                float headDist = Math.min(len, f.artillery ? Math.min(len, 64.0F) : Math.min(len, 34.0F));
                float tailDist = Math.min(headDist - 0.25F, headDist * (t * 0.45F));
                Vector3f segStart = new Vector3f(p0).fma(Math.max(0.08F, tailDist), dir);
                Vector3f segEnd = new Vector3f(p0).fma(headDist, dir);

                Vector3f perpA = new Vector3f();
                Vector3f ref = Math.abs(dir.y) < 0.90F ? new Vector3f(0.0F, 1.0F, 0.0F) : new Vector3f(1.0F, 0.0F, 0.0F);
                ref.cross(dir, perpA).normalize();
                Vector3f perpB = new Vector3f(dir).cross(perpA).normalize();

                float outerW = (f.artillery ? 0.088F : 0.044F) * (1.0F - 0.42F * t);
                float coreW = outerW * 0.40F;
                float outerAlpha = (f.artillery ? 0.78F : 0.62F) * fade;
                float coreAlpha = Math.min(1.0F, outerAlpha * 1.30F);

                // Imperial Gold outer glow for artillery blast, Arcane Cyan for enchant bullet
                float oR = f.artillery ? 1.00F : 0.32F;
                float oG = f.artillery ? 0.80F : 0.96F;
                float oB = f.artillery ? 0.26F : 1.00F;

                if (beamVc == null) {
                    beamVc = buffers.getBuffer(beamRt);
                }
                drawRibbonSegment(mat, nMat, beamVc, segStart, segEnd, dir, perpA, outerW, oR, oG, oB, outerAlpha);
                drawRibbonSegment(mat, nMat, beamVc, segStart, segEnd, dir, perpB, outerW, oR, oG, oB, outerAlpha);
                drawRibbonSegment(mat, nMat, beamVc, segStart, segEnd, dir, perpA, coreW, 1.00F, 0.99F, 0.94F, coreAlpha);
                drawRibbonSegment(mat, nMat, beamVc, segStart, segEnd, dir, perpB, coreW, 1.00F, 0.99F, 0.94F, coreAlpha);
            }
        }

        // 2. Active in-flight mana/artillery bullets: sleek tapered plasma comet bolt (head -> feathered tail)
        if (manaBullets != null) {
            for (EntityKineticBullet bullet : manaBullets) {
                boolean isArt = bullet.getPersistentData().getBoolean(TanyaMagicCombatEvents.NBT_ARTILLERY_BULLET);
                double bx = Mth.lerp(partialTick, bullet.xo, bullet.getX());
                double by = Mth.lerp(partialTick, bullet.yo, bullet.getY());
                double bz = Mth.lerp(partialTick, bullet.zo, bullet.getZ());
                Vec3 vel = bullet.getDeltaMovement();
                double speed = vel.length();
                if (speed < 0.05D) {
                    continue;
                }
                double distFromEye = Double.MAX_VALUE;
                Vec3 muzzleShift = Vec3.ZERO;
                if (bullet.getOwner() instanceof LivingEntity owner) {
                    Vec3 bPos = new Vec3(bx, by, bz);
                    distFromEye = bPos.distanceTo(owner.getEyePosition(partialTick));
                    if (distFromEye < 0.45D) {
                        continue;
                    }
                    Vec3 candidate = TanyaMuzzleTracker.getBulletConvergenceOffset(bullet, partialTick, distFromEye);
                    if (candidate.lengthSqr() < 4.0D) {
                        muzzleShift = candidate;
                    }
                }
                Vector3f dir = new Vector3f((float) (vel.x / speed), (float) (vel.y / speed), (float) (vel.z / speed));
                Vector3f head = new Vector3f(
                        (float) (bx + muzzleShift.x - camPos.x),
                        (float) (by + muzzleShift.y - camPos.y),
                        (float) (bz + muzzleShift.z - camPos.z));
                float streakLen = Math.min(isArt ? 4.2F : 2.3F, Math.max(0.75F, (float) speed * (isArt ? 0.85F : 0.65F)));
                if (distFromEye < Double.MAX_VALUE) {
                    streakLen = Math.min(streakLen, (float) Math.max(0.20D, distFromEye - 0.25D));
                }
                Vector3f tail = new Vector3f(head).fma(-streakLen, dir);

                Vector3f perpA = new Vector3f();
                Vector3f ref = Math.abs(dir.y) < 0.90F ? new Vector3f(0.0F, 1.0F, 0.0F) : new Vector3f(1.0F, 0.0F, 0.0F);
                ref.cross(dir, perpA).normalize();
                Vector3f perpB = new Vector3f(dir).cross(perpA).normalize();

                if (beamVc == null) {
                    beamVc = buffers.getBuffer(beamRt);
                }
                float wOuter = isArt ? 0.105F : 0.052F;
                float wCore = wOuter * 0.42F;
                float bR = isArt ? 1.00F : 0.36F;
                float bG = isArt ? 0.82F : 0.96F;
                float bB = isArt ? 0.28F : 1.00F;
                drawRibbonSegment(mat, nMat, beamVc, tail, head, dir, perpA, wOuter, bR, bG, bB, 0.85F);
                drawRibbonSegment(mat, nMat, beamVc, tail, head, dir, perpB, wOuter, bR, bG, bB, 0.85F);
                drawRibbonSegment(mat, nMat, beamVc, tail, head, dir, perpA, wCore, 1.00F, 0.99F, 0.94F, 0.96F);
                drawRibbonSegment(mat, nMat, beamVc, tail, head, dir, perpB, wCore, 1.00F, 0.99F, 0.94F, 0.96F);
            }
        }

        if (beamVc != null) {
            buffers.endBatch(beamRt);
        }

        // 3. Crisp barrel muzzle glints, expanding artillery muzzle rings, impact flash stars & bullet tip sparks
        for (SpellFlashEffect f : SPELL_FLASHES) {
            long age = nowMs - f.startMs;
            if (f.impactOnly) {
                if (age < 0L || age > 170L) {
                    continue;
                }
                float t = age / 170.0F;
                float fade = (1.0F - t) * (1.0F - t);
                Vector3f pos = new Vector3f(
                        (float) (f.ex - camPos.x),
                        (float) (f.ey - camPos.y),
                        (float) (f.ez - camPos.z));
                drawBillboardStar(buffers, mat, nMat, pos, 0.55F + 0.65F * t, 0.68F, 0.98F, 1.00F, fade * 0.92F);
            } else {
                long glintLife = f.artillery ? 150L : 80L;
                if (age < 0L || age > glintLife) {
                    continue;
                }
                float gt = age / (float) glintLife;
                float gFade = (1.0F - gt) * (1.0F - gt);
                boolean fpLocal = firstPerson && f.shooterId == localId;
                float glintSize = fpLocal
                        ? (f.artillery ? 0.26F : 0.15F)
                        : (f.artillery ? 0.52F : 0.26F);
                Vector3f muzzlePos = new Vector3f(
                        (float) (f.sx - camPos.x),
                        (float) (f.sy - camPos.y),
                        (float) (f.sz - camPos.z));
                float mR = f.artillery ? 1.00F : 0.65F;
                float mG = f.artillery ? 0.90F : 0.98F;
                float mB = f.artillery ? 0.52F : 1.00F;
                drawBillboardStar(buffers, mat, nMat, muzzlePos,
                        glintSize * (0.72F + 0.48F * gt),
                        mR, mG, mB, gFade * (fpLocal ? 0.72F : 0.94F));

                // Expanding golden recoil sigil ring at muzzle on artillery shot in 3rd person
                if (f.artillery && !fpLocal) {
                    Vector3f shotDir = new Vector3f(
                            (float) (f.ex - f.sx),
                            (float) (f.ey - f.sy),
                            (float) (f.ez - f.sz));
                    if (shotDir.lengthSquared() > 1.0E-4F) {
                        shotDir.normalize();
                        Vector3f refUp = Math.abs(shotDir.y) < 0.92F ? new Vector3f(0.0F, 1.0F, 0.0F) : new Vector3f(1.0F, 0.0F, 0.0F);
                        Vector3f sRight = new Vector3f(shotDir).cross(refUp).normalize();
                        Vector3f sUp = new Vector3f(sRight).cross(shotDir).normalize();
                        float ringR = 0.28F + 0.68F * gt;
                        drawMandalaQuad(buffers, CIRCLE_RETICLE_TEX, mat, nMat,
                                muzzlePos, sRight, sUp, shotDir,
                                ringR, ringR, gt * 1.8F, 1.00F, 0.86F, 0.36F, gFade * 0.85F);
                    }
                }
            }
        }

        if (manaBullets != null) {
            for (EntityKineticBullet bullet : manaBullets) {
                boolean isArt = bullet.getPersistentData().getBoolean(TanyaMagicCombatEvents.NBT_ARTILLERY_BULLET);
                double bx = Mth.lerp(partialTick, bullet.xo, bullet.getX());
                double by = Mth.lerp(partialTick, bullet.yo, bullet.getY());
                double bz = Mth.lerp(partialTick, bullet.zo, bullet.getZ());
                Vec3 muzzleShift = Vec3.ZERO;
                if (bullet.getOwner() instanceof LivingEntity owner) {
                    double distFromEye = new Vec3(bx, by, bz).distanceTo(owner.getEyePosition(partialTick));
                    if (distFromEye < 0.45D) {
                        continue;
                    }
                    Vec3 candidate = TanyaMuzzleTracker.getBulletConvergenceOffset(bullet, partialTick, distFromEye);
                    if (candidate.lengthSqr() < 4.0D) {
                        muzzleShift = candidate;
                    }
                }
                Vector3f head = new Vector3f(
                        (float) (bx + muzzleShift.x - camPos.x),
                        (float) (by + muzzleShift.y - camPos.y),
                        (float) (bz + muzzleShift.z - camPos.z));
                if (isArt) {
                    drawBillboardStar(buffers, mat, nMat, head, 0.34F, 1.00F, 0.92F, 0.62F, 0.95F);
                } else {
                    drawBillboardStar(buffers, mat, nMat, head, 0.18F, 0.72F, 0.98F, 1.00F, 0.90F);
                }
            }
        }

        poseStack.popPose();
    }

    private static void drawBillboardStar(MultiBufferSource.BufferSource buffers,
                                          Matrix4f mat, Matrix3f nMat,
                                          Vector3f center, float halfSize,
                                          float r, float g, float b, float alpha) {
        drawBillboardTex(buffers, FLASH_STAR_TEX, mat, nMat, center, halfSize, r, g, b, alpha);
    }

    private static void drawBillboardTex(MultiBufferSource.BufferSource buffers,
                                         ResourceLocation tex,
                                         Matrix4f mat, Matrix3f nMat,
                                         Vector3f center, float halfSize,
                                         float r, float g, float b, float alpha) {
        if (alpha <= 0.01F || halfSize <= 0.01F) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        float yawRad = (float) Math.toRadians(mc.gameRenderer.getMainCamera().getYRot());
        float pitchRad = (float) Math.toRadians(mc.gameRenderer.getMainCamera().getXRot());
        Vector3f camFwd = new Vector3f(
                -Mth.sin(yawRad) * Mth.cos(pitchRad),
                -Mth.sin(pitchRad),
                Mth.cos(yawRad) * Mth.cos(pitchRad)).normalize();
        Vector3f camRight = new Vector3f(-Mth.cos(yawRad), 0.0F, -Mth.sin(yawRad)).normalize();
        Vector3f camUp = new Vector3f(camRight).cross(camFwd).normalize();
        Vector3f backNorm = new Vector3f(camFwd).negate();
        drawMandalaQuad(buffers, tex, mat, nMat,
                center, camRight, camUp, backNorm,
                halfSize, halfSize, 0.0F, r, g, b, alpha);
    }

    private static void drawRibbonSegment(Matrix4f mat, Matrix3f nMat, VertexConsumer vc,
                                          Vector3f p0, Vector3f p1,
                                          Vector3f dir, Vector3f sideAxis, float halfWidth,
                                          float r, float g, float b, float alpha) {
        if (alpha <= 0.01F || halfWidth <= 0.001F) {
            return;
        }
        Vector3f norm = new Vector3f(dir).cross(sideAxis).normalize();
        Vector3f v0 = new Vector3f(p0).fma(-halfWidth, sideAxis);
        Vector3f v1 = new Vector3f(p0).fma(halfWidth, sideAxis);
        Vector3f v2 = new Vector3f(p1).fma(halfWidth, sideAxis);
        Vector3f v3 = new Vector3f(p1).fma(-halfWidth, sideAxis);
        emitTexturedQuad(mat, nMat, vc, v0, v1, v2, v3, norm, r, g, b, alpha);
        Vector3f revNorm = new Vector3f(norm).negate();
        emitTexturedQuad(mat, nMat, vc, v3, v2, v1, v0, revNorm, r, g, b, alpha);
    }

    private static void drawMandalaQuad(MultiBufferSource.BufferSource buffers,
                                        ResourceLocation tex,
                                        Matrix4f mat, Matrix3f nMat,
                                        Vector3f center, Vector3f axisX, Vector3f axisY, Vector3f normal,
                                        float halfW, float halfH, float rotRad,
                                        float r, float g, float b, float alpha) {
        if (alpha <= 0.01F || halfW <= 0.01F || halfH <= 0.01F) {
            return;
        }
        RenderType rt = cachedEmissive(tex);
        VertexConsumer vc = buffers.getBuffer(rt);

        float cr = Mth.cos(rotRad);
        float sr = Mth.sin(rotRad);
        Vector3f rx = new Vector3f(axisX).mul(cr).fma(sr, axisY);
        Vector3f ry = new Vector3f(axisX).mul(-sr).fma(cr, axisY);

        Vector3f bl = new Vector3f(center).fma(-halfW, rx).fma(-halfH, ry);
        Vector3f br = new Vector3f(center).fma(halfW, rx).fma(-halfH, ry);
        Vector3f tr = new Vector3f(center).fma(halfW, rx).fma(halfH, ry);
        Vector3f tl = new Vector3f(center).fma(-halfW, rx).fma(halfH, ry);

        emitTexturedQuad(mat, nMat, vc, bl, br, tr, tl, normal, r, g, b, alpha);
        Vector3f revNorm = new Vector3f(normal).negate();
        emitTexturedQuad(mat, nMat, vc, tl, tr, br, bl, revNorm, r, g, b, alpha * 0.82F);
        buffers.endBatch(rt);
    }

    private static void renderLocalizedHitBarrier(PoseStack poseStack,
                                                  VertexConsumer vc,
                                                  Vec3 camPos,
                                                  LivingEntity entity,
                                                  ClientTanyaState.Entry state,
                                                  float partialTick,
                                                  long nowMs,
                                                  boolean firstPersonLocal) {
        double ex = Mth.lerp(partialTick, entity.xo, entity.getX());
        double ey = Mth.lerp(partialTick, entity.yo, entity.getY()) + entity.getBbHeight() * 0.52D;
        double ez = Mth.lerp(partialTick, entity.zo, entity.getZ());

        Vector3f sphereCenter = new Vector3f(
                (float) (ex - camPos.x),
                (float) (ey - camPos.y),
                (float) (ez - camPos.z)
        );
        Vector3f toCam = new Vector3f(-sphereCenter.x, -sphereCenter.y, -sphereCenter.z);
        if (toCam.lengthSquared() > 1.0E-5F) {
            toCam.normalize();
        } else {
            toCam.set(0.0F, 0.0F, 1.0F);
        }

        Vector3f camForward = new Vector3f(0.0F, 0.0F, 1.0F);
        if (firstPersonLocal) {
            Minecraft mc = Minecraft.getInstance();
            float yawRad = (float) Math.toRadians(mc.gameRenderer.getMainCamera().getYRot());
            float pitchRad = (float) Math.toRadians(mc.gameRenderer.getMainCamera().getXRot());
            camForward.set(
                    -Mth.sin(yawRad) * Mth.cos(pitchRad),
                    -Mth.sin(pitchRad),
                    Mth.cos(yawRad) * Mth.cos(pitchRad)).normalize();
        }

        float timeSec = (nowMs % 100000L) / 1000.0F;
        float baseRadius = Math.max(1.18F, entity.getBbWidth() * 1.15F + 0.48F);

        float spin = timeSec * 0.22F;
        float cosSpin = Mth.cos(spin);
        float sinSpin = Mth.sin(spin);

        poseStack.pushPose();
        Matrix4f mat = poseStack.last().pose();
        Matrix3f nMat = poseStack.last().normal();

        Vector3f worldDir = new Vector3f();
        Vector3f tileCenter = new Vector3f();
        Vector3f refAxis = new Vector3f();
        Vector3f tileRight = new Vector3f();
        Vector3f tileUp = new Vector3f();
        Vector3f revNorm = new Vector3f();

        int passCount = firstPersonLocal ? 1 : 2;
        for (int pass = 0; pass < passCount; pass++) {
            for (int i = 0; i < BARRIER_HEX_DIRS.length; i++) {
                Vector3f localDir = BARRIER_HEX_DIRS[i];
                worldDir.set(
                        localDir.x * cosSpin + localDir.z * sinSpin,
                        localDir.y,
                        -localDir.x * sinSpin + localDir.z * cosSpin
                ).normalize();

                if (!firstPersonLocal) {
                    boolean frontHemisphere = worldDir.dot(toCam) >= 0.05F;
                    if ((pass == 0 && frontHemisphere) || (pass == 1 && !frontHemisphere)) {
                        continue;
                    }
                }

                // Evaluate localized impact ripple across active hits; skip untouched sectors!
                float maxAlpha = 0.0F;
                float maxGlow = 0.0F;
                float maxPop = 0.0F;
                for (ClientTanyaState.BarrierImpact imp : state.barrierImpacts) {
                    long age = nowMs - imp.startMs;
                    if (age < 0L || age > 650L) {
                        continue;
                    }
                    float dot = worldDir.x * imp.dirX + worldDir.y * imp.dirY + worldDir.z * imp.dirZ;
                    if (dot <= 0.34F) {
                        continue;
                    }
                    float t = age / 650.0F;
                    float inv = 1.0F - t;
                    float easeOut = 1.0F - inv * inv;
                    float waveDot = Mth.lerp(easeOut, 0.99F, 0.42F);
                    float waveDist = dot - waveDot;
                    float waveGlow = (float) Math.exp(-(waveDist * waveDist) / 0.024D);
                    float coreFlash = (dot > 0.72F && t < 0.35F)
                            ? (1.0F - t / 0.35F) * ((dot - 0.72F) / 0.28F)
                            : 0.0F;
                    float coneNorm = Mth.clamp((dot - 0.34F) / 0.24F, 0.0F, 1.0F);
                    float coneFade = coneNorm * coneNorm * (3.0F - 2.0F * coneNorm);
                    float timeFade = (1.0F - t) * (1.0F - 0.35F * t);

                    float energy = Mth.clamp((0.36F + 0.78F * waveGlow + 0.65F * coreFlash) * coneFade * timeFade * imp.intensity, 0.0F, 1.0F);
                    if (energy > maxAlpha) {
                        maxAlpha = energy;
                    }
                    float glow = Mth.clamp((waveGlow * 0.75F + coreFlash) * timeFade, 0.0F, 1.0F);
                    if (glow > maxGlow) {
                        maxGlow = glow;
                    }
                    float pop = waveGlow * timeFade * imp.intensity;
                    if (pop > maxPop) {
                        maxPop = pop;
                    }
                }

                if (maxAlpha < 0.02F) {
                    continue;
                }

                if (Math.abs(worldDir.y) < 0.92F) {
                    refAxis.set(0.0F, 1.0F, 0.0F);
                } else {
                    refAxis.set(1.0F, 0.0F, 0.0F);
                }
                refAxis.cross(worldDir, tileRight).normalize();
                worldDir.cross(tileRight, tileUp).normalize();

                float tileRadius = baseRadius + 0.055F * Mth.clamp(maxPop, 0.0F, 1.3F);
                float tileHalfSize = baseRadius * (0.235F + 0.045F * maxGlow);
                tileCenter.set(sphereCenter).fma(tileRadius, worldDir);

                // White-hot arcane core at impact crest, electric cyan on surrounding hex cells
                float rTint = Mth.lerp(maxGlow, 0.28F, 1.00F);
                float gTint = Mth.lerp(maxGlow, 0.94F, 1.00F);
                float bTint = 1.00F;

                if (firstPersonLocal) {
                    float lookAlign = worldDir.dot(camForward);
                    float sightFade = 1.0F - Mth.clamp((lookAlign - 0.58F) / 0.38F, 0.0F, 0.62F);
                    float fpAlpha = Mth.clamp(maxAlpha * 0.76F * sightFade, 0.02F, 0.85F);
                    revNorm.set(worldDir).negate();
                    drawSingleFace(mat, nMat, vc, tileCenter, tileRight, tileUp, revNorm, tileHalfSize,
                            rTint, gTint, bTint, fpAlpha, true);
                } else if (pass == 0) {
                    float backAlpha = Mth.clamp(maxAlpha * 0.62F, 0.02F, 0.72F);
                    revNorm.set(worldDir).negate();
                    drawSingleFace(mat, nMat, vc, tileCenter, tileRight, tileUp, revNorm, tileHalfSize,
                            rTint, gTint, bTint, backAlpha, true);
                } else {
                    float frontAlpha = Mth.clamp(maxAlpha * 0.96F, 0.04F, 0.98F);
                    drawSingleFace(mat, nMat, vc, tileCenter, tileRight, tileUp, worldDir, tileHalfSize,
                            rTint, gTint, bTint, frontAlpha, false);
                }
            }
        }

        poseStack.popPose();
    }

    private static void renderBarrierImpactSigils(PoseStack poseStack,
                                                  MultiBufferSource.BufferSource buffers,
                                                  Vec3 camPos,
                                                  LivingEntity entity,
                                                  ClientTanyaState.Entry state,
                                                  float partialTick,
                                                  long nowMs,
                                                  boolean firstPersonLocal) {
        double ex = Mth.lerp(partialTick, entity.xo, entity.getX());
        double ey = Mth.lerp(partialTick, entity.yo, entity.getY()) + entity.getBbHeight() * 0.52D;
        double ez = Mth.lerp(partialTick, entity.zo, entity.getZ());

        Vector3f sphereCenter = new Vector3f(
                (float) (ex - camPos.x),
                (float) (ey - camPos.y),
                (float) (ez - camPos.z)
        );
        float baseRadius = Math.max(1.18F, entity.getBbWidth() * 1.15F + 0.48F);

        poseStack.pushPose();
        Matrix4f mat = poseStack.last().pose();
        Matrix3f nMat = poseStack.last().normal();

        Vector3f impDir = new Vector3f();
        Vector3f hitPos = new Vector3f();
        Vector3f refAxis = new Vector3f();
        Vector3f right = new Vector3f();
        Vector3f up = new Vector3f();

        for (ClientTanyaState.BarrierImpact imp : state.barrierImpacts) {
            long age = nowMs - imp.startMs;
            if (age < 0L || age > 420L) {
                continue;
            }
            impDir.set(imp.dirX, imp.dirY, imp.dirZ).normalize();
            hitPos.set(sphereCenter).fma(baseRadius + 0.045F, impDir);

            if (Math.abs(impDir.y) < 0.92F) {
                refAxis.set(0.0F, 1.0F, 0.0F);
            } else {
                refAxis.set(1.0F, 0.0F, 0.0F);
            }
            refAxis.cross(impDir, right).normalize();
            impDir.cross(right, up).normalize();

            float t = age / 420.0F;
            float fade = (1.0F - t) * (1.0F - t);
            float fpScale = firstPersonLocal ? 0.65F : 1.0F;
            float ringR = (0.22F + 0.68F * (1.0F - (1.0F - t) * (1.0F - t))) * fpScale;

            drawMandalaQuad(buffers, CIRCLE_RETICLE_TEX, mat, nMat,
                    hitPos, right, up, impDir,
                    ringR, ringR, t * 2.1F,
                    0.45F, 0.98F, 1.00F, fade * 0.85F * fpScale);

            if (age < 170L) {
                float st = age / 170.0F;
                float sFade = (1.0F - st) * (1.0F - st);
                drawBillboardStar(buffers, mat, nMat, hitPos,
                        (0.38F + 0.34F * st) * fpScale,
                        0.72F, 0.99F, 1.00F, sFade * 0.92F * fpScale);
            }
        }

        poseStack.popPose();
    }

    private static void drawSingleFace(Matrix4f mat, Matrix3f nMat, VertexConsumer vc,
                                       Vector3f center, Vector3f axisX, Vector3f axisY, Vector3f normal,
                                       float halfSize,
                                       float r, float g, float b, float alpha,
                                       boolean reverseWinding) {
        Vector3f bl = new Vector3f(center).fma(-halfSize, axisX).fma(-halfSize, axisY);
        Vector3f br = new Vector3f(center).fma(halfSize, axisX).fma(-halfSize, axisY);
        Vector3f tr = new Vector3f(center).fma(halfSize, axisX).fma(halfSize, axisY);
        Vector3f tl = new Vector3f(center).fma(-halfSize, axisX).fma(halfSize, axisY);

        if (reverseWinding) {
            emitTexturedQuad(mat, nMat, vc, tl, tr, br, bl, normal, r, g, b, alpha);
        } else {
            emitTexturedQuad(mat, nMat, vc, bl, br, tr, tl, normal, r, g, b, alpha);
        }
    }

    private static void emitTexturedQuad(Matrix4f mat, Matrix3f nMat, VertexConsumer vc,
                                         Vector3f v0, Vector3f v1, Vector3f v2, Vector3f v3,
                                         Vector3f norm,
                                         float r, float g, float b, float alpha) {
        vc.vertex(mat, v0.x, v0.y, v0.z).color(r, g, b, alpha).uv(0.0F, 1.0F)
                .overlayCoords(OverlayTexture.NO_OVERLAY).uv2(LightTexture.FULL_BRIGHT)
                .normal(nMat, norm.x, norm.y, norm.z).endVertex();
        vc.vertex(mat, v1.x, v1.y, v1.z).color(r, g, b, alpha).uv(1.0F, 1.0F)
                .overlayCoords(OverlayTexture.NO_OVERLAY).uv2(LightTexture.FULL_BRIGHT)
                .normal(nMat, norm.x, norm.y, norm.z).endVertex();
        vc.vertex(mat, v2.x, v2.y, v2.z).color(r, g, b, alpha).uv(1.0F, 0.0F)
                .overlayCoords(OverlayTexture.NO_OVERLAY).uv2(LightTexture.FULL_BRIGHT)
                .normal(nMat, norm.x, norm.y, norm.z).endVertex();
        vc.vertex(mat, v3.x, v3.y, v3.z).color(r, g, b, alpha).uv(0.0F, 0.0F)
                .overlayCoords(OverlayTexture.NO_OVERLAY).uv2(LightTexture.FULL_BRIGHT)
                .normal(nMat, norm.x, norm.y, norm.z).endVertex();
    }

    // ---- 3. Minimal Type-95 Mana & Ability HUD + Detonation Flash Overlay ---
    @SubscribeEvent
    public static void onRenderHud(RenderGuiOverlayEvent.Post event) {
        if (event.getOverlay() != VanillaGuiOverlay.HOTBAR.type()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        Player player = mc.player;
        if (player == null || mc.options.hideGui) {
            return;
        }

        GuiGraphics gg = event.getGuiGraphics();
        int sw = mc.getWindow().getGuiScaledWidth();
        int sh = mc.getWindow().getGuiScaledHeight();

        // Brief blinding atmospheric flash when witnessing an Explosion Formula detonation
        if (!BLAST_EFFECTS.isEmpty()) {
            long nowMs = System.currentTimeMillis();
            Vec3 eye = player.getEyePosition();
            float flashAlpha = 0.0F;
            for (ArtilleryBlastEffect blast : BLAST_EFFECTS) {
                long age = nowMs - blast.startMs;
                if (age < 0L || age > 520L) {
                    continue;
                }
                double dist = eye.distanceTo(new Vec3(blast.x, blast.y, blast.z));
                double maxDist = Math.max(96.0D, blast.radius * 4.5D);
                if (dist >= maxDist) {
                    continue;
                }
                float ft = age / 520.0F;
                float prox = (float) (1.0D - dist / maxDist);
                flashAlpha = Math.max(flashAlpha, (1.0F - ft) * (1.0F - ft) * prox * 0.52F);
            }
            if (flashAlpha > 0.01F) {
                int a = Mth.clamp(Math.round(flashAlpha * 255.0F), 0, 140);
                gg.fill(0, 0, sw, sh, (a << 24) | 0xFFF7E2);
            }
        }

        if (!TanyaFlightEvents.hasFullTanyaSet(player)) {
            return;
        }
        ClientTanyaState.Entry state = ClientTanyaState.get(player.getId());
        if (state == null) {
            return;
        }

        String bTag = state.barrierActive ? "§b[B]SHLD" : "§7[B]SHLD";
        String nTag = state.infusionActive ? "§b[N]SPL" : "§7[N]SPL";
        String xTag = state.boostActive ? "§e⚡[X]BST" : "§7[X]BST";
        String hTag;
        if (state.artilleryCastTicks > 0) {
            int pct = Mth.clamp(Math.round((1.0F - (float) state.artilleryCastTicks / Math.max(1, state.artilleryCastMax)) * 100.0F), 0, 100);
            hTag = "§e[H]" + pct + "%";
        } else if (state.artilleryArmed) {
            hTag = "§a✦[H]RDY";
        } else if (state.artilleryCooldownTicks > 0) {
            int sec = Math.max(1, (state.artilleryCooldownTicks + 19) / 20);
            hTag = "§7[H]" + sec + "s";
        } else {
            hTag = "§b[H]BLST";
        }
        String label = bTag + " " + nTag + " " + xTag + " " + hTag;

        int barW = Math.max(136, mc.font.width(label) + 2);
        int x = Math.min(sw - barW - 4, sw / 2 + 94);
        int y = sh - 22;

        gg.fill(x - 2, y - 12, x + barW + 2, y + 10, 0x9910141A);
        gg.fill(x, y + 1, x + barW, y + 6, 0xFF1A232B);

        float ratio = Mth.clamp((float) state.manaTicks / (float) Math.max(1, state.maxManaTicks), 0.0F, 1.0F);
        int fillW = Math.round(barW * ratio);
        int barCol;
        if (ratio < 0.15F) {
            barCol = 0xFFFF4D4D;
        } else if (state.boostActive && state.flying) {
            barCol = 0xFFFFD84D;
        } else {
            barCol = state.barrierActive ? 0xFF42FFF6 : 0xFF1CE2D8;
        }
        if (fillW > 0) {
            gg.fill(x, y + 1, x + fillW, y + 6, barCol);
        }

        gg.drawString(mc.font, label, x, y - 9, 0xFFFFFF, true);
    }
}
