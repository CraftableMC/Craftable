package org.craftablemc.craftable.execution;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.NonNullList;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.craftablemc.craftable.Craftable;
import org.craftablemc.craftable.api.CraftingResultCode;
import org.craftablemc.craftable.planner.CraftPlan;
import org.craftablemc.craftable.planner.CraftRequest;
import org.craftablemc.craftable.planner.CraftSearch;
import org.craftablemc.craftable.planner.SearchBudget;
import org.craftablemc.craftable.recipe.CraftingRecipes;

/** 在真实配方和背包上验证先付种子、回补、再交付的顺序。循环存在本身不能授予材料。
 * Check funded startup, replenishment, and delivery against real recipes and inventory.
 * The existence of a cycle does not grant materials. */
@GameTestHolder(Craftable.MOD_ID)
@PrefixGameTestTemplate(false)
public final class CyclicProductionGameTests {
    private static final String EMPTY = "bastion/mobs/empty";
    private static final ResourceLocation COARSE_DIRT = ResourceLocation.withDefaultNamespace("coarse_dirt");

    @GameTest(templateNamespace = "minecraft", template = EMPTY)
    public static void coarseDirtLoopCanReplenishSeedsAndDeliverSixDirt(GameTestHelper helper) {
        var player = PlanningTestSupport.player(helper);
        var manager = player.getServer().getRecipeManager();
        var original = List.copyOf(manager.getRecipes());
        var spread = manager.byKey(COARSE_DIRT).orElseThrow();
        var toDirt = restore("cycle_coarse_dirt_to_dirt", Items.DIRT);
        var inventory = player.getInventory();
        try {
            manager.replaceRecipes(List.of(spread, toDirt));
            inventory.setItem(0, new ItemStack(Items.DIRT, 2));
            inventory.setItem(1, new ItemStack(Items.GRAVEL, 4));
            var request = CraftRequest.one(toDirt.id()).withBatches(6);
            var snapshot = CraftingSessions.refreshBrowsing(player);
            var catalog = new CraftingRecipes(player, snapshot.workbench());
            var before = CraftPlan.stackKeys(MainInventoryInsertion.copyMainInventory(inventory));

            // 六次交付需要十个实际操作。九步搜索不得发布完整或部分合成授权。
            // Six deliveries need ten actual operations. Nine steps cannot authorize any execution.
            var limited = new CraftSearch(catalog, request.withPartial(true), snapshot.sources(), logical(), 9, ignored -> null).run();
            helper.assertValueEqual(limited.code(), CraftingResultCode.SEARCH_BUDGET_EXCEEDED, "The cycle bypassed the step limit");
            helper.assertTrue(!limited.completeSearch() && limited.plan().isEmpty(), "An exhausted search published a plan");
            helper.assertValueEqual(CraftPlan.stackKeys(MainInventoryInsertion.copyMainInventory(inventory)), before,
                    "The step-limited read-only search changed the player's inventory");

            var readOnly = new CraftSearch(catalog, request, snapshot.sources(), logical(), 10, ignored -> null).run();
            helper.assertValueEqual(readOnly.code(), CraftingResultCode.CREATED, "The same route should fit exactly ten steps");
            var readOnlyPlan = readOnly.plan().orElseThrow();
            assertReplenishment(helper, readOnlyPlan, COARSE_DIRT, toDirt.id(), 10);
            boolean exportRejected = false;
            try { CraftPlan.Witness.from(readOnlyPlan, snapshot); }
            catch (IllegalArgumentException expected) { exportRejected = true; }
            helper.assertTrue(exportRejected, "The ancestral-repeat route should use server-side planning");

            // 沙砾每轮少两份，初始种子也已经包含在六份可交付泥土中。
            // Each pass spends two gravel; the six deliverable dirt already include the initial seeds.
            var excessive = CraftingService.create(player, request.withBatches(7), false, logical());
            helper.assertValueEqual(excessive.code(), CraftingResultCode.MISSING_INGREDIENTS,
                    "Two spread batches cannot fund seven dirt");
            helper.assertValueEqual(inventory.countItem(Items.DIRT), 2, "Rejected request consumed its seed");
            helper.assertValueEqual(inventory.countItem(Items.GRAVEL), 4, "Rejected request consumed gravel");

            var draft = CraftingService.preview(player, request, "", null, -1, logical(), null);
            helper.assertValueEqual(draft.view().code(), CraftingResultCode.CREATED, "The server could not review the recycle loop");
            helper.assertTrue(!draft.token().equals(new UUID(0, 0)), "The complete review did not issue a token");
            helper.assertValueEqual(draft.view().operations().size(), 10, "The review omitted cycle operations");
            helper.assertValueEqual(PlanningTestSupport.count(draft.view().primary(), Items.DIRT), 6, "Wrong reviewed dirt count");
            helper.assertValueEqual(CraftPlan.stackKeys(MainInventoryInsertion.copyMainInventory(inventory)), before,
                    "Review paid the cycle's materials before confirmation");

            // 加一份沙砾仍能执行同样的路线，但已审阅的来源槽指纹失效。
            // One extra gravel keeps the route feasible while invalidating the reviewed source fingerprint.
            inventory.setItem(1, new ItemStack(Items.GRAVEL, 5));
            var changed = CraftPlan.stackKeys(MainInventoryInsertion.copyMainInventory(inventory));
            var stale = CraftingService.confirm(player, draft.token(), null, -1, logical(), null);
            helper.assertValueEqual(stale.code(), CraftingResultCode.ENVIRONMENT_CHANGED, "The stale review still authorized the loop");
            helper.assertValueEqual(CraftPlan.stackKeys(MainInventoryInsertion.copyMainInventory(inventory)), changed,
                    "Stale confirmation consumed or delivered stock");

            inventory.setItem(1, new ItemStack(Items.GRAVEL, 4));
            var fresh = CraftingService.preview(player, request, "", null, -1, logical(), null);
            helper.assertValueEqual(fresh.view().code(), CraftingResultCode.CREATED, "Restoring the gravel did not allow a new review");
            helper.assertTrue(!fresh.token().equals(draft.token()), "The fresh review reused the stale token");
            var funded = CraftingService.confirm(player, fresh.token(), null, -1, logical(), null);
            helper.assertValueEqual(funded.code(), CraftingResultCode.CREATED, "Stock-funded recycle loop did not commit");
            var plan = funded.plan();
            helper.assertValueEqual(plan.completedBatches(), 6, "The two seed returns counted as deliveries");
            helper.assertValueEqual(PlanningTestSupport.count(plan.primary(), Items.DIRT), 6, "Wrong delivered dirt count");
            assertReplenishment(helper, plan, COARSE_DIRT, toDirt.id(), 10);
            helper.assertValueEqual(inventory.countItem(Items.DIRT), 6, "The transaction did not deliver six dirt");
            helper.assertValueEqual(inventory.countItem(Items.GRAVEL), 0, "The second batch did not pay for gravel");
            helper.assertValueEqual(inventory.countItem(Items.COARSE_DIRT), 0, "Spent intermediate stock was also delivered");
        } finally {
            manager.replaceRecipes(original);
            PlanningTestSupport.remove(player);
        }
        helper.succeed();
    }

