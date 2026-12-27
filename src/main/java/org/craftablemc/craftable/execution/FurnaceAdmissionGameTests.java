package org.craftablemc.craftable.execution;

import static org.craftablemc.craftable.execution.FurnaceJobTestSupport.cleanup;
import static org.craftablemc.craftable.execution.FurnaceJobTestSupport.compression;
import static org.craftablemc.craftable.execution.FurnaceJobTestSupport.orders;
import static org.craftablemc.craftable.workstation.WorkstationCapability.FURNACE;

import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.FurnaceBlockEntity;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.craftablemc.craftable.Craftable;
import org.craftablemc.craftable.api.CraftingResultCode;
import org.craftablemc.craftable.environment.EnvironmentSnapshotService;
import org.craftablemc.craftable.network.CraftingDetailPayloads;
import org.craftablemc.craftable.planner.CraftRequest;
import org.craftablemc.craftable.planner.SearchBudget;

/** 同炉型的空闲端点必须从扫描、审阅一直可用到最终提交。两个玩家的预览都不会预占。
 * An idle peer must remain usable from scanning through commit. Neither player's preview reserves it. */
@GameTestHolder(Craftable.MOD_ID)
@PrefixGameTestTemplate(false)
public final class FurnaceAdmissionGameTests {
    private static final String EMPTY = "bastion/mobs/empty";
    private static final CraftRequest STONE = CraftRequest.one(ResourceLocation.withDefaultNamespace("stone"));

    private FurnaceAdmissionGameTests() {}

    @GameTest(batch = "furnace_admission_self", templateNamespace = "minecraft", template = EMPTY)
    public static void oneOwnerUsesBothFurnacesAndRejectsAThirdDebit(GameTestHelper helper) {
        withFurnaces(helper, (owner, other, a, b) -> {
            var first = preview(owner);
            helper.assertTrue(orders(owner).isEmpty(), "preview reserved a furnace");
            helper.assertValueEqual(confirm(owner, first), CraftingResultCode.FURNACE_QUEUED, "first furnace");
            assertAvailable(helper, owner, true);
            assertAvailable(helper, other, true);

            var mine = preview(owner);
            var theirs = preview(other);
            helper.assertValueEqual(confirm(owner, mine), CraftingResultCode.FURNACE_QUEUED, "free peer was blocked by first order");
            helper.assertValueEqual(orders(owner).stream().map(FurnaceAdmissionGameTests::position).toList(),
                    List.of(a, b), "second debit replaced the first order or double-bound a furnace");
            assertAvailable(helper, other, false);
            var stale = confirm(other, theirs);
            helper.assertTrue(stale == CraftingResultCode.ENVIRONMENT_CHANGED || stale == CraftingResultCode.FURNACE_BUSY,
                    "loser of the last furnace race was not rejected: " + stale);
            helper.assertTrue(orders(other).isEmpty(), "loser also received an order");
            assertPaid(helper, other, 0);
            helper.assertValueEqual(create(owner), CraftingResultCode.FURNACE_BUSY, "full station set accepted another order");
            assertPaid(helper, owner, 2);
        });
    }

    @GameTest(batch = "furnace_admission_other", templateNamespace = "minecraft", template = EMPTY)
    public static void otherOwnersReservationDoesNotMaskAnIdlePeerInEitherOrder(GameTestHelper helper) {
        withFurnaces(helper, (owner, other, a, b) -> {
            // 先绑定扫描排首位的炉，再反向检查同一对端点。不能只取扫描到的第一台。
            // Reserve the first scanned furnace, then check both orders of the same endpoints.
            helper.assertValueEqual(create(other), CraftingResultCode.FURNACE_QUEUED, "other owner's order");
            var stations = EnvironmentSnapshotService.fresh(owner).workstations();
            helper.assertValueEqual(ProcessingStations.busyMask(owner, stations) & FURNACE.bit(), 0, "first reservation masked peer");
            helper.assertValueEqual(ProcessingStations.busyMask(owner, stations.reversed()) & FURNACE.bit(), 0, "scan order mattered");
            assertAvailable(helper, owner, true);
            helper.assertValueEqual(confirm(owner, preview(owner)), CraftingResultCode.FURNACE_QUEUED, "peer unavailable");
            helper.assertValueEqual(position(orders(other).getFirst()), a, "wrong first station");
            helper.assertValueEqual(position(orders(owner).getFirst()), b, "second owner took occupied station");
            assertPaid(helper, owner, 1);
            assertPaid(helper, other, 1);
        });
    }

