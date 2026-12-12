package io.github.madis0;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.EntityTypeTags;
import net.minecraft.tags.TagKey;
import net.minecraft.util.Mth;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BigDripleafBlock;
import net.minecraft.world.level.block.Fallable;
import net.minecraft.world.level.block.SmallDripleafBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

public final class FallDamageEstimator {
    private static final double FALL_DISTANCE_TOLERANCE = 1.0E-6; // Avoid floating-point edge errors in surface and damage calculations.
    // Powder snow enables this landing shape only after the entity has fallen this far.
    private static final double POWDER_SNOW_COLLISION_FALL_DISTANCE = 2.5;
    private static final double POWDER_SNOW_FALLING_COLLISION_HEIGHT = 0.9;
    private static final TagKey<Fluid> WATERLOGGED = TagKey.create(Registries.FLUID, Identifier.withDefaultNamespace("water"));
    private static final float NO_REDUCTION_MULTIPLIER = 1.0F;
    private static final float NO_FALL_DAMAGE_MULTIPLIER = 0.0F;
    private static final float REDUCED_FALL_DAMAGE_MULTIPLIER = 0.2F;
    private static final float MIN_BLOCK_FALL_DISTANCE_REDUCTION = 0.0F;
    private static final float MAX_BLOCK_FALL_DISTANCE_REDUCTION = 1.0F;
    private static final int FALL_PROTECTION_POINT_SCALE = 25; // Vanilla reduces damage by 4% per protection point.
    private static final int RESISTANCE_POINTS_PER_LEVEL = 5;
    private static final int MAX_RESISTANCE_POINTS = FALL_PROTECTION_POINT_SCALE;
    private static final int MAX_ENCHANTMENT_PROTECTION_POINTS = 20;
    private static final int FEATHER_FALLING_PROTECTION_PER_LEVEL = 3;
    private static final int EFFECT_LEVEL_OFFSET = 1;
    private static final float ARMOR_DAMAGE_BASE = 2.0F;
    private static final float ARMOR_TOUGHNESS_DIVISOR = 4.0F;
    private static final float MIN_EFFECTIVE_ARMOR_RATIO = 0.2F;
    private static final float MAX_EFFECTIVE_ARMOR = 20.0F;
    private static final int TOTEM_SURVIVAL_HEALTH = 1;

    private FallDamageEstimator() {}

    public record Estimate(double fallHeight, double landingY, float damage, int healthAfterFall) {
        public boolean hurts() {
            return damage > 0;
        }
    }

    private record Landing(double y, BlockState state, boolean water) {}
    private record BlockFallModifier(float distanceMultiplier, float damageMultiplier) {}

    public static Estimate estimate(Player player, double startY) {
        BlockPos unstableSupport = findUnstableSupport(player);
        var landing = findLanding(player, startY, unstableSupport);
        if (landing == null) {
            return new Estimate(0, startY, 0, Mth.ceil(player.getHealth()));
        }

        double fallHeight = Math.max(0, player.fallDistance + startY - landing.y());
        float damage = 0;
        if (!landing.water()
                && !player.isInWater()
                && !player.hasEffect(MobEffects.SLOW_FALLING)
                && !player.isCreative()
                && !player.isSpectator()
                && !player.is(EntityTypeTags.FALL_DAMAGE_IMMUNE)) {
            damage = estimateDamage(player, fallHeight, landing.state());
        }

        float damageAfterAbsorption = Math.max(0, damage - player.getAbsorptionAmount());
        int healthAfterFall = Mth.ceil(Math.max(0, player.getHealth() - damageAfterAbsorption));
        if (healthAfterFall == 0
                && (player.getMainHandItem().is(Items.TOTEM_OF_UNDYING)
                || player.getOffhandItem().is(Items.TOTEM_OF_UNDYING))) {
            healthAfterFall = TOTEM_SURVIVAL_HEALTH;
        }
        return new Estimate(fallHeight, landing.y(), damage, healthAfterFall);
    }

