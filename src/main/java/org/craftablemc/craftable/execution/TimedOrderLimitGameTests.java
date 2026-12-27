package org.craftablemc.craftable.execution;

import static org.craftablemc.craftable.execution.FurnaceJobTestSupport.*;
import static org.craftablemc.craftable.network.CraftingDetailPayloads.NO_TOKEN;
import static org.craftablemc.craftable.workstation.WorkstationCapability.FURNACE;

import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.common.ModConfigSpec;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.craftablemc.craftable.Craftable;
import org.craftablemc.craftable.api.CraftingResultCode;
import org.craftablemc.craftable.planner.CraftRequest;
import org.craftablemc.craftable.planner.SearchBudget;
import org.craftablemc.craftable.recipe.CraftingRecipes;

/** 两台炉子保证抢到最后一个名额后仍有空炉，因而不能靠“工位忙”通过拒绝测试。
 * Two furnaces leave a free station after the last admission. A busy-station rejection cannot satisfy these tests. */
@GameTestHolder(Craftable.MOD_ID)
@PrefixGameTestTemplate(false)
public final class TimedOrderLimitGameTests {
    private static final String EMPTY = "bastion/mobs/empty";
    private static final CraftRequest STONE = CraftRequest.one(id("stone"));
    private static final ResourceLocation SMELT = id("iron_ingot_from_smelting_raw_iron");

    private TimedOrderLimitGameTests() {}

    @GameTest(templateNamespace = "minecraft", template = EMPTY, batch = "personal_order_capacity")
    public static void eighthOrderBlocksOnlyItsOwnerUntilSettlement(GameTestHelper helper) {
        withPending(helper, 7, 7, (player, peer, compression) -> {
            helper.assertTrue(FurnaceJobs.orderLimit(player) == null, "seventh order exhausted the quota");
            var first = review(player, STONE);
            helper.assertTrue(first.timedOrder() && !NO_TOKEN.equals(first.token()), "eighth order not reviewable");
            helper.assertValueEqual(confirm(player, first), CraftingResultCode.FURNACE_QUEUED, "eighth order rejected");
            assertFull(helper, player, CraftingResultCode.FURNACE_ORDER_LIMIT, 2);
            helper.assertTrue(!NO_TOKEN.equals(review(peer, STONE).token()), "personal limit leaked to another player");

            releasePending(player);
            helper.assertTrue(FurnaceJobs.orderLimit(player) == null, "personal quota stayed full after release");
            helper.assertValueEqual(confirm(player, review(player, STONE)), CraftingResultCode.FURNACE_QUEUED, "released slot unusable");
            helper.assertValueEqual(orders(player).size(), 8, "personal admission replaced a paid job");
            assertStock(helper, player, 1);
        });
    }

    @GameTest(templateNamespace = "minecraft", template = EMPTY, batch = "server_order_capacity")
    public static void anotherPlayerClaimsLastSlotAfterReview(GameTestHelper helper) {
        withPending(helper, 0, 63, (player, peer, compression) -> {
            var reviewed = review(player, STONE);
            helper.assertTrue(!NO_TOKEN.equals(reviewed.token()), "review at 63 should succeed");
            helper.assertValueEqual(create(peer), CraftingResultCode.FURNACE_QUEUED, "review reserved the final slot");
            helper.assertValueEqual(confirm(player, reviewed), CraftingResultCode.FURNACE_SERVER_LIMIT, "stale review bypassed server limit");
            helper.assertValueEqual(confirm(player, reviewed), CraftingResultCode.CONFIRMATION_EXPIRED, "failed confirmation replayed");
            assertFull(helper, player, CraftingResultCode.FURNACE_SERVER_LIMIT, 3);
            helper.assertTrue(orders(player).isEmpty(), "losing review acquired a paid order");
            assertStock(helper, peer, 2);

            releasePending(player);
            helper.assertTrue(FurnaceJobs.orderLimit(player) == null, "server quota stayed full after release");
            helper.assertValueEqual(confirm(player, review(player, STONE)), CraftingResultCode.FURNACE_QUEUED, "64th order not restored");
            helper.assertValueEqual(orders(player).size(), 1, "winner did not receive a distinct order");
            helper.assertValueEqual(orders(peer).size(), 1, "another player's order was displaced");
            assertStock(helper, player, 2);
        });
    }