    @GameTest(batch = "furnace_admission_lock", templateNamespace = "minecraft", template = EMPTY)
    public static void lockedIdlePeerCannotBeUsedEvenAfterReview(GameTestHelper helper) {
        withFurnaces(helper, (owner, other, a, b) -> {
            var first = (FurnaceBlockEntity) helper.getLevel().getBlockEntity(a);
            first.setItem(0, new ItemStack(Items.COBBLESTONE));
            assertAvailable(helper, owner, true);
            var review = preview(owner);
            var second = (FurnaceBlockEntity) helper.getLevel().getBlockEntity(b);
            var tag = second.saveCustomOnly(helper.getLevel().registryAccess());
            tag.putString("Lock", "locked-peer");
            second.loadCustomOnly(tag, helper.getLevel().registryAccess());
            assertAvailable(helper, owner, false);
            var stale = confirm(owner, review);
            helper.assertTrue(stale == CraftingResultCode.ENVIRONMENT_CHANGED || stale == CraftingResultCode.FURNACE_BUSY,
                    "a locked peer inherited the earlier review: " + stale);
            helper.assertValueEqual(create(owner), CraftingResultCode.FURNACE_BUSY, "locked B bypassed native use of A");
            assertPaid(helper, owner, 0);
            helper.assertTrue(orders(owner).isEmpty(), "rejection retained a partial reservation");
            tag.remove("Lock");
            second.loadCustomOnly(tag, helper.getLevel().registryAccess());
            helper.assertValueEqual(confirm(owner, preview(owner)), CraftingResultCode.FURNACE_QUEUED, "unlock did not restore B");
            helper.assertValueEqual(position(orders(owner).getFirst()), b, "native use of A ignored");
            assertAvailable(helper, owner, false);
            first.setItem(0, ItemStack.EMPTY);
            assertAvailable(helper, owner, true);
            helper.assertValueEqual(create(owner), CraftingResultCode.FURNACE_QUEUED, "free A masked by occupied B");
            assertPaid(helper, owner, 2);
        });
    }

    @GameTest(batch = "furnace_admission_identity", templateNamespace = "minecraft", template = EMPTY)
    public static void aReplacementNeedsFreshDiscoveryBeforeDebit(GameTestHelper helper) {
        withFurnaces(helper, (owner, other, a, b) -> {
            var level = helper.getLevel();
            level.setBlockAndUpdate(b, Blocks.AIR.defaultBlockState());
            var original = level.getBlockEntity(a);
            var snapshot = EnvironmentSnapshotService.fresh(owner);
            var prepared = CraftingService.prepare(owner, STONE, snapshot, budget());
            var plan = prepared.result().plan().orElseThrow();
            // 确认入口会重扫并可合法选中新炉。直接复用扣料前的那份扫描，才能验证原位换炉失效。
            // Confirmation rescans and may legitimately pick the new furnace. Exercise the old debit snapshot directly.
            level.setBlockAndUpdate(a, Blocks.AIR.defaultBlockState());
            level.setBlockAndUpdate(a, Blocks.FURNACE.defaultBlockState());
            helper.assertTrue(level.getBlockEntity(a) instanceof FurnaceBlockEntity replacement && replacement != original,
                    "fixture did not replace the furnace");
            helper.assertValueEqual(CraftingTransaction.execute(owner, plan, snapshot, prepared.delivery(), false),
                    CraftingResultCode.ENVIRONMENT_CHANGED, "replacement inherited a stale station binding");
            assertPaid(helper, owner, 0);
            helper.assertTrue(orders(owner).isEmpty(), "stale binding left a reservation");
            helper.assertValueEqual(confirm(owner, preview(owner)), CraftingResultCode.FURNACE_QUEUED,
                    "fresh review could not use the replacement");
            helper.assertValueEqual(position(orders(owner).getFirst()), a, "fresh review used another furnace");
            assertPaid(helper, owner, 1);
        });
    }

