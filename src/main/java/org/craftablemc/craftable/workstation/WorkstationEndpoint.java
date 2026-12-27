package org.craftablemc.craftable.workstation;

import java.lang.ref.WeakReference;
import java.util.Objects;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BaseContainerBlockEntity;
import org.craftablemc.craftable.environment.ContainerEndpoint;

/** 单次快照中某工作台能力的稳定来源；位置复制为不可变值，不持有活方块或容器。
 * Stable source of one workstation capability in a snapshot; position is copied immutably,
 * with no retained live block/container. */
public record WorkstationEndpoint(
        String id,
        WorkstationCapability capability,
        @Nullable BlockPos position,
        @Nullable WeakReference<BlockEntity> observed) {
    public WorkstationEndpoint(String id, WorkstationCapability capability, @Nullable BlockPos position) {
        this(id, capability, position, null);
    }

    /** 只为当前扫描记录实体身份。弱引用失效或原位换站均须重扫，不强加载区块。
     * Bind identity for this scan only. Expired or replaced entities require a fresh scan, never a forced load. */
    public static WorkstationEndpoint observe(String id, WorkstationCapability capability, BlockPos pos, ServerLevel level) {
        var chunk = capability.timedProcessing() ? FurnaceWorkstation.chunk(level, pos) : null;
        return new WorkstationEndpoint(id, capability, pos,
                chunk == null ? null : new WeakReference<>(chunk.getBlockEntities().get(pos)));
    }

    public WorkstationEndpoint {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(capability, "capability");
        position = position == null ? null : position.immutable();
    }

    /** 提交前核对端点还在已加载区块内且可使用；范围和维度仍由本次服务端扫描固定。
     * Recheck the endpoint in a loaded chunk before commit. The current server scan still fixes range and dimension. */
    public boolean isStillAvailable(ServerPlayer player) {
        return availability(player) == Availability.AVAILABLE;
    }

    public enum Availability { HIDDEN, INACTIVE, AVAILABLE }

    /** 只有通过同样的实体、距离和锁检查，浏览页才可得知暂不可用的工作站存在。
     * Even an inactive station may be shown only after the same entity, range and lock checks. */
    public Availability availability(ServerPlayer player) {
        if (!accessible(player)) return Availability.HIDDEN;
        if (capability.timedProcessing() && (!FurnaceWorkstation.ticking(player.serverLevel(), position)
                || !FurnaceWorkstation.idle(player.serverLevel(), position))) return Availability.INACTIVE;
        return Availability.AVAILABLE;
    }

    private boolean accessible(ServerPlayer player) {
        if (position == null) return capability == WorkstationCapability.CRAFTING_2X2;
        var level = player.serverLevel();
        var chunk = FurnaceWorkstation.chunk(level, position);
        if (chunk == null || !level.getWorldBorder().isWithinBounds(position)
                || !FurnaceWorkstation.matchesBlock(chunk.getBlockState(position), capability)) return false;
        if (!capability.timedProcessing()) return true;
        if (FurnaceWorkstation.capability(level, position) != capability) return false;
        if (observed != null && !observed.refersTo(chunk.getBlockEntities().get(position))) return false;
        // 自定义酿造可能覆盖原版结果，提交时也要检查。 / Custom brewing can override vanilla results, even at commit.
        if (capability == WorkstationCapability.BREWING_STAND && !level.potionBrewing().getRecipes().isEmpty()) return false;
        if (capability == WorkstationCapability.CAMPFIRE) return player.canInteractWithBlock(position, 4);
        var entity = chunk.getBlockEntities().get(position);
        return entity instanceof BaseContainerBlockEntity container && container.stillValid(player)
                && ContainerEndpoint.canOpenWithoutSideEffects(player, container);
    }
}
