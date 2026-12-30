package com.poseidon.sem_classsystem.world;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

// Overworld SavedData storing each player's Brigade -> Squad command hierarchy:
//   Brigade (id, display name, RGB color)
//     └── Squad (id matching Squads NBT tag, display name, brigadeId, RGB color, leaderUuid)
// Units carry their squad id in entity persistentData (Squads.java), so world saves
// remain backwards-compatible and units stay bound across chunk unload/reload.
public class BrigadeSavedData extends SavedData {

    private static final String DATA_NAME = "sem_classsystem_brigades";

    public static final int MAX_BRIGADES_PER_OWNER = 16;
    public static final int MAX_SQUADS_PER_OWNER = 32;
    public static final int MAX_BRIGADE_NAME = 18;
    public static final int MAX_SQUAD_NAME = 12;
    public static final int MAX_CONTROL_GROUP_UNITS = 256;

    // 8 high-contrast tactical colors (RGB without alpha)
    public static final int[] PALETTE = {
            0x3BF59C, // Emerald
            0x38BDF8, // Sky Cyan
            0xFACC15, // Gold
            0xFB7185, // Coral
            0xA78BFA, // Violet
            0xFB923C, // Amber
            0xA3E635, // Lime
            0xF472B6  // Magenta
    };

    public record BrigadeEntry(String id, String name, int colorRgb) {}

    public record SquadEntry(String id, String name, String brigadeId, int colorRgb, @Nullable UUID leaderUuid) {}

    public record OwnerSnapshot(List<BrigadeEntry> brigades,
                                List<SquadEntry> squads,
                                Map<Integer, List<UUID>> controlGroups) {
        public static final OwnerSnapshot EMPTY = new OwnerSnapshot(List.of(), List.of(), Map.of());
    }

    private static final class OwnerData {
        final Map<String, BrigadeEntry> brigades = new LinkedHashMap<>();
        final Map<String, SquadEntry> squads = new LinkedHashMap<>();
        final Map<Integer, List<UUID>> controlGroups = new LinkedHashMap<>();
    }

    private final Map<UUID, OwnerData> owners = new HashMap<>();

    public BrigadeSavedData() {}

    public static BrigadeSavedData get(ServerLevel level) {
        ServerLevel overworld = level.getServer().overworld();
        return overworld.getDataStorage().computeIfAbsent(
                BrigadeSavedData::load, BrigadeSavedData::new, DATA_NAME);
    }

