package org.craftablemc.craftable.execution;

import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.network.connection.ConnectionType;
import org.craftablemc.craftable.Craftable;
import org.craftablemc.craftable.api.CraftingResultCode;
import org.craftablemc.craftable.environment.EnvironmentSnapshotService;
import org.craftablemc.craftable.network.CraftingDetailPayloads;
import org.craftablemc.craftable.planner.CraftPlan;
import org.craftablemc.craftable.planner.CraftRequest;
import org.craftablemc.craftable.planner.CraftSearch;
import org.craftablemc.craftable.planner.SearchBudget;
import org.craftablemc.craftable.recipe.CraftingRecipes;

import static org.craftablemc.craftable.planner.CraftRequest.InputKey.fuel;

/** 只用实际收支或服务端复验区分指定燃料和自动路线，预览中的图标不能证明正确扣料。
 * Check the server and actual debits. A preview icon alone cannot prove which fuel was paid. */
@GameTestHolder(Craftable.MOD_ID)
@PrefixGameTestTemplate(false)
public final class FuelSelectionGameTests {
    private static final String EMPTY = "bastion/mobs/empty";
    private static final ResourceLocation IRON = id("iron_ingot_from_smelting_raw_iron");
    private static final BlockPos STATION = new BlockPos(2, 1, 1);
    private static final BlockPos TABLE = new BlockPos(1, 1, 1);

    private static ResourceLocation id(String name) { return ResourceLocation.withDefaultNamespace(name); }

    private static CraftRequest selected(ResourceLocation recipe, String item) {
        return new CraftRequest(recipe, 1, false, false, CraftRequest.PartialPolicy.EXPLICIT_SAFE,
                Map.of(), Map.of(fuel("0", recipe), id(item)));
    }

    private static SearchBudget budget() {
        return new SearchBudget(() -> 0, 8_000_000L, SearchBudget.MAX_STATES);
    }

