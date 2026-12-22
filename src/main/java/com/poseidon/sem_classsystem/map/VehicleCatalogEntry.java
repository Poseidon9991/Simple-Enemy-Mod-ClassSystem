package com.poseidon.sem_classsystem.map;

// Lightweight client-safe catalog metadata for one registered SBW/FCP/Ultima Ratio vehicle or launcher.
public record VehicleCatalogEntry(String id, String name, String category, String autoRole) {
}