    @GameTest(templateNamespace = "minecraft", template = EMPTY)
    public static void repeatedDirtReturnCanPrepareItsMissingInputFromAnAlternativeIngredient(GameTestHelper helper) {
        var player = PlanningTestSupport.player(helper);
        var manager = player.getServer().getRecipeManager();
        var original = List.copyOf(manager.getRecipes());
        var spread = manager.byKey(COARSE_DIRT).orElseThrow();
        var toMud = oneInput("cycle_alternative_to_mud", Items.MUD, Ingredient.of(Items.COARSE_DIRT, Items.AMETHYST_SHARD));
        var toDirt = oneInput("cycle_mud_to_dirt", Items.DIRT, Ingredient.of(Items.MUD));
        var inventory = player.getInventory();
        try {
            manager.replaceRecipes(List.of(spread, toMud, toDirt));
            inventory.setItem(0, new ItemStack(Items.DIRT, 2));
            inventory.setItem(1, new ItemStack(Items.GRAVEL, 4));

            // 再次进入泥土配方时没有现成泥巴。两份回补必须分别从首轮砂土得到泥巴，不能使用不存在的紫晶碎片。
            // Neither re-entry starts with mud. Each seed return must make its mud from the first spread, using no absent amethyst.
            var outcome = CraftingService.create(player, CraftRequest.one(toDirt.id()).withBatches(6), false, logical());
            helper.assertValueEqual(outcome.code(), CraftingResultCode.CREATED, "Repeated return could not prepare its missing input");
            var plan = outcome.plan();
            helper.assertValueEqual(plan.completedBatches(), 6, "Seed returns counted as deliveries");
            helper.assertValueEqual(inventory.countItem(Items.DIRT), 6, "Wrong amount of dirt delivered");
            var steps = plan.steps();
            var seedReturns = assertReplenishment(helper, plan, COARSE_DIRT, toDirt.id(), 18);
            var firstSpread = steps.stream().filter(step -> step.recipe().id().equals(COARSE_DIRT)).findFirst().orElseThrow();
            for (var seedReturn : seedReturns) {
                var mud = steps.get(seedReturn.inputOrigins().getFirst());
                helper.assertValueEqual(mud.recipe().id(), toMud.id(), "Seed return lacked an earlier mud conversion");
                helper.assertTrue(mud.inputs().getFirst().is(Items.COARSE_DIRT), "The conversion spent the unavailable alternative");
                helper.assertTrue(steps.get(mud.inputOrigins().getFirst()) == firstSpread,
                        "The seed-return precursor did not use the first spread's actual stock");
            }
        } finally {
            manager.replaceRecipes(original);
            PlanningTestSupport.remove(player);
        }
        helper.succeed();
    }

