package com.poseidon.sem_classsystem.client;

import com.poseidon.sem_classsystem.map.VehicleMarker;

// Xaero-free visual styling for vehicle markers so Minimap and World Map renderers
// never force-classload each other when only one Xaero mod is installed.
public final class VehicleMarkerStyle {

    private VehicleMarkerStyle() {}

    public static int roleColor(VehicleMarker vm) {
        return switch (vm.roleTag()) {
            case "TANK" -> 0xFFE69F00;
            case "IFV" -> 0xFF56B4E9;
            case "SPAA" -> 0xFF009E73;
            case "ARTY" -> 0xFFD55E00;
            case "MORTAR" -> 0xFFF0E442;
            case "TOW" -> 0xFFCC79A7;
            case "DRONE" -> 0xFF55EEFF;
            case "HELI" -> 0xFF38BDF8;
            case "PLANE" -> 0xFFA78BFA;
            case "SHIP" -> 0xFF22A8F0;
            case "SSBN" -> 0xFF1D4ED8;
            default -> 0xFFAAAAAA;
        };
    }

    public static String shortGlyph(VehicleMarker vm) {
        return switch (vm.roleTag()) {
            case "TANK" -> "TK";
            case "IFV" -> "IF";
            case "SPAA" -> "AA";
            case "ARTY" -> "AR";
            case "MORTAR" -> "MT";
            case "TOW" -> "AT";
            case "DRONE" -> "DR";
            case "HELI" -> "HL";
            case "PLANE" -> "PL";
            case "SHIP" -> "SH";
            case "SSBN" -> "SB";
            default -> "VH";
        };
    }
}
