package com.poseidon.sem_classsystem.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.poseidon.sem_classsystem.SemClassSystem;
import com.poseidon.sem_classsystem.item.NvgMode;
import com.poseidon.sem_classsystem.network.PacketCallMedic;
import com.poseidon.sem_classsystem.network.PacketOpenWornVest;
import com.poseidon.sem_classsystem.network.PacketSbwOrder;
import com.poseidon.sem_classsystem.network.PacketToggleNvg;
import com.poseidon.sem_classsystem.network.PacketToggleTanyaAbility;
import com.poseidon.sem_classsystem.network.SemcsNetwork;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.settings.KeyConflictContext;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.lwjgl.glfw.GLFW;

// Client keybinding handler for opening the tactical vest / armor plate GUI.
// Default key is 'V' (standard tactical vest / plate carrier hotkey).
public final class SemcsClientKeyHandler {

    public static final KeyMapping KEY_OPEN_VEST = new KeyMapping(
            "key.sem_classsystem.open_vest",
            KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_V,
            "key.categories.sem_classsystem");

    public static final KeyMapping KEY_TANYA_BARRIER = new KeyMapping(
            "key.sem_classsystem.tanya_barrier",
            KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_B,
            "key.categories.sem_classsystem");

    public static final KeyMapping KEY_TANYA_SPELL_BULLETS = new KeyMapping(
            "key.sem_classsystem.tanya_spell_bullets",
            KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_N,
            "key.categories.sem_classsystem");

    public static final KeyMapping KEY_TANYA_ARTILLERY = new KeyMapping(
            "key.sem_classsystem.tanya_artillery",
            KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_H,
            "key.categories.sem_classsystem");

    public static final KeyMapping KEY_TANYA_BOOST = new KeyMapping(
            "key.sem_classsystem.tanya_boost",
            KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_X,
            "key.categories.sem_classsystem");

    public static final KeyMapping KEY_TOGGLE_NVG = new KeyMapping(
            "key.sem_classsystem.toggle_nvg",
            KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_G,
            "key.categories.sem_classsystem");

    public static final KeyMapping KEY_CALL_MEDIC = new KeyMapping(
            "key.sem_classsystem.call_medic",
            KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_J,
            "key.categories.sem_classsystem");

    public static final KeyMapping KEY_HELI_RAPPEL = new KeyMapping(
            "key.sem_classsystem.heli_rappel",
            KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_K,
            "key.categories.sem_classsystem");

    private SemcsClientKeyHandler() {
    }

    @Mod.EventBusSubscriber(modid = SemClassSystem.MODID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
    public static class ModBusEvents {
        @SubscribeEvent
        public static void onRegisterKeyMappings(RegisterKeyMappingsEvent event) {
            event.register(KEY_OPEN_VEST);
            event.register(KEY_TANYA_BARRIER);
            event.register(KEY_TANYA_SPELL_BULLETS);
            event.register(KEY_TANYA_ARTILLERY);
            event.register(KEY_TANYA_BOOST);
            event.register(KEY_TOGGLE_NVG);
            event.register(KEY_CALL_MEDIC);
            event.register(KEY_HELI_RAPPEL);
        }
    }

    @Mod.EventBusSubscriber(modid = SemClassSystem.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
    public static class ForgeBusEvents {
        @SubscribeEvent
        public static void onKeyInput(InputEvent.Key event) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null || mc.screen != null) {
                return;
            }
            if (KEY_OPEN_VEST.consumeClick()) {
                SemcsNetwork.CHANNEL.sendToServer(new PacketOpenWornVest());
            }
            if (KEY_TANYA_BARRIER.consumeClick()) {
                SemcsNetwork.CHANNEL.sendToServer(
                        new PacketToggleTanyaAbility(PacketToggleTanyaAbility.ABILITY_BARRIER));
            }
            if (KEY_TANYA_SPELL_BULLETS.consumeClick()) {
                SemcsNetwork.CHANNEL.sendToServer(
                        new PacketToggleTanyaAbility(PacketToggleTanyaAbility.ABILITY_SPELL_BULLETS));
            }
            if (KEY_TANYA_ARTILLERY.consumeClick()) {
                SemcsNetwork.CHANNEL.sendToServer(
                        new PacketToggleTanyaAbility(PacketToggleTanyaAbility.ABILITY_ARTILLERY));
            }
            if (KEY_TANYA_BOOST.consumeClick()) {
                SemcsNetwork.CHANNEL.sendToServer(
                        new PacketToggleTanyaAbility(PacketToggleTanyaAbility.ABILITY_BOOST));
            }
            if (KEY_TOGGLE_NVG.consumeClick()) {
                if (ClientNvgState.getEquippedMode(mc.player) != NvgMode.NONE) {
                    boolean next = ClientNvgState.toggle();
                    SemcsNetwork.CHANNEL.sendToServer(new PacketToggleNvg(next));
                }
            }
            if (KEY_CALL_MEDIC.consumeClick()) {
                SemcsNetwork.CHANNEL.sendToServer(new PacketCallMedic());
            }
            if (KEY_HELI_RAPPEL.consumeClick()) {
                var veh = mc.player.getVehicle();
                if (veh != null && !veh.onGround()) {
                    ClientRappelState.markHeliRappelling(veh.getId(), mc.player.level().getGameTime() + 100L);
                    SemcsNetwork.CHANNEL.sendToServer(new PacketSbwOrder(
                            PacketSbwOrder.Action.PASSENGER_RAPPEL, new int[0], null, -1));
                }
            }
        }
    }
}