    @GameTest(templateNamespace = "minecraft", template = EMPTY, batch = "order_capacity_scope")
    public static void quotaFollowsActualWorkRatherThanTheTargetOrMissingRoute(GameTestHelper helper) {
        withPending(helper, 8, 8, (player, peer, compression) -> {
            var inventory = player.getInventory();
            var unknown = CraftingService.preview(player, STONE, "", null, -1, new SearchBudget(() -> 0L, 1, 1), null);
            helper.assertValueEqual(unknown.view().code(), CraftingResultCode.SEARCH_BUDGET_EXCEEDED, "quota masked an unknown route");
            helper.assertValueEqual(unknown.token(), NO_TOKEN, "incomplete search authorized work");
            inventory.setItem(1, ItemStack.EMPTY);
            helper.assertValueEqual(review(player, STONE).view().code(), CraftingResultCode.MISSING_FUEL, "quota masked missing fuel");

            // 只缺燧石时准备的是铁锭，必须开单。缺铁时，图上的熔炼只是建议，实际只能先做木棍。
            // Without flint the preparation smelts iron. Without iron the diagram may show smelting but only sticks are prepared.
            for (var who : List.of(player, peer)) {
                who.getInventory().clearContent();
                who.getInventory().setItem(0, new ItemStack(Items.RAW_IRON));
                who.getInventory().setItem(1, new ItemStack(Items.COAL));
            }
            var prepareIron = prepareWithSmelting(player, "flint_and_steel", CraftRequest.PartialPolicy.CONFIRM);
            var iron = review(player, prepareIron);
            helper.assertTrue(iron.timedOrder() && NO_TOKEN.equals(iron.token())
                    && iron.view().operations().stream().anyMatch(op -> SMELT.equals(op.recipe())), "timed preparation lost its work");
            helper.assertValueEqual(iron.view().code(), CraftingResultCode.FURNACE_ORDER_LIMIT, "timed preparation escaped quota");
            // 快捷部分准备会在进入事务前决定是否弹出确认。只改变名额，验证该提前返回也检查开单限制。
            // The shortcut can ask for confirmation before reaching the transaction. Only the full owner should be denied.
            helper.assertValueEqual(CraftingService.create(peer, prepareIron, false, budget()).code(),
                    CraftingResultCode.CONFIRMATION_REQUIRED, "the control did not require confirmation");
            helper.assertValueEqual(CraftingService.create(player, prepareIron, false, budget()).code(),
                    CraftingResultCode.FURNACE_ORDER_LIMIT, "full quota prompted confirmation for a timed preparation");
            helper.assertValueEqual(inventory.countItem(Items.RAW_IRON), 1, "blocked preparation debited raw iron");
            helper.assertValueEqual(inventory.countItem(Items.COAL), 1, "blocked preparation debited coal");
            helper.assertValueEqual(inventory.countItem(Items.IRON_INGOT), 0, "blocked preparation delivered iron");
            inventory.clearContent();
            inventory.setItem(0, new ItemStack(Items.OAK_LOG));
            var sticks = review(player, prepareWithSmelting(player, "iron_pickaxe", CraftRequest.PartialPolicy.EXPLICIT_SAFE));
            helper.assertTrue(!sticks.timedOrder() && sticks.view().nodes().stream().anyMatch(n -> n.explanation() && n.recipes().contains(SMELT)),
                    "partial preparation confused a missing smelt with paid work");
            helper.assertValueEqual(confirm(player, sticks), CraftingResultCode.PARTIAL_CREATED, "immediate preparation blocked");
            helper.assertValueEqual(inventory.countItem(Items.STICK), 4, "wrong preparation delivery");
            helper.assertValueEqual(inventory.countItem(Items.OAK_LOG), 0, "free sticks");

            inventory.clearContent();
            inventory.setItem(0, new ItemStack(Items.OAK_LOG));
            var planks = review(player, CraftRequest.one(id("oak_planks")));
            helper.assertValueEqual(confirm(player, planks), CraftingResultCode.CREATED, "ordinary crafting blocked");
            helper.assertValueEqual(inventory.countItem(Items.OAK_PLANKS), 4, "planks not delivered");
            compression.set(true);
            inventory.clearContent();
            inventory.setItem(0, new ItemStack(Items.COBBLESTONE));
            inventory.setItem(1, new ItemStack(Items.COAL));
            var compressed = review(player, STONE);
            helper.assertTrue(!compressed.timedOrder(), "compressed route requires a job");
            helper.assertValueEqual(confirm(player, compressed), CraftingResultCode.CREATED, "compressed smelt blocked");
            helper.assertValueEqual(inventory.countItem(Items.STONE), 1, "compressed smelt not delivered");
            helper.assertValueEqual(inventory.countItem(Items.COAL), 0, "compressed smelt did not pay fuel");
            helper.assertValueEqual(orders(player).size(), 8, "instant work altered pending orders");
        });
    }

    private static CraftRequest prepareWithSmelting(ServerPlayer player, String target, CraftRequest.PartialPolicy policy) {
        var requests = new HashMap<String, ResourceLocation>();
        var recipe = new CraftingRecipes(player, true).find(id(target));
        for (var demand : recipe.requirements())
            if (demand.ingredient().test(new ItemStack(Items.IRON_INGOT))) requests.put("0." + demand.slot(), SMELT);
        return new CraftRequest(recipe.id(), 1, true, false, policy, requests);
    }

