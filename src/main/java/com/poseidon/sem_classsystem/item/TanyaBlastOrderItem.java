package com.poseidon.sem_classsystem.item;

import com.poseidon.sem_classsystem.event.TanyaFlightEvents;
import com.poseidon.sem_classsystem.registry.SemcsRegistries;
import net.minecraft.ChatFormatting;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;

import javax.annotation.Nullable;
import java.util.List;

// Imperial Blast Command Seal - consumable tactical strike authorization key.
// Right-clicking authorizes every owned unit wearing the full Imperial Aerial Mage
// (Tanya) armor set within 160 blocks to cast Explosion Formula (Blast) 1 time.
public class TanyaBlastOrderItem extends Item {

    private static final double COMMAND_RANGE_SQR = 160.0D * 160.0D;

    public TanyaBlastOrderItem(Properties properties) {
        super(properties);
    }

    @Override
    public boolean isFoil(ItemStack stack) {
        return true;
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (level.isClientSide || !(level instanceof ServerLevel server)) {
            return InteractionResultHolder.success(stack);
        }

        int authorized = 0;
        for (Entity entity : server.getAllEntities()) {
            if (!(entity instanceof PmcUnitEntity unit) || !unit.isAlive() || !unit.isOwnedBy(player)) {
                continue;
            }
            if (!TanyaFlightEvents.hasFullTanyaSet(unit)) {
                continue;
            }
            if (unit.distanceToSqr(player) > COMMAND_RANGE_SQR) {
                continue;
            }
            TanyaFlightEvents.grantUnitArtilleryCharge(unit, 1);
            TanyaFlightEvents.sendParticlesLongDistance(server, ParticleTypes.END_ROD,
                    unit.getX(), unit.getY() + unit.getBbHeight() * 0.65D, unit.getZ(),
                    14, 0.45D, 0.45D, 0.45D, 0.08D);
            TanyaFlightEvents.sendParticlesLongDistance(server, TanyaFlightEvents.GOLD_MANA_DUST,
                    unit.getX(), unit.getY() + unit.getBbHeight() * 0.65D, unit.getZ(),
                    18, 0.55D, 0.55D, 0.55D, 0.04D);
            authorized++;
        }

        if (authorized <= 0) {
            player.displayClientMessage(Component.translatable("message.sem_classsystem.tanya_blast_order_none")
                    .withStyle(ChatFormatting.RED), true);
            return InteractionResultHolder.fail(stack);
        }

        TanyaFlightEvents.sendParticlesLongDistance(server, ParticleTypes.END_ROD,
                player.getX(), player.getEyeY(), player.getZ(),
                18, 0.55D, 0.35D, 0.55D, 0.08D);
        server.playSound(null, player.blockPosition(),
                SemcsRegistries.TANYA_ARTILLERY_ARMED.get(), SoundSource.PLAYERS, 1.15F, 1.05F);
        server.playSound(null, player.blockPosition(),
                SoundEvents.BEACON_POWER_SELECT, SoundSource.PLAYERS, 0.85F, 1.35F);

        player.displayClientMessage(Component.translatable("message.sem_classsystem.tanya_blast_order_ok", authorized)
                .withStyle(ChatFormatting.GOLD), true);

        if (!player.getAbilities().instabuild) {
            stack.shrink(1);
        }
        player.getCooldowns().addCooldown(this, 20);
        return InteractionResultHolder.sidedSuccess(stack, level.isClientSide);
    }

    @Override
    public void appendHoverText(ItemStack stack, @Nullable Level level, List<Component> tooltip, TooltipFlag flag) {
        tooltip.add(Component.translatable("item.sem_classsystem.tanya_blast_order.desc")
                .withStyle(ChatFormatting.GOLD));
        tooltip.add(Component.translatable("item.sem_classsystem.tanya_blast_order.hint")
                .withStyle(ChatFormatting.GRAY));
    }
}
