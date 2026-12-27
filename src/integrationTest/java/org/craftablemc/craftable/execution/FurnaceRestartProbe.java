package org.craftablemc.craftable.execution;

import com.mojang.authlib.GameProfile;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.FurnaceBlockEntity;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.common.util.FakePlayerFactory;
import org.craftablemc.craftable.Craftable;
import org.craftablemc.craftable.workstation.FurnaceWorkstation;
import org.craftablemc.craftable.workstation.WorkstationCapability;

/** 只在独立重启夹具的测试世界使用。原版占槽冻结两张进度不同的单，炉内另存校验值，与重启后的订单逐一比对。
 * Only for the isolated restart world. Pause two different jobs with native slots, preserving independent checks in their furnaces. */
public final class FurnaceRestartProbe {
    private static final GameProfile OWNER = new GameProfile(UUID.fromString("0da34874-c510-43bf-a44a-d4ef746132f1"), "CraftableTest");
    private static final String MARKER = "craftable_restart_order";
    private static final String PROGRESS = "craftable_restart_elapsed";
    private static int age;

    private FurnaceRestartProbe() {}

    public static boolean advance(MinecraftServer server, boolean restart) {
        if (!server.isDedicatedServer() || !server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize()
                .endsWith(Path.of("knowledgeServerSmoke", "craftable-knowledge-smoke")))
            throw new AssertionError("Unexpected world for the furnace restart fixture");
        var level = server.overworld();
        var spawn = level.getSharedSpawnPos();
        var a = new BlockPos((spawn.getX() & ~15) + 7, level.getMaxBuildHeight() - 8, (spawn.getZ() & ~15) + 7);
        var b = a.east();
        var player = FakePlayerFactory.get(level, OWNER);
        player.setPos(a.getX() + 0.5, a.getY(), a.getZ() - 1.5);
        if (!restart && age == 0) {
            // 上次运行若在重启前中断，仅清理此专用身份和带夹具标记的炉子。
            // A prior interrupted run may leave only this profile and the marked fixture furnaces behind.
            FurnaceJobTestSupport.clearOrders(player);
            for (var pos : List.of(a, b)) {
                if (!level.isEmptyBlock(pos)) {
                    if (!furnace(level, pos).getPersistentData().hasUUID(MARKER))
                        throw new AssertionError("Unexpected block in restart fixture at " + pos);
                    remove(level, pos);
                }
                level.setBlockAndUpdate(pos, Blocks.FURNACE.defaultBlockState());
                furnace(level, pos).getPersistentData().putUUID(MARKER, OWNER.getId());
            }
        }
        for (var pos : List.of(a, b)) {
            furnace(level, pos);
            if (!FurnaceWorkstation.ticking(level, pos)) throw new AssertionError("Inactive spawn furnace " + pos);
        }
        if (!restart) {
            if (age == 0) start(player, a);
            if (age == 4) start(player, b);
            if (++age < 9) return false;
        }
        var jobs = FurnaceJobTestSupport.orders(player);
        if (jobs.size() != 2) throw new AssertionError("Expected two owned jobs, got " + jobs);
        int first = verify(level, jobs, a, restart);
        int second = verify(level, jobs, b, restart);
        if (first <= second || second <= 0) throw new AssertionError("Lost independent furnace progress");
        if (restart) {
            // 第一次检查原始进度并解除占槽。后续检查只有真实区块 tick 能让两张订单继续。
            // First check the original progress and clear the slots. Then require real ticking to advance both orders.
            if (++age < 4) return false;
            FurnaceJobTestSupport.clearOrders(player);
            remove(level, a);
            remove(level, b);
            if (!FurnaceJobTestSupport.orders(player).isEmpty()) throw new AssertionError("Fixture left paid orders behind");
        }
        Craftable.LOGGER.warn("FURNACE_RESTART {} owner={} elapsed={},{} cleaned={}",
                restart ? "RESUMED" : "PAUSED", player.getUUID(), first, second, restart);
        return true;
    }

    private static void start(ServerPlayer player, BlockPos pos) {
        var work = List.of(new FurnaceJobs.Work(pos, WorkstationCapability.FURNACE, 200));
        var code = FurnaceJobs.submit(player, work, List.of(new ItemStack(Items.COBBLESTONE), new ItemStack(Items.COAL)),
                List.of(new ItemStack(Items.STONE)), List.of(), List.of());
        if (code != org.craftablemc.craftable.api.CraftingResultCode.FURNACE_QUEUED)
            throw new AssertionError("Could not queue restart fixture at " + pos + ": " + code);
    }

    private static int verify(ServerLevel level, List<CompoundTag> jobs, BlockPos pos, boolean restart) {
        var station = furnace(level, pos);
        var data = station.getPersistentData();
        var job = jobs.stream().filter(tag -> tag.getList("Stations", Tag.TAG_COMPOUND).getCompound(0).getLong("Pos") == pos.asLong())
                .findFirst().orElseThrow(() -> new AssertionError("Lost furnace at " + pos));
        int elapsed = job.getInt("Elapsed");
        if (job.getBoolean("Refund")) throw new AssertionError("Restart lost the original furnace identity");
        if (!restart) {
            data.putUUID(MARKER, job.getUUID("Id"));
            data.putInt(PROGRESS, elapsed);
            station.setItem(0, new ItemStack(Items.COBBLESTONE));
            station.setChanged();
        } else {
            if (!job.getUUID("Id").equals(data.getUUID(MARKER)) || elapsed != data.getInt(PROGRESS) + age)
                throw new AssertionError("Wrong job or elapsed at " + pos + ", expected " + (data.getInt(PROGRESS) + age) + ", got " + job);
            if (age == 0) {
                if (!station.getItem(0).is(Items.COBBLESTONE)) throw new AssertionError("Lost native pause");
                station.setItem(0, ItemStack.EMPTY);
            }
        }
        return elapsed;
    }

    private static FurnaceBlockEntity furnace(ServerLevel level, BlockPos pos) {
        if (level.getBlockEntity(pos) instanceof FurnaceBlockEntity station) return station;
        throw new AssertionError("Missing test furnace at " + pos);
    }

    private static void remove(ServerLevel level, BlockPos pos) {
        furnace(level, pos).clearContent();
        level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
    }
}
