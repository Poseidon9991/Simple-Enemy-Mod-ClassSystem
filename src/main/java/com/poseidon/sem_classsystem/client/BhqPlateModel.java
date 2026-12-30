package com.poseidon.sem_classsystem.client;

import com.poseidon.sem_classsystem.SemClassSystem;
import com.poseidon.sem_classsystem.item.ArmorPlateItem;
import net.minecraft.resources.ResourceLocation;
import software.bernie.geckolib.model.GeoModel;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// GeckoLib 3D model binding for body trauma plates & helmet ballistic inserts.
public class BhqPlateModel extends GeoModel<ArmorPlateItem> {

    private static final ResourceLocation HELMET_GEO = ResourceLocation.fromNamespaceAndPath(
            SemClassSystem.MODID, "geo/helmet_plate_3d.geo.json");
    private static final ResourceLocation ARMOR_GEO = ResourceLocation.fromNamespaceAndPath(
            SemClassSystem.MODID, "geo/armor_plate_3d.geo.json");
    private static final Map<String, ResourceLocation> TEXTURE_CACHE = new ConcurrentHashMap<>();

    @Override
    public ResourceLocation getModelResource(ArmorPlateItem item) {
        return item.isHelmetPlate() ? HELMET_GEO : ARMOR_GEO;
    }

    @Override
    public ResourceLocation getTextureResource(ArmorPlateItem item) {
        return TEXTURE_CACHE.computeIfAbsent(item.modelSlug(),
                slug -> ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "textures/models/armor/" + slug + ".png"));
    }

    @Override
    public ResourceLocation getAnimationResource(ArmorPlateItem item) {
        return null;
    }
}
