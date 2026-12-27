package org.craftablemc.craftable.execution;

import static org.craftablemc.craftable.execution.FurnaceJobTestSupport.*;
import static org.craftablemc.craftable.workstation.WorkstationCapability.BLAST_FURNACE;
import static org.craftablemc.craftable.workstation.WorkstationCapability.FURNACE;

import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.craftablemc.craftable.Craftable;
import org.craftablemc.craftable.api.CraftingResultCode;
import org.craftablemc.craftable.environment.EnvironmentSnapshotService;
import org.craftablemc.craftable.planner.CraftRequest;
import org.craftablemc.craftable.planner.SearchBudget;
import org.craftablemc.craftable.workstation.WorkstationCapability;

/** 从收料后的托管边界开始，用短时步骤检查真实方块 tick、重载和结算。收料本身由双炉准入用例覆盖。
 * Short funded jobs exercise native ticks, persistence and settlement. Admission tests cover the actual debit. */
@GameTestHolder(Craftable.MOD_ID)
@PrefixGameTestTemplate(false)
public final class ConcurrentFurnaceJobsGameTests {
    private static final String EMPTY = "bastion/mobs/empty";

    private ConcurrentFurnaceJobsGameTests() {}

    @GameTest(batch = "furnace_jobs_unloaded", templateNamespace = "minecraft", template = EMPTY, timeoutTicks = 80)
    public static void unloadedOrderRetainsItsProgressWhileAnotherFinishes(GameTestHelper helper) {
        var player = PlanningTestSupport.player(helper);
        var a = furnace(helper, 1, 1);
        var b = furnace(helper, 2, 1);
        var far = new BlockPos(20_000_000, a.getY(), 20_000_000);
        var level = helper.getLevel();
        check(player, () -> {
            start(player, a, FURNACE, 20, Items.RAW_IRON, Items.IRON_INGOT, 0);
            var id = job(player).getUUID("Id");
            helper.runAtTickTime(5, () -> check(player, () -> {
                var progress = job(player).getInt("Elapsed");
                helper.assertTrue(progress > 0 && progress < 20, "A must have begun before pausing");
                // GameTest 持有原区块票。只移动这条存档的绑定到未加载位置，保留原方块实体和令牌用于恢复。
                // GameTest holds a chunk ticket. Move only the saved binding to an unloaded position and keep the live token for resumption.
                helper.assertTrue(level.getChunkSource().getChunkNow(far.getX() >> 4, far.getZ() >> 4) == null, "far chunk already loaded");
                var single = serialized(player);
                var legacy = orderTag(single, id);
                // 用旧版订单字段重载，即使未来新版另加必填字段也能检测兼容性回退。
                // Keep only the legacy fields so later required additions cannot silently break old saves.
                legacy.getAllKeys().retainAll(List.of("Id", "Owner", "Dimension", "Elapsed", "Refund", "Work", "Stations",
                        "Paid", "Delivery", "Rewards", "Completed"));
                relocate(legacy, far);
                reload(player, single);
                start(player, b, FURNACE, 3, Items.COBBLESTONE, Items.STONE, 0);
                reload(player, serialized(player));
                helper.assertValueEqual(orders(player).size(), 2, "reload lost a same-owner job");
                helper.runAtTickTime(14, () -> check(player, () -> {
                    var pending = job(player);
                    helper.assertTrue(pending.getUUID("Id").equals(id) && pending.getInt("Elapsed") == progress,
                            "unloaded A changed identity or progress");
                    helper.assertTrue(level.getChunkSource().getChunkNow(far.getX() >> 4, far.getZ() >> 4) == null,
                            "order forced the distant chunk to load");
                    helper.assertValueEqual(player.getInventory().countItem(Items.STONE), 1, "B waited behind A");
                    helper.assertValueEqual(player.getInventory().countItem(Items.IRON_INGOT), 0, "A delivered early");
                    var restore = serialized(player);
                    relocate(orderTag(restore, id), a);
                    reload(player, restore);
                }));
                helper.runAtTickTime(17, () -> check(player, () -> {
                    int resumed = job(player).getInt("Elapsed");
                    helper.assertTrue(resumed > progress && resumed <= progress + 4, "A caught up lost ticks or restarted");
                }));
            }));
            helper.runAtTickTime(43, () -> {
                try {
                    helper.assertTrue(orders(player).isEmpty(), "A did not settle on return");
                    helper.assertValueEqual(player.getInventory().countItem(Items.STONE), 1, "B delivered twice");
                    helper.assertValueEqual(player.getInventory().countItem(Items.IRON_INGOT), 1, "A settlement mismatch");
                    helper.assertValueEqual(player.getInventory().countItem(Items.RAW_IRON), 0, "A was also refunded");
                    helper.succeed();
                } finally { cleanup(player, a, b); }
            });
        });
    }