    private static BlockPos findUnstableSupport(Player player) {
        if (!player.onGround()) {
            return null;
        }

        int x = Mth.floor(player.getX());
        int y = Mth.floor(player.getY() - FALL_DISTANCE_TOLERANCE);
        int z = Mth.floor(player.getZ());
        BlockPos supportPos = new BlockPos(x, y, z);
        BlockState supportState = player.level().getBlockState(supportPos);
        var block = supportState.getBlock();
        if (!(block instanceof Fallable || block instanceof BigDripleafBlock || block instanceof SmallDripleafBlock)) {
            return null;
        }

        VoxelShape shape = supportState.getCollisionShape(player.level(), supportPos, CollisionContext.of(player));
        if (shape.isEmpty()) {
            return null;
        }

        double top = shape.max(Direction.Axis.Y, player.getX() - x, player.getZ() - z);
        if (!Double.isFinite(top) || Math.abs(y + top - player.getY()) > FALL_DISTANCE_TOLERANCE) {
            return null;
        }

        return supportPos;
    }

    private static Landing findLanding(Player player, double startY, BlockPos ignoredSupport) {
        var level = player.level();
        int x = Mth.floor(player.getX());
        int z = Mth.floor(player.getZ());
        int startBlockY = Math.min(Mth.floor(startY), level.getMaxY() - 1);
        if (startBlockY < level.getMinY()) {
            return null;
        }

        var pos = new BlockPos.MutableBlockPos();
        for (int y = startBlockY; y >= level.getMinY(); y--) {
            pos.set(x, y, z);
            BlockState state = level.getBlockState(pos);
            var fluidState = state.getFluidState();
            double waterSurfaceY = fluidState.is(WATERLOGGED)
                    ? y + fluidState.getHeight(level, pos)
                    : Double.NEGATIVE_INFINITY;
            VoxelShape shape = state.getCollisionShape(level, pos, CollisionContext.of(player));
            double collisionSurfaceY = Double.NEGATIVE_INFINITY;
            if (!pos.equals(ignoredSupport) && !shape.isEmpty()) {
                double top = shape.max(Direction.Axis.Y, player.getX() - x, player.getZ() - z);
                if (Double.isFinite(top)) {
                    double surfaceY = y + top;
                    if (surfaceY <= startY + FALL_DISTANCE_TOLERANCE) {
                        collisionSurfaceY = surfaceY;
                    }
                }
            }
            if (!Double.isFinite(collisionSurfaceY) && state.is(Blocks.POWDER_SNOW)) {
                double surfaceY = y + POWDER_SNOW_FALLING_COLLISION_HEIGHT;
                double predictedFallDistance = player.fallDistance + startY - surfaceY;
                if (surfaceY <= startY + FALL_DISTANCE_TOLERANCE
                        && predictedFallDistance > POWDER_SNOW_COLLISION_FALL_DISTANCE) {
                    collisionSurfaceY = surfaceY;
                }
            }

            if (Double.isFinite(waterSurfaceY)
                    && (!Double.isFinite(collisionSurfaceY)
                    || waterSurfaceY > collisionSurfaceY + FALL_DISTANCE_TOLERANCE)) {
                return new Landing(waterSurfaceY, state, true);
            }
            if (Double.isFinite(collisionSurfaceY)) {
                return new Landing(collisionSurfaceY, state, false);
            }
        }

        return null;
    }

