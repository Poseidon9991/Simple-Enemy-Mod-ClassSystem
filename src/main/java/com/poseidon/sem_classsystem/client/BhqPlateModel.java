package com.poseidon.sem_classsystem.client;

import com.poseidon.sem_classsystem.SemClassSystem;
import com.poseidon.sem_classsystem.item.ArmorPlateItem;
import net.minecraft.resources.ResourceLocation;
import software.bernie.geckolib.model.GeoModel;

// GeckoLib 3D model binding for body trauma plates & helmet ballistic inserts.
public class BhqPlateModel extends GeoModel<ArmorPlateItem> {

    @Override
    public ResourceLocation getModelResource(ArmorPlateItem item) {
        String geo = item.isHelmetPlate() ? "geo/helmet_plate_3d.geo.json" : "geo/armor_plate_3d.geo.json";
        return ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, geo);
    }

    @Override
    public ResourceLocation getTextureResource(ArmorPlateItem item) {
        return ResourceLocation.fromNamespaceAndPath(
                SemClassSystem.MODID, "textures/models/armor/" + item.modelSlug() + ".png");
    }

    @Override
    public ResourceLocation getAnimationResource(ArmorPlateItem item) {
        return null;
    }
}