    @GameTest(templateNamespace = "minecraft", template = EMPTY)
    public static void bothReturnsCannotIncreaseDeliverableCoarseDirt(GameTestHelper helper) {
        var player = PlanningTestSupport.player(helper);
        var manager = player.getServer().getRecipeManager();
        var original = List.copyOf(manager.getRecipes());
        var spread = manager.byKey(COARSE_DIRT).orElseThrow();
        var inventory = player.getInventory();
        try {
            manager.replaceRecipes(List.of(spread, restore("cycle_coarse_dirt_to_dirt", Items.DIRT),
                    restore("cycle_coarse_dirt_to_gravel", Items.GRAVEL)));
            inventory.setItem(0, new ItemStack(Items.DIRT, 2));
            inventory.setItem(1, new ItemStack(Items.GRAVEL, 2));
            var before = CraftPlan.stackKeys(MainInventoryInsertion.copyMainInventory(inventory));
            var request = CraftRequest.one(spread.id());

            // 四份砂土可以全部回补种子，也可以全部交付；同一份库存不能同时做两件事。
            // Four coarse dirt can replenish seed stock or be delivered. The same stock cannot do both.
            var excessive = CraftingService.create(player, request.withBatches(2), false, logical());
            helper.assertTrue((excessive.code() == CraftingResultCode.MISSING_INGREDIENTS
                    || excessive.code() == CraftingResultCode.SEARCH_BUDGET_EXCEEDED) && excessive.plan() == null,
                    "A zero-net loop funded eight coarse dirt");
            helper.assertValueEqual(CraftPlan.stackKeys(MainInventoryInsertion.copyMainInventory(inventory)), before,
                    "Rejected delivery consumed or produced stock");

            var direct = CraftingService.create(player, request, false, logical());
            helper.assertValueEqual(direct.code(), CraftingResultCode.CREATED, "The directly funded coarse dirt could not be delivered");
            helper.assertValueEqual(direct.plan().steps().size(), 1, "A directly funded batch ran an unnecessary loop");
            helper.assertValueEqual(inventory.countItem(Items.COARSE_DIRT), 4, "Wrong delivered coarse dirt count");
            helper.assertValueEqual(inventory.countItem(Items.DIRT), 0, "The direct batch did not consume both dirt");
            helper.assertValueEqual(inventory.countItem(Items.GRAVEL), 0, "The direct batch did not consume both gravel");
        } finally {
            manager.replaceRecipes(original);
            PlanningTestSupport.remove(player);
        }
        helper.succeed();
    }