    private static BlockPos position(net.minecraft.nbt.CompoundTag order) {
        return BlockPos.of(order.getList("Stations", Tag.TAG_COMPOUND).getCompound(0).getLong("Pos"));
    }

    private static void assertAvailable(GameTestHelper helper, ServerPlayer player, boolean available) {
        var browse = CraftingSessions.captureBrowsing(player);
        boolean enabled = (browse.snapshot().furnaceMask() & FURNACE.bit()) != 0;
        boolean busy = (browse.unavailableMask() & FURNACE.bit()) != 0;
        helper.assertTrue(enabled == available && busy != available,
                "preview capability and unavailable hint disagree, expected available=" + available);
    }

    private static void assertPaid(GameTestHelper helper, ServerPlayer player, int paid) {
        var inventory = player.getInventory();
        helper.assertValueEqual(inventory.countItem(Items.COBBLESTONE), 3 - paid, "wrong stone input debit");
        helper.assertValueEqual(inventory.countItem(Items.COAL), 3 - paid, "fuel crossed order boundaries");
        helper.assertValueEqual(inventory.countItem(Items.STONE), 0, "timed delivery became instant");
    }

    private static SearchBudget budget() {
        return new SearchBudget(() -> 0, 8_000_000L, SearchBudget.MAX_STATES);
    }

    private static CraftingResultCode create(ServerPlayer player) {
        return CraftingService.create(player, STONE, false, budget()).code();
    }

    private static CraftingService.Draft preview(ServerPlayer player) {
        var result = CraftingService.preview(player, STONE, "", null, -1, budget(), null);
        if (result.token().equals(CraftingDetailPayloads.NO_TOKEN))
            throw new AssertionError("Expected a reviewable route, got " + result.view().code());
        return result;
    }

    private static CraftingResultCode confirm(ServerPlayer player, CraftingService.Draft review) {
        return CraftingService.confirm(player, review.token(), null, -1, budget(), null).code();
    }

    private interface Inspection { void run(ServerPlayer owner, ServerPlayer other, BlockPos a, BlockPos b); }

    // 只在同一次同步调用内改规则，用真实扫描顺序确定 A 和 B。清理先恢复原值，不跨 tick 留配置。
    // Change the rule only for this synchronous call. Name A and B by actual scan order and restore the setting before returning.
    private static void withFurnaces(GameTestHelper helper, Inspection checks) {
        var compression = compression();
        var previous = compression.getRaw();
        var owner = PlanningTestSupport.player(helper);
        var other = PlanningTestSupport.player(helper);
        var left = new BlockPos(1, 2, 1);
        var right = new BlockPos(2, 2, 1);
        try {
            compression.set(false);
            helper.setBlock(left, Blocks.FURNACE);
            helper.setBlock(right, Blocks.FURNACE);
            for (var player : List.of(owner, other)) {
                player.getInventory().setItem(0, new ItemStack(Items.COBBLESTONE, 3));
                player.getInventory().setItem(1, new ItemStack(Items.COAL, 3));
            }
            var peers = EnvironmentSnapshotService.fresh(owner).workstations().stream()
                    .filter(station -> station.capability() == FURNACE).toList();
            helper.assertValueEqual(peers.size(), 2, "test requires exactly two authorized furnaces");
            checks.run(owner, other, peers.getFirst().position(), peers.getLast().position());
        } finally {
            compression.set(previous);
            cleanup(owner);
            cleanup(other);
            helper.setBlock(left, Blocks.AIR);
            helper.setBlock(right, Blocks.AIR);
        }
        helper.succeed();
    }
}