    @GameTest(batch = "furnace_jobs_parallel", templateNamespace = "minecraft", template = EMPTY, timeoutTicks = 80)
    public static void simultaneousJobsSettleIndividuallyAcrossFullInventoryAndRemoval(GameTestHelper helper) {
        var player = PlanningTestSupport.player(helper);
        var a = furnace(helper, 1, 1);
        var b = furnace(helper, 2, 1);
        var c = helper.absolutePos(new BlockPos(1, 2, 2));
        var level = helper.getLevel();
        level.setBlockAndUpdate(c, Blocks.BLAST_FURNACE.defaultBlockState());
        var inventory = player.getInventory();
        var awards = new java.util.ArrayList<Integer>();
        // 在发放处截取经验，避免经验球合并或被捡起后掩盖重复发放。
        // Count XP at emission, before orb merging or pickup can obscure a replay.
        Consumer<EntityJoinLevelEvent> xp = event -> {
            if (event.getEntity() instanceof ExperienceOrb orb && event.getLevel() == level && orb.distanceToSqr(player) < 1) {
                awards.add(orb.getValue());
                event.setCanceled(true);
            }
        };
        NeoForge.EVENT_BUS.addListener(EntityJoinLevelEvent.class, xp);
        try {
            for (int i = 0; i < 36; i++) inventory.setItem(i, new ItemStack(Items.STONE, 64));
            inventory.setItem(0, new ItemStack(Items.STONE, 63));
            start(player, a, FURNACE, 8, Items.RAW_IRON, Items.IRON_INGOT, 3);
            start(player, b, FURNACE, 8, Items.COBBLESTONE, Items.STONE, 1);
            start(player, c, BLAST_FURNACE, 24, Items.RAW_GOLD, Items.GOLD_INGOT, 7);
            reload(player, serialized(player));
            helper.runAtTickTime(4, () -> observed(player, xp, () -> {
                var jobs = orders(player);
                int elapsed = jobs.getFirst().getInt("Elapsed");
                helper.assertTrue(elapsed > 0 && jobs.size() == 3 && jobs.stream().allMatch(order -> order.getInt("Elapsed") == elapsed),
                        "independent orders did not advance together");
                level.setBlockAndUpdate(c, Blocks.AIR.defaultBlockState());
                level.setBlockAndUpdate(c, Blocks.BLAST_FURNACE.defaultBlockState());
            }));
            helper.runAtTickTime(12, () -> observed(player, xp, () -> {
                var jobs = orders(player);
                helper.assertTrue(jobs.size() == 2 && jobs.stream().filter(j -> j.getBoolean("Refund")).count() == 1,
                        "full pack did not leave separate delivery and refund");
                helper.assertValueEqual(inventory.countItem(Items.STONE), 36 * 64, "ready A prevented B fitting its last item");
                helper.assertValueEqual(awards, List.of(1), "XP issued before delivery or for a refund");
                helper.assertTrue(FurnaceJobs.canStart(player, List.of(new FurnaceJobs.Work(a, FURNACE, 2),
                        new FurnaceJobs.Work(c, BLAST_FURNACE, 2))), "pending items held stations");
                // 再次占用同一位置后重载，已释放的历史绑定不能与新单冲突。
                // On reload, retired bindings must not conflict with new work at the same position.
                start(player, c, BLAST_FURNACE, 3, Items.RAW_COPPER, Items.COPPER_INGOT, 0);
                reload(player, serialized(player));
                helper.assertValueEqual(orders(player).size(), 3, "released reservation blocked replacement order on load");
                level.setBlockAndUpdate(a, Blocks.AIR.defaultBlockState());
                for (int i = 0; i < 3; i++) inventory.setItem(i, ItemStack.EMPTY);
            }));
            helper.runAtTickTime(24, () -> {
                try {
                    helper.assertTrue(orders(player).isEmpty(), "delivery or refund retained replayable ownership");
                    helper.assertValueEqual(inventory.countItem(Items.IRON_INGOT), 1, "completed order lost on demolition");
                    helper.assertValueEqual(inventory.countItem(Items.RAW_IRON), 0, "completed order also refunded");
                    helper.assertValueEqual(inventory.countItem(Items.GOLD_INGOT), 0, "demolished order delivered");
                    helper.assertValueEqual(inventory.countItem(Items.RAW_GOLD), 1, "wrong refund after replacement");
                    helper.assertValueEqual(inventory.countItem(Items.COPPER_INGOT), 1, "new order did not settle independently");
                    helper.assertValueEqual(awards, List.of(1, 3), "XP was lost, replayed or issued for a refund");
                    helper.succeed();
                } finally { NeoForge.EVENT_BUS.unregister(xp); cleanup(player, a, b, c); }
            });
        } catch (RuntimeException | AssertionError failure) {
            NeoForge.EVENT_BUS.unregister(xp); cleanup(player, a, b, c); throw failure;
        }
    }