    private static void assertFull(GameTestHelper helper, ServerPlayer player, CraftingResultCode reason, int remaining) {
        helper.assertValueEqual(FurnaceJobs.orderLimit(player), reason, "wrong quota owner");
        var capture = CraftingSessions.captureBrowsing(player);
        helper.assertTrue((capture.snapshot().furnaceMask() & FURNACE.bit()) != 0
                && (capture.unavailableMask() & FURNACE.bit()) == 0, "quota made the free furnace disappear");
        var blocked = review(player, STONE);
        helper.assertValueEqual(blocked.view().code(), reason, "review misreported quota");
        helper.assertValueEqual(blocked.token(), NO_TOKEN, "full quota issued execution authority");
        helper.assertTrue(blocked.timedOrder() && !blocked.view().nodes().isEmpty() && !blocked.view().operations().isEmpty()
                && PlanningTestSupport.count(blocked.view().consumed(), Items.COBBLESTONE) == 1
                && PlanningTestSupport.count(blocked.view().consumed(), Items.COAL) == 1, "full quota erased the plan or bill");
        helper.assertValueEqual(create(player), reason, "shortcut did not use the same quota");
        assertStock(helper, player, remaining);
    }

    private static void assertStock(GameTestHelper helper, ServerPlayer player, int remaining) {
        var inventory = player.getInventory();
        helper.assertValueEqual(inventory.countItem(Items.COBBLESTONE), remaining, "unexpected input debit");
        helper.assertValueEqual(inventory.countItem(Items.COAL), remaining, "unexpected fuel debit");
        helper.assertValueEqual(inventory.countItem(Items.STONE), 0, "unpaid or early output");
    }

    private static ResourceLocation id(String name) { return ResourceLocation.withDefaultNamespace(name); }
    private static SearchBudget budget() { return new SearchBudget(() -> 0, 8_000_000L, SearchBudget.MAX_STATES); }
    private static CraftingService.Draft review(ServerPlayer player, CraftRequest request) {
        return CraftingService.preview(player, request, "", null, -1, budget(), null);
    }
    private static CraftingResultCode confirm(ServerPlayer player, CraftingService.Draft draft) {
        return CraftingService.confirm(player, draft.token(), null, -1, budget(), null).code();
    }
    private static CraftingResultCode create(ServerPlayer player) {
        return CraftingService.create(player, STONE, false, budget()).code();
    }

    private interface Exercise { void run(ServerPlayer player, ServerPlayer peer, ModConfigSpec.BooleanValue compression); }

    // 借用一张合法存档构造待领和待退记录，只在这次同步调用内填满或释放名额，真实订单仍走审阅和提交。
    // Fill and release pending deliveries and refunds from a valid save within one synchronous call. New orders use real admission.
    private static void withPending(GameTestHelper helper, int personal, int total, Exercise exercise) {
        var compression = compression();
        var previous = compression.getRaw();
        var player = PlanningTestSupport.player(helper);
        var peer = PlanningTestSupport.player(helper);
        var initial = serialized(player);
        var a = helper.absolutePos(new BlockPos(1, 2, 1));
        var b = helper.absolutePos(new BlockPos(2, 2, 1));
        var table = helper.absolutePos(new BlockPos(1, 2, 2));
        try {
            compression.set(false);
            var level = helper.getLevel();
            level.setBlockAndUpdate(a, Blocks.FURNACE.defaultBlockState());
            level.setBlockAndUpdate(b, Blocks.FURNACE.defaultBlockState());
            level.setBlockAndUpdate(table, Blocks.CRAFTING_TABLE.defaultBlockState());
            var work = List.of(new FurnaceJobs.Work(a, FURNACE, 5));
            helper.assertTrue(FurnaceJobs.start(player, work, List.of(new ItemStack(Items.COBBLESTONE)),
                    List.of(new ItemStack(Items.STONE)), List.of(), List.of()), "pending setup failed");
            var template = job(player);
            var data = serialized(player);
            var jobs = data.getList("Jobs", Tag.TAG_COMPOUND);
            jobs.clear();
            for (int i = 0; i < total; i++) {
                var record = template.copy();
                record.putUUID("Id", UUID.randomUUID());
                record.putUUID("Owner", i < personal ? player.getUUID() : UUID.randomUUID());
                if (i % 2 == 0) record.putInt("Elapsed", 5);
                else record.putBoolean("Refund", true);
                jobs.add(record);
            }
            reload(player, data);
            for (var who : List.of(player, peer)) {
                who.getInventory().setItem(0, new ItemStack(Items.COBBLESTONE, 3));
                who.getInventory().setItem(1, new ItemStack(Items.COAL, 3));
            }
            exercise.run(player, peer, compression);
        } finally {
            compression.set(previous);
            reload(player, initial);
            cleanup(player, a, b, table);
            cleanup(peer);
        }
        helper.succeed();
    }

    private static void releasePending(ServerPlayer player) {
        var data = serialized(player);
        var jobs = data.getList("Jobs", Tag.TAG_COMPOUND);
        var refund = jobs.stream().map(net.minecraft.nbt.CompoundTag.class::cast)
                .filter(order -> order.getBoolean("Refund")).findFirst().orElseThrow();
        jobs.remove(refund);
        reload(player, data);
    }
}
