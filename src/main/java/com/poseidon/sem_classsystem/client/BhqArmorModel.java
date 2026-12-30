// Client-only - GeckoLib model binding for BHQ armor pieces.
package com.poseidon.sem_classsystem.client;

import com.poseidon.sem_classsystem.SemClassSystem;
import com.poseidon.sem_classsystem.item.BhqArmorItem;
import net.minecraft.resources.ResourceLocation;
import software.bernie.geckolib.model.GeoModel;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// One model per piece: the geo file holds only that piece's bones, so a
// vest physically cannot draw a cap no matter which renderer drives it.
public class BhqArmorModel extends GeoModel<BhqArmorItem> {

    private static final Map<String, ResourceLocation> MODEL_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, ResourceLocation> TEXTURE_CACHE = new ConcurrentHashMap<>();

    @Override
    public ResourceLocation getModelResource(BhqArmorItem item) {
        return MODEL_CACHE.computeIfAbsent(item.piece(),
                piece -> ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "geo/" + piece + ".geo.json"));
    }

    @Override
    public ResourceLocation getTextureResource(BhqArmorItem item) {
        return TEXTURE_CACHE.computeIfAbsent(item.piece(),
                piece -> ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "textures/models/armor/" + piece + ".png"));
    }

    @Override
    public ResourceLocation getAnimationResource(BhqArmorItem item) {
        return null;
    }
}