    private static float estimateDamage(Player player, double fallHeight, BlockState landingState) {
        BlockFallModifier blockModifier = getBlockFallModifier(landingState);
        double safeFallDistance = player.getAttributeValue(Attributes.SAFE_FALL_DISTANCE);
        double fallDamageMultiplier = player.getAttributeValue(Attributes.FALL_DAMAGE_MULTIPLIER);
        int damage = Mth.floor((fallHeight * blockModifier.distanceMultiplier() + FALL_DISTANCE_TOLERANCE - safeFallDistance)
                * blockModifier.damageMultiplier() * fallDamageMultiplier);
        if (damage <= 0) {
            return 0;
        }

        float damageAfterArmor = applyArmor(player, damage);
        float damageAfterResistance = applyResistance(player, damageAfterArmor);
        return applyProtectionEnchantments(player, damageAfterResistance);
    }

    private static BlockFallModifier getBlockFallModifier(BlockState state) {
        if (state.is(Blocks.SLIME_BLOCK) || state.is(Blocks.POWDER_SNOW)) {
            return new BlockFallModifier(NO_REDUCTION_MULTIPLIER, NO_FALL_DAMAGE_MULTIPLIER);
        }
        if (state.is(Blocks.HAY_BLOCK) || state.is(Blocks.HONEY_BLOCK)) {
            return new BlockFallModifier(NO_REDUCTION_MULTIPLIER, REDUCED_FALL_DAMAGE_MULTIPLIER);
        }

        float distanceMultiplier = NO_REDUCTION_MULTIPLIER - Math.min(MAX_BLOCK_FALL_DISTANCE_REDUCTION,
                Math.max(MIN_BLOCK_FALL_DISTANCE_REDUCTION, state.getBlock().getFallDistanceReduction()));
        return new BlockFallModifier(distanceMultiplier, NO_REDUCTION_MULTIPLIER);
    }

    private static float applyArmor(Player player, float damage) {
        float armor = player.getArmorValue();
        float toughness = (float) player.getAttributeValue(Attributes.ARMOR_TOUGHNESS);
        float effectiveArmor = Math.min(MAX_EFFECTIVE_ARMOR, Math.max(armor * MIN_EFFECTIVE_ARMOR_RATIO,
                armor - damage / (ARMOR_DAMAGE_BASE + toughness / ARMOR_TOUGHNESS_DIVISOR)));
        return damage * (NO_REDUCTION_MULTIPLIER - effectiveArmor / FALL_PROTECTION_POINT_SCALE);
    }

    private static float applyResistance(Player player, float damage) {
        var resistance = player.getEffect(MobEffects.RESISTANCE);
        if (resistance == null) {
            return damage;
        }

        int resistancePoints = Math.min(MAX_RESISTANCE_POINTS,
                (resistance.getAmplifier() + EFFECT_LEVEL_OFFSET) * RESISTANCE_POINTS_PER_LEVEL);
        return damage * (FALL_PROTECTION_POINT_SCALE - resistancePoints) / FALL_PROTECTION_POINT_SCALE;
    }

    private static float applyProtectionEnchantments(Player player, float damage) {
        var enchantments = player.level().registryAccess().lookupOrThrow(Registries.ENCHANTMENT);
        Holder<Enchantment> protection = enchantments.get(Enchantments.PROTECTION).orElseThrow();
        Holder<Enchantment> featherFalling = enchantments.get(Enchantments.FEATHER_FALLING).orElseThrow();

        int protectionPoints = 0;
        for (EquipmentSlot slot : EquipmentSlot.values()) {
            if (slot.getType() != EquipmentSlot.Type.HUMANOID_ARMOR) {
                continue;
            }

            var armor = player.getItemBySlot(slot);
            protectionPoints += EnchantmentHelper.getItemEnchantmentLevel(protection, armor);
            if (slot == EquipmentSlot.FEET) {
                protectionPoints += FEATHER_FALLING_PROTECTION_PER_LEVEL
                        * EnchantmentHelper.getItemEnchantmentLevel(featherFalling, armor);
            }
        }

        return damage * (FALL_PROTECTION_POINT_SCALE - Math.min(MAX_ENCHANTMENT_PROTECTION_POINTS, protectionPoints))
                / FALL_PROTECTION_POINT_SCALE;
    }
}
