package org.craftablemc.craftable.environment;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.monster.Shulker;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.EnderChestBlock;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity;
import net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import org.craftablemc.craftable.config.EnvironmentScanSettings;
import org.craftablemc.craftable.workstation.FurnaceWorkstation;
import org.craftablemc.craftable.workstation.WorkstationCapability;
import org.craftablemc.craftable.workstation.WorkstationEndpoint;

/**
 * 为快照服务执行一次有界原版扫描；只读已加载区块，不开容器、不生成战利品、不加载区块。
 * 输出活端点只供当前主线程扫描链使用；可扫描不等于允许执行，提交门面仍检查模式与当前规则。
 * One bounded vanilla scan for the snapshot service: inspect loaded chunks without opening containers, generating loot or loading chunks.
 * Live endpoints stay in the server-thread scan chain; discovery does not replace execution mode/current-rule checks.
 */
final class EnvironmentScanner {
    private static final String VANILLA_NAMESPACE = "minecraft";

    private EnvironmentScanner() {}

    static EnvironmentSnapshot scan(
            ServerPlayer player, EnvironmentScanSettings settings, long generation) {
        ServerLevel level = player.serverLevel();
        BlockPos origin = player.blockPosition();
        List<ContainerEndpoint> endpoints = new ArrayList<>();
        List<WorkstationEndpoint> workstations = new ArrayList<>();
        int inactiveStations = 0;
        endpoints.add(new ContainerEndpoint(
                "player:" + player.getUUID() + ":inventory",
                EndpointKind.PLAYER,
                null,
                player.getInventory(),
                0,
                36));
        var menuInputs = PlayerMenuInputs.current(player);
        if (menuInputs != null) {
            endpoints.add(new ContainerEndpoint(
                    "player:" + player.getUUID() + ":menu_inputs",
                    EndpointKind.MENU_INPUT, null, menuInputs, 0, menuInputs.getContainerSize()));
        }
        workstations.add(new WorkstationEndpoint(
                "player:" + player.getUUID() + ":crafting_2x2",
                WorkstationCapability.CRAFTING_2X2,
                null));

        boolean enderChestAvailable = false;
        BlockPos enderChestPosition = null;
        Set<BlockPos> scannedChests = new HashSet<>();

        int horizontalRadius = settings.horizontalRadius();
        int verticalRadius = settings.verticalRadius();
        BlockPos min = origin.offset(-horizontalRadius, -verticalRadius, -horizontalRadius);
        BlockPos max = origin.offset(horizontalRadius, verticalRadius, horizontalRadius);
        for (BlockPos mutablePos : BlockPos.betweenClosed(min, max)) {
            int sectionX = SectionPos.blockToSectionCoord(mutablePos.getX());
            int sectionZ = SectionPos.blockToSectionCoord(mutablePos.getZ());
            if (!level.hasChunk(sectionX, sectionZ)) {
                continue;
            }

            BlockState state = level.getBlockState(mutablePos);
            Block block = state.getBlock();
            // 先排除普通地形。只有这三种无方块实体的工位需要保留，候选仍逐一检查权限和实际状态。
            // Skip ordinary terrain before copying positions and looking up block entities. Keep the three stateless
            // stations and perform the same live access and state checks on every candidate.
            if (!state.hasBlockEntity() && block != Blocks.CRAFTING_TABLE
                    && block != Blocks.STONECUTTER && block != Blocks.SMITHING_TABLE) continue;
            BlockPos pos = mutablePos.immutable();
            if (block == Blocks.CRAFTING_TABLE) {
                workstations.add(new WorkstationEndpoint(
                        workstationEndpointId(level, pos, WorkstationCapability.CRAFTING_3X3),
                        WorkstationCapability.CRAFTING_3X3,
                        pos));
                continue;
            }

            if (settings.includeEnderChest() && block instanceof EnderChestBlock) {
                BlockPos above = pos.above();
                if (!enderChestAvailable && !level.getBlockState(above).isRedstoneConductor(level, above)) {
                    enderChestAvailable = true;
                    enderChestPosition = pos;
                }
                continue;
            }

            ResourceLocation blockId = BuiltInRegistries.BLOCK.getKey(block);
            if (!VANILLA_NAMESPACE.equals(blockId.getNamespace())) {
                continue;
            }

            if (block instanceof ChestBlock chestBlock) {
                BlockPos canonicalPos = state.getValue(ChestBlock.TYPE) == ChestType.RIGHT
                        ? pos.relative(ChestBlock.getConnectedDirection(state))
                        : pos;
                if (scannedChests.add(canonicalPos)) {
                    addChest(player, level, endpoints, canonicalPos, chestBlock);
                }
                continue;
            }

            // 篝火和酿造台的槽位由原版独占。仅把已授权但暂不可用的类型标给选择页。
            // Native processing owns the slots. Only accessible but inactive types are flagged for the chooser.
            WorkstationCapability station = null;
            if (block == Blocks.STONECUTTER) station = WorkstationCapability.STONECUTTER;
            else if (block == Blocks.SMITHING_TABLE) station = WorkstationCapability.SMITHING_TABLE;
            else if (block == Blocks.BREWING_STAND) station = WorkstationCapability.BREWING_STAND;
            else if (block == Blocks.CAMPFIRE || block == Blocks.SOUL_CAMPFIRE) station = WorkstationCapability.CAMPFIRE;
            if (station != null) {
                // 自定义酿造可能覆盖原版结果，因此只有纯原版配方表才提供这项虚拟能力。
                // Custom brewing can override vanilla results. Offer virtual brewing only for the vanilla table.
                if (station == WorkstationCapability.BREWING_STAND && !level.potionBrewing().getRecipes().isEmpty()) continue;
                var endpoint = WorkstationEndpoint.observe(workstationEndpointId(level, pos, station), station, pos, level);
                var availability = endpoint.availability(player);
                if (availability == WorkstationEndpoint.Availability.AVAILABLE) workstations.add(endpoint);
                else if (availability == WorkstationEndpoint.Availability.INACTIVE) inactiveStations |= station.bit();
                continue;
            }

            BlockEntity blockEntity = level.getBlockEntity(pos);
            if (!(blockEntity instanceof Container container)
                    || hasUnresolvedLoot(blockEntity)
                    || !ContainerEndpoint.canOpenWithoutSideEffects(player, blockEntity)
                    || !hasPhysicalAccess(level, pos, state, blockEntity)
                    || !container.stillValid(player)) {
                continue;
            }

            // 与容器共用锁和实际可用性检查，但只有空闲且真正 ticking 的原版炉提供处理能力。
            // Reuse lock/usability checks; only idle, actually ticking vanilla furnaces provide processing capability.
            var cooking = FurnaceWorkstation.capability(level, pos);
            if (cooking != null && FurnaceWorkstation.ticking(level, pos) && FurnaceWorkstation.idle(level, pos)) {
                workstations.add(WorkstationEndpoint.observe(workstationEndpointId(level, pos, cooking), cooking, pos, level));
            } else if (cooking != null && level.getWorldBorder().isWithinBounds(pos)) {
                inactiveStations |= cooking.bit();
            }

            endpoints.add(new ContainerEndpoint(
                    blockEndpointId(level, pos),
                    EndpointKind.BLOCK,
                    pos,
                    container,
                    0,
                    container.getContainerSize()));
        }

        if (enderChestAvailable) {
            Container enderInventory = player.getEnderChestInventory();
            endpoints.add(new ContainerEndpoint(
                    "player:" + player.getUUID() + ":ender_chest",
                    EndpointKind.ENDER_CHEST,
                    enderChestPosition,
                    enderInventory,
                    0,
                    enderInventory.getContainerSize()));
        }

        return new EnvironmentSnapshot(
                level.dimension(),
                origin,
                settings,
                level.getGameTime(),
                generation,
                endpoints,
                workstations,
                inactiveStations);
    }