    @GameTest(templateNamespace = "minecraft", template = EMPTY)
    public static void coarseDirtLoopCannotStartFromGravelAlone(GameTestHelper helper) {
        var player = PlanningTestSupport.player(helper);
        var manager = player.getServer().getRecipeManager();
        var original = List.copyOf(manager.getRecipes());
        var spread = manager.byKey(COARSE_DIRT).orElseThrow();
        var toDirt = restore("cycle_coarse_dirt_to_dirt", Items.DIRT);
        var toGravel = restore("cycle_coarse_dirt_to_gravel", Items.GRAVEL);
        var inventory = player.getInventory();
        try {
            manager.replaceRecipes(List.of(spread, toDirt, toGravel));
            inventory.setItem(0, new ItemStack(Items.GRAVEL, 8));
            for (var recipe : List.of(spread, toDirt)) {
                var outcome = CraftingService.create(player, CraftRequest.one(recipe.id()), false, logical());
                helper.assertValueEqual(outcome.code(), CraftingResultCode.MISSING_INGREDIENTS,
                        "The cycle invented dirt or coarse dirt to start");
            }
            helper.assertValueEqual(inventory.countItem(Items.GRAVEL), 8, "A seedless request consumed gravel");
            helper.assertValueEqual(inventory.countItem(Items.DIRT), 0, "A seedless request produced dirt");
            helper.assertValueEqual(inventory.countItem(Items.COARSE_DIRT), 0, "A seedless request produced coarse dirt");
        } finally {
            manager.replaceRecipes(original);
            PlanningTestSupport.remove(player);
        }
        helper.succeed();
    }

