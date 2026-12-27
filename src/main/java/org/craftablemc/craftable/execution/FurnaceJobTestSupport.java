package org.craftablemc.craftable.execution;

import java.util.List;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.saveddata.SavedData;
import net.neoforged.neoforge.common.NeoForge;

/** 测试用存档边界。按真实归属和订单 ID 核对存档，不依赖运行时的索引结构。
 * Test the persisted owner and order IDs independently of the live index structure. */
final class FurnaceJobTestSupport {
    private static final String DATA_ID = "craftable_furnace_jobs";

    private FurnaceJobTestSupport() {}

    private static SavedData state(ServerPlayer player) {
        try {
            var method = FurnaceJobs.class.getDeclaredMethod("state", net.minecraft.server.MinecraftServer.class);
            method.setAccessible(true);
            return (SavedData) method.invoke(null, player.getServer());
        } catch (ReflectiveOperationException exception) { throw new AssertionError(exception); }
    }

    static CompoundTag serialized(ServerPlayer player) {
        return state(player).save(new CompoundTag(), player.registryAccess());
    }

    static void reload(ServerPlayer player, CompoundTag tag) {
        try {
            var storage = player.getServer().overworld().getDataStorage();
            var state = state(player);
            var load = state.getClass().getDeclaredMethod("load", CompoundTag.class, HolderLookup.Provider.class);
            load.setAccessible(true);
            storage.set(DATA_ID, (SavedData) load.invoke(null, tag, player.registryAccess()));
        } catch (ReflectiveOperationException exception) { throw new AssertionError(exception); }
    }

    static List<CompoundTag> orders(ServerPlayer player) {
        return serialized(player).getList("Jobs", Tag.TAG_COMPOUND).stream().map(CompoundTag.class::cast)
                .filter(record -> player.getUUID().equals(record.getUUID("Owner"))).toList();
    }

    static CompoundTag job(ServerPlayer player) {
        var jobs = orders(player);
        if (jobs.size() > 1) throw new AssertionError("Expected at most one order for " + player.getUUID());
        return jobs.isEmpty() ? null : jobs.getFirst();
    }

    static void clearOrders(ServerPlayer player) {
        var before = serialized(player);
        if (before.getList("Jobs", Tag.TAG_COMPOUND).removeIf(record ->
                player.getUUID().equals(((CompoundTag) record).getUUID("Owner")))) {
            reload(player, before);
            state(player).setDirty();
        }
    }

    static void cleanup(ServerPlayer player, BlockPos... stations) {
        // 真实扫描半径可以跨越相邻模板。测试结束即移除本例放置的工位。
        // Nearby templates can share a scan radius. Remove the stations this test placed as soon as it ends.
        for (var pos : stations) player.serverLevel().setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
        try { clearOrders(player); }
        finally { PlanningTestSupport.remove(player); }
    }

    static void check(ServerPlayer player, Runnable action, ServerPlayer... others) {
        try { action.run(); }
        catch (RuntimeException | AssertionError failure) {
            cleanup(player);
            for (var other : others) cleanup(other);
            throw failure;
        }
    }

    static void observed(ServerPlayer player, Consumer<?> observer, Runnable action) {
        try { action.run(); }
        catch (RuntimeException | AssertionError failure) {
            NeoForge.EVENT_BUS.unregister(observer); cleanup(player); throw failure;
        }
    }
}
