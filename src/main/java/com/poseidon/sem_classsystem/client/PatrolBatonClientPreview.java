package com.poseidon.sem_classsystem.client;

import com.poseidon.sem_classsystem.SemClassSystem;
import com.poseidon.sem_classsystem.item.PatrolBatonItem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.joml.Vector3f;

/**
 * Renders an ambient tactical particle preview of the waypoints stored on the
 * held Patrol Baton so players can inspect routes in-world without a map.
 */
@Mod.EventBusSubscriber(modid = SemClassSystem.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class PatrolBatonClientPreview {

    private static final DustParticleOptions START_MARKER =
            new DustParticleOptions(new Vector3f(0.20F, 0.95F, 0.45F), 1.35F);
    private static final DustParticleOptions NODE_MARKER =
            new DustParticleOptions(new Vector3f(0.95F, 0.82F, 0.22F), 1.15F);
    private static final DustParticleOptions LINK_DOT =
            new DustParticleOptions(new Vector3f(0.28F, 0.85F, 0.95F), 0.75F);

    private PatrolBatonClientPreview() {
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        Player player = mc.player;
        ClientLevel level = mc.level;
        if (player == null || level == null || mc.isPaused()) {
            return;
        }
        if ((player.tickCount % 5) != 0) {
            return;
        }

        ItemStack baton = heldBaton(player);
        if (baton.isEmpty()) {
            return;
        }
        String dim = level.dimension().location().toString();
        long[] route = PatrolBatonItem.getRoute(baton, dim);
        if (route.length == 0) {
            return;
        }

        double maxDistSqr = 72.0 * 72.0;
        for (int i = 0; i < route.length; i++) {
            BlockPos wp = BlockPos.of(route[i]);
            if (player.distanceToSqr(wp.getX() + 0.5, wp.getY(), wp.getZ() + 0.5) <= maxDistSqr) {
                DustParticleOptions marker = (i == 0) ? START_MARKER : NODE_MARKER;
                level.addParticle(marker, wp.getX() + 0.5, wp.getY() + 0.45, wp.getZ() + 0.5,
                        0.0, 0.015, 0.0);
                if (i == 0) {
                    level.addParticle(START_MARKER, wp.getX() + 0.5, wp.getY() + 1.1, wp.getZ() + 0.5,
                            0.0, 0.02, 0.0);
                }
            }

            if (route.length >= 2) {
                BlockPos next = BlockPos.of(route[(i + 1) % route.length]);
                double x1 = wp.getX() + 0.5;
                double y1 = wp.getY() + 0.35;
                double z1 = wp.getZ() + 0.5;
                double x2 = next.getX() + 0.5;
                double y2 = next.getY() + 0.35;
                double z2 = next.getZ() + 0.5;
                double dist = Math.sqrt((x2 - x1) * (x2 - x1) + (y2 - y1) * (y2 - y1) + (z2 - z1) * (z2 - z1));
                int steps = Math.min(12, Math.max(1, (int) (dist / 2.2)));
                for (int s = 1; s < steps; s++) {
                    double t = s / (double) steps;
                    double px = x1 + (x2 - x1) * t;
                    double py = y1 + (y2 - y1) * t;
                    double pz = z1 + (z2 - z1) * t;
                    if (player.distanceToSqr(px, py, pz) <= maxDistSqr) {
                        level.addParticle(LINK_DOT, px, py, pz, 0.0, 0.0, 0.0);
                    }
                }
            }
        }
    }

    private static ItemStack heldBaton(Player player) {
        ItemStack main = player.getMainHandItem();
        if (main.getItem() instanceof PatrolBatonItem) {
            return main;
        }
        ItemStack off = player.getOffhandItem();
        if (off.getItem() instanceof PatrolBatonItem) {
            return off;
        }
        return ItemStack.EMPTY;
    }
}