    @GameTest(batch = "furnace_jobs_binding", templateNamespace = "minecraft", template = EMPTY)
    public static void failedMultiStationOrderCannotPartiallyReserveAnIdleStation(GameTestHelper helper) {
        var owner = PlanningTestSupport.player(helper);
        var peer = PlanningTestSupport.player(helper);
        var a = furnace(helper, 1, 1);
        var b = helper.absolutePos(new BlockPos(2, 2, 1));
        helper.getLevel().setBlockAndUpdate(b, Blocks.BLAST_FURNACE.defaultBlockState());
        try {
            start(owner, b, BLAST_FURNACE, 8, Items.RAW_IRON, Items.IRON_INGOT, 0);
            var work = List.of(new FurnaceJobs.Work(a, FURNACE, 3), new FurnaceJobs.Work(b, BLAST_FURNACE, 3));
            helper.assertValueEqual(FurnaceJobs.startFailure(peer, work), CraftingResultCode.FURNACE_BUSY, "reserved second station");
            helper.assertTrue(!FurnaceJobs.start(peer, work, List.of(new ItemStack(Items.RAW_IRON)),
                    List.of(new ItemStack(Items.IRON_INGOT)), List.of(), List.of()), "conflicting work admitted");
            helper.assertTrue(orders(peer).isEmpty(), "failed admission retained part of the new order");
            start(peer, a, FURNACE, 3, Items.COBBLESTONE, Items.STONE, 0);
            helper.assertTrue(job(owner) != null && job(peer) != null, "old or new owner lost their station");
        } finally { cleanup(owner, a, b); cleanup(peer); }
        helper.succeed();
    }

    @GameTest(batch = "furnace_jobs_limits", templateNamespace = "minecraft", template = EMPTY)
    public static void pendingOrdersCountAgainstOwnerAndServerLimitsWithoutOccupyingFurnaces(GameTestHelper helper) {
        var owner = PlanningTestSupport.player(helper);
        var peer = PlanningTestSupport.player(helper);
        var a = furnace(helper, 1, 1);
        var work = List.of(new FurnaceJobs.Work(a, FURNACE, 5));
        var before = serialized(owner);
        try {
            start(owner, a, FURNACE, 5, Items.COBBLESTONE, Items.STONE, 0);
            var saved = serialized(owner);
            var jobs = saved.getList("Jobs", Tag.TAG_COMPOUND);
            var ready = orderTag(saved, job(owner).getUUID("Id"));
            ready.putInt("Elapsed", 5);
            // 同一炉上先后完成的订单可以保留相同的历史绑定。只在这次同步检查内构造满额档，不让合成订单参与结算。
            // Completed jobs may retain the same historical binding. Restore the original data before any synthetic job can settle.
            for (int i = 1; i < 8; i++) jobs.add(copyOrder(ready, owner.getUUID()));
            reload(owner, saved);
            helper.assertValueEqual(orders(owner).size(), 8, "lost ready jobs on reload");
            helper.assertValueEqual(FurnaceJobs.startFailure(owner, work), CraftingResultCode.FURNACE_ORDER_LIMIT, "player limit");
            owner.getInventory().setItem(0, new ItemStack(Items.COBBLESTONE));
            owner.getInventory().setItem(1, new ItemStack(Items.COAL));
            var snapshot = EnvironmentSnapshotService.fresh(owner);
            var prepared = CraftingService.prepare(owner, CraftRequest.one(ResourceLocation.withDefaultNamespace("stone")), snapshot,
                    new SearchBudget(() -> 0, 8_000_000L, SearchBudget.MAX_STATES));
            helper.assertValueEqual(CraftingTransaction.execute(owner, prepared.result().plan().orElseThrow(),
                    snapshot, prepared.delivery(), false), CraftingResultCode.FURNACE_ORDER_LIMIT, "wrong transaction refusal");
            helper.assertValueEqual(owner.getInventory().countItem(Items.COBBLESTONE), 1, "limit consumed input");
            helper.assertValueEqual(owner.getInventory().countItem(Items.COAL), 1, "limit consumed fuel");
            helper.assertValueEqual(orders(owner).size(), 8, "limit replaced an existing order");
            helper.assertTrue(FurnaceJobs.canStart(peer, work), "another owner inherited the first player's limit");
            // 运行时不再接第九单，旧档中已收料的第九单仍须保留，并且不能触发全服隔离。
            // The admission limit rejects new work, never an already paid ninth job recovered from a save.
            var ninth = copyOrder(ready, owner.getUUID());
            jobs.add(ninth);
            reload(owner, saved);
            reload(owner, serialized(owner));
            helper.assertValueEqual(orders(owner).size(), 9, "runtime cap discarded a paid order");
            helper.assertValueEqual(orderTag(serialized(owner), ninth.getUUID("Id")), ninth, "legacy job changed on reload");
            helper.assertValueEqual(FurnaceJobs.orderLimit(owner), CraftingResultCode.FURNACE_ORDER_LIMIT, "over-limit owner admitted");
            helper.assertTrue(FurnaceJobs.canStart(peer, work), "over-limit legacy orders blocked other players");
            while (jobs.size() < 64) jobs.add(copyOrder(ready, UUID.randomUUID()));
            reload(owner, saved);
            helper.assertValueEqual(FurnaceJobs.startFailure(peer, work), CraftingResultCode.FURNACE_SERVER_LIMIT, "server limit");
            helper.assertValueEqual(serialized(peer).getList("Jobs", Tag.TAG_COMPOUND).size(), 64, "full world lost stored orders");
        } finally { reload(owner, before); cleanup(owner, a); cleanup(peer); }
        helper.succeed();
    }

