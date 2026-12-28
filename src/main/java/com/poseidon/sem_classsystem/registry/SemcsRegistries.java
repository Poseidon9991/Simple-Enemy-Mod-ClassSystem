// Registry package - every Forge object our mod owns is registered here
package com.poseidon.sem_classsystem.registry;

import com.poseidon.sem_classsystem.SemClassSystem;
import com.poseidon.sem_classsystem.block.ArmorerBenchBlock;
import com.poseidon.sem_classsystem.block.ArmorerBenchBlockEntity;
import com.poseidon.sem_classsystem.block.BhqRecruitTableBlock;
import com.poseidon.sem_classsystem.block.CommsRadarBlock;
import com.poseidon.sem_classsystem.block.CommsRadarBlockEntity;
import com.poseidon.sem_classsystem.block.FieldCotBlock;
import com.poseidon.sem_classsystem.block.FieldCotBlockEntity;
import com.poseidon.sem_classsystem.block.GuardPostBlock;
import com.poseidon.sem_classsystem.block.VehicleDepotBlock;
import com.poseidon.sem_classsystem.block.VehicleDepotBlockEntity;
import com.poseidon.sem_classsystem.block.GuardPostBlockEntity;
import com.poseidon.sem_classsystem.block.MedicalStationBlock;
import com.poseidon.sem_classsystem.block.MedicalStationBlockEntity;
import com.poseidon.sem_classsystem.entity.BhqUnitEntity;
import com.poseidon.sem_classsystem.entity.TerroristUnitEntity;
import com.poseidon.sem_classsystem.entity.VdfUnitEntity;
import com.poseidon.sem_classsystem.faction.WeaponClass;
import com.poseidon.sem_classsystem.item.ArmorPlateItem;
import com.poseidon.sem_classsystem.item.ArtilleryRadioItem;
import com.poseidon.sem_classsystem.item.BhqArmorItem;
import com.poseidon.sem_classsystem.item.ClassSpawnEggItem;
import com.poseidon.sem_classsystem.item.CombatStimItem;
import com.poseidon.sem_classsystem.item.FieldTabletItem;
import com.poseidon.sem_classsystem.item.LaserDesignatorItem;
import com.poseidon.sem_classsystem.item.PatrolBatonItem;
import com.poseidon.sem_classsystem.item.SemcsCurioItem;
import com.poseidon.sem_classsystem.item.SquadWhistleItem;
import com.poseidon.sem_classsystem.item.TanyaBlastOrderItem;
import com.poseidon.sem_classsystem.menu.ArmorPlateMenu;
import com.poseidon.sem_classsystem.menu.ArmorerBenchMenu;
import com.poseidon.sem_classsystem.menu.MedicalStationMenu;
import com.poseidon.sem_classsystem.menu.RecruitTableMenu;
import net.minecraft.ChatFormatting;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.SpawnPlacements;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.MapColor;
import net.minecraftforge.common.extensions.IForgeMenuType;
import net.minecraftforge.event.BuildCreativeModeTabContentsEvent;
import net.minecraftforge.event.entity.EntityAttributeCreationEvent;
import net.minecraftforge.event.entity.SpawnPlacementRegisterEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;
import net.nekoyuni.SimpleEnemyMod.entity.ai.roles.utils.UnitRole;
import net.nekoyuni.SimpleEnemyMod.item.RoleSpawnEggItem;
import net.nekoyuni.SimpleEnemyMod.registry.ModEntities;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

// DeferredRegisters for our entity, block and items - same pattern SEM uses
// in ModEntities/ModBlocks/ModItems, but everything lives under our modid.
public final class SemcsRegistries {

    private SemcsRegistries() {
    }

    public static final DeferredRegister<EntityType<?>> ENTITY_TYPES =
            DeferredRegister.create(ForgeRegistries.ENTITY_TYPES, SemClassSystem.MODID);

    public static final DeferredRegister<Block> BLOCKS =
            DeferredRegister.create(ForgeRegistries.BLOCKS, SemClassSystem.MODID);

    public static final DeferredRegister<BlockEntityType<?>> BLOCK_ENTITIES =
            DeferredRegister.create(ForgeRegistries.BLOCK_ENTITY_TYPES, SemClassSystem.MODID);

    public static final DeferredRegister<Item> ITEMS =
            DeferredRegister.create(ForgeRegistries.ITEMS, SemClassSystem.MODID);

    public static final DeferredRegister<CreativeModeTab> CREATIVE_TABS =
            DeferredRegister.create(Registries.CREATIVE_MODE_TAB, SemClassSystem.MODID);

    public static final DeferredRegister<MenuType<?>> MENU_TYPES =
            DeferredRegister.create(ForgeRegistries.MENU_TYPES, SemClassSystem.MODID);

    public static final DeferredRegister<ParticleType<?>> PARTICLE_TYPES =
            DeferredRegister.create(ForgeRegistries.PARTICLE_TYPES, SemClassSystem.MODID);

    public static final DeferredRegister<SoundEvent> SOUND_EVENTS =
            DeferredRegister.create(ForgeRegistries.SOUND_EVENTS, SemClassSystem.MODID);