    // 库存不变，只换指定。缺圆石时也要让本地草稿和联机回包分清可用的煤与缺少的木板。
    // With no cobblestone, changing only the pin must distinguish available coal from missing planks on both paths.
    @GameTest(templateNamespace = "minecraft", template = EMPTY, batch = "fuel_selection")
    public static void fuelPreviewSurvivesTheWireWithoutBecomingACost(GameTestHelper helper) {
        var player = PlanningTestSupport.player(helper);
        var buffer = new RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), player.registryAccess(), ConnectionType.OTHER);
        try {
            helper.setBlock(STATION, Blocks.FURNACE);
            player.getInventory().setItem(0, new ItemStack(Items.COAL));
            var stone = id("stone");
            for (var request : java.util.List.of(CraftRequest.one(stone), selected(stone, "oak_planks"))) {
                var draft = CraftingService.preview(player, request, "", null, -1, budget(), null);
                var codec = CraftingDetailPayloads.PreviewResponse.CODEC;
                codec.encode(buffer, new CraftingDetailPayloads.PreviewResponse(0, 1, draft));
                var remote = codec.decode(buffer).draft();
                for (var response : java.util.List.of(CraftingDetailPayloads.boundedLocal(draft, player.registryAccess()), remote)) {
                    var view = response.view();
                    helper.assertTrue(response.token().equals(CraftingDetailPayloads.NO_TOKEN)
                            && view.code() == CraftingResultCode.MISSING_INGREDIENTS && view.missing().size() == 1
                            && view.missing().getFirst().count() == 1 && view.consumed().isEmpty()
                            && view.operations().isEmpty() && view.primary().isEmpty() && view.surplus().isEmpty(),
                            "Fuel preview changed the shortage, settlement or authority");
                    var fuel = view.nodes().stream().filter(n -> n.path().equals("0")).findFirst().orElseThrow().fuel();
                    helper.assertTrue(fuel != null && (request.inputs().isEmpty()
                            ? fuel.stock().size() == 1 && ItemStack.matches(fuel.stock().getFirst(), new ItemStack(Items.COAL))
                                    && fuel.shortage().isEmpty()
                            : fuel.stock().isEmpty() && ItemStack.matches(fuel.shortage(), new ItemStack(Items.OAK_PLANKS))),
                            "Fuel stock or shortage lost for " + request);
                }
            }
            helper.assertValueEqual(player.getInventory().countItem(Items.COAL), 1, "Explanatory coal was debited");
        } finally {
            buffer.release();
            helper.setBlock(STATION, Blocks.AIR);
            PlanningTestSupport.remove(player);
        }
        helper.succeed();
    }

    @GameTest(templateNamespace = "minecraft", template = EMPTY, batch = "fuel_selection")
    public static void confirmationMustRecheckFuelAndRejectSubstitutes(GameTestHelper helper) {
        var player = PlanningTestSupport.player(helper);
        var inventory = player.getInventory();
        try {
            helper.setBlock(STATION, Blocks.FURNACE);
            inventory.setItem(0, new ItemStack(Items.RAW_IRON, 4));
            inventory.setItem(1, new ItemStack(Items.COAL));
            inventory.setItem(2, new ItemStack(Items.OAK_PLANKS, 3));
            var coal = selected(IRON, "coal");
            var review = CraftingService.preview(player, coal, "", null, -1, budget(), null);
            helper.assertFalse(review.token().equals(CraftingDetailPayloads.NO_TOKEN), "selected fuel was not reviewed");
            helper.assertValueEqual(PlanningTestSupport.count(review.view().consumed(), Items.COAL), 1, "coal pin lost before review");
            inventory.setItem(1, ItemStack.EMPTY);
            helper.assertValueEqual(CraftingService.confirm(player, review.token(), null, -1, budget(), null).code(),
                    CraftingResultCode.ENVIRONMENT_CHANGED, "changed fuel did not invalidate review");
            helper.assertValueEqual(CraftingService.create(player, coal, false, budget()).code(),
                    CraftingResultCode.MISSING_FUEL, "unavailable selected coal silently switched to planks");
            helper.assertValueEqual(inventory.countItem(Items.RAW_IRON), 4, "rejection consumed ore");
            helper.assertValueEqual(inventory.countItem(Items.OAK_PLANKS), 3, "rejection consumed alternate fuel");

            inventory.setItem(1, new ItemStack(Items.COAL));
            var fresh = CraftingService.preview(player, coal, "", null, -1, budget(), null);
            helper.assertValueEqual(CraftingService.confirm(player, fresh.token(), null, -1, budget(), null).code(),
                    CraftingResultCode.CREATED, "new review failed after replenishing coal");
            helper.assertValueEqual(inventory.countItem(Items.COAL), 0, "confirmed coal pin not debited");
            helper.assertValueEqual(inventory.countItem(Items.OAK_PLANKS), 3, "coal pin consumed planks");

            inventory.setItem(inventory.getFreeSlot(), new ItemStack(Items.COAL));
            inventory.setItem(2, new ItemStack(Items.OAK_PLANKS));
            var one = selected(IRON, "oak_planks");
            helper.assertValueEqual(CraftingService.preview(player, one, "", null, -1, budget(), null).view().code(),
                    CraftingResultCode.CREATED, "one plank did not support one smelt");
            helper.assertValueEqual(CraftingService.create(player, one.withBatches(2), false, budget()).code(),
                    CraftingResultCode.MISSING_FUEL, "larger quantity silently mixed coal into the pinned plank budget");
            helper.assertValueEqual(inventory.countItem(Items.RAW_IRON), 3, "failed larger quantity partially debited ore");
            inventory.setItem(2, new ItemStack(Items.OAK_PLANKS, 3));
            var planks = one.withBatches(3);
            var created = CraftingService.create(player, planks, false, budget());
            helper.assertValueEqual(created.code(), CraftingResultCode.CREATED, "three selected smelts failed");
            helper.assertValueEqual(inventory.countItem(Items.OAK_PLANKS), 1, "three smelts must share heat from two planks");
            helper.assertValueEqual(inventory.countItem(Items.COAL), 1, "batch consumed unselected coal");
            helper.assertValueEqual(inventory.countItem(Items.IRON_INGOT), 4, "wrong cumulative delivery");

            // 即使求解器返回一份真正可执行的计划，按另一份燃料约束复核也必须拒绝。
            // A physically valid plan still fails live replay under a different selector.
            var prepared = CraftingService.prepare(player, planks, EnvironmentSnapshotService.fresh(player), budget());
            helper.assertTrue(prepared.recipes().validate(created.plan(), planks), "positive live replay failed");
            helper.assertFalse(prepared.recipes().validate(created.plan(), coal.withBatches(3)), "replay ignored selected item");
        } finally {
            helper.setBlock(STATION, Blocks.AIR);
            PlanningTestSupport.remove(player);
        }
        helper.succeed();
    }

    @GameTest(templateNamespace = "minecraft", template = EMPTY, batch = "fuel_selection")
    public static void siblingSmeltsKeepTheirOwnFuelEvenUnderOneRecipe(GameTestHelper helper) {
        var player = PlanningTestSupport.player(helper);
        var inventory = player.getInventory();
        try {
            helper.setBlock(STATION, Blocks.FURNACE);
            helper.setBlock(TABLE, Blocks.CRAFTING_TABLE);
            inventory.setItem(0, new ItemStack(Items.RAW_IRON, 2));
            inventory.setItem(1, new ItemStack(Items.COAL));
            inventory.setItem(2, new ItemStack(Items.OAK_PLANKS));
            var sword = id("iron_sword");
            var demand = new CraftingRecipes(player, true).find(sword).requirements().stream()
                    .filter(r -> r.ingredient().test(new ItemStack(Items.IRON_INGOT))).map(r -> "0." + r.slot()).toList();
            var first = demand.getFirst();
            var second = demand.getLast();
            var request = new CraftRequest(sword, 1, false, false, CraftRequest.PartialPolicy.EXPLICIT_SAFE,
                    Map.of(first, IRON, second, IRON), Map.of(fuel(first, IRON), id("stick"), fuel(second, IRON), id("oak_planks")));
            // 留一根木棍给剑柄。炉子不能把同一根木棍算第二次，也不能临时换烧煤。
            // A single stick cannot pay for both the blade and the handle. Extra coal cannot rescue the pinned step.
            inventory.setItem(3, new ItemStack(Items.STICK));
            helper.assertTrue(CraftingService.create(player, request, false, budget()).plan() == null, "double-spent stick produced a sword");
            helper.assertValueEqual(inventory.countItem(Items.STICK), 1, "failed reservation consumed the stick");
            inventory.setItem(3, new ItemStack(Items.STICK, 3));
            var result = CraftingService.create(player, request, false, budget());
            helper.assertValueEqual(result.code(), CraftingResultCode.CREATED, "two fuel choices on the same recipe failed");
            for (var path : demand) {
                var step = result.plan().steps().stream().filter(s -> s.path().equals(path)).findFirst().orElseThrow();
                var expected = first.equals(path) ? Items.STICK : Items.OAK_PLANKS;
                helper.assertTrue(step.inputs().size() > 1 && step.inputs().stream().skip(1).allMatch(stack -> stack.is(expected)),
                        "fuel crossed sibling path " + path);
            }
            helper.assertValueEqual(inventory.countItem(Items.IRON_SWORD), 1, "no sword delivery");
            helper.assertValueEqual(inventory.countItem(Items.COAL), 1, "unselected fuel consumed");
            helper.assertValueEqual(inventory.countItem(Items.OAK_PLANKS), 0, "plank pin ignored");
        } finally {
            helper.setBlock(STATION, Blocks.AIR);
            helper.setBlock(TABLE, Blocks.AIR);
            PlanningTestSupport.remove(player);
        }
        helper.succeed();
    }

    @GameTest(templateNamespace = "minecraft", template = EMPTY, batch = "fuel_selection")
    public static void partialPreparationHonorsPinsAcrossReadOnlyAndExplicitReview(GameTestHelper helper) {
        var player = PlanningTestSupport.player(helper);
        var inventory = player.getInventory();
        try {
            helper.setBlock(STATION, Blocks.FURNACE);
            inventory.setItem(0, new ItemStack(Items.RAW_IRON));
            inventory.setItem(1, new ItemStack(Items.COAL));
            inventory.setItem(2, new ItemStack(Items.OAK_PLANKS));
            var root = id("flint_and_steel");
            var iron = new CraftingRecipes(player, false).find(root).requirements().stream()
                    .filter(r -> r.ingredient().test(new ItemStack(Items.IRON_INGOT))).findFirst().orElseThrow();
            var path = "0." + iron.slot();
            var key = fuel(path, IRON);
            var request = new CraftRequest(root, 1, false, false, CraftRequest.PartialPolicy.EXPLICIT_SAFE,
                    Map.of(path, IRON), Map.of(key, id("oak_planks")));
            // 缺打火石时只能先炼铁。库存不变，改选燃料后旧诊断不能沿用到本次审阅。
            // With no flint only the ingot can be prepared. Same inventory, different fuel means different evidence.
            var diagnostic = CraftingService.preview(player, request, "", null, -1, budget(), null);
            helper.assertValueEqual(diagnostic.token(), CraftingDetailPayloads.NO_TOKEN, "diagnostics authorized preparation");
            helper.assertValueEqual(PlanningTestSupport.count(diagnostic.view().consumed(), Items.OAK_PLANKS), 1,
                    "read-only preparation ignored planks");
            var coal = new CraftRequest(root, 1, false, false, request.policy(),
                    request.selections(), Map.of(key, id("coal")));
            var review = CraftingService.preview(player, coal.withPartial(true), "", null, -1, budget(), null);
            helper.assertValueEqual(PlanningTestSupport.count(review.view().consumed(), Items.COAL), 1,
                    "preparation reused plank cost after switching to coal");
            helper.assertValueEqual(CraftingService.confirm(player, review.token(), null, -1, budget(), null).code(),
                    CraftingResultCode.PARTIAL_CREATED, "explicit fuel-bound preparation failed");
            helper.assertValueEqual(inventory.countItem(Items.IRON_INGOT), 1, "partial delivery mismatch");
            helper.assertValueEqual(inventory.countItem(Items.COAL), 0, "partial order did not use selected coal");
            helper.assertValueEqual(inventory.countItem(Items.OAK_PLANKS), 1, "partial order consumed unselected planks");
        } finally {
            helper.setBlock(STATION, Blocks.AIR);
            PlanningTestSupport.remove(player);
        }
        helper.succeed();
    }

    @GameTest(templateNamespace = "minecraft", template = EMPTY, batch = "fuel_selection")
    public static void collectionCannotBypassFuelThroughContainerSlot(GameTestHelper helper) {
        var player = PlanningTestSupport.player(helper);
        var inventory = player.getInventory();
        try {
            helper.setBlock(STATION, Blocks.FURNACE);
            inventory.setItem(0, new ItemStack(Items.WET_SPONGE, 3));
            inventory.setItem(1, new ItemStack(Items.LAVA_BUCKET));
            inventory.setItem(2, new ItemStack(Items.COAL));
            var collection = CraftingRecipes.DRY_SPONGE_WITH_WATER;
            var coal = selected(collection, "coal");
            helper.assertTrue(CraftingService.create(player, coal, false, budget()).plan() == null,
                    "lava collector bypassed coal selection without an empty bucket");
            inventory.setItem(3, new ItemStack(Items.BUCKET, 2));
            helper.assertValueEqual(CraftingService.create(player, coal, false, budget()).code(), CraftingResultCode.CREATED,
                    "coal and an empty bucket failed");
            helper.assertValueEqual(inventory.countItem(Items.COAL), 0, "collection did not use selected coal");
            helper.assertValueEqual(inventory.countItem(Items.LAVA_BUCKET), 1, "collector burned unselected lava");
            helper.assertValueEqual(inventory.countItem(Items.BUCKET), 1, "collector did not pay one empty bucket");
            var lava = selected(collection, "lava_bucket").withBatches(2);
            helper.assertValueEqual(CraftingService.create(player, lava, false, budget()).code(), CraftingResultCode.CREATED,
                    "one lava bucket and one empty bucket should support two collections");
            helper.assertValueEqual(inventory.countItem(Items.WATER_BUCKET), 3, "water bucket receipt mismatch");
            helper.assertValueEqual(inventory.countItem(Items.SPONGE), 3, "sponge receipt mismatch");
            helper.assertValueEqual(inventory.countItem(Items.BUCKET) + inventory.countItem(Items.LAVA_BUCKET), 0,
                    "collection double-returned a bucket or duplicated heat");
        } finally {
            helper.setBlock(STATION, Blocks.AIR);
            PlanningTestSupport.remove(player);
        }
        helper.succeed();
    }

    @GameTest(templateNamespace = "minecraft", template = EMPTY, batch = "fuel_selection")
    public static void invalidOrSkippedFuelPathsCannotAcquireWitnessAuthority(GameTestHelper helper) {
        var player = PlanningTestSupport.player(helper);
        var inventory = player.getInventory();
        try {
            helper.setBlock(STATION, Blocks.FURNACE);
            inventory.setItem(0, new ItemStack(Items.RAW_IRON));
            inventory.setItem(1, new ItemStack(Items.COAL));
            for (var fuel : java.util.List.of("dirt", "nonexistent_fuel")) {
                var result = CraftingService.create(player, selected(IRON, fuel), false, budget());
                helper.assertValueEqual(result.code(), CraftingResultCode.UNSUPPORTED_RECIPE, "invalid item accepted " + fuel);
            }
            helper.assertValueEqual(inventory.countItem(Items.COAL), 1, "invalid choice consumed stock");
            helper.setBlock(STATION, Blocks.CAMPFIRE);
            inventory.setItem(2, new ItemStack(Items.BEEF));
            var campfire = selected(id("cooked_beef_from_campfire_cooking"), "coal");
            helper.assertValueEqual(CraftingService.create(player, campfire, false, budget()).code(),
                    CraftingResultCode.UNSUPPORTED_RECIPE, "campfire accepted a fake fuel slot");
            helper.assertValueEqual(inventory.countItem(Items.BEEF), 1, "invalid campfire selector debited food");
            helper.setBlock(STATION, Blocks.FURNACE);
            inventory.clearContent();
            inventory.setItem(0, new ItemStack(Items.IRON_INGOT, 2));
            var root = id("heavy_weighted_pressure_plate");
            var route = Map.of("0.0", IRON);
            var request = new CraftRequest(root, 1, false, false, CraftRequest.PartialPolicy.EXPLICIT_SAFE,
                    route, Map.of(fuel("0.0", IRON), id("coal")));
            var stale = new CraftRequest(root, 1, false, false, request.policy(),
                    Map.of("0.8", IRON), Map.of(fuel("0.8", IRON), id("coal")));
            helper.assertValueEqual(CraftingService.create(player, stale, false, budget()).code(),
                    CraftingResultCode.UNSUPPORTED_RECIPE, "nonexistent branch was accepted with enough stock");
            // 现货可以跳过炉子。合法的原版网格见证仍不能代替服务端验证投入路径。
            // Stock skips the furnace. A valid grid witness still cannot replace authority over the input path.
            var snapshot = CraftingSessions.refreshBrowsing(player);
            var catalog = new CraftingRecipes(player, false);
            var plan = new CraftSearch(catalog, CraftRequest.one(root), snapshot.sources(), budget(),
                    SearchBudget.DEFAULT_MAX_STEPS, p -> null).run().plan().orElseThrow();
            var witness = CraftPlan.Witness.from(plan, snapshot);
            var ordinary = CraftingService.preview(player, CraftRequest.one(root), "", witness, 110, budget(), null);
            helper.assertFalse(ordinary.token().equals(CraftingDetailPayloads.NO_TOKEN), "control witness failed");
            var rejected = CraftingService.preview(player, request, "", witness, 111, budget(), null);
            helper.assertValueEqual(rejected.token(), CraftingDetailPayloads.NO_TOKEN, "witness bypassed explicit fuel path");
            helper.assertValueEqual(CraftingService.create(player, request, false, budget()).code(),
                    CraftingResultCode.CREATED, "valid skipped step demanded fuel");
            helper.assertValueEqual(inventory.countItem(Items.HEAVY_WEIGHTED_PRESSURE_PLATE), 1, "skipped step delivery mismatch");
        } finally {
            helper.setBlock(STATION, Blocks.AIR);
            PlanningTestSupport.remove(player);
        }
        helper.succeed();
    }
}