    @GameTest(batch = "furnace_jobs_corruption", templateNamespace = "minecraft", template = EMPTY)
    public static void duplicateIdentityConflictingReservationAndInvalidProgressStayQuarantined(GameTestHelper helper) {
        var player = PlanningTestSupport.player(helper);
        var a = furnace(helper, 1, 1);
        var b = furnace(helper, 2, 1);
        var before = serialized(player);
        try {
            start(player, a, FURNACE, 5, Items.COBBLESTONE, Items.STONE, 0);
            var original = job(player);
            var saved = serialized(player);
            var jobs = saved.getList("Jobs", Tag.TAG_COMPOUND);
            var duplicate = original.copy();
            relocate(duplicate, b);
            jobs.add(duplicate);
            jobs.add(copyOrder(original, UUID.randomUUID()));
            var malformed = copyOrder(original, player.getUUID());
            relocate(malformed, b);
            malformed.putInt("Elapsed", -1);
            jobs.add(malformed);
            reload(player, saved);
            reload(player, serialized(player));
            var restored = serialized(player);
            helper.assertValueEqual(job(player), original, "corrupt sibling displaced the valid order");
            helper.assertValueEqual(restored.getList("Jobs", Tag.TAG_COMPOUND).size(), before.getList("Jobs", Tag.TAG_COMPOUND).size() + 1,
                    "conflicting station still live");
            helper.assertValueEqual(restored.getList("Rejected", Tag.TAG_COMPOUND).size(),
                    before.getList("Rejected", Tag.TAG_COMPOUND).size() + 3, "invalid records lost or replayable after reload");
            helper.assertValueEqual(FurnaceJobs.startFailure(player, List.of(new FurnaceJobs.Work(b, FURNACE, 5))),
                    CraftingResultCode.FURNACE_START_FAILED, "invalid storage misreported as a busy station");
        } finally { reload(player, before); cleanup(player, a, b); }
        helper.succeed();
    }

    private static CompoundTag copyOrder(CompoundTag order, UUID owner) {
        var copy = order.copy();
        copy.putUUID("Id", UUID.randomUUID());
        copy.putUUID("Owner", owner);
        return copy;
    }

    private static BlockPos furnace(GameTestHelper helper, int x, int z) {
        var pos = helper.absolutePos(new BlockPos(x, 2, z));
        helper.getLevel().setBlockAndUpdate(pos, Blocks.FURNACE.defaultBlockState());
        return pos;
    }

    private static void start(ServerPlayer player, BlockPos position, WorkstationCapability kind,
            int ticks, Item paid, Item output, int xp) {
        var rewards = xp == 0 ? List.<FurnaceJobs.Reward>of()
                : List.of(new FurnaceJobs.Reward(ResourceLocation.withDefaultNamespace("stone"), 1, xp));
        if (!FurnaceJobs.start(player, List.of(new FurnaceJobs.Work(position, kind, ticks)),
                List.of(new ItemStack(paid)), List.of(new ItemStack(output)), rewards, List.of()))
            throw new AssertionError("Failed to start " + kind + " at " + position);
    }

    private static CompoundTag orderTag(CompoundTag data, UUID id) {
        return data.getList("Jobs", Tag.TAG_COMPOUND).stream().map(CompoundTag.class::cast)
                .filter(order -> order.getUUID("Id").equals(id)).findFirst().orElseThrow();
    }

    private static void relocate(CompoundTag order, BlockPos position) {
        for (var key : List.of("Stations", "Work"))
            order.getList(key, Tag.TAG_COMPOUND).getCompound(0).putLong("Pos", position.asLong());
    }

}