    public static String normalizeId(@Nullable String raw, int maxLen) {
        if (raw == null) return "";
        String cleaned = raw.trim().toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9_\\- ]", "")
                .replaceAll("\\s+", "_");
        if (cleaned.length() > maxLen) {
            cleaned = cleaned.substring(0, maxLen);
        }
        return cleaned;
    }

    public static String sanitizeDisplayName(@Nullable String raw, int maxLen) {
        if (raw == null) return "";
        String trimmed = raw.trim().replaceAll("[\\r\\n\\t]", " ");
        return trimmed.length() > maxLen ? trimmed.substring(0, maxLen) : trimmed;
    }

    public static int nextPaletteColor(int currentRgb) {
        int masked = currentRgb & 0x00FFFFFF;
        for (int i = 0; i < PALETTE.length; i++) {
            if (PALETTE[i] == masked) {
                return PALETTE[(i + 1) % PALETTE.length];
            }
        }
        return PALETTE[0];
    }

    private OwnerData ownerData(UUID owner) {
        return this.owners.computeIfAbsent(owner, k -> new OwnerData());
    }

    @Nullable
    public BrigadeEntry createBrigade(UUID owner, String rawName, int colorRgb) {
        if (owner == null) return null;
        OwnerData data = ownerData(owner);
        if (data.brigades.size() >= MAX_BRIGADES_PER_OWNER) return null;
        String display = sanitizeDisplayName(rawName, MAX_BRIGADE_NAME);
        if (display.isEmpty()) {
            display = autoBrigadeName(data);
        }
        String id = normalizeId(display, MAX_BRIGADE_NAME);
        if (id.isEmpty()) return null;
        if (data.brigades.containsKey(id)) {
            return data.brigades.get(id);
        }
        int col = (colorRgb & 0x00FFFFFF) != 0
                ? (colorRgb & 0x00FFFFFF)
                : PALETTE[data.brigades.size() % PALETTE.length];
        BrigadeEntry entry = new BrigadeEntry(id, display, col);
        data.brigades.put(id, entry);
        setDirty();
        return entry;
    }

    public boolean deleteBrigade(UUID owner, String brigadeId) {
        OwnerData data = this.owners.get(owner);
        if (data == null || brigadeId == null) return false;
        String id = normalizeId(brigadeId, MAX_BRIGADE_NAME);
        if (data.brigades.remove(id) == null) return false;
        // Detach squads that belonged to this brigade instead of deleting them
        for (Map.Entry<String, SquadEntry> e : data.squads.entrySet()) {
            SquadEntry sq = e.getValue();
            if (id.equals(sq.brigadeId())) {
                e.setValue(new SquadEntry(sq.id(), sq.name(), "", sq.colorRgb(), sq.leaderUuid()));
            }
        }
        setDirty();
        return true;
    }

    @Nullable
    public BrigadeEntry cycleBrigadeColor(UUID owner, String brigadeId) {
        OwnerData data = this.owners.get(owner);
        if (data == null || brigadeId == null) return null;
        String id = normalizeId(brigadeId, MAX_BRIGADE_NAME);
        BrigadeEntry cur = data.brigades.get(id);
        if (cur == null) return null;
        BrigadeEntry next = new BrigadeEntry(cur.id(), cur.name(), nextPaletteColor(cur.colorRgb()));
        data.brigades.put(id, next);
        setDirty();
        return next;
    }

    @Nullable
    public SquadEntry createOrGetSquad(UUID owner, String rawName, @Nullable String brigadeId, int colorRgb) {
        if (owner == null) return null;
        OwnerData data = ownerData(owner);
        String display = sanitizeDisplayName(rawName, MAX_SQUAD_NAME);
        if (display.isEmpty()) {
            display = autoSquadName(data);
        }
        String id = normalizeId(display, MAX_SQUAD_NAME);
        if (id.isEmpty()) return null;
        SquadEntry existing = data.squads.get(id);
        if (existing != null) {
            return existing;
        }
        if (data.squads.size() >= MAX_SQUADS_PER_OWNER) return null;
        String bId = brigadeId == null ? "" : normalizeId(brigadeId, MAX_BRIGADE_NAME);
        if (!bId.isEmpty() && !data.brigades.containsKey(bId)) {
            bId = "";
        }
        int col = (colorRgb & 0x00FFFFFF) != 0
                ? (colorRgb & 0x00FFFFFF)
                : (!bId.isEmpty() ? data.brigades.get(bId).colorRgb()
                : PALETTE[data.squads.size() % PALETTE.length]);
        SquadEntry entry = new SquadEntry(id, display, bId, col, null);
        data.squads.put(id, entry);
        setDirty();
        return entry;
    }

    public boolean deleteSquad(UUID owner, String squadId) {
        OwnerData data = this.owners.get(owner);
        if (data == null || squadId == null) return false;
        String id = normalizeId(squadId, MAX_SQUAD_NAME);
        if (data.squads.remove(id) == null) return false;
        setDirty();
        return true;
    }

    @Nullable
    public SquadEntry setSquadBrigade(UUID owner, String squadId, @Nullable String brigadeId) {
        OwnerData data = this.owners.get(owner);
        if (data == null || squadId == null) return null;
        String id = normalizeId(squadId, MAX_SQUAD_NAME);
        SquadEntry cur = data.squads.get(id);
        if (cur == null) return null;
        String bId = brigadeId == null ? "" : normalizeId(brigadeId, MAX_BRIGADE_NAME);
        if (!bId.isEmpty() && !data.brigades.containsKey(bId)) {
            bId = "";
        }
        SquadEntry updated = new SquadEntry(cur.id(), cur.name(), bId, cur.colorRgb(), cur.leaderUuid());
        data.squads.put(id, updated);
        setDirty();
        return updated;
    }

    @Nullable
    public SquadEntry cycleSquadBrigade(UUID owner, String squadId) {
        OwnerData data = this.owners.get(owner);
        if (data == null || squadId == null) return null;
        String id = normalizeId(squadId, MAX_SQUAD_NAME);
        SquadEntry cur = data.squads.get(id);
        if (cur == null) return null;
        List<String> keys = new ArrayList<>(data.brigades.keySet());
        if (keys.isEmpty()) {
            return setSquadBrigade(owner, id, "");
        }
        if (cur.brigadeId().isEmpty()) {
            return setSquadBrigade(owner, id, keys.get(0));
        }
        int idx = keys.indexOf(cur.brigadeId());
        if (idx < 0 || idx + 1 >= keys.size()) {
            return setSquadBrigade(owner, id, "");
        }
        return setSquadBrigade(owner, id, keys.get(idx + 1));
    }

    @Nullable
    public SquadEntry cycleSquadColor(UUID owner, String squadId) {
        OwnerData data = this.owners.get(owner);
        if (data == null || squadId == null) return null;
        String id = normalizeId(squadId, MAX_SQUAD_NAME);
        SquadEntry cur = data.squads.get(id);
        if (cur == null) return null;
        SquadEntry updated = new SquadEntry(cur.id(), cur.name(), cur.brigadeId(),
                nextPaletteColor(cur.colorRgb()), cur.leaderUuid());
        data.squads.put(id, updated);
        setDirty();
        return updated;
    }

    @Nullable
    public SquadEntry setSquadLeader(UUID owner, String squadId, @Nullable UUID leaderUuid) {
        OwnerData data = this.owners.get(owner);
        if (data == null || squadId == null) return null;
        String id = normalizeId(squadId, MAX_SQUAD_NAME);
        SquadEntry cur = data.squads.get(id);
        if (cur == null) return null;
        if (Objects.equals(cur.leaderUuid(), leaderUuid)) return cur;
        SquadEntry updated = new SquadEntry(cur.id(), cur.name(), cur.brigadeId(), cur.colorRgb(), leaderUuid);
        data.squads.put(id, updated);
        setDirty();
        return updated;
    }

    @Nullable
    public SquadEntry getSquad(UUID owner, @Nullable String squadId) {
        if (owner == null || squadId == null || squadId.isEmpty()) return null;
        OwnerData data = this.owners.get(owner);
        if (data == null) return null;
        return data.squads.get(normalizeId(squadId, MAX_SQUAD_NAME));
    }

    @Nullable
    public BrigadeEntry getBrigade(UUID owner, @Nullable String brigadeId) {
        if (owner == null || brigadeId == null || brigadeId.isEmpty()) return null;
        OwnerData data = this.owners.get(owner);
        if (data == null) return null;
        return data.brigades.get(normalizeId(brigadeId, MAX_BRIGADE_NAME));
    }

    public Set<String> squadIdsInBrigade(UUID owner, @Nullable String brigadeId) {
        if (owner == null || brigadeId == null || brigadeId.isEmpty()) return Set.of();
        OwnerData data = this.owners.get(owner);
        if (data == null) return Set.of();
        String bId = normalizeId(brigadeId, MAX_BRIGADE_NAME);
        Set<String> out = new HashSet<>();
        for (SquadEntry sq : data.squads.values()) {
            if (bId.equals(sq.brigadeId())) {
                out.add(sq.id());
            }
        }
        return out;
    }

    public int resolveSquadColor(UUID owner, @Nullable String squadId) {
        SquadEntry sq = getSquad(owner, squadId);
        if (sq == null) return 0;
        if (sq.colorRgb() != 0) return sq.colorRgb();
        BrigadeEntry br = getBrigade(owner, sq.brigadeId());
        return br != null ? br.colorRgb() : 0;
    }

    public String resolveBrigadeName(UUID owner, @Nullable String squadId) {
        SquadEntry sq = getSquad(owner, squadId);
        if (sq == null || sq.brigadeId().isEmpty()) return "";
        BrigadeEntry br = getBrigade(owner, sq.brigadeId());
        return br != null ? br.name() : "";
    }

    public boolean isSquadLeader(UUID owner, @Nullable String squadId, @Nullable UUID unitUuid) {
        if (unitUuid == null) return false;
        SquadEntry sq = getSquad(owner, squadId);
        return sq != null && unitUuid.equals(sq.leaderUuid());
    }

    public int setControlGroup(UUID owner, int slot, List<UUID> unitUuids) {
        if (owner == null || slot < 1 || slot > 9) return 0;
        OwnerData data = ownerData(owner);
        if (unitUuids == null || unitUuids.isEmpty()) {
            if (data.controlGroups.remove(slot) != null) {
                setDirty();
            }
            return 0;
        }
        List<UUID> dedup = new ArrayList<>();
        Set<UUID> seen = new HashSet<>();
        for (UUID u : unitUuids) {
            if (u != null && seen.add(u)) {
                dedup.add(u);
                if (dedup.size() >= MAX_CONTROL_GROUP_UNITS) break;
            }
        }
        if (dedup.isEmpty()) {
            if (data.controlGroups.remove(slot) != null) {
                setDirty();
            }
            return 0;
        }
        data.controlGroups.put(slot, dedup);
        setDirty();
        return dedup.size();
    }

    public List<UUID> controlGroup(UUID owner, int slot) {
        OwnerData data = this.owners.get(owner);
        if (data == null || slot < 1 || slot > 9) return List.of();
        List<UUID> list = data.controlGroups.get(slot);
        return list == null ? List.of() : Collections.unmodifiableList(list);
    }

    public OwnerSnapshot snapshotFor(UUID owner) {
        OwnerData data = this.owners.get(owner);
        if (data == null || (data.brigades.isEmpty() && data.squads.isEmpty() && data.controlGroups.isEmpty())) {
            return OwnerSnapshot.EMPTY;
        }
        List<BrigadeEntry> bs = new ArrayList<>(data.brigades.values());
        bs.sort(Comparator.comparing(BrigadeEntry::name, String.CASE_INSENSITIVE_ORDER));
        List<SquadEntry> ss = new ArrayList<>(data.squads.values());
        ss.sort(Comparator.comparing(SquadEntry::brigadeId).thenComparing(SquadEntry::name, String.CASE_INSENSITIVE_ORDER));
        Map<Integer, List<UUID>> gs = new LinkedHashMap<>();
        for (Map.Entry<Integer, List<UUID>> ge : data.controlGroups.entrySet()) {
            if (!ge.getValue().isEmpty()) {
                gs.put(ge.getKey(), List.copyOf(ge.getValue()));
            }
        }
        return new OwnerSnapshot(Collections.unmodifiableList(bs),
                Collections.unmodifiableList(ss),
                Collections.unmodifiableMap(gs));
    }

    private static String autoBrigadeName(OwnerData data) {
        for (int i = 1; i <= MAX_BRIGADES_PER_OWNER + 4; i++) {
            String suffix = (i == 1) ? "st" : (i == 2) ? "nd" : (i == 3) ? "rd" : "th";
            String name = i + suffix + " Brigade";
            if (!data.brigades.containsKey(normalizeId(name, MAX_BRIGADE_NAME))) {
                return name;
            }
        }
        return "Brigade " + (data.brigades.size() + 1);
    }

    private static final String[] PHONETIC = {
            "alpha", "bravo", "charlie", "delta", "echo", "foxtrot", "golf", "hotel",
            "india", "juliet", "kilo", "lima", "mike", "november", "oscar", "papa"
    };

    private static String autoSquadName(OwnerData data) {
        for (String name : PHONETIC) {
            if (!data.squads.containsKey(name)) {
                return name;
            }
        }
        for (int i = 1; i <= MAX_SQUADS_PER_OWNER + 4; i++) {
            String name = "sq" + i;
            if (!data.squads.containsKey(name)) {
                return name;
            }
        }
        return "squad" + (data.squads.size() + 1);
    }

    @Override
    public CompoundTag save(CompoundTag tag) {
        ListTag ownerList = new ListTag();
        for (Map.Entry<UUID, OwnerData> e : this.owners.entrySet()) {
            OwnerData d = e.getValue();
            if (d.brigades.isEmpty() && d.squads.isEmpty() && d.controlGroups.isEmpty()) continue;
            CompoundTag ot = new CompoundTag();
            ot.putUUID("owner", e.getKey());

            ListTag bList = new ListTag();
            for (BrigadeEntry b : d.brigades.values()) {
                CompoundTag bt = new CompoundTag();
                bt.putString("id", b.id());
                bt.putString("name", b.name());
                bt.putInt("color", b.colorRgb());
                bList.add(bt);
            }
            ot.put("brigades", bList);

            ListTag sList = new ListTag();
            for (SquadEntry s : d.squads.values()) {
                CompoundTag st = new CompoundTag();
                st.putString("id", s.id());
                st.putString("name", s.name());
                st.putString("brigade", s.brigadeId());
                st.putInt("color", s.colorRgb());
                if (s.leaderUuid() != null) {
                    st.putUUID("leader", s.leaderUuid());
                }
                sList.add(st);
            }
            ot.put("squads", sList);

            ListTag gList = new ListTag();
            for (Map.Entry<Integer, List<UUID>> ge : d.controlGroups.entrySet()) {
                if (ge.getValue().isEmpty()) continue;
                CompoundTag gt = new CompoundTag();
                gt.putInt("slot", ge.getKey());
                ListTag uList = new ListTag();
                for (UUID u : ge.getValue()) {
                    CompoundTag ut = new CompoundTag();
                    ut.putUUID("u", u);
                    uList.add(ut);
                }
                gt.put("units", uList);
                gList.add(gt);
            }
            ot.put("groups", gList);
            ownerList.add(ot);
        }
        tag.put("owners", ownerList);
        return tag;
    }

    public static BrigadeSavedData load(CompoundTag tag) {
        BrigadeSavedData data = new BrigadeSavedData();
        ListTag ownerList = tag.getList("owners", Tag.TAG_COMPOUND);
        for (int i = 0; i < ownerList.size(); i++) {
            CompoundTag ot = ownerList.getCompound(i);
            if (!ot.hasUUID("owner")) continue;
            UUID ownerId = ot.getUUID("owner");
            OwnerData od = data.ownerData(ownerId);

            ListTag bList = ot.getList("brigades", Tag.TAG_COMPOUND);
            for (int j = 0; j < bList.size(); j++) {
                CompoundTag bt = bList.getCompound(j);
                String id = normalizeId(bt.getString("id"), MAX_BRIGADE_NAME);
                if (id.isEmpty()) continue;
                String name = sanitizeDisplayName(bt.getString("name"), MAX_BRIGADE_NAME);
                if (name.isEmpty()) name = id;
                od.brigades.put(id, new BrigadeEntry(id, name, bt.getInt("color") & 0x00FFFFFF));
            }

            ListTag sList = ot.getList("squads", Tag.TAG_COMPOUND);
            for (int j = 0; j < sList.size(); j++) {
                CompoundTag st = sList.getCompound(j);
                String id = normalizeId(st.getString("id"), MAX_SQUAD_NAME);
                if (id.isEmpty()) continue;
                String name = sanitizeDisplayName(st.getString("name"), MAX_SQUAD_NAME);
                if (name.isEmpty()) name = id;
                String bId = normalizeId(st.getString("brigade"), MAX_BRIGADE_NAME);
                if (!od.brigades.containsKey(bId)) bId = "";
                UUID leader = st.hasUUID("leader") ? st.getUUID("leader") : null;
                od.squads.put(id, new SquadEntry(id, name, bId, st.getInt("color") & 0x00FFFFFF, leader));
            }

            ListTag gList = ot.getList("groups", Tag.TAG_COMPOUND);
            for (int j = 0; j < gList.size(); j++) {
                CompoundTag gt = gList.getCompound(j);
                int slot = gt.getInt("slot");
                if (slot < 1 || slot > 9) continue;
                ListTag uList = gt.getList("units", Tag.TAG_COMPOUND);
                List<UUID> uuids = new ArrayList<>();
                Set<UUID> seen = new HashSet<>();
                for (int k = 0; k < uList.size() && uuids.size() < MAX_CONTROL_GROUP_UNITS; k++) {
                    CompoundTag ut = uList.getCompound(k);
                    if (ut.hasUUID("u")) {
                        UUID u = ut.getUUID("u");
                        if (seen.add(u)) uuids.add(u);
                    }
                }
                if (!uuids.isEmpty()) {
                    od.controlGroups.put(slot, uuids);
                }
            }
        }
        return data;
    }
}
