// Entity package - our own soldier types (VDF militia lives here)
package com.poseidon.sem_classsystem.entity;

import net.minecraft.core.BlockPos;                                   // village center anchor
import net.minecraft.nbt.CompoundTag;                                  // village-center + variant NBT persistence
import net.minecraft.network.syncher.EntityDataAccessor;               // variant synched-data key
import net.minecraft.network.syncher.EntityDataSerializers;            // INT serializer
import net.minecraft.network.syncher.SynchedEntityData;                // entity data registry
import net.minecraft.resources.ResourceLocation;                       // militia gun ids
import net.minecraft.server.level.ServerLevel;                         // POI scan on spawn/load
import net.minecraft.util.Mth;                                         // combat-yaw atan2
import net.minecraft.sounds.SoundEvent;                                // sound return type
import net.minecraft.sounds.SoundEvents;                               // villager hums
import net.minecraft.world.DifficultyInstance;                         // finalizeSpawn signature arg
import net.minecraft.world.entity.AnimationState;                      // client-side animation states
import net.minecraft.world.entity.Entity;                              // alliance & friendly-fire checks
import net.minecraft.world.entity.EntityType;                          // entity type parameter
import net.minecraft.world.entity.EquipmentSlot;                       // armor + hand slots
import net.minecraft.world.entity.LivingEntity;                        // target predicate entity type
import net.minecraft.world.entity.Mob;                                 // base attributes builder
import net.minecraft.world.entity.MobSpawnType;                        // finalizeSpawn signature arg
import net.minecraft.world.entity.SpawnGroupData;                      // finalizeSpawn signature + return
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;     // createAttributes builder
import net.minecraft.world.entity.ai.attributes.Attributes;            // MAX_HEALTH / MOVEMENT_SPEED / ...
import net.minecraft.world.entity.ai.goal.FloatGoal;                   // don't drown
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal;            // idle gaze at nearby players
import net.minecraft.world.entity.ai.goal.RandomLookAroundGoal;        // idle head turns
import net.minecraft.world.entity.ai.goal.target.HurtByTargetGoal;     // retaliate when hit
import net.minecraft.world.entity.ai.village.poi.PoiManager;           // village bell/bed lookup
import net.minecraft.world.entity.ai.village.poi.PoiTypes;             // MEETING / HOME POIs
import net.minecraft.world.entity.PathfinderMob;                       // our base - navigable mob, no Enemy flag
import net.minecraft.world.entity.animal.IronGolem;                    // protected village defender
import net.minecraft.world.entity.monster.Monster;                     // hostile-mob target class
import net.minecraft.world.entity.npc.AbstractVillager;                // protected villagers
import net.minecraft.world.entity.player.Player;                       // player neutrality gate
import net.minecraft.world.entity.raid.Raider;                         // raid mobs (pillagers, vindicators, ravagers)
import net.minecraft.world.item.ItemStack;                             // loadout stacks
import net.minecraft.world.level.Level;                                // entity world reference
import net.minecraft.world.level.ServerLevelAccessor;                  // finalizeSpawn signature arg
import net.nekoyuni.SimpleEnemyMod.entity.ai.goals.VerticalAwareTargetGoal;  // SEM's 3D-aware nearest-target goal
import net.nekoyuni.SimpleEnemyMod.entity.unit.AbstractUnit;           // SEM soldier exclusion in target lists
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;          // PMC + BHQ neutrality pact
import net.nekoyuni.SimpleEnemyMod.entity.unit.util.UnitFactionTags;   // ru_units/us_units tag checks
import com.poseidon.sem_classsystem.bridge.IClassifiedUnit;           // class-system interface (native, no mixin needed - this is OUR class)
import com.poseidon.sem_classsystem.bridge.ILodUnit;
import com.poseidon.sem_classsystem.compat.sbw.SbwCompat;
import com.poseidon.sem_classsystem.faction.ClassLoadouts;            // gun-id -> class inference on fallbacks
import com.poseidon.sem_classsystem.faction.UnitClassAttributes;       // configured stat application
import com.poseidon.sem_classsystem.faction.WeaponClassSupport;        // NBT save/restore + last-resort class roll
import com.poseidon.sem_classsystem.entity.ai.UnitWeaponFallbackGoal;  // shared sidearm/primary swap keys
import com.poseidon.sem_classsystem.menu.ArmorPlateMenu;
import com.poseidon.sem_classsystem.registry.SemcsRegistries;          // vdf_* militia armor set
import com.poseidon.sem_classsystem.faction.WeaponClass;              // militia loadout roll categories
import com.tacz.guns.api.item.IGun;                                    // held-gun checks
import com.tacz.guns.api.item.builder.AttachmentItemBuilder;           // sidearm attachments
import com.tacz.guns.api.item.builder.GunItemBuilder;                  // militia gun construction
import com.tacz.guns.api.item.gun.FireMode;                            // SEMI/AUTO
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import org.jetbrains.annotations.Nullable;                             // Nullable marker for the anchor

