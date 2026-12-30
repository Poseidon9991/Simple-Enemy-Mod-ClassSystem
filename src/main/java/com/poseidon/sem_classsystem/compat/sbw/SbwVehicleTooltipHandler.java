package com.poseidon.sem_classsystem.compat.sbw;

import com.atsuishio.superbwarfare.item.container.ContainerBlockItem;
import com.atsuishio.superbwarfare.item.misc.MortarDeployerItem;
import com.atsuishio.superbwarfare.item.misc.TowDeployerItem;
import net.minecraft.ChatFormatting;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.player.ItemTooltipEvent;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

// Client-only item tooltip enhancer covering Superb Warfare, Ultima Ratio, FCP 2.0, and DragonRise.
// Appends crisp color-coded [SEMC Role], capability tags (Radar/AA/Artillery/Airlift/Seats), and pack name
// on every vehicle container crate, deployer item, and vehicle spawn item so players instantly know each hull's role.
public final class SbwVehicleTooltipHandler {

    private static volatile boolean registered = false;
    private static final Map<Item, Optional<EntityType<?>>> ITEM_ENTITY_CACHE = new ConcurrentHashMap<>();

    private SbwVehicleTooltipHandler() {}

    public static void register() {
        if (registered) return;
        registered = true;
        MinecraftForge.EVENT_BUS.addListener(SbwVehicleTooltipHandler::onItemTooltip);
    }

    private static void onItemTooltip(ItemTooltipEvent event) {
        ItemStack stack = event.getItemStack();
        if (stack.isEmpty()) return;

        EntityType<?> entityType = resolveEntityType(stack);
        if (entityType == null) return;

        HullClassifier.VehicleRoleInfo info = HullClassifier.describeEntityType(entityType);
        if (info == null) return;

        List<Component> tip = event.getToolTip();
        Style roleStyle = Style.EMPTY.withColor(info.colorRgb()).withBold(true);
        tip.add(Component.literal("SEMC Role: ")
                .withStyle(ChatFormatting.DARK_GRAY)
                .append(Component.literal("[" + info.roleCode() + "] " + info.roleName()).withStyle(roleStyle)));
        if (!info.tags().isEmpty()) {
            tip.add(Component.literal("  " + String.join(" \u2022 ", info.tags()))
                    .withStyle(ChatFormatting.GRAY));
        }
        tip.add(Component.literal("  Pack: " + info.packName())
                .withStyle(ChatFormatting.DARK_AQUA));
    }

    @Nullable
    private static EntityType<?> resolveEntityType(ItemStack stack) {
        Item item = stack.getItem();
        // 1. SBW / Ultima Ratio / FCP / DragonRise packaged vehicle containers (BlockEntityTag.EntityType)
        if (item instanceof ContainerBlockItem) {
            CompoundTag beTag = BlockItem.getBlockEntityData(stack);
            if (beTag != null && beTag.contains("EntityType")) {
                String raw = beTag.getString("EntityType");
                if (!raw.isEmpty()) {
                    ResourceLocation rl = ResourceLocation.tryParse(raw);
                    if (rl != null && ForgeRegistries.ENTITY_TYPES.containsKey(rl)) {
                        return ForgeRegistries.ENTITY_TYPES.getValue(rl);
                    }
                }
            }
            return null;
        }

        // 2. Direct deployers (SBW Mortar/TOW, DragonRise emplacements/drones, etc.)
        return ITEM_ENTITY_CACHE.computeIfAbsent(item, SbwVehicleTooltipHandler::resolveDirectDeployerType)
                .orElse(null);
    }

    private static Optional<EntityType<?>> resolveDirectDeployerType(Item item) {
        if (item instanceof MortarDeployerItem) {
            return lookupEntity("superbwarfare", "mortar");
        }
        if (item instanceof TowDeployerItem) {
            return lookupEntity("superbwarfare", "tow");
        }
        ResourceLocation key = ForgeRegistries.ITEMS.getKey(item);
        if (key == null) return Optional.empty();
        String ns = key.getNamespace().toLowerCase(Locale.ROOT);
        if (!"superbwarfare".equals(ns) && !"ultimaratio".equals(ns)
                && !"fcp".equals(ns) && !"dragonrise_reforge".equals(ns)) {
            return Optional.empty();
        }
        String path = key.getPath().toLowerCase(Locale.ROOT);
        if (path.endsWith("_deployer")) {
            String base = path.substring(0, path.length() - "_deployer".length());
            Optional<EntityType<?>> exact = lookupEntity(ns, base);
            if (exact.isPresent()) return exact;
        }
        if (path.endsWith("_spawn_egg")) {
            String base = path.substring(0, path.length() - "_spawn_egg".length());
            Optional<EntityType<?>> exact = lookupEntity(ns, base);
            if (exact.isPresent()) return exact;
        }
        // DragonRise deployer names like "zu23_deployer", "hj8_deployer", "attack_drone_deployer", "r9m133_deployer"
        if ("dragonrise_reforge".equals(ns)) {
            String stripped = path.replace("_deployer", "").replace("_item", "");
            Optional<EntityType<?>> direct = lookupEntity(ns, stripped);
            if (direct.isPresent()) return direct;
            if (stripped.equals("r9m133")) return lookupEntity(ns, "9m133");
            if (stripped.equals("attack_drone")) return lookupEntity(ns, "attack_drone");
            if (stripped.equals("r6_drone")) return lookupEntity(ns, "r6_drone");
        }
        return Optional.empty();
    }

    private static Optional<EntityType<?>> lookupEntity(String ns, String path) {
        ResourceLocation rl = ResourceLocation.tryBuild(ns, path);
        if (rl != null && ForgeRegistries.ENTITY_TYPES.containsKey(rl)) {
            return Optional.ofNullable(ForgeRegistries.ENTITY_TYPES.getValue(rl));
        }
        return Optional.empty();
    }
}