    private static void addChest(
            ServerPlayer player,
            ServerLevel level,
            List<ContainerEndpoint> endpoints,
            BlockPos pos,
            ChestBlock chestBlock) {
        int sectionX = SectionPos.blockToSectionCoord(pos.getX());
        int sectionZ = SectionPos.blockToSectionCoord(pos.getZ());
        if (!level.hasChunk(sectionX, sectionZ)) {
            return;
        }
        BlockState state = level.getBlockState(pos);
        if (!(state.getBlock() instanceof ChestBlock)) {
            return;
        }
        ChestType type = state.getValue(ChestBlock.TYPE);
        if (type == ChestType.RIGHT) {
            return;
        }

        BlockEntity first = level.getBlockEntity(pos);
        if (hasUnresolvedLoot(first) || !ContainerEndpoint.canOpenWithoutSideEffects(player, first)) {
            return;
        }

        if (type != ChestType.SINGLE) {
            BlockPos partnerPos = pos.relative(ChestBlock.getConnectedDirection(state));
            int partnerSectionX = SectionPos.blockToSectionCoord(partnerPos.getX());
            int partnerSectionZ = SectionPos.blockToSectionCoord(partnerPos.getZ());
            if (!level.hasChunk(partnerSectionX, partnerSectionZ)) {
                return;
            }
            BlockEntity partner = level.getBlockEntity(partnerPos);
            if (hasUnresolvedLoot(partner) || !ContainerEndpoint.canOpenWithoutSideEffects(player, partner)) {
                return;
            }
        }

        Container container = ChestBlock.getContainer(chestBlock, state, level, pos, false);
        if (container == null || !container.stillValid(player)) {
            return;
        }

        endpoints.add(new ContainerEndpoint(
                blockEndpointId(level, pos),
                EndpointKind.BLOCK,
                pos,
                container,
                0,
                container.getContainerSize()));
    }

    private static boolean hasUnresolvedLoot(BlockEntity blockEntity) {
        return blockEntity instanceof RandomizableContainerBlockEntity randomizable
                && randomizable.getLootTable() != null;
    }

    private static boolean hasPhysicalAccess(
            ServerLevel level, BlockPos pos, BlockState state, BlockEntity blockEntity) {
        if (!(state.getBlock() instanceof ShulkerBoxBlock)
                || !(blockEntity instanceof ShulkerBoxBlockEntity shulkerBox)
                || shulkerBox.getAnimationStatus() != ShulkerBoxBlockEntity.AnimationStatus.CLOSED) {
            return true;
        }
        return level.noCollision(Shulker.getProgressDeltaAabb(
                        1.0F, state.getValue(ShulkerBoxBlock.FACING), 0.0F, 0.5F)
                .move(pos)
                .deflate(1.0E-6));
    }

    private static String blockEndpointId(ServerLevel level, BlockPos pos) {
        return "block:" + level.dimension().location() + ":" + pos.getX() + "," + pos.getY() + "," + pos.getZ();
    }

    private static String workstationEndpointId(
            ServerLevel level, BlockPos pos, WorkstationCapability capability) {
        return "workstation:" + level.dimension().location() + ":"
                + pos.getX() + "," + pos.getY() + "," + pos.getZ() + ":"
                + capability.name().toLowerCase(java.util.Locale.ROOT);
    }
}
