// Client-only - manages seamless looping aerial mana-thruster SFX for flying
// players and units wearing the full Type-95 Imperial Aerial Mage set.
// Pitch and volume surge dynamically with airspeed and Booster Mode ([X]).
package com.poseidon.sem_classsystem.client;

import com.poseidon.sem_classsystem.SemClassSystem;
import com.poseidon.sem_classsystem.registry.SemcsRegistries;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

@Mod.EventBusSubscriber(modid = SemClassSystem.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class TanyaFlightSoundHandler {

    private static final double MAX_HEAR_DIST_SQ = 52.0D * 52.0D;
    private static final Map<Integer, FlightLoopSound> ACTIVE_SOUNDS = new HashMap<>();

    private TanyaFlightSoundHandler() {
    }

    @SubscribeEvent
    public static void onClientLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        stopAll();
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null || mc.isPaused()) {
            return;
        }

        // Prune finished or invalid loops
        Iterator<Map.Entry<Integer, FlightLoopSound>> it = ACTIVE_SOUNDS.entrySet().iterator();
        while (it.hasNext()) {
            FlightLoopSound snd = it.next().getValue();
            if (snd.isStopped()) {
                it.remove();
            }
        }

        // Start loop for local player & nearby flying Tanya-equipped entities
        for (Entity entity : mc.level.entitiesForRendering()) {
            if (!(entity instanceof LivingEntity living) || !living.isAlive() || living.isSpectator()) {
                continue;
            }
            if (!TanyaFlightAnim.isType95Flying(living)) {
                continue;
            }
            if (living != mc.player && living.distanceToSqr(mc.player) > MAX_HEAR_DIST_SQ) {
                continue;
            }
            int id = living.getId();
            FlightLoopSound existing = ACTIVE_SOUNDS.get(id);
            if (existing == null || existing.isStopped()) {
                FlightLoopSound sound = new FlightLoopSound(living, living == mc.player);
                ACTIVE_SOUNDS.put(id, sound);
                mc.getSoundManager().play(sound);
            }
        }
    }

    private static void stopAll() {
        for (FlightLoopSound s : ACTIVE_SOUNDS.values()) {
            s.forceStop();
        }
        ACTIVE_SOUNDS.clear();
    }

    private static final class FlightLoopSound extends AbstractTickableSoundInstance {

        private final LivingEntity entity;
        private final boolean localPlayer;
        private float fade = 0.05F;
        private float smoothSpeed = 0.0F;
        private float smoothBoost = 0.0F;

        FlightLoopSound(LivingEntity entity, boolean localPlayer) {
            super(SemcsRegistries.TANYA_FLIGHT_LOOP.get(), SoundSource.PLAYERS, SoundInstance.createUnseededRandom());
            this.entity = entity;
            this.localPlayer = localPlayer;
            this.looping = true;
            this.delay = 0;
            this.relative = localPlayer;
            this.attenuation = localPlayer ? Attenuation.NONE : Attenuation.LINEAR;
            this.volume = 0.02F;
            this.pitch = 0.88F;
            this.x = localPlayer ? 0.0D : entity.getX();
            this.y = localPlayer ? 0.0D : entity.getY();
            this.z = localPlayer ? 0.0D : entity.getZ();
        }

        void forceStop() {
            this.stop();
        }

        @Override
        public boolean canStartSilent() {
            return true;
        }

        @Override
        public void tick() {
            Minecraft mc = Minecraft.getInstance();
            if (mc.level == null || mc.player == null || !this.entity.isAlive() || this.entity.isRemoved()) {
                this.stop();
                return;
            }

            boolean stillFlying = TanyaFlightAnim.isType95Flying(this.entity)
                    && (this.localPlayer || this.entity.distanceToSqr(mc.player) <= MAX_HEAR_DIST_SQ);

            if (stillFlying) {
                this.fade = Math.min(1.0F, this.fade + 0.14F);
            } else {
                this.fade = Math.max(0.0F, this.fade - 0.16F);
                if (this.fade <= 0.01F) {
                    this.stop();
                    return;
                }
            }

            if (!this.localPlayer) {
                this.x = this.entity.getX();
                this.y = this.entity.getY() + this.entity.getBbHeight() * 0.45D;
                this.z = this.entity.getZ();
            }

            double dx = this.entity.getX() - this.entity.xo;
            double dy = this.entity.getY() - this.entity.yo;
            double dz = this.entity.getZ() - this.entity.zo;
            float instSpeed = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (instSpeed > 3.0F) {
                instSpeed = 0.0F;
            }
            this.smoothSpeed = Mth.lerp(0.20F, this.smoothSpeed, instSpeed);

            boolean boosting = ClientTanyaState.isBoostActive(this.entity.getId());
            this.smoothBoost = Mth.lerp(0.18F, this.smoothBoost, boosting ? 1.0F : 0.0F);

            float speedFactor = Mth.clamp(this.smoothSpeed / 0.55F, 0.0F, 1.0F);
            float baseVol = this.localPlayer
                    ? (0.24F + 0.22F * speedFactor + 0.24F * this.smoothBoost)
                    : (0.40F + 0.28F * speedFactor + 0.25F * this.smoothBoost);
            this.volume = Mth.clamp(baseVol * this.fade, 0.01F, 0.95F);

            float targetPitch = 0.84F + 0.30F * speedFactor + 0.40F * this.smoothBoost;
            this.pitch = Mth.clamp(targetPitch, 0.75F, 1.75F);
        }
    }
}