// VDF (Village Defense Force) - village militia, NOT a faction soldier.
//
// Extends PathfinderMob - deliberately independent of SEM's
// AbstractUnit/RUunitEntity hierarchy, and deliberately NOT Monster:
// Monster implements Enemy, which flagged militia on village golems'
// hostile scan (the event veto in VdfFriendlyFireEvents stays as a
// fallback) and made them despawn on Peaceful difficulty. PathfinderMob
// keeps everything the unit actually uses (navigation, goal selectors,
// finalizeSpawn) without the hostile marker.
//
// Its animation states are driven locally from the vanilla movement
// tracker (Entity.walkAnimation is synced by the entity tracker), its
// combat package is a single gun goal (every militia member carries a
// firearm), and its stats come from our own [vdf_unit] config section
// via UnitClassAttributes.
public class VdfUnitEntity extends PathfinderMob implements IClassifiedUnit, ILodUnit {

    private byte semcs$lodTier = 0;
    private long semcs$lodStamp = 0L;
    private long semcs$lodWakeUntil = 0L;
    private int semcs$lodWakeTargetId = -1;

    @Override
    public byte semcs$lodTier() { return this.semcs$lodTier; }

    @Override
    public long semcs$lodStamp() { return this.semcs$lodStamp; }

    @Override
    public void semcs$setLod(byte tier, long gameTime) {
        this.semcs$lodTier = tier;
        this.semcs$lodStamp = gameTime;
    }

    @Override
    public long semcs$lodWakeUntil() { return this.semcs$lodWakeUntil; }

    @Override
    public void semcs$setLodWakeUntil(long gameTime) { this.semcs$lodWakeUntil = gameTime; }

    @Override
    public int semcs$lodWakeTargetId() { return this.semcs$lodWakeTargetId; }

    @Override
    public void semcs$setLodWakeTargetId(int id) { this.semcs$lodWakeTargetId = id; }

    // How many militia skins ship under textures/entity/vdf_unit/.
    public static final int VARIANT_COUNT = 4;

    // Synched skin index - saved into NBT via the persistent-data merge.
    private static final EntityDataAccessor<Integer> DATA_VARIANT =
            SynchedEntityData.defineId(VdfUnitEntity.class, EntityDataSerializers.INT);

    // Synched weapon-class ordinal (-1 = unassigned). Synced so the CLIENT
    // model reads the same class the server assigned (pose/recoil/WAILA) -
    // same pattern as DATA_VARIANT. Implementing IClassifiedUnit natively
    // puts the militia on the exact contract the AbstractUnit mixin gives
    // SEM units, so WeaponClassSupport.get/getEffective work unchanged.
    private static final EntityDataAccessor<Integer> DATA_WEAPON_CLASS =
            SynchedEntityData.defineId(VdfUnitEntity.class, EntityDataSerializers.INT);