    @GameTest(templateNamespace = "minecraft", template = EMPTY)
    public static void overlappingAlternativesNeedSeparateStockOrEarlierProduction(GameTestHelper helper) {
        var player = PlanningTestSupport.player(helper);
        var manager = player.getServer().getRecipeManager();
        var original = List.copyOf(manager.getRecipes());
        var spread = shapeless("cycle_two_coarse_dirt", new ItemStack(Items.COARSE_DIRT, 2),
                Ingredient.of(Items.DIRT), Ingredient.of(Items.DIRT), Ingredient.of(Items.GRAVEL), Ingredient.of(Items.GRAVEL));
        var toDirt = shapeless("cycle_overlapping_return", new ItemStack(Items.DIRT, 2),
                Ingredient.of(Items.COARSE_DIRT), Ingredient.of(Items.COARSE_DIRT, Items.CLAY_BALL));
        var toClay = oneInput("cycle_shard_to_clay", Items.CLAY_BALL, Ingredient.of(Items.AMETHYST_SHARD));
        var inventory = player.getInventory();
        try {
            manager.replaceRecipes(List.of(spread, toDirt, toClay));
            inventory.setItem(0, new ItemStack(Items.DIRT, 2));
            inventory.setItem(1, new ItemStack(Items.GRAVEL, 4));
            inventory.setItem(2, new ItemStack(Items.AMETHYST_SHARD, 4));

            // 两批砂土共四份，分别支付一次回补和三次交付的固定槽。各备选槽只能用实际制得的黏土球。
            // Four coarse dirt pay the fixed slots of one return and three deliveries. Each alternative slot needs real crafted clay.
            var outcome = CraftingService.create(player, CraftRequest.one(toDirt.id()).withBatches(3), false, logical());
            helper.assertValueEqual(outcome.code(), CraftingResultCode.CREATED, "Overlapping input counts prevented a feasible loop");
            var plan = outcome.plan();
            helper.assertValueEqual(plan.completedBatches(), 3, "Seed replenishment counted as a delivery");
            helper.assertValueEqual(inventory.countItem(Items.DIRT), 6, "Wrong dirt delivery");
            helper.assertValueEqual(inventory.countItem(Items.AMETHYST_SHARD), 0, "The clay alternatives were not fully paid");
            var seedReturns = assertReplenishment(helper, plan, spread.id(), toDirt.id(), 10);
            helper.assertTrue(seedReturns.getFirst() == seedReturns.getLast(), "The second spread did not use both outputs of one return");
            var steps = plan.steps();
            for (var step : steps) {
                if (!step.recipe().id().equals(toDirt.id())) continue;
                helper.assertTrue(step.inputs().getFirst().is(Items.COARSE_DIRT) && step.inputs().get(1).is(Items.CLAY_BALL),
                        "The same coarse dirt was counted for both slots");
                var clay = steps.get(step.inputOrigins().get(1));
                helper.assertTrue(clay.recipe().id().equals(toClay.id()) && clay.inputs().getFirst().is(Items.AMETHYST_SHARD)
                        && clay.inputOrigins().getFirst() == -1, "An alternative was not sourced from real shard stock");
            }
        } finally {
            manager.replaceRecipes(original);
            PlanningTestSupport.remove(player);
        }
        helper.succeed();
    }

    private static List<CraftPlan.Step> assertReplenishment(GameTestHelper helper, CraftPlan plan, ResourceLocation spread,
            ResourceLocation toDirt, int expectedSteps) {
        var steps = plan.steps();
        var seedReturns = new ArrayList<CraftPlan.Step>();
        int spreadBatches = 0;
        for (var step : steps) {
            if (!step.recipe().id().equals(spread) || ++spreadBatches != 2) continue;
            var inputs = step.inputs();
            var origins = step.inputOrigins();
            // 第二批的两个泥土槽必须引用已经完成的回补步骤，不能引用稍后交付的根产物。
            // The second spread must read actual earlier replenishment, not dirt reserved for delivery.
            for (int slot = 0; slot < inputs.size(); slot++) {
                if (!inputs.get(slot).is(Items.DIRT)) continue;
                int origin = origins.get(slot);
                helper.assertTrue(origin >= 0 && steps.get(origin).recipe().id().equals(toDirt)
                        && !steps.get(origin).path().equals("0"), "The second spread lacks an intermediate dirt source");
                seedReturns.add(steps.get(origin));
            }
        }
        helper.assertValueEqual(spreadBatches, 2, "Wrong number of spread batches");
        helper.assertValueEqual(seedReturns.size(), 2, "Both dirt slots must use replenished seeds");
        helper.assertValueEqual(steps.size(), expectedSteps, "Unexpected manufacture or double counting in the finite loop");
        return seedReturns;
    }

    private static RecipeHolder<?> restore(String id, Item output) {
        return oneInput(id, output, Ingredient.of(Items.COARSE_DIRT));
    }

    private static RecipeHolder<?> oneInput(String id, Item output, Ingredient input) {
        return shapeless(id, new ItemStack(output), input);
    }

    private static RecipeHolder<?> shapeless(String id, ItemStack output, Ingredient... inputs) {
        var ingredients = NonNullList.of(Ingredient.EMPTY, inputs);
        return new RecipeHolder<>(ResourceLocation.withDefaultNamespace(id),
                new ShapelessRecipe("", CraftingBookCategory.MISC, output, ingredients));
    }

    private static SearchBudget logical() { return new SearchBudget(() -> 0, 1, SearchBudget.MAX_STATES); }
}