    // Faction voice sets (Gemini 2.5 TTS + SEM outdoor polish)
    public static final RegistryObject<SoundEvent> VOICE_PMC_ALERT =
            SOUND_EVENTS.register("voice_pmc_alert", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "voice_pmc_alert")));
    public static final RegistryObject<SoundEvent> VOICE_PMC_WARNING =
            SOUND_EVENTS.register("voice_pmc_warning", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "voice_pmc_warning")));
    public static final RegistryObject<SoundEvent> VOICE_PMC_HURT =
            SOUND_EVENTS.register("voice_pmc_hurt", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "voice_pmc_hurt")));
    public static final RegistryObject<SoundEvent> VOICE_PMC_DEATH =
            SOUND_EVENTS.register("voice_pmc_death", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "voice_pmc_death")));
    public static final RegistryObject<SoundEvent> VOICE_BHQ_ALERT =
            SOUND_EVENTS.register("voice_bhq_alert", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "voice_bhq_alert")));
    public static final RegistryObject<SoundEvent> VOICE_BHQ_WARNING =
            SOUND_EVENTS.register("voice_bhq_warning", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "voice_bhq_warning")));
    public static final RegistryObject<SoundEvent> VOICE_BHQ_HURT =
            SOUND_EVENTS.register("voice_bhq_hurt", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "voice_bhq_hurt")));
    public static final RegistryObject<SoundEvent> VOICE_BHQ_DEATH =
            SOUND_EVENTS.register("voice_bhq_death", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "voice_bhq_death")));
    public static final RegistryObject<SoundEvent> VOICE_TERRORIST_ALERT =
            SOUND_EVENTS.register("voice_terrorist_alert", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "voice_terrorist_alert")));
    public static final RegistryObject<SoundEvent> VOICE_TERRORIST_HURT =
            SOUND_EVENTS.register("voice_terrorist_hurt", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "voice_terrorist_hurt")));
    public static final RegistryObject<SoundEvent> VOICE_TERRORIST_DEATH =
            SOUND_EVENTS.register("voice_terrorist_death", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "voice_terrorist_death")));
    public static final RegistryObject<SoundEvent> VOICE_PMC_MEDIC_CALL =
            SOUND_EVENTS.register("voice_pmc_medic_call", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "voice_pmc_medic_call")));
    public static final RegistryObject<SoundEvent> VOICE_PMC_MEDIC_INCOMING =
            SOUND_EVENTS.register("voice_pmc_medic_incoming", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "voice_pmc_medic_incoming")));
    public static final RegistryObject<SoundEvent> VOICE_PMC_MEDIC_DONE =
            SOUND_EVENTS.register("voice_pmc_medic_done", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "voice_pmc_medic_done")));
    public static final RegistryObject<SoundEvent> VOICE_BHQ_MEDIC_CALL =
            SOUND_EVENTS.register("voice_bhq_medic_call", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "voice_bhq_medic_call")));
    public static final RegistryObject<SoundEvent> VOICE_BHQ_MEDIC_INCOMING =
            SOUND_EVENTS.register("voice_bhq_medic_incoming", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "voice_bhq_medic_incoming")));
    public static final RegistryObject<SoundEvent> VOICE_BHQ_MEDIC_DONE =
            SOUND_EVENTS.register("voice_bhq_medic_done", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "voice_bhq_medic_done")));
    public static final RegistryObject<SoundEvent> VOICE_TERRORIST_MEDIC_CALL =
            SOUND_EVENTS.register("voice_terrorist_medic_call", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "voice_terrorist_medic_call")));
    public static final RegistryObject<SoundEvent> VOICE_TERRORIST_MEDIC_INCOMING =
            SOUND_EVENTS.register("voice_terrorist_medic_incoming", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "voice_terrorist_medic_incoming")));
    public static final RegistryObject<SoundEvent> VOICE_TERRORIST_MEDIC_DONE =
            SOUND_EVENTS.register("voice_terrorist_medic_done", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "voice_terrorist_medic_done")));
    public static final RegistryObject<SoundEvent> VOICE_PMC_BACKUP_CALL =
            SOUND_EVENTS.register("voice_pmc_backup_call", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "voice_pmc_backup_call")));
    public static final RegistryObject<SoundEvent> VOICE_PMC_BACKUP_REPLY =
            SOUND_EVENTS.register("voice_pmc_backup_reply", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "voice_pmc_backup_reply")));
    public static final RegistryObject<SoundEvent> VOICE_PMC_KILL_CONFIRM =
            SOUND_EVENTS.register("voice_pmc_kill_confirm", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "voice_pmc_kill_confirm")));
    public static final RegistryObject<SoundEvent> VOICE_PMC_CONTACT =
            SOUND_EVENTS.register("voice_pmc_contact", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "voice_pmc_contact")));
    public static final RegistryObject<SoundEvent> VOICE_PMC_ORDER_ACK =
            SOUND_EVENTS.register("voice_pmc_order_ack", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "voice_pmc_order_ack")));
    public static final RegistryObject<SoundEvent> VOICE_PMC_GREET =
            SOUND_EVENTS.register("voice_pmc_greet", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "voice_pmc_greet")));
    public static final RegistryObject<SoundEvent> VOICE_BHQ_BACKUP_CALL =
            SOUND_EVENTS.register("voice_bhq_backup_call", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "voice_bhq_backup_call")));
    public static final RegistryObject<SoundEvent> VOICE_BHQ_BACKUP_REPLY =
            SOUND_EVENTS.register("voice_bhq_backup_reply", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "voice_bhq_backup_reply")));
    public static final RegistryObject<SoundEvent> VOICE_BHQ_KILL_CONFIRM =
            SOUND_EVENTS.register("voice_bhq_kill_confirm", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "voice_bhq_kill_confirm")));
    public static final RegistryObject<SoundEvent> VOICE_BHQ_CONTACT =
            SOUND_EVENTS.register("voice_bhq_contact", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "voice_bhq_contact")));
    public static final RegistryObject<SoundEvent> VOICE_BHQ_ORDER_ACK =
            SOUND_EVENTS.register("voice_bhq_order_ack", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "voice_bhq_order_ack")));
    public static final RegistryObject<SoundEvent> VOICE_BHQ_GREET =
            SOUND_EVENTS.register("voice_bhq_greet", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "voice_bhq_greet")));
    public static final RegistryObject<SoundEvent> VOICE_TERRORIST_ENEMY_TAUNT =
            SOUND_EVENTS.register("voice_terrorist_enemy_taunt", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "voice_terrorist_enemy_taunt")));

    // Imperial Aerial Mage (Tanya / Type-95) magic combat SFX
    public static final RegistryObject<SoundEvent> TANYA_BARRIER_DEPLOY =
            SOUND_EVENTS.register("tanya_barrier_deploy", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "tanya_barrier_deploy")));
    public static final RegistryObject<SoundEvent> TANYA_BARRIER_HIT =
            SOUND_EVENTS.register("tanya_barrier_hit", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "tanya_barrier_hit")));
    public static final RegistryObject<SoundEvent> TANYA_BARRIER_SHATTER =
            SOUND_EVENTS.register("tanya_barrier_shatter", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "tanya_barrier_shatter")));
    public static final RegistryObject<SoundEvent> TANYA_SPELL_SHOOT =
            SOUND_EVENTS.register("tanya_spell_shoot", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "tanya_spell_shoot")));
    public static final RegistryObject<SoundEvent> TANYA_SPELL_BLAST =
            SOUND_EVENTS.register("tanya_spell_blast", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "tanya_spell_blast")));
    public static final RegistryObject<SoundEvent> TANYA_FLIGHT_ACTIVATE =
            SOUND_EVENTS.register("tanya_flight_activate", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "tanya_flight_activate")));
    public static final RegistryObject<SoundEvent> TANYA_FLIGHT_LOOP =
            SOUND_EVENTS.register("tanya_flight_loop", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "tanya_flight_loop")));
    public static final RegistryObject<SoundEvent> TANYA_FLIGHT_BOOST =
            SOUND_EVENTS.register("tanya_flight_boost", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "tanya_flight_boost")));
    public static final RegistryObject<SoundEvent> TANYA_ARTILLERY_CHARGE_START =
            SOUND_EVENTS.register("tanya_artillery_charge_start", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "tanya_artillery_charge_start")));
    public static final RegistryObject<SoundEvent> TANYA_ARTILLERY_CHARGE_PULSE =
            SOUND_EVENTS.register("tanya_artillery_charge_pulse", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "tanya_artillery_charge_pulse")));
    public static final RegistryObject<SoundEvent> TANYA_ARTILLERY_ARMED =
            SOUND_EVENTS.register("tanya_artillery_armed", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "tanya_artillery_armed")));
    public static final RegistryObject<SoundEvent> TANYA_ARTILLERY_FIRE =
            SOUND_EVENTS.register("tanya_artillery_fire", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "tanya_artillery_fire")));
    public static final RegistryObject<SoundEvent> TANYA_ARTILLERY_EXPLOSION =
            SOUND_EVENTS.register("tanya_artillery_explosion", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "tanya_artillery_explosion")));

    // Ballistic armor plate combat & insertion SFX
    public static final RegistryObject<SoundEvent> PLATE_HIT_BODY =
            SOUND_EVENTS.register("plate_hit_body", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "plate_hit_body")));
    public static final RegistryObject<SoundEvent> PLATE_HIT_HEAD =
            SOUND_EVENTS.register("plate_hit_head", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "plate_hit_head")));
    public static final RegistryObject<SoundEvent> PLATE_CRACK =
            SOUND_EVENTS.register("plate_crack", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "plate_crack")));
    public static final RegistryObject<SoundEvent> PLATE_SHATTER_BODY =
            SOUND_EVENTS.register("plate_shatter_body", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "plate_shatter_body")));
    public static final RegistryObject<SoundEvent> PLATE_SHATTER_HEAD =
            SOUND_EVENTS.register("plate_shatter_head", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "plate_shatter_head")));
    public static final RegistryObject<SoundEvent> PLATE_INSERT_START =
            SOUND_EVENTS.register("plate_insert_start", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "plate_insert_start")));
    public static final RegistryObject<SoundEvent> PLATE_INSERT_FINISH =
            SOUND_EVENTS.register("plate_insert_finish", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "plate_insert_finish")));
    public static final RegistryObject<SoundEvent> PLATE_UNZIP =
            SOUND_EVENTS.register("plate_unzip", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "plate_unzip")));
    public static final RegistryObject<SoundEvent> PLATE_INSERT_SLIDE =
            SOUND_EVENTS.register("plate_insert_slide", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "plate_insert_slide")));
    public static final RegistryObject<SoundEvent> PLATE_ZIP_BACK =
            SOUND_EVENTS.register("plate_zip_back", () -> SoundEvent.createVariableRangeEvent(
                    ResourceLocation.fromNamespaceAndPath(SemClassSystem.MODID, "plate_zip_back")));

    // ---- custom particles ---------------------------------------------------
    // Zero-dependency unit VFX (see client/particle + event/UnitEffectsEvents).
    // SimpleParticleType carries no data - position/velocity come from the
    // sendParticles spread args.
    public static final RegistryObject<SimpleParticleType> SPARK_PARTICLE =
            PARTICLE_TYPES.register("spark", () -> new SimpleParticleType(false));
    public static final RegistryObject<SimpleParticleType> MUZZLE_FLASH_PARTICLE =
            PARTICLE_TYPES.register("muzzle_flash", () -> new SimpleParticleType(false));
    public static final RegistryObject<SimpleParticleType> ZZZ_PARTICLE =
            PARTICLE_TYPES.register("zzz", () -> new SimpleParticleType(false));
    public static final RegistryObject<SimpleParticleType> MANA_SPARK_PARTICLE =
            PARTICLE_TYPES.register("mana_spark", () -> new SimpleParticleType(false));
    public static final RegistryObject<SimpleParticleType> MANA_BLAST_PARTICLE =
            PARTICLE_TYPES.register("mana_blast", () -> new SimpleParticleType(false));
    public static final RegistryObject<SimpleParticleType> MED_CROSS_PARTICLE =
            PARTICLE_TYPES.register("med_cross", () -> new SimpleParticleType(false));

    public static final RegistryObject<MenuType<RecruitTableMenu>> RECRUIT_TABLE_MENU =
            MENU_TYPES.register("recruit_table", () -> IForgeMenuType.create(RecruitTableMenu::new));

    public static final RegistryObject<MenuType<ArmorPlateMenu>> ARMOR_PLATE_MENU =
            MENU_TYPES.register("armor_plate_menu", () -> IForgeMenuType.create(ArmorPlateMenu::new));

    public static final RegistryObject<MenuType<ArmorerBenchMenu>> ARMORER_BENCH_MENU =
            MENU_TYPES.register("armorer_bench_menu", () -> IForgeMenuType.create(ArmorerBenchMenu::new));

    public static final RegistryObject<MenuType<MedicalStationMenu>> MEDICAL_STATION_MENU =
            MENU_TYPES.register("medical_station_menu", () -> IForgeMenuType.create(MedicalStationMenu::new));

    // ---- BHQ unit ---------------------------------------------------------
    // Same physical box + tracking range SEM uses for pmcunit so hitboxes,
    // pathing and rendering behave identically.
    public static final RegistryObject<EntityType<BhqUnitEntity>> BHQ_UNIT =
            ENTITY_TYPES.register("bhqunit",
                    () -> EntityType.Builder.of(BhqUnitEntity::new, MobCategory.MONSTER)
                            .sized(0.6F, 1.95F)
                            .clientTrackingRange(256)
                            .build("bhqunit"));

    // ---- VDF militia ------------------------------------------------------
    // Village Defense Force - RU-lineage entity (no inventory, no owner,
    // unlimited ammo) that garrisons villages. Same box + tracking as the
    // other unit types.
    public static final RegistryObject<EntityType<VdfUnitEntity>> VDF_UNIT =
            ENTITY_TYPES.register("vdfunit",
                    () -> EntityType.Builder.of(VdfUnitEntity::new, MobCategory.MONSTER)
                            .sized(0.6F, 1.95F)
                            .clientTrackingRange(256)
                            .build("vdfunit"));

    // ---- Terrorist Insurgent ----------------------------------------------
    // Desert hostile faction - universally aggressive to every non-Terrorist
    // unit and player, restricted exclusively to Rifle, Demolisher, Camper.
    public static final RegistryObject<EntityType<TerroristUnitEntity>> TERRORIST_UNIT =
            ENTITY_TYPES.register("terrorist_unit",
                    () -> EntityType.Builder.of(TerroristUnitEntity::new, MobCategory.MONSTER)
                            .sized(0.6F, 1.95F)
                            .clientTrackingRange(256)
                            .build("terrorist_unit"));

    // ---- BHQ recruit table ------------------------------------------------
    public static final RegistryObject<Block> BHQ_RECRUIT_TABLE = BLOCKS.register(
            "bhq_recruit_table",
            () -> new BhqRecruitTableBlock(
                    BlockBehaviour.Properties.of()
                            .mapColor(MapColor.COLOR_BLACK)
                            .strength(1.0F)
                            .sound(SoundType.METAL)
            )
    );

    public static final RegistryObject<Item> BHQ_RECRUIT_TABLE_ITEM = ITEMS.register(
            "bhq_recruit_table",
            () -> new BlockItem(BHQ_RECRUIT_TABLE.get(), new Item.Properties())
    );

    // ---- Squad Rally Whistle ----------------------------------------------
    // Right-click rallies owned units behind the player; sneak+click cycles
    // the march order (loose follow wedge -> wedge -> column).
    public static final RegistryObject<Item> SQUAD_WHISTLE = ITEMS.register(
            "squad_whistle",
            () -> new SquadWhistleItem(new Item.Properties().stacksTo(1))
    );

    public static final RegistryObject<Item> ARTILLERY_RADIO = ITEMS.register(
            "artillery_radio",
            () -> new ArtilleryRadioItem(new Item.Properties().stacksTo(1))
    );

    public static final RegistryObject<Item> PATROL_BATON = ITEMS.register(
            "patrol_baton",
            () -> new PatrolBatonItem(new Item.Properties().stacksTo(1))
    );

    public static final RegistryObject<Item> LASER_DESIGNATOR = ITEMS.register(
            "laser_designator",
            () -> new LaserDesignatorItem(new Item.Properties().stacksTo(1))
    );

    public static final RegistryObject<Item> COMBAT_STIM = ITEMS.register(
            "combat_stim",
            () -> new CombatStimItem(new Item.Properties().stacksTo(8))
    );

    // ---- Guard Post ---------------------------------------------------------
    // A billet marker block: two slots (primary + reserve). The primary
    // stands on the post; the reserve is promoted when the primary dies or
    // is ordered elsewhere, and stands down when the primary returns.
    public static final RegistryObject<Block> GUARD_POST = BLOCKS.register(
            "guard_post",
            () -> new GuardPostBlock(
                    BlockBehaviour.Properties.of()
                            .mapColor(MapColor.METAL)
                            .strength(1.0F)
                            .sound(SoundType.METAL)
            )
    );

    public static final RegistryObject<Item> GUARD_POST_ITEM = ITEMS.register(
            "guard_post",
            () -> new BlockItem(GUARD_POST.get(), new Item.Properties())
    );

    public static final RegistryObject<BlockEntityType<GuardPostBlockEntity>> GUARD_POST_BE =
            BLOCK_ENTITIES.register("guard_post",
                    () -> BlockEntityType.Builder.of(GuardPostBlockEntity::new,
                            GUARD_POST.get()).build(null));

    // ---- Ration Crate -------------------------------------------------------
    // Squad pantry: 27-slot container that need-driven units prefer when
    // pulling food/ammo from the owner's stockpiles ([needs] mode).
    public static final RegistryObject<Block> SUPPLY_CRATE = BLOCKS.register(
            "ration_crate",
            () -> new com.poseidon.sem_classsystem.block.SupplyCrateBlock(
                    BlockBehaviour.Properties.of()
                            .mapColor(MapColor.WOOD)
                            .strength(1.5F)
                            .sound(SoundType.WOOD)
            )
    );

    public static final RegistryObject<Item> SUPPLY_CRATE_ITEM = ITEMS.register(
            "ration_crate",
            () -> new BlockItem(SUPPLY_CRATE.get(), new Item.Properties())
    );

    public static final RegistryObject<BlockEntityType<com.poseidon.sem_classsystem.block.SupplyCrateBlockEntity>> SUPPLY_CRATE_BE =
            BLOCK_ENTITIES.register("ration_crate",
                    () -> BlockEntityType.Builder.of(
                            com.poseidon.sem_classsystem.block.SupplyCrateBlockEntity::new,
                            SUPPLY_CRATE.get()).build(null));

    // ---- Armorer Bench ------------------------------------------------------
    public static final RegistryObject<Block> ARMORER_BENCH = BLOCKS.register(
            "armorer_bench",
            () -> new ArmorerBenchBlock(
                    BlockBehaviour.Properties.of()
                            .mapColor(MapColor.METAL)
                            .strength(2.0F)
                            .sound(SoundType.METAL)
                            .noOcclusion()
            )
    );

    public static final RegistryObject<Item> ARMORER_BENCH_ITEM = ITEMS.register(
            "armorer_bench",
            () -> new BlockItem(ARMORER_BENCH.get(), new Item.Properties())
    );

    public static final RegistryObject<BlockEntityType<ArmorerBenchBlockEntity>> ARMORER_BENCH_BE =
            BLOCK_ENTITIES.register("armorer_bench",
                    () -> BlockEntityType.Builder.of(ArmorerBenchBlockEntity::new,
                            ARMORER_BENCH.get()).build(null));

    // ---- Field Medical Station ----------------------------------------------
    public static final RegistryObject<Block> MEDICAL_STATION = BLOCKS.register(
            "medical_station",
            () -> new MedicalStationBlock(
                    BlockBehaviour.Properties.of()
                            .mapColor(MapColor.QUARTZ)
                            .strength(1.5F)
                            .sound(SoundType.METAL)
                            .noOcclusion()
            )
    );

    public static final RegistryObject<Item> MEDICAL_STATION_ITEM = ITEMS.register(
            "medical_station",
            () -> new BlockItem(MEDICAL_STATION.get(), new Item.Properties())
    );

    public static final RegistryObject<BlockEntityType<MedicalStationBlockEntity>> MEDICAL_STATION_BE =
            BLOCK_ENTITIES.register("medical_station",
                    () -> BlockEntityType.Builder.of(MedicalStationBlockEntity::new,
                            MEDICAL_STATION.get()).build(null));

    // ---- Tactical Comms Radar -----------------------------------------------
    public static final RegistryObject<Block> COMMS_RADAR = BLOCKS.register(
            "comms_radar",
            () -> new CommsRadarBlock(
                    BlockBehaviour.Properties.of()
                            .mapColor(MapColor.COLOR_CYAN)
                            .strength(2.0F)
                            .sound(SoundType.METAL)
                            .noOcclusion()
            )
    );

    public static final RegistryObject<Item> COMMS_RADAR_ITEM = ITEMS.register(
            "comms_radar",
            () -> new BlockItem(COMMS_RADAR.get(), new Item.Properties())
    );

    public static final RegistryObject<BlockEntityType<CommsRadarBlockEntity>> COMMS_RADAR_BE =
            BLOCK_ENTITIES.register("comms_radar",
                    () -> BlockEntityType.Builder.of(CommsRadarBlockEntity::new,
                            COMMS_RADAR.get()).build(null));

    // ---- Barracks Field Cot -------------------------------------------------
    public static final RegistryObject<Block> FIELD_COT = BLOCKS.register(
            "field_cot",
            () -> new FieldCotBlock(
                    BlockBehaviour.Properties.of()
                            .mapColor(MapColor.COLOR_GREEN)
                            .strength(0.8F)
                            .sound(SoundType.WOOD)
                            .noOcclusion()
            )
    );

    public static final RegistryObject<Item> FIELD_COT_ITEM = ITEMS.register(
            "field_cot",
            () -> new BlockItem(FIELD_COT.get(), new Item.Properties())
    );

    public static final RegistryObject<BlockEntityType<FieldCotBlockEntity>> FIELD_COT_BE =
            BLOCK_ENTITIES.register("field_cot",
                    () -> BlockEntityType.Builder.of(FieldCotBlockEntity::new,
                            FIELD_COT.get()).build(null));

    // ---- Vehicle Depot / Motor Pool Pad -------------------------------------
    public static final RegistryObject<Block> VEHICLE_DEPOT = BLOCKS.register(
            "vehicle_depot",
            () -> new VehicleDepotBlock(
                    BlockBehaviour.Properties.of()
                            .mapColor(MapColor.METAL)
                            .strength(2.5F)
                            .sound(SoundType.METAL)
                            .noOcclusion()
            )
    );

    public static final RegistryObject<Item> VEHICLE_DEPOT_ITEM = ITEMS.register(
            "vehicle_depot",
            () -> new BlockItem(VEHICLE_DEPOT.get(), new Item.Properties())
    );

    // ---- Airfield Runway Pad (Fixed-Wing Aircraft) --------------------------
    public static final RegistryObject<Block> AIRFIELD_RUNWAY = BLOCKS.register(
            "airfield_runway",
            () -> new com.poseidon.sem_classsystem.block.RunwayBlock(
                    BlockBehaviour.Properties.of()
                            .mapColor(MapColor.COLOR_GRAY)
                            .strength(4.0F, 9.0F)
                            .sound(SoundType.METAL)
                            .noOcclusion()
            )
    );

    public static final RegistryObject<Item> AIRFIELD_RUNWAY_ITEM = ITEMS.register(
            "airfield_runway",
            () -> new BlockItem(AIRFIELD_RUNWAY.get(), new Item.Properties())
    );

    // ---- Naval Pier Pad (Surface Ships & Submarines) ------------------------
    public static final RegistryObject<Block> NAVAL_PIER = BLOCKS.register(
            "naval_pier",
            () -> new com.poseidon.sem_classsystem.block.NavalPierBlock(
                    BlockBehaviour.Properties.of()
                            .mapColor(MapColor.WOOD)
                            .strength(3.5F, 8.0F)
                            .sound(SoundType.WOOD)
                            .noOcclusion()
            )
    );

    public static final RegistryObject<Item> NAVAL_PIER_ITEM = ITEMS.register(
            "naval_pier",
            () -> new BlockItem(NAVAL_PIER.get(), new Item.Properties())
    );

    public static final RegistryObject<BlockEntityType<VehicleDepotBlockEntity>> VEHICLE_DEPOT_BE =
            BLOCK_ENTITIES.register("vehicle_depot",
                    () -> BlockEntityType.Builder.of(VehicleDepotBlockEntity::new,
                            VEHICLE_DEPOT.get(), AIRFIELD_RUNWAY.get(), NAVAL_PIER.get()).build(null));

    // ---- Field Tablet -------------------------------------------------------
    // Squad command PDA - right-click boots the SEM-OS desktop (Squad roster
    // app + Intel app). Read-only client UI over synced marker data.
    public static final RegistryObject<Item> FIELD_TABLET = ITEMS.register(
            "field_tablet",
            () -> new FieldTabletItem(new Item.Properties().stacksTo(1))
    );

    // ---- Curios accessories -------------------------------------------------
    // Plain items; their Curios behaviour is bound by compat.SemcsCurios only
    // when the Curios mod is present. Slot fit comes from data/curios/tags.
    public static final RegistryObject<Item> SPOTTING_SCOPE = ITEMS.register(
            "spotting_scope",
            () -> new SemcsCurioItem(new Item.Properties().stacksTo(1))
    );

    public static final RegistryObject<Item> SERGEANTS_INSIGNIA = ITEMS.register(
            "sergeants_insignia",
            () -> new SemcsCurioItem(new Item.Properties().stacksTo(1))
    );

    public static final RegistryObject<Item> IFAK_POUCH = ITEMS.register(
            "ifak_pouch",
            () -> new SemcsCurioItem(new Item.Properties().stacksTo(1).durability(8))
    );

    public static final RegistryObject<Item> NVG_NIGHT = ITEMS.register(
            "nvg_night",
            () -> new SemcsCurioItem(new Item.Properties().stacksTo(1))
    );

    public static final RegistryObject<Item> NVG_INFRARED = ITEMS.register(
            "nvg_infrared",
            () -> new SemcsCurioItem(new Item.Properties().stacksTo(1))
    );

    public static final RegistryObject<Item> NVG_SMART = ITEMS.register(
            "nvg_smart",
            () -> new SemcsCurioItem(new Item.Properties().stacksTo(1))
    );

    // ---- Ballistic Armor Plates (Level 1 to Level 5) ------------------------
    // Body trauma plates slotted into tactical vests (2 slots: Front + Back)
    public static final RegistryObject<Item> ARMOR_PLATE_T1 = ITEMS.register(
            "armor_plate_t1",
            () -> new ArmorPlateItem(1, 150, 0.20F, 0.32F, ChatFormatting.GREEN, ArmorPlateItem.PlateTarget.BODY)
    );
    public static final RegistryObject<Item> ARMOR_PLATE_T2 = ITEMS.register(
            "armor_plate_t2",
            () -> new ArmorPlateItem(2, 300, 0.32F, 0.48F, ChatFormatting.WHITE, ArmorPlateItem.PlateTarget.BODY)
    );
    public static final RegistryObject<Item> ARMOR_PLATE_T3 = ITEMS.register(
            "armor_plate_t3",
            () -> new ArmorPlateItem(3, 450, 0.45F, 0.64F, ChatFormatting.AQUA, ArmorPlateItem.PlateTarget.BODY)
    );
    public static final RegistryObject<Item> ARMOR_PLATE_T4 = ITEMS.register(
            "armor_plate_t4",
            () -> new ArmorPlateItem(4, 650, 0.58F, 0.78F, ChatFormatting.GOLD, ArmorPlateItem.PlateTarget.BODY)
    );
    public static final RegistryObject<Item> ARMOR_PLATE_T5 = ITEMS.register(
            "armor_plate_t5",
            () -> new ArmorPlateItem(5, 900, 0.70F, 0.88F, ChatFormatting.LIGHT_PURPLE, ArmorPlateItem.PlateTarget.BODY)
    );

    // Dedicated Helmet Ballistic Inserts (Level 1 to Level 5) for headgear only
    public static final RegistryObject<Item> HELMET_PLATE_T1 = ITEMS.register(
            "helmet_plate_t1",
            () -> new ArmorPlateItem(1, 120, 0.06F, 0.10F, ChatFormatting.GREEN, ArmorPlateItem.PlateTarget.HEAD)
    );
    public static final RegistryObject<Item> HELMET_PLATE_T2 = ITEMS.register(
            "helmet_plate_t2",
            () -> new ArmorPlateItem(2, 220, 0.09F, 0.14F, ChatFormatting.WHITE, ArmorPlateItem.PlateTarget.HEAD)
    );
    public static final RegistryObject<Item> HELMET_PLATE_T3 = ITEMS.register(
            "helmet_plate_t3",
            () -> new ArmorPlateItem(3, 340, 0.13F, 0.18F, ChatFormatting.AQUA, ArmorPlateItem.PlateTarget.HEAD)
    );
    public static final RegistryObject<Item> HELMET_PLATE_T4 = ITEMS.register(
            "helmet_plate_t4",
            () -> new ArmorPlateItem(4, 480, 0.17F, 0.23F, ChatFormatting.GOLD, ArmorPlateItem.PlateTarget.HEAD)
    );
    public static final RegistryObject<Item> HELMET_PLATE_T5 = ITEMS.register(
            "helmet_plate_t5",
            () -> new ArmorPlateItem(5, 660, 0.22F, 0.28F, ChatFormatting.LIGHT_PURPLE, ArmorPlateItem.PlateTarget.HEAD)
    );

    // ---- BHQ armor set -----------------------------------------------------
    // GeckoLib pieces - each owns its geo model + texture. Cap and helmet
    // are both helmet slot: soft cap vs ballistic shell.
    public static final RegistryObject<Item> BHQ_CAP = ITEMS.register("bhq_cap",
            () -> new BhqArmorItem("bhq_cap", ArmorItem.Type.HELMET));
    public static final RegistryObject<Item> BHQ_HELMET = ITEMS.register("bhq_helmet",
            () -> new BhqArmorItem("bhq_helmet", ArmorItem.Type.HELMET));
    public static final RegistryObject<Item> BHQ_VEST = ITEMS.register("bhq_vest",
            () -> new BhqArmorItem("bhq_vest", ArmorItem.Type.CHESTPLATE));
    public static final RegistryObject<Item> BHQ_LEGGINGS = ITEMS.register("bhq_leggings",
            () -> new BhqArmorItem("bhq_leggings", ArmorItem.Type.LEGGINGS));
    public static final RegistryObject<Item> BHQ_BOOTS = ITEMS.register("bhq_boots",
            () -> new BhqArmorItem("bhq_boots", ArmorItem.Type.BOOTS));

    // ---- 911 Special Forces set --------------------------------------------
    // Cambodia's counter-terror unit: red beret + tiger-stripe kit.
    public static final RegistryObject<Item> SF911_BERET = ITEMS.register("sf911_beret",
            () -> new BhqArmorItem("sf911_beret", ArmorItem.Type.HELMET));
    public static final RegistryObject<Item> SF911_VEST = ITEMS.register("sf911_vest",
            () -> new BhqArmorItem("sf911_vest", ArmorItem.Type.CHESTPLATE));
    public static final RegistryObject<Item> SF911_PANTS = ITEMS.register("sf911_pants",
            () -> new BhqArmorItem("sf911_pants", ArmorItem.Type.LEGGINGS));
    public static final RegistryObject<Item> SF911_BOOTS = ITEMS.register("sf911_boots",
            () -> new BhqArmorItem("sf911_boots", ArmorItem.Type.BOOTS));

    // ---- GRK (Gendarmerie Royale Kambodja) set ------------------------------
    public static final RegistryObject<Item> GRK_HELMET = ITEMS.register("grk_helmet",
            () -> new BhqArmorItem("grk_helmet", ArmorItem.Type.HELMET));
    public static final RegistryObject<Item> GRK_VEST = ITEMS.register("grk_vest",
            () -> new BhqArmorItem("grk_vest", ArmorItem.Type.CHESTPLATE));
    public static final RegistryObject<Item> GRK_PANTS = ITEMS.register("grk_pants",
            () -> new BhqArmorItem("grk_pants", ArmorItem.Type.LEGGINGS));
    public static final RegistryObject<Item> GRK_BOOTS = ITEMS.register("grk_boots",
            () -> new BhqArmorItem("grk_boots", ArmorItem.Type.BOOTS));

    // ---- RAF (Royal Armed Forces) set ---------------------------------------
    public static final RegistryObject<Item> RAF_HELMET = ITEMS.register("raf_helmet",
            () -> new BhqArmorItem("raf_helmet", ArmorItem.Type.HELMET));
    public static final RegistryObject<Item> RAF_VEST = ITEMS.register("raf_vest",
            () -> new BhqArmorItem("raf_vest", ArmorItem.Type.CHESTPLATE));
    public static final RegistryObject<Item> RAF_PANTS = ITEMS.register("raf_pants",
            () -> new BhqArmorItem("raf_pants", ArmorItem.Type.LEGGINGS));
    public static final RegistryObject<Item> RAF_BOOTS = ITEMS.register("raf_boots",
            () -> new BhqArmorItem("raf_boots", ArmorItem.Type.BOOTS));

    // ---- Camper (sniper) set -----------------------------------------------
    public static final RegistryObject<Item> CAMPER_HELMET = ITEMS.register("camper_helmet",
            () -> new BhqArmorItem("camper_helmet", ArmorItem.Type.HELMET));
    public static final RegistryObject<Item> CAMPER_VEST = ITEMS.register("camper_vest",
            () -> new BhqArmorItem("camper_vest", ArmorItem.Type.CHESTPLATE));
    public static final RegistryObject<Item> CAMPER_PANTS = ITEMS.register("camper_pants",
            () -> new BhqArmorItem("camper_pants", ArmorItem.Type.LEGGINGS));
    public static final RegistryObject<Item> CAMPER_BOOTS = ITEMS.register("camper_boots",
            () -> new BhqArmorItem("camper_boots", ArmorItem.Type.BOOTS));

    // ---- Suppressor (heavy MG) set -----------------------------------------
    public static final RegistryObject<Item> SUPPRESSOR_HELMET = ITEMS.register("suppressor_helmet",
            () -> new BhqArmorItem("suppressor_helmet", ArmorItem.Type.HELMET));
    public static final RegistryObject<Item> SUPPRESSOR_VEST = ITEMS.register("suppressor_vest",
            () -> new BhqArmorItem("suppressor_vest", ArmorItem.Type.CHESTPLATE));
    public static final RegistryObject<Item> SUPPRESSOR_PANTS = ITEMS.register("suppressor_pants",
            () -> new BhqArmorItem("suppressor_pants", ArmorItem.Type.LEGGINGS));
    public static final RegistryObject<Item> SUPPRESSOR_BOOTS = ITEMS.register("suppressor_boots",
            () -> new BhqArmorItem("suppressor_boots", ArmorItem.Type.BOOTS));

    // ---- Demolisher (ordnance) set -----------------------------------------
    public static final RegistryObject<Item> DEMOLISHER_HELMET = ITEMS.register("demolisher_helmet",
            () -> new BhqArmorItem("demolisher_helmet", ArmorItem.Type.HELMET));
    public static final RegistryObject<Item> DEMOLISHER_VEST = ITEMS.register("demolisher_vest",
            () -> new BhqArmorItem("demolisher_vest", ArmorItem.Type.CHESTPLATE));
    public static final RegistryObject<Item> DEMOLISHER_PANTS = ITEMS.register("demolisher_pants",
            () -> new BhqArmorItem("demolisher_pants", ArmorItem.Type.LEGGINGS));
    public static final RegistryObject<Item> DEMOLISHER_BOOTS = ITEMS.register("demolisher_boots",
            () -> new BhqArmorItem("demolisher_boots", ArmorItem.Type.BOOTS));

    // ---- RU (Ratnik) set ---------------------------------------------------
    public static final RegistryObject<Item> RU_HELMET = ITEMS.register("ru_helmet",
            () -> new BhqArmorItem("ru_helmet", ArmorItem.Type.HELMET));
    public static final RegistryObject<Item> RU_VEST = ITEMS.register("ru_vest",
            () -> new BhqArmorItem("ru_vest", ArmorItem.Type.CHESTPLATE));
    public static final RegistryObject<Item> RU_PANTS = ITEMS.register("ru_pants",
            () -> new BhqArmorItem("ru_pants", ArmorItem.Type.LEGGINGS));
    public static final RegistryObject<Item> RU_BOOTS = ITEMS.register("ru_boots",
            () -> new BhqArmorItem("ru_boots", ArmorItem.Type.BOOTS));

    // ---- VDF militia set ----------------------------------------------------
    // Uncraftable by design - no recipes ship. The militia's improvised kit
    // only enters circulation as a rare drop off fallen VDF.
    public static final RegistryObject<Item> VDF_HELMET = ITEMS.register("vdf_helmet",
            () -> new BhqArmorItem("vdf_helmet", ArmorItem.Type.HELMET));
    public static final RegistryObject<Item> VDF_VEST = ITEMS.register("vdf_vest",
            () -> new BhqArmorItem("vdf_vest", ArmorItem.Type.CHESTPLATE));
    public static final RegistryObject<Item> VDF_PANTS = ITEMS.register("vdf_pants",
            () -> new BhqArmorItem("vdf_pants", ArmorItem.Type.LEGGINGS));
    public static final RegistryObject<Item> VDF_BOOTS = ITEMS.register("vdf_boots",
            () -> new BhqArmorItem("vdf_boots", ArmorItem.Type.BOOTS));

    // ---- US (OCP MultiCam) set ---------------------------------------------
    public static final RegistryObject<Item> US_HELMET = ITEMS.register("us_helmet",
            () -> new BhqArmorItem("us_helmet", ArmorItem.Type.HELMET));
    public static final RegistryObject<Item> US_VEST = ITEMS.register("us_vest",
            () -> new BhqArmorItem("us_vest", ArmorItem.Type.CHESTPLATE));
    public static final RegistryObject<Item> US_PANTS = ITEMS.register("us_pants",
            () -> new BhqArmorItem("us_pants", ArmorItem.Type.LEGGINGS));
    public static final RegistryObject<Item> US_BOOTS = ITEMS.register("us_boots",
            () -> new BhqArmorItem("us_boots", ArmorItem.Type.BOOTS));

    // ---- PMC (Operator Tactical) set ---------------------------------------
    public static final RegistryObject<Item> PMC_HELMET = ITEMS.register("pmc_helmet",
            () -> new BhqArmorItem("pmc_helmet", ArmorItem.Type.HELMET));
    public static final RegistryObject<Item> PMC_VEST = ITEMS.register("pmc_vest",
            () -> new BhqArmorItem("pmc_vest", ArmorItem.Type.CHESTPLATE));
    public static final RegistryObject<Item> PMC_PANTS = ITEMS.register("pmc_pants",
            () -> new BhqArmorItem("pmc_pants", ArmorItem.Type.LEGGINGS));
    public static final RegistryObject<Item> PMC_BOOTS = ITEMS.register("pmc_boots",
            () -> new BhqArmorItem("pmc_boots", ArmorItem.Type.BOOTS));

    // ---- Terrorist Insurgent (Desert Guerrilla) set ------------------------
    public static final RegistryObject<Item> TERRORIST_HELMET = ITEMS.register("terrorist_helmet",
            () -> new BhqArmorItem("terrorist_helmet", ArmorItem.Type.HELMET));
    public static final RegistryObject<Item> TERRORIST_VEST = ITEMS.register("terrorist_vest",
            () -> new BhqArmorItem("terrorist_vest", ArmorItem.Type.CHESTPLATE));
    public static final RegistryObject<Item> TERRORIST_PANTS = ITEMS.register("terrorist_pants",
            () -> new BhqArmorItem("terrorist_pants", ArmorItem.Type.LEGGINGS));
    public static final RegistryObject<Item> TERRORIST_BOOTS = ITEMS.register("terrorist_boots",
            () -> new BhqArmorItem("terrorist_boots", ArmorItem.Type.BOOTS));

    // ---- Terrorist Shadow Cell (Urban Black Insurgent) set -----------------
    public static final RegistryObject<Item> TERRORIST_BLACK_HELMET = ITEMS.register("terrorist_black_helmet",
            () -> new BhqArmorItem("terrorist_black_helmet", ArmorItem.Type.HELMET));
    public static final RegistryObject<Item> TERRORIST_BLACK_VEST = ITEMS.register("terrorist_black_vest",
            () -> new BhqArmorItem("terrorist_black_vest", ArmorItem.Type.CHESTPLATE));
    public static final RegistryObject<Item> TERRORIST_BLACK_PANTS = ITEMS.register("terrorist_black_pants",
            () -> new BhqArmorItem("terrorist_black_pants", ArmorItem.Type.LEGGINGS));
    public static final RegistryObject<Item> TERRORIST_BLACK_BOOTS = ITEMS.register("terrorist_black_boots",
            () -> new BhqArmorItem("terrorist_black_boots", ArmorItem.Type.BOOTS));

    // ---- Terrorist Sahel Militant (Bush/Desert Turban) set -----------------
    public static final RegistryObject<Item> TERRORIST_SAHEL_HELMET = ITEMS.register("terrorist_sahel_helmet",
            () -> new BhqArmorItem("terrorist_sahel_helmet", ArmorItem.Type.HELMET));
    public static final RegistryObject<Item> TERRORIST_SAHEL_VEST = ITEMS.register("terrorist_sahel_vest",
            () -> new BhqArmorItem("terrorist_sahel_vest", ArmorItem.Type.CHESTPLATE));
    public static final RegistryObject<Item> TERRORIST_SAHEL_PANTS = ITEMS.register("terrorist_sahel_pants",
            () -> new BhqArmorItem("terrorist_sahel_pants", ArmorItem.Type.LEGGINGS));
    public static final RegistryObject<Item> TERRORIST_SAHEL_BOOTS = ITEMS.register("terrorist_sahel_boots",
            () -> new BhqArmorItem("terrorist_sahel_boots", ArmorItem.Type.BOOTS));

    // ---- Terrorist Heavy Breacher (Captured Armor + Steel Plate) set -------
    public static final RegistryObject<Item> TERRORIST_HEAVY_HELMET = ITEMS.register("terrorist_heavy_helmet",
            () -> new BhqArmorItem("terrorist_heavy_helmet", ArmorItem.Type.HELMET));
    public static final RegistryObject<Item> TERRORIST_HEAVY_VEST = ITEMS.register("terrorist_heavy_vest",
            () -> new BhqArmorItem("terrorist_heavy_vest", ArmorItem.Type.CHESTPLATE));
    public static final RegistryObject<Item> TERRORIST_HEAVY_PANTS = ITEMS.register("terrorist_heavy_pants",
            () -> new BhqArmorItem("terrorist_heavy_pants", ArmorItem.Type.LEGGINGS));
    public static final RegistryObject<Item> TERRORIST_HEAVY_BOOTS = ITEMS.register("terrorist_heavy_boots",
            () -> new BhqArmorItem("terrorist_heavy_boots", ArmorItem.Type.BOOTS));

    // ---- Imperial Aerial Mage (Tanya / Type-95) set ------------------------
    // Wearing all 4 pieces activates timed aerial mana flight for N minutes.
    public static final RegistryObject<Item> TANYA_HELMET = ITEMS.register("tanya_helmet",
            () -> new BhqArmorItem("tanya_helmet", ArmorItem.Type.HELMET));
    public static final RegistryObject<Item> TANYA_VEST = ITEMS.register("tanya_vest",
            () -> new BhqArmorItem("tanya_vest", ArmorItem.Type.CHESTPLATE));
    public static final RegistryObject<Item> TANYA_PANTS = ITEMS.register("tanya_pants",
            () -> new BhqArmorItem("tanya_pants", ArmorItem.Type.LEGGINGS));
    public static final RegistryObject<Item> TANYA_BOOTS = ITEMS.register("tanya_boots",
            () -> new BhqArmorItem("tanya_boots", ArmorItem.Type.BOOTS));
    public static final RegistryObject<Item> TANYA_BLAST_ORDER = ITEMS.register("tanya_blast_order",
            () -> new TanyaBlastOrderItem(new Item.Properties().stacksTo(16)
                    .rarity(net.minecraft.world.item.Rarity.RARE)));

    // Spawn egg uses SEM's RoleSpawnEggItem so eggs spawn with the same
    // FRIENDLY_DEFAULT role SEM's own PMC egg assigns.
    // Colors: tactical black shell + Cambodian-flag red spots.
    public static final RegistryObject<Item> BHQ_UNIT_SPAWN_EGG = ITEMS.register(
            "bhq_unit_spawn_egg",
            () -> new RoleSpawnEggItem(
                    BHQ_UNIT::get,
                    0x141414,   // primary - black armour
                    0xBA1E28,   // secondary - cambodian red
                    new Item.Properties().stacksTo(64),
                    UnitRole.FRIENDLY_DEFAULT
            )
    );

    // VDF egg uses the DEFAULT (enemy-line) role - militia fight as lone
    // wolves, never as commandable squad members.
    // Colors: farmer tan shell + work-worn brown spots.
    public static final RegistryObject<Item> VDF_UNIT_SPAWN_EGG = ITEMS.register(
            "vdf_unit_spawn_egg",
            () -> new RoleSpawnEggItem(
                    VDF_UNIT::get,
                    0x7A5C2E,   // primary - militia tan
                    0x4E3B1F,   // secondary - worn brown
                    new Item.Properties().stacksTo(64),
                    UnitRole.DEFAULT
            )
    );

    public static final RegistryObject<Item> TERRORIST_UNIT_SPAWN_EGG = ITEMS.register(
            "terrorist_unit_spawn_egg",
            () -> new RoleSpawnEggItem(
                    TERRORIST_UNIT::get,
                    0x22201C,   // primary - insurgent black/charcoal
                    0x9E3028,   // secondary - checkered keffiyeh red
                    new Item.Properties().stacksTo(64),
                    UnitRole.DEFAULT
            )
    );

    // ---- per-class spawn eggs ----------------------------------------------
    // One egg per (faction x main weapon class): 4 factions x 7 classes.
    // Egg colour = faction base, spots = class accent. PISTOL is a subclass -
    // it is not spawned, it is equipped, so it gets no egg.
    public static final List<RegistryObject<Item>> CLASS_SPAWN_EGGS;

    private static final Map<WeaponClass, Integer> CLASS_SPOT_COLORS = new EnumMap<>(WeaponClass.class);

    // The class accent colour shared by spawn eggs, WAILA tooltip and the
    // inventory badge - single source so every UI agrees.
    public static int classAccent(WeaponClass cls) {
        return CLASS_SPOT_COLORS.getOrDefault(cls, 0xFFFFFF);
    }

    static {
        CLASS_SPOT_COLORS.put(WeaponClass.SMG, 0xD9A62E);      // amber - breach
        CLASS_SPOT_COLORS.put(WeaponClass.RIFLE, 0x8C8C8C);    // steel gray
        CLASS_SPOT_COLORS.put(WeaponClass.SHOTGUN, 0xB0402C);  // breaching red
        CLASS_SPOT_COLORS.put(WeaponClass.SNIPER, 0x3E6EA8);   // recon blue
        CLASS_SPOT_COLORS.put(WeaponClass.HEAVY_MG, 0x7B4FA6); // suppression purple
        CLASS_SPOT_COLORS.put(WeaponClass.HEAVY, 0xC97B1E);    // ordnance orange
        CLASS_SPOT_COLORS.put(WeaponClass.JACK, 0x5C8A4D);     // ranger green
        CLASS_SPOT_COLORS.put(WeaponClass.MEDIC, 0xD63A3A);    // medical red cross

        List<RegistryObject<Item>> eggs = new ArrayList<>();
        eggs.addAll(registerClassEggs("ru", ModEntities.RUUNIT, 0x4B5320));   // olive drab
        eggs.addAll(registerClassEggs("us", ModEntities.USUNIT, 0x9C8B6B));   // desert tan
        eggs.addAll(registerClassEggs("pmc", ModEntities.PMCUNIT, 0x3B3B3F)); // charcoal
        eggs.addAll(registerClassEggs("bhq", BHQ_UNIT, 0x141B2E));            // midnight navy
        for (WeaponClass cls : TerroristUnitEntity.ALLOWED_CLASSES) {
            eggs.add(ITEMS.register(
                    "terrorist_" + cls.configKey() + "_spawn_egg",
                    () -> new ClassSpawnEggItem(
                            TERRORIST_UNIT,
                            0x3A3228,
                            CLASS_SPOT_COLORS.get(cls),
                            cls,
                            UnitRole.DEFAULT)));
        }
        CLASS_SPAWN_EGGS = Collections.unmodifiableList(eggs);
    }

    // Own creative tab - everything this mod adds, one place. Items also
    // stay in the vanilla tabs below (functional block + spawn eggs) so
    // they show up where players already look.
    public static final RegistryObject<CreativeModeTab> SEMCS_TAB = CREATIVE_TABS.register(
            "semcs",
            () -> CreativeModeTab.builder()
                    .title(Component.translatable("itemGroup.sem_classsystem"))
                    .icon(() -> new ItemStack(BHQ_RECRUIT_TABLE_ITEM.get()))
                    .displayItems((params, output) -> {
                        output.accept(BHQ_RECRUIT_TABLE_ITEM.get());
                        output.accept(GUARD_POST_ITEM.get());
                        output.accept(SUPPLY_CRATE_ITEM.get());
                        output.accept(ARMORER_BENCH_ITEM.get());
                        output.accept(MEDICAL_STATION_ITEM.get());
                        output.accept(COMMS_RADAR_ITEM.get());
                        output.accept(FIELD_COT_ITEM.get());
                        output.accept(VEHICLE_DEPOT_ITEM.get());
                        output.accept(AIRFIELD_RUNWAY_ITEM.get());
                        output.accept(NAVAL_PIER_ITEM.get());
                        output.accept(BHQ_CAP.get());
                        output.accept(BHQ_HELMET.get());
                        output.accept(BHQ_VEST.get());
                        output.accept(BHQ_LEGGINGS.get());
                        output.accept(BHQ_BOOTS.get());
                        output.accept(SF911_BERET.get());
                        output.accept(SF911_VEST.get());
                        output.accept(SF911_PANTS.get());
                        output.accept(SF911_BOOTS.get());
                        output.accept(GRK_HELMET.get());
                        output.accept(GRK_VEST.get());
                        output.accept(GRK_PANTS.get());
                        output.accept(GRK_BOOTS.get());
                        output.accept(RAF_HELMET.get());
                        output.accept(RAF_VEST.get());
                        output.accept(RAF_PANTS.get());
                        output.accept(RAF_BOOTS.get());
                        output.accept(CAMPER_HELMET.get());
                        output.accept(CAMPER_VEST.get());
                        output.accept(CAMPER_PANTS.get());
                        output.accept(CAMPER_BOOTS.get());
                        output.accept(SUPPRESSOR_HELMET.get());
                        output.accept(SUPPRESSOR_VEST.get());
                        output.accept(SUPPRESSOR_PANTS.get());
                        output.accept(SUPPRESSOR_BOOTS.get());
                        output.accept(DEMOLISHER_HELMET.get());
                        output.accept(DEMOLISHER_VEST.get());
                        output.accept(DEMOLISHER_PANTS.get());
                        output.accept(DEMOLISHER_BOOTS.get());
                        output.accept(RU_HELMET.get());
                        output.accept(RU_VEST.get());
                        output.accept(RU_PANTS.get());
                        output.accept(RU_BOOTS.get());
                        output.accept(US_HELMET.get());
                        output.accept(US_VEST.get());
                        output.accept(US_PANTS.get());
                        output.accept(US_BOOTS.get());
                        output.accept(PMC_HELMET.get());
                        output.accept(PMC_VEST.get());
                        output.accept(PMC_PANTS.get());
                        output.accept(PMC_BOOTS.get());
                        output.accept(VDF_HELMET.get());
                        output.accept(VDF_VEST.get());
                        output.accept(VDF_PANTS.get());
                        output.accept(VDF_BOOTS.get());
                        output.accept(TERRORIST_HELMET.get());
                        output.accept(TERRORIST_VEST.get());
                        output.accept(TERRORIST_PANTS.get());
                        output.accept(TERRORIST_BOOTS.get());
                        output.accept(TERRORIST_BLACK_HELMET.get());
                        output.accept(TERRORIST_BLACK_VEST.get());
                        output.accept(TERRORIST_BLACK_PANTS.get());
                        output.accept(TERRORIST_BLACK_BOOTS.get());
                        output.accept(TERRORIST_SAHEL_HELMET.get());
                        output.accept(TERRORIST_SAHEL_VEST.get());
                        output.accept(TERRORIST_SAHEL_PANTS.get());
                        output.accept(TERRORIST_SAHEL_BOOTS.get());
                        output.accept(TERRORIST_HEAVY_HELMET.get());
                        output.accept(TERRORIST_HEAVY_VEST.get());
                        output.accept(TERRORIST_HEAVY_PANTS.get());
                        output.accept(TERRORIST_HEAVY_BOOTS.get());
                        output.accept(TANYA_HELMET.get());
                        output.accept(TANYA_VEST.get());
                        output.accept(TANYA_PANTS.get());
                        output.accept(TANYA_BOOTS.get());
                        output.accept(TANYA_BLAST_ORDER.get());
                        output.accept(SQUAD_WHISTLE.get());
                        output.accept(PATROL_BATON.get());
                        output.accept(LASER_DESIGNATOR.get());
                        output.accept(ARTILLERY_RADIO.get());
                        output.accept(FIELD_TABLET.get());
                        output.accept(SPOTTING_SCOPE.get());
                        output.accept(NVG_NIGHT.get());
                        output.accept(NVG_INFRARED.get());
                        output.accept(NVG_SMART.get());
                        output.accept(SERGEANTS_INSIGNIA.get());
                        output.accept(IFAK_POUCH.get());
                        output.accept(COMBAT_STIM.get());
                        output.accept(ARMOR_PLATE_T1.get());
                        output.accept(ARMOR_PLATE_T2.get());
                        output.accept(ARMOR_PLATE_T3.get());
                        output.accept(ARMOR_PLATE_T4.get());
                        output.accept(ARMOR_PLATE_T5.get());
                        output.accept(HELMET_PLATE_T1.get());
                        output.accept(HELMET_PLATE_T2.get());
                        output.accept(HELMET_PLATE_T3.get());
                        output.accept(HELMET_PLATE_T4.get());
                        output.accept(HELMET_PLATE_T5.get());
                        output.accept(BHQ_UNIT_SPAWN_EGG.get());
                        output.accept(VDF_UNIT_SPAWN_EGG.get());
                        output.accept(TERRORIST_UNIT_SPAWN_EGG.get());
                        for (RegistryObject<Item> egg : CLASS_SPAWN_EGGS) {
                            output.accept(egg.get());
                        }
                    })
                    .build());

    // Registers one egg per main weapon class for a faction. Item id looks
    // like "pmc_heavy_mg_spawn_egg".
    private static List<RegistryObject<Item>> registerClassEggs(
            String factionPrefix,
            Supplier<? extends EntityType<? extends net.minecraft.world.entity.Mob>> type,
            int baseColor) {
        List<RegistryObject<Item>> out = new ArrayList<>();
        for (WeaponClass cls : WeaponClass.mainClasses()) {
            out.add(ITEMS.register(
                    factionPrefix + "_" + cls.configKey() + "_spawn_egg",
                    () -> new ClassSpawnEggItem(type, baseColor, CLASS_SPOT_COLORS.get(cls), cls)));
        }
        return out;
    }

    // Called from the mod constructor: hook all three registers onto the bus.
    public static void registerAll() {
        IEventBus bus = FMLJavaModLoadingContext.get().getModEventBus();
        ENTITY_TYPES.register(bus);
        BLOCKS.register(bus);
        BLOCK_ENTITIES.register(bus);
        ITEMS.register(bus);
        CREATIVE_TABS.register(bus);
        MENU_TYPES.register(bus);
        PARTICLE_TYPES.register(bus);
        SOUND_EVENTS.register(bus);
    }

    // Forge asks every entity type for its attribute table at startup.
    // BhqUnitEntity inherits AbstractUnit.createAttributes(); the per-faction
    // numbers come from our [bhq_unit] config at spawn/load time anyway.
    @Mod.EventBusSubscriber(modid = SemClassSystem.MODID, bus = Mod.EventBusSubscriber.Bus.MOD)
    public static final class ModEvents {

        private ModEvents() {
        }

        // Curios is a soft dependency - SemcsCurios is only referenced inside
        // the ModList guard so its Curios imports never resolve on installs
        // without the mod (the items stay registered regardless).
        @SubscribeEvent
        public static void commonSetup(FMLCommonSetupEvent event) {
            event.enqueueWork(() -> {
                if (ModList.get().isLoaded("curios")) {
                    com.poseidon.sem_classsystem.compat.SemcsCurios.register();
                }
                net.nekoyuni.SimpleEnemyMod.procedural.events.DynamicEventManager.registerEvent(
                        new com.poseidon.sem_classsystem.event.TerroristPatrolEvent());
            });
        }

        @SubscribeEvent
        public static void registerAttributes(EntityAttributeCreationEvent event) {
            event.put(BHQ_UNIT.get(), BhqUnitEntity.createAttributes().build());
            event.put(VDF_UNIT.get(), VdfUnitEntity.createAttributes().build());
            event.put(TERRORIST_UNIT.get(), TerroristUnitEntity.createAttributes().build());
        }

        @SubscribeEvent
        public static void registerSpawnPlacements(SpawnPlacementRegisterEvent event) {
            event.register(
                    TERRORIST_UNIT.get(),
                    SpawnPlacements.Type.ON_GROUND,
                    Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                    TerroristUnitEntity::canSpawnNaturally,
                    SpawnPlacementRegisterEvent.Operation.REPLACE
            );
        }

        // Put our items in vanilla creative tabs so players can find them
        // (SEM's own tab is registered for its modid and can't be extended
        // safely, so functional blocks + spawn eggs is the clean spot).
        @SubscribeEvent
        public static void addCreative(BuildCreativeModeTabContentsEvent event) {
            if (event.getTabKey() == CreativeModeTabs.FUNCTIONAL_BLOCKS) {
                event.accept(BHQ_RECRUIT_TABLE_ITEM.get());
                event.accept(GUARD_POST_ITEM.get());
                event.accept(SUPPLY_CRATE_ITEM.get());
                event.accept(ARMORER_BENCH_ITEM.get());
                event.accept(MEDICAL_STATION_ITEM.get());
                event.accept(COMMS_RADAR_ITEM.get());
                event.accept(FIELD_COT_ITEM.get());
                event.accept(VEHICLE_DEPOT_ITEM.get());
                event.accept(AIRFIELD_RUNWAY_ITEM.get());
                event.accept(NAVAL_PIER_ITEM.get());
            }
            if (event.getTabKey() == CreativeModeTabs.TOOLS_AND_UTILITIES) {
                event.accept(SQUAD_WHISTLE.get());
                event.accept(PATROL_BATON.get());
                event.accept(LASER_DESIGNATOR.get());
                event.accept(ARTILLERY_RADIO.get());
                event.accept(FIELD_TABLET.get());
                event.accept(SPOTTING_SCOPE.get());
                event.accept(NVG_NIGHT.get());
                event.accept(NVG_INFRARED.get());
                event.accept(NVG_SMART.get());
                event.accept(SERGEANTS_INSIGNIA.get());
                event.accept(IFAK_POUCH.get());
                event.accept(COMBAT_STIM.get());
            }
            if (event.getTabKey() == CreativeModeTabs.COMBAT) {
                event.accept(ARMOR_PLATE_T1.get());
                event.accept(ARMOR_PLATE_T2.get());
                event.accept(ARMOR_PLATE_T3.get());
                event.accept(ARMOR_PLATE_T4.get());
                event.accept(ARMOR_PLATE_T5.get());
                event.accept(HELMET_PLATE_T1.get());
                event.accept(HELMET_PLATE_T2.get());
                event.accept(HELMET_PLATE_T3.get());
                event.accept(HELMET_PLATE_T4.get());
                event.accept(HELMET_PLATE_T5.get());
            }
            if (event.getTabKey() == CreativeModeTabs.SPAWN_EGGS) {
                event.accept(BHQ_UNIT_SPAWN_EGG.get());
                event.accept(VDF_UNIT_SPAWN_EGG.get());
                event.accept(TERRORIST_UNIT_SPAWN_EGG.get());
                for (RegistryObject<Item> egg : CLASS_SPAWN_EGGS) {
                    event.accept(egg.get());
                }
            }
        }
    }
}