    // Synched combat flag + facing yaw - the militia's copy of SEM's
    // AbstractUnit.IS_IN_COMBAT / COMBAT_YAW. mob.getTarget() only exists on
    // the server, so without these the client never knew a militia was
    // fighting: arms stayed in low-ready, no raise-to-aim, body never turned
    // to the target. NaN yaw = "no valid facing yet" (no body lock).
    private static final EntityDataAccessor<Boolean> DATA_IN_COMBAT =
            SynchedEntityData.defineId(VdfUnitEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Float> DATA_COMBAT_YAW =
            SynchedEntityData.defineId(VdfUnitEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Byte> DATA_CREW_ACTIVITY =
            SynchedEntityData.defineId(VdfUnitEntity.class, EntityDataSerializers.BYTE);
    private static final EntityDataAccessor<ItemStack> DATA_CREW_ORDNANCE =
            SynchedEntityData.defineId(VdfUnitEntity.class, EntityDataSerializers.ITEM_STACK);
    private static final EntityDataAccessor<Integer> DATA_LOAD_START_TICK =
            SynchedEntityData.defineId(VdfUnitEntity.class, EntityDataSerializers.INT);

    // Client-side animation states. Driven in tick() below, straight off
    // Entity.walkAnimation (the vanilla synced movement tracker) - so the
    // legs move whenever the server-side position actually moves, and idle
    // the moment it stops. No SEM locomotion condition in the loop.
    public final AnimationState walkAnimationState = new AnimationState();
    public final AnimationState idleAnimationState = new AnimationState();
    public final AnimationState hurtAnimationState = new AnimationState();
    public final AnimationState deathAnimationState = new AnimationState();
    private static final int HURT_ANIM_TICKS = 10;
    private int hurtAnimStartTick;
    public int hurtVariant;

    // Village bell / meeting-point this militia defends - set by the
    // garrison spawner, persisted so patrol/raid goals survive chunk reloads.
    @Nullable
    private BlockPos villageCenter;

    // Class roll weights for militia gunners - the pick happens BEFORE the
    // gun is drawn from data/sem_classsystem/class_loadouts/vdf_units.json
    // and becomes the unit's assigned weapon class.
    private static final WeaponClass[] MILITIA_POOL = {
            WeaponClass.RIFLE, WeaponClass.RIFLE,
            WeaponClass.SHOTGUN, WeaponClass.SMG,
            WeaponClass.SNIPER, WeaponClass.PISTOL
    };
    // Inline armory: village-appropriate rifles/shotguns/SMGs mirroring the
    // datapack table - the FALLBACK for when the table is missing or hands
    // back a non-gun stack. The class is then inferred from the drawn gun.
    private static final ResourceLocation[] MILITIA_GUNS = {
            ResourceLocation.fromNamespaceAndPath("tacz", "ak47"),
            ResourceLocation.fromNamespaceAndPath("tacz", "type_81"),
            ResourceLocation.fromNamespaceAndPath("tacz", "sks_tactical"),
            ResourceLocation.fromNamespaceAndPath("tacz", "m870"),
            ResourceLocation.fromNamespaceAndPath("tacz", "spas_12"),
            ResourceLocation.fromNamespaceAndPath("tacz", "uzi"),
            ResourceLocation.fromNamespaceAndPath("tacz", "hk_mp5a5"),
    };
    private static final int[] MILITIA_AMMO = {30, 30, 10, 7, 8, 32, 30};
    private static final FireMode[] MILITIA_MODE = {
            FireMode.SEMI, FireMode.SEMI, FireMode.SEMI,
            FireMode.SEMI, FireMode.SEMI, FireMode.AUTO, FireMode.AUTO};

    public VdfUnitEntity(EntityType<? extends PathfinderMob> entityType, Level level) {
        super(entityType, level);
        setVariant(this.random.nextInt(VARIANT_COUNT));
        // Militia is a garrison, not wildlife - never let spawn rules
        // despawn a posted guard.
        this.setPersistenceRequired();
        this.setCanPickUpLoot(false);
        // Monster bases get xpReward 5 for free - keep the same bounty
        // now that the class sits on PathfinderMob.
        this.xpReward = 5;
    }

    // Vanilla attribute set - UnitClassAttributes.apply() overwrites the
    // bases with the [vdf_unit] config numbers on spawn/load, same as the
    // SEM factions.
    public static AttributeSupplier.Builder createAttributes() {
        return Mob.createMobAttributes()
                .add(Attributes.MAX_HEALTH, 20.0D)
                .add(Attributes.MOVEMENT_SPEED, 0.35D)
                .add(Attributes.FOLLOW_RANGE, 32.0D)
                // 3.0 matches SEM's AbstractUnit base (PMC melee value) -
                // VDF never swings, but parity costs nothing.
                .add(Attributes.ATTACK_DAMAGE, 3.0D)
                .add(Attributes.ARMOR, 0.0D);
    }

    @Override
    protected void defineSynchedData() {
        super.defineSynchedData();
        this.entityData.define(DATA_VARIANT, 0);
        this.entityData.define(DATA_WEAPON_CLASS, -1);
        this.entityData.define(DATA_IN_COMBAT, false);
        this.entityData.define(DATA_COMBAT_YAW, Float.NaN);
        this.entityData.define(DATA_CREW_ACTIVITY, UnitCrewPresentation.ACTIVITY_NONE);
        this.entityData.define(DATA_CREW_ORDNANCE, ItemStack.EMPTY);
        this.entityData.define(DATA_LOAD_START_TICK, 0);
    }

    public byte semcs$getCrewActivity() {
        return this.entityData.get(DATA_CREW_ACTIVITY);
    }

    public void semcs$setCrewActivity(byte activity) {
        this.entityData.set(DATA_CREW_ACTIVITY, activity);
    }

    public ItemStack semcs$getCrewOrdnance() {
        return this.entityData.get(DATA_CREW_ORDNANCE);
    }

    public void semcs$setCrewOrdnance(ItemStack ordnance, int startTick) {
        this.entityData.set(DATA_CREW_ORDNANCE, ordnance == null ? ItemStack.EMPTY : ordnance);
        this.entityData.set(DATA_LOAD_START_TICK, startTick);
    }

    public int semcs$getLoadStartTick() {
        return this.entityData.get(DATA_LOAD_START_TICK);
    }

    public boolean isInCombat() {
        return this.entityData.get(DATA_IN_COMBAT);
    }

    public int getVariant() {
        return this.entityData.get(DATA_VARIANT);
    }

    public void setVariant(int variant) {
        this.entityData.set(DATA_VARIANT, Math.floorMod(variant, VARIANT_COUNT));
    }

    // ---- IClassifiedUnit --------------------------------------------------
    // Same accessors MixinAbstractUnit injects on SEM units - backed by the
    // synced ordinal above instead of a plain field so the client side
    // resolves the identical class.
    @Override
    public WeaponClass semcs$getWeaponClass() {
        int ordinal = this.entityData.get(DATA_WEAPON_CLASS);
        WeaponClass[] values = WeaponClass.values();
        return ordinal < 0 || ordinal >= values.length ? null : values[ordinal];
    }

    @Override
    public void semcs$setWeaponClass(WeaponClass weaponClass) {
        this.entityData.set(DATA_WEAPON_CLASS,
                weaponClass == null ? -1 : weaponClass.ordinal());
        this.effCacheTick = -1;
        this.effCacheStack = ItemStack.EMPTY;
    }

    private int effCacheTick = -1;
    private ItemStack effCacheStack = ItemStack.EMPTY;
    @Nullable
    private WeaponClass effCacheClass = null;

    @Override
    @Nullable
    public WeaponClass semcs$getCachedEffectiveClass() {
        int now = this.tickCount;
        ItemStack held = this.getMainHandItem();
        if (now == this.effCacheTick && held == this.effCacheStack) {
            return this.effCacheClass;
        }
        WeaponClass computed = WeaponClassSupport.computeEffective(this, held);
        this.effCacheTick = now;
        this.effCacheStack = held;
        this.effCacheClass = computed;
        return computed;
    }

    // ---- client animation ---------------------------------------------------

    // Drive the four animation states straight off the synced movement
    // tracker. walkAnimation.speed() is exactly what vanilla feeds into
    // limbSwingAmount, so the walk clip plays iff the body is actually
    // translating - this is the root fix for the "sliding legs" bug.
    @Override
    public void tick() {
        super.tick();
        if (!this.level().isClientSide) {
            UnitCrewPresentation.tickParachuteState(this);
            // Same rule as SEM's AbstractUnit.tick: in combat while the target
            // lives or for 5s after being hurt by a mob; face the target.
            LivingEntity target = this.getTarget();
            boolean targetAlive = target != null && target.isAlive();
            int hurtStamp = this.getLastHurtByMobTimestamp();
            boolean inCombat = targetAlive || (hurtStamp > 0 && this.tickCount - hurtStamp < 100);
            this.entityData.set(DATA_IN_COMBAT, inCombat);
            if (targetAlive) {
                double dx = target.getX() - this.getX();
                double dz = target.getZ() - this.getZ();
                this.entityData.set(DATA_COMBAT_YAW,
                        (float) (Mth.atan2(dz, dx) * 57.29577951308232D) - 90.0F);
            } else if (!inCombat) {
                this.entityData.set(DATA_COMBAT_YAW, Float.NaN);
            }
        }
        // Client + server: lock body/head toward the target while fighting
        // (SEM units do exactly this) so the shouldered gun points at it.
        float combatYaw = this.entityData.get(DATA_COMBAT_YAW);
        if (this.isInCombat() && !this.isDeadOrDying() && !Float.isNaN(combatYaw)
                && !UnitCrewPresentation.shouldHideHeldWeapon(this)) {
            this.yBodyRot = combatYaw;
            this.yHeadRot = combatYaw;
        }
        if (this.level().isClientSide) {
            double cdx = this.getX() - this.xo;
            double cdz = this.getZ() - this.zo;
            if (this.walkAnimation.speed() > 0.008F || (cdx * cdx + cdz * cdz) > 0.000004D) {
                this.walkAnimationState.startIfStopped(this.tickCount);
                this.idleAnimationState.stop();
            } else {
                this.idleAnimationState.startIfStopped(this.tickCount);
                this.walkAnimationState.stop();
            }
            // Hurt clip is one-shot: SEM's UNIT_HURT variants are 1.0s long,
            // played at 2x -> 10 ticks. It MUST be stopped afterwards - a
            // permanently started state froze the pose and made the model skip
            // its whole locomotion/gun tail pass (raw sliding walk, no recoil).
            if (this.hurtAnimationState.isStarted()) {
                if (this.tickCount - this.hurtAnimStartTick >= HURT_ANIM_TICKS) {
                    this.hurtAnimationState.stop();
                }
            } else if (this.hurtTime > 0) {
                this.hurtAnimationState.start(this.tickCount);
                this.hurtAnimStartTick = this.tickCount;
                this.hurtVariant = this.random.nextInt(2);
            }
            if (!this.isAlive() && !this.deathAnimationState.isStarted()) {
                this.deathAnimationState.start(this.tickCount);
            }
        }
    }

    @Override
    public InteractionResult mobInteract(Player player, InteractionHand hand) {
        if (player.isCreative() || isWearingFullVdfSet(player)) {
            InteractionResult res = ArmorPlateMenu.tryOpenEntityPlateMenu(player, this, hand);
            if (res != null) {
                return res;
            }
        }
        return super.mobInteract(player, hand);
    }

    // ---- village anchor -----------------------------------------------------

    @Nullable
    public BlockPos getVillageCenter() {                                // patrol/raid goals anchor here
        return this.villageCenter;
    }

    public void setVillageCenter(@Nullable BlockPos pos) {              // garrison spawner assigns the bell
        this.villageCenter = pos;
    }

    // ---- ally rules -----------------------------------------------------------

    // True when a living entity is wearing all 4 pieces of the VDF militia
    // armor set ("Village Warden" 4-piece bonus: VDF treats the wearer as a
    // sworn village ally and rallies to their defense).
    public static boolean isWearingFullVdfSet(@Nullable Entity entity) {
        if (!(entity instanceof LivingEntity living)) {
            return false;
        }
        return living.getItemBySlot(EquipmentSlot.HEAD).is(SemcsRegistries.VDF_HELMET.get())
                && living.getItemBySlot(EquipmentSlot.CHEST).is(SemcsRegistries.VDF_VEST.get())
                && living.getItemBySlot(EquipmentSlot.LEGS).is(SemcsRegistries.VDF_PANTS.get())
                && living.getItemBySlot(EquipmentSlot.FEET).is(SemcsRegistries.VDF_BOOTS.get());
    }

    // Entities a VDF militia member is sworn never to harm or target:
    // villagers, golems, fellow VDF militia, neutral PMC/BHQ operators, and
    // anyone wearing the full 4-piece VDF Village Warden armor set.
    public static boolean isProtectedAlly(@Nullable Entity entity) {
        return entity instanceof VdfUnitEntity
                || entity instanceof AbstractVillager
                || entity instanceof IronGolem
                || entity instanceof PmcUnitEntity
                || isWearingFullVdfSet(entity);
    }

    @Override
    public boolean isAlliedTo(Entity other) {
        if (other != null && isProtectedAlly(other)) {
            return true;
        }
        return super.isAlliedTo(other);
    }

    @Override
    public boolean canAttack(LivingEntity target) {
        if (isProtectedAlly(target)) {
            return false;
        }
        if (target instanceof Player && target != this.getLastHurtByMob()) {
            return false;
        }
        return super.canAttack(target);
    }

    // Single chokepoint for all target assignment (goals, bullet-impact
    // reactions, and target sharing).
    @Override
    public void setTarget(@Nullable LivingEntity target) {
        if (target != null) {
            if (UnitCrewPresentation.isMountedInVehicle(this)
                    && SbwCompat.isArtilleryVehicle(this.getVehicle())) {
                return;
            }
            if (isProtectedAlly(target)) {
                return;
            }
            if (target instanceof Player && target != this.getLastHurtByMob()) {
                return;
            }
        }
        super.setTarget(target);
    }

    // ---- AI -----------------------------------------------------------------

    @Override
    protected void registerGoals() {
        // --- combat core (our own gun goal replaces SEM's role goals) ---
        this.goalSelector.addGoal(0, new FloatGoal(this));
        this.goalSelector.addGoal(1, new com.poseidon.sem_classsystem.entity.ai.UnitMedicHealGoal(this));
        this.goalSelector.addGoal(1, new com.poseidon.sem_classsystem.entity.ai.VdfGunAttackGoal(this, 1.0D));
        this.goalSelector.addGoal(9, new UnitWeaponFallbackGoal(this));
        com.poseidon.sem_classsystem.compat.sbw.SbwCompat.registerGoals(this);

        // --- militia duties ---
        this.goalSelector.addGoal(3, new com.poseidon.sem_classsystem.entity.ai.VdfRaidResponseGoal(this));
        this.goalSelector.addGoal(3, new com.poseidon.sem_classsystem.entity.ai.VdfInteractGoal(this));  // greeting preempts the stroll
        this.goalSelector.addGoal(3, new com.poseidon.sem_classsystem.entity.ai.VdfNightWatchGoal(this)); // dusk watch + rain shelter
        this.goalSelector.addGoal(4, new com.poseidon.sem_classsystem.entity.ai.VdfPatrolGoal(this));

        // --- idle presence ---
        this.goalSelector.addGoal(8, new LookAtPlayerGoal(this, Player.class, 10.0F, 0.02F));
        this.goalSelector.addGoal(9, new RandomLookAroundGoal(this));

        // Retaliate when hit; alert nearby militia so the garrison reacts as
        // one. The varargs are damage sources we NEVER retaliate against -
        // villagers/golems/militia are protected, and PmcUnitEntity covers the
        // PMC + BHQ neutrality pact (BhqUnitEntity extends it): a stray
        // friendly shot must not start a war with the player's own soldiers.
        this.targetSelector.addGoal(1, new HurtByTargetGoal(this,
                        AbstractVillager.class,
                        IronGolem.class,
                        VdfUnitEntity.class,
                        PmcUnitEntity.class)
                .setAlertOthers(VdfUnitEntity.class)
                .setUnseenMemoryTicks(300));

        // Raid members first - they get their own goal so raid response can
        // outrank ambient monsters during an active raid. 32.0 matches the
        // verticalRange SEM passes on its own units.
        this.targetSelector.addGoal(2, new VerticalAwareTargetGoal<>(
                this, Raider.class, true, 32.0D));

        // Every other hostile mob in the village's sight bubble (zombies,
        // skeletons, spiders, vexes...) - raiders handled above. Both
        // exclusions are LOAD-BEARING: SEM units are Monsters (the tag goal
        // below handles them deliberately, not by accident) and the
        // VdfUnitEntity exclusion keeps the garrison from flagging any
        // Monster-typed straggler ally as a threat.
        this.targetSelector.addGoal(3, new VerticalAwareTargetGoal<>(
                this, Monster.class, true, 32.0D,
                e -> !(e instanceof Raider)
                        && !(e instanceof VdfUnitEntity)
                        && !(e instanceof AbstractUnit)
                        && !isProtectedAlly(e)));

        // SEM's foreign armies + Terrorist insurgents
        this.targetSelector.addGoal(3, new VerticalAwareTargetGoal<>(
                this, LivingEntity.class, true, 32.0D,
                e -> UnitFactionTags.isRuUnit(e) || UnitFactionTags.isUsUnit(e)
                        || e instanceof TerroristUnitEntity));
    }

    // ---- armament -----------------------------------------------------------

    // Every militia member carries a firearm - a village-appropriate gun
    // with a dummy-ammo reserve (unlimited reloads, SEM convention). Guns
    // come from the datapack table data/*/class_loadouts/vdf_units.json so
    // pack authors can retune the armament; the inline pool below is the
    // fallback so a bad table never leaves a unit unarmed.
    //
    // The weapon class rolls FIRST (MILITIA_POOL weights) - the datapack
    // pool for that class then picks the gun, and the roll itself becomes
    // the unit's assigned class: it IS the intended class, same contract
    // MixinAbstractUnit gives SEM units at finalizeSpawn HEAD.
    private void equipMilitiaWeapon() {
        WeaponClass rolled = MILITIA_POOL[this.random.nextInt(MILITIA_POOL.length)];
        ItemStack gun = rollMilitiaGun(rolled);
        IGun iGun = IGun.getIGunOrNull(gun);
        if (iGun == null) {
            gun = rollInlineMilitiaGun();
            iGun = IGun.getIGunOrNull(gun);
            if (iGun == null) {
                return;                                   // keep whatever it had
            }
            // Inline fallback: the class follows the gun actually drawn,
            // not the pool roll that found no datapack entry.
            ResourceLocation gunId = iGun.getGunId(gun);     // @Nullable per TacZ API
            rolled = gunId == null ? null : ClassLoadouts.inferClass(gunId);
        }
        if (rolled != null) {
            this.semcs$setWeaponClass(rolled);
        } else {
            // Gun id maps to no class anywhere - assign at random so the
            // militia still joins the class system.
            WeaponClassSupport.getOrAssign(this, this.random);
        }
        iGun.setMaxDummyAmmoAmount(gun, Integer.MAX_VALUE);     // unlimited reserve
        iGun.setDummyAmmoAmount(gun, 9999);
        this.setItemSlot(EquipmentSlot.MAINHAND, gun);
        this.setDropChance(EquipmentSlot.MAINHAND, 0.0F);       // stays on the corpse
        equipBackupSidearm();
    }

    private void equipBackupSidearm() {
        WeaponClass assigned = this.semcs$getWeaponClass();
        if (assigned == WeaponClass.PISTOL) {
            return;
        }
        CompoundTag pdata = this.getPersistentData();
        if (pdata.contains(UnitWeaponFallbackGoal.SIDEARM_NBT)
                || pdata.contains(UnitWeaponFallbackGoal.PRIMARY_NBT)) {
            return;
        }
        net.nekoyuni.SimpleEnemyMod.data.UnitLoadout pistolLoadout =
                ClassLoadouts.pick("vdf_units", WeaponClass.PISTOL, this.random);
        ItemStack pistol;
        if (pistolLoadout != null && pistolLoadout.gunId != null) {
            FireMode fm = "AUTO".equalsIgnoreCase(pistolLoadout.fireMode)
                    ? FireMode.AUTO : FireMode.SEMI;
            pistol = GunItemBuilder.create()
                    .setId(pistolLoadout.gunId)
                    .setAmmoCount(pistolLoadout.ammoCount)
                    .setFireMode(fm)
                    .setCount(1)
                    .build();
            IGun pg = IGun.getIGunOrNull(pistol);
            if (pg != null) {
                pistolLoadout.scopeId.ifPresent(id ->
                        pg.installAttachment(pistol, AttachmentItemBuilder.create().setId(id).build()));
                pistolLoadout.muzzleId.ifPresent(id ->
                        pg.installAttachment(pistol, AttachmentItemBuilder.create().setId(id).build()));
                pistolLoadout.gripId.ifPresent(id ->
                        pg.installAttachment(pistol, AttachmentItemBuilder.create().setId(id).build()));
            }
        } else {
            pistol = GunItemBuilder.create()
                    .setId(ResourceLocation.fromNamespaceAndPath("tacz", "glock_17"))
                    .setAmmoCount(17)
                    .setFireMode(FireMode.SEMI)
                    .setCount(1)
                    .build();
        }
        IGun pistolGun = IGun.getIGunOrNull(pistol);
        if (pistolGun == null) {
            return;
        }
        pistolGun.setMaxDummyAmmoAmount(pistol, Integer.MAX_VALUE);
        pistolGun.setDummyAmmoAmount(pistol, 9999);
        pdata.put(UnitWeaponFallbackGoal.SIDEARM_NBT, pistol.save(new CompoundTag()));
    }

    // One gun stack from the datapack table for the already-rolled class.
    // ItemStack.EMPTY when the table has no pool for it so the caller falls
    // back to the inline armory (and re-derives the class from whatever it
    // actually draws).
    private ItemStack rollMilitiaGun(WeaponClass cls) {
        net.nekoyuni.SimpleEnemyMod.data.UnitLoadout loadout =
                ClassLoadouts.pick("vdf_units", cls, this.random);
        if (loadout == null || loadout.gunId == null) {
            return ItemStack.EMPTY;
        }
        GunItemBuilder builder = GunItemBuilder.create()
                .setId(loadout.gunId)
                .setAmmoCount(loadout.ammoCount)
                .setCount(1);
        try {
            builder.setFireMode(FireMode.valueOf(loadout.fireMode));
        } catch (IllegalArgumentException ignored) {
        }
        return builder.build();
    }

    // Inline pool pick - the hardcoded village armory used when the
    // datapack table is absent or hands back a non-gun stack.
    private ItemStack rollInlineMilitiaGun() {
        int pick = this.random.nextInt(MILITIA_GUNS.length);
        return GunItemBuilder.create()
                .setId(MILITIA_GUNS[pick])
                .setAmmoCount(MILITIA_AMMO[pick])
                .setFireMode(MILITIA_MODE[pick])
                .setCount(1)
                .build();
    }

    // Equips the VDF militia armor set with 0% vanilla drop chance so only
    // VdfDropEvents' configured player-kill roll awards pieces.
    public void equipMilitiaArmor() {
        this.setItemSlot(EquipmentSlot.HEAD, new ItemStack(SemcsRegistries.VDF_HELMET.get()));
        this.setItemSlot(EquipmentSlot.CHEST, new ItemStack(SemcsRegistries.VDF_VEST.get()));
        this.setItemSlot(EquipmentSlot.LEGS, new ItemStack(SemcsRegistries.VDF_PANTS.get()));
        this.setItemSlot(EquipmentSlot.FEET, new ItemStack(SemcsRegistries.VDF_BOOTS.get()));
        this.setDropChance(EquipmentSlot.HEAD, 0.0F);
        this.setDropChance(EquipmentSlot.CHEST, 0.0F);
        this.setDropChance(EquipmentSlot.LEGS, 0.0F);
        this.setDropChance(EquipmentSlot.FEET, 0.0F);
    }

    private void ensureVillageAnchor() {
        if (this.villageCenter != null || !(this.level() instanceof ServerLevel serverLevel)) {
            return;
        }
        BlockPos origin = this.blockPosition();
        this.villageCenter = serverLevel.getPoiManager()
                .findClosest(h -> h.is(PoiTypes.MEETING) || h.is(PoiTypes.HOME),
                        origin, 96, PoiManager.Occupancy.ANY)
                .orElse(origin);
    }

    // ---- spawn / persistence --------------------------------------------------

    @Override
    public SpawnGroupData finalizeSpawn(ServerLevelAccessor level,
                                        DifficultyInstance difficulty,
                                        MobSpawnType spawnType,
                                        @Nullable SpawnGroupData groupData,
                                        @Nullable CompoundTag tag) {
        SpawnGroupData data = super.finalizeSpawn(level, difficulty, spawnType, groupData, tag);
        // Configured [vdf_unit] stats - same application path as SEM units
        // get via the AbstractUnit mixin, just invoked directly here.
        UnitClassAttributes.apply(this, true);
        equipMilitiaArmor();
        equipMilitiaWeapon();
        ensureVillageAnchor();
        this.setPersistenceRequired();
        return data;
    }

    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        tag.putInt("vdfVariant", this.getVariant());
        // Same "semcs_weapon_class" key + WeaponClass.byName format the
        // AbstractUnit mixin writes for SEM units.
        WeaponClassSupport.saveToTag(this, tag);
        if (this.villageCenter != null) {
            tag.putLong("vdfCenter", this.villageCenter.asLong());       // bell anchor survives restarts
        }
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        // Restore the class up front (same spot the SEM mixin restores it)
        // so every step below - including the legacy re-arm - can read it.
        WeaponClassSupport.restoreFromTag(this, tag);
        if (tag.contains("vdfVariant")) {
            setVariant(tag.getInt("vdfVariant"));
        }
        this.villageCenter = tag.contains("vdfCenter")
                ? BlockPos.of(tag.getLong("vdfCenter"))
                : null;
        // Configured stats on load - keeps HP (clamps only when max dropped)
        UnitClassAttributes.apply(this, false);
        ensureVillageAnchor();
        if (this.getItemBySlot(EquipmentSlot.HEAD).isEmpty()) {
            equipMilitiaArmor();
        }
        // Legacy migration: militia saved before the all-gunner change may
        // still hold a melee weapon - re-arm them so no old save keeps a
        // sword-carrying VDF the combat goals can no longer drive. The
        // re-arm also assigns the class itself.
        if (IGun.getIGunOrNull(this.getMainHandItem()) == null) {
            equipMilitiaWeapon();
        }
        // Militia saved before it joined the class system (or after a
        // failed re-arm) has no class in NBT - infer one from the held
        // gun, mirroring the MixinAbstractUnit readAdditionalSaveData tail;
        // a gun no table/type can classify falls back to a random roll.
        if (this.semcs$getWeaponClass() == null) {
            ItemStack held = this.getMainHandItem();
            IGun heldGun = IGun.getIGunOrNull(held);
            ResourceLocation heldId = heldGun == null ? null : heldGun.getGunId(held);
            WeaponClass inferred = heldId == null ? null : ClassLoadouts.inferClass(heldId);
            if (inferred != null) {
                this.semcs$setWeaponClass(inferred);
            } else {
                WeaponClassSupport.getOrAssign(this, this.random);
            }
        }
        equipBackupSidearm();
    }

    // ---- voice ---------------------------------------------------------------

    // Villager hums instead of military voice lines - the whole point of the
    // unit is "armed villager", so it sounds like one.
    @Override
    protected SoundEvent getAmbientSound() {
        return UnitCrewPresentation.isMountedInVehicle(this) ? null : SoundEvents.VILLAGER_AMBIENT;
    }

    @Override
    protected SoundEvent getHurtSound(net.minecraft.world.damagesource.DamageSource source) {
        return SoundEvents.VILLAGER_HURT;
    }

    @Override
    protected SoundEvent getDeathSound() {
        return SoundEvents.VILLAGER_DEATH;
    }
}
