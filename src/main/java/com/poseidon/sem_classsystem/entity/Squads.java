// Entity package - fireteam & brigade helpers on owned units
package com.poseidon.sem_classsystem.entity;

import com.poseidon.sem_classsystem.world.BrigadeSavedData;
import net.minecraft.server.level.ServerLevel;
import net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

// One-word squad tag ("alpha", "recon") stored in persistentData NBT so it
// survives reloads. Linked to BrigadeSavedData for Brigade hierarchy, colors,
// and Squad Leader cohesion. Also provides formation spacing indexing.
public final class Squads {

    private static final String KEY = "semcs:squad";
    public static final int MAX_LEN = 12;

    private Squads() {
    }

    // Normalised squad id (lowercase, "" when unassigned).
    public static String squad(PmcUnitEntity unit) {
        return unit.getPersistentData().getString(KEY);
    }

    public static void setSquad(PmcUnitEntity unit, @Nullable String name) {
        if (name == null || name.isBlank() || name.equalsIgnoreCase("clear")
                || name.equalsIgnoreCase("none")) {
            unit.getPersistentData().remove(KEY);
        } else {
            String id = BrigadeSavedData.normalizeId(name, MAX_LEN);
            if (id.isEmpty()) {
                unit.getPersistentData().remove(KEY);
            } else {
                unit.getPersistentData().putString(KEY, id);
            }
        }
    }

    public static boolean isLeader(PmcUnitEntity unit) {
        if (!(unit.level() instanceof ServerLevel sl)) return false;
        UUID owner = unit.getOwnerUUID();
        String sq = squad(unit);
        if (owner == null || sq.isEmpty()) return false;
        return BrigadeSavedData.get(sl).isSquadLeader(owner, sq, unit.getUUID());
    }

    public static boolean sameSquad(@Nullable PmcUnitEntity a, @Nullable PmcUnitEntity b) {
        if (a == null || b == null) return false;
        UUID oa = a.getOwnerUUID();
        if (oa == null || !oa.equals(b.getOwnerUUID())) return false;
        String sa = squad(a);
        return !sa.isEmpty() && sa.equals(squad(b));
    }

    // Pure formation index allocator (JUnit-testable):
    // Mounted vehicles claim a 2-slot stride so armored hulls never overlap
    // foot soldiers or neighboring vehicles in WEDGE/COLUMN formations.
    public static int[] computeFormationIndices(List<Boolean> mountedFlags) {
        int[] out = new int[mountedFlags.size()];
        int cursor = 0;
        for (int i = 0; i < mountedFlags.size(); i++) {
            out[i] = cursor;
            cursor += Boolean.TRUE.equals(mountedFlags.get(i)) ? 2 : 1;
        }
        return out;
    }

    // Applies an OrderType to a group of units with deterministic, collision-free
    // formation indices (leaders at slot 0, vehicles given extra spacing).
    public static void applyFormationOrder(List<PmcUnitEntity> units, OrderType order) {
        if (units == null || units.isEmpty()) return;
        List<PmcUnitEntity> ordered = new ArrayList<>(units);
        ServerLevel sl = ordered.get(0).level() instanceof ServerLevel s ? s : null;
        BrigadeSavedData data = sl != null ? BrigadeSavedData.get(sl) : null;

        ordered.sort((a, b) -> {
            boolean la = data != null && a.getOwnerUUID() != null
                    && data.isSquadLeader(a.getOwnerUUID(), squad(a), a.getUUID());
            boolean lb = data != null && b.getOwnerUUID() != null
                    && data.isSquadLeader(b.getOwnerUUID(), squad(b), b.getUUID());
            if (la != lb) return la ? -1 : 1;
            boolean ma = a.isPassenger();
            boolean mb = b.isPassenger();
            if (ma != mb) return ma ? 1 : -1;
            return Integer.compare(a.getId(), b.getId());
        });

        List<Boolean> mountedFlags = new ArrayList<>(ordered.size());
        for (PmcUnitEntity u : ordered) {
            mountedFlags.add(u.isPassenger());
        }
        int[] indices = computeFormationIndices(mountedFlags);

        boolean formationOrder = order == OrderType.FOLLOW_COMMANDER
                || order == OrderType.FORM_WEDGE
                || order == OrderType.FORM_COLUMN;
        for (int i = 0; i < ordered.size(); i++) {
            PmcUnitEntity u = ordered.get(i);
            if (formationOrder) {
                u.releaseMovementLock();
                u.setFormationIndex(indices[i]);
                u.resetCommanderGoalCooldown();
            }
            u.setOrder(order);
        }
    }
}
