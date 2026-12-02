package com.poseidon.sem_classsystem.client.particle;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleProvider;
import net.minecraft.client.particle.ParticleRenderType;
import net.minecraft.client.particle.SpriteSet;
import net.minecraft.client.particle.TextureSheetParticle;
import net.minecraft.core.particles.SimpleParticleType;

/**
 * Floating medical cross particle used during Medic field triage and treatment completion.
 */
public class MedCrossParticle extends TextureSheetParticle {

    protected MedCrossParticle(ClientLevel level, double x, double y, double z,
                               double xd, double yd, double zd, SpriteSet sprite) {
        super(level, x, y, z, xd, yd, zd);
        this.lifetime = 24 + this.random.nextInt(10);
        this.gravity = -0.012F;
        this.quadSize = 0.11F + this.random.nextFloat() * 0.04F;
        this.hasPhysics = false;
        this.friction = 0.90F;
        this.xd = xd == 0.0 ? this.random.nextGaussian() * 0.005 : xd;
        this.yd = Math.max(0.018, yd + 0.022 + this.random.nextDouble() * 0.012);
        this.zd = zd == 0.0 ? this.random.nextGaussian() * 0.005 : zd;
        this.setSpriteFromAge(sprite);
    }

    @Override
    public void tick() {
        super.tick();
        this.xd += Math.sin(this.age * 0.35) * 0.0015;
        float half = this.lifetime / 2.0F;
        this.alpha = this.age < 4 ? this.age / 4.0F
                : Math.min(1.0F, Math.max(0.0F, (this.lifetime - this.age) / half));
    }

    @Override
    public ParticleRenderType getRenderType() {
        return ParticleRenderType.PARTICLE_SHEET_TRANSLUCENT;
    }

    public static class Provider implements ParticleProvider<SimpleParticleType> {
        private final SpriteSet sprite;

        public Provider(SpriteSet sprite) {
            this.sprite = sprite;
        }

        @Override
        public Particle createParticle(SimpleParticleType type, ClientLevel level,
                                       double x, double y, double z,
                                       double xd, double yd, double zd) {
            return new MedCrossParticle(level, x, y, z, xd, yd, zd, this.sprite);
        }
    }
}
