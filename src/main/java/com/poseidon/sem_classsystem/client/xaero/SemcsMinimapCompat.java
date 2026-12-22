// Client.xaero package - hangs the unit renderer on Xaero's Minimap
package com.poseidon.sem_classsystem.client.xaero;

import com.poseidon.sem_classsystem.client.UnitMarkerStore;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import xaero.common.HudMod;
import xaero.hud.minimap.BuiltInHudModules;

// Soft compat with Xaero's Minimap. The element door is
// HudMod.INSTANCE.getMinimap().getOverMapRendererHandler().add(...) - the same
// shape as the world map's mapElementRenderHandler. Claim highlights ride on
// SemcsMinimapClaimHighlighter via MixinSemcsMinimapHighlighters, refreshed
// whenever PacketSyncClaims arrives.
public final class SemcsMinimapCompat {

    public static final String MODID = "xaerominimap";

    private static boolean hung;

    private SemcsMinimapCompat() {
    }

    public static void register() {
        UnitMarkerStore.setOnClaimsUpdated(SemcsMinimapCompat::refreshClaims);
        MinecraftForge.EVENT_BUS.register(SemcsMinimapCompat.class);
    }

    public static void refreshClaims() {
        try {
            var session = BuiltInHudModules.MINIMAP.getCurrentSession();
            if (session == null || session.getProcessor() == null
                    || session.getProcessor().getMinimapWriter() == null) {
                return;
            }
            var handler = session.getProcessor().getMinimapWriter().getDimensionHighlightHandler();
            if (handler != null) {
                handler.requestRefresh();
            }
        } catch (Throwable ignored) {
        }
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (hung || event.phase != TickEvent.Phase.END) {
            return;
        }
        if (HudMod.INSTANCE == null || HudMod.INSTANCE.getMinimap() == null
                || HudMod.INSTANCE.getMinimap().getOverMapRendererHandler() == null) {
            return;
        }
        HudMod.INSTANCE.getMinimap().getOverMapRendererHandler()
                .add(UnitMinimapElements.INSTANCE);
        HudMod.INSTANCE.getMinimap().getOverMapRendererHandler()
                .add(VehicleMinimapElements.INSTANCE);
        refreshClaims();
        hung = true;
    }
}
