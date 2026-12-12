package org.craftablemc.craftable.execution;

import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.craftablemc.craftable.Craftable;
import org.craftablemc.craftable.api.CraftingResultCode;
import org.craftablemc.craftable.planner.CraftPlan;
import org.craftablemc.craftable.planner.CraftRequest;
import org.craftablemc.craftable.planner.CraftSearch;
import org.craftablemc.craftable.planner.SearchBudget;
import org.craftablemc.craftable.recipe.CraftingRecipes;

/** 经实际服务端搜索和提交验证切石、锻造、原版模板和装备保护。
 * Exercise stonecutting, smithing, vanilla templates and protected gear through server planning and commit. */
@GameTestHolder(Craftable.MOD_ID)
@PrefixGameTestTemplate(false)
public final class NativeStationGameTests {
    private static final ResourceLocation TEMPLATE_COPY = ResourceLocation.withDefaultNamespace("netherite_upgrade_smithing_template");
    private static final ResourceLocation SWORD_UPGRADE = ResourceLocation.withDefaultNamespace("netherite_sword_smithing");

    @GameTest(templateNamespace = "minecraft", template = "bastion/mobs/empty", batch = "native_station")
    public static void stonecuttingUsesItsOwnStationAndPaysOneInput(GameTestHelper helper) {
        var station = new BlockPos(2, 1, 1);
        var player = PlanningTestSupport.player(helper);
        var inventory = player.getInventory();
        var cut = CraftRequest.one(ResourceLocation.withDefaultNamespace("cobblestone_slab_from_cobblestone_stonecutting"));
        try {
            inventory.setItem(0, new ItemStack(Items.COBBLESTONE, 2));
            helper.setBlock(station, Blocks.CRAFTING_TABLE);
            helper.assertValueEqual(CraftingService.create(player, cut, false, budget()).code(),
                    CraftingResultCode.MISSING_WORKSTATION, "Crafting table admitted a stonecutting route");
            helper.assertValueEqual(inventory.countItem(Items.COBBLESTONE), 2, "Rejected cutting consumed cobblestone");

            helper.setBlock(station, Blocks.STONECUTTER);
            var result = CraftingService.create(player, cut, false, budget());
            helper.assertValueEqual(result.code(), CraftingResultCode.CREATED, "Nearby stonecutter did not cut cobblestone");
            helper.assertValueEqual(inventory.countItem(Items.COBBLESTONE), 1, "One stonecutting batch used the wrong input count");
            helper.assertValueEqual(inventory.countItem(Items.COBBLESTONE_SLAB), 2, "The stonecutter yielded the wrong number of slabs");
        } finally {
            helper.setBlock(station, Blocks.AIR);
            PlanningTestSupport.remove(player);
        }
        helper.succeed();
    }

    @GameTest(templateNamespace = "minecraft", template = "bastion/mobs/empty", batch = "native_station")
    public static void smithingPaysThreeInputsAndLeavesPersonalizedGearIntact(GameTestHelper helper) {
        var station = new BlockPos(2, 1, 1);
        var player = PlanningTestSupport.player(helper);
        var inventory = player.getInventory();
        var smith = CraftRequest.one(SWORD_UPGRADE);
        try {
            helper.setBlock(station, Blocks.SMITHING_TABLE);
            var personalized = new ItemStack(Items.DIAMOND_SWORD);
            personalized.set(DataComponents.CUSTOM_NAME, Component.literal("Personalized"));
            personalized.setDamageValue(1);
            inventory.setItem(0, new ItemStack(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE));
            inventory.setItem(1, personalized.copy());
            inventory.setItem(2, new ItemStack(Items.NETHERITE_INGOT));
            // 即使原版锻造保留组件，递归搜索也不能擅自把唯一的定制装备作为原料。
            // Native smithing preserves components, but an automatic chain must still leave unique gear alone.
            var rejected = CraftingService.create(player, smith, false, budget());
            helper.assertTrue(rejected.code() != CraftingResultCode.CREATED
                    && ItemStack.matches(inventory.getItem(1), personalized), "Automatic smithing consumed protected gear");
            helper.assertValueEqual(inventory.countItem(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE), 1, "Rejected smithing took its template");
            helper.assertValueEqual(inventory.countItem(Items.NETHERITE_INGOT), 1, "Rejected smithing took its ingot");
            helper.assertValueEqual(inventory.countItem(Items.NETHERITE_SWORD), 0, "Rejected smithing published a sword");

            inventory.setItem(3, new ItemStack(Items.DIAMOND_SWORD));
            helper.assertValueEqual(CraftingService.create(player, smith, false, budget()).code(),
                    CraftingResultCode.CREATED, "Unmodified diamond sword could not be upgraded");
            helper.assertValueEqual(inventory.countItem(Items.NETHERITE_SWORD), 1, "Expected exactly one upgraded sword");
            helper.assertValueEqual(inventory.countItem(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE), 0, "Upgrade did not consume the template");
            helper.assertValueEqual(inventory.countItem(Items.NETHERITE_INGOT), 0, "Upgrade did not consume the ingot");
            helper.assertValueEqual(inventory.countItem(Items.DIAMOND_SWORD), 1, "Upgrade used the wrong base count");
            helper.assertTrue(ItemStack.matches(inventory.getItem(1), personalized), "Unmodified upgrade changed the personalized sword");
        } finally {
            helper.setBlock(station, Blocks.AIR);
            PlanningTestSupport.remove(player);
        }
        helper.succeed();
    }

    @GameTest(templateNamespace = "minecraft", template = "bastion/mobs/empty", batch = "native_station")
    public static void smithingCopiesItsOnlyTemplateBeforeUpgrading(GameTestHelper helper) {
        var table = new BlockPos(1, 1, 1);
        var station = new BlockPos(2, 1, 1);
        var player = PlanningTestSupport.player(helper);
        var inventory = player.getInventory();
        var request = CraftRequest.one(SWORD_UPGRADE);
        try {
            helper.setBlock(table, Blocks.CRAFTING_TABLE);
            helper.setBlock(station, Blocks.SMITHING_TABLE);
            inventory.setItem(0, new ItemStack(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE));
            inventory.setItem(1, new ItemStack(Items.DIAMOND, 7));
            inventory.setItem(2, new ItemStack(Items.NETHERRACK));
            inventory.setItem(3, new ItemStack(Items.DIAMOND_SWORD));
            inventory.setItem(4, new ItemStack(Items.NETHERITE_INGOT));

            // 详情和实际提交都必须展示复制的真实投入，旧路线曾直接花掉最后一个模板。
            // Review and commit must both account for the copy; the old route spent the last template directly.
            var draft = CraftingService.preview(player, request, "0", null, 1L, budget(), null);
            helper.assertTrue(draft.view().complete(), "Template-funded upgrade was not reviewable");
            helper.assertValueEqual(PlanningTestSupport.count(draft.view().surplus(), Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE),
                    1, "Review did not show the retained template");
            helper.assertValueEqual(inventory.countItem(Items.DIAMOND), 7, "Review consumed the copy materials");

            var result = CraftingService.confirm(player, draft.token(), null, 2L, budget(), null);
            helper.assertValueEqual(result.code(), CraftingResultCode.CREATED, "Template-funded upgrade did not commit");
            var plannedRecipes = result.plan().steps().stream().map(step -> step.recipe().id()).toList();
            helper.assertValueEqual(plannedRecipes, java.util.List.of(TEMPLATE_COPY, SWORD_UPGRADE),
                    "Copy must run before upgrading with the template it produced");
            helper.assertValueEqual(inventory.countItem(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE), 1, "Upgrade lost the seed template");
            helper.assertValueEqual(inventory.countItem(Items.NETHERITE_SWORD), 1, "Upgrade did not deliver the sword");
            helper.assertValueEqual(inventory.countItem(Items.DIAMOND), 0, "Copy did not charge seven diamonds");
            helper.assertValueEqual(inventory.countItem(Items.NETHERRACK), 0, "Copy did not charge its netherrack");
            helper.assertValueEqual(inventory.countItem(Items.DIAMOND_SWORD), 0, "Upgrade did not consume its base");
            helper.assertValueEqual(inventory.countItem(Items.NETHERITE_INGOT), 0, "Upgrade did not consume its ingot");
        } finally {
            helper.setBlock(table, Blocks.AIR);
            helper.setBlock(station, Blocks.AIR);
            PlanningTestSupport.remove(player);
        }
        helper.succeed();
    }

    @GameTest(templateNamespace = "minecraft", template = "bastion/mobs/empty", batch = "native_station")
    public static void smithingCannotStartWithoutASeedOrExceedCopyMaterials(GameTestHelper helper) {
        var table = new BlockPos(1, 1, 1);
        var station = new BlockPos(2, 1, 1);
        var player = PlanningTestSupport.player(helper);
        var inventory = player.getInventory();
        var request = CraftRequest.one(SWORD_UPGRADE);
        try {
            helper.setBlock(table, Blocks.CRAFTING_TABLE);
            helper.setBlock(station, Blocks.SMITHING_TABLE);
            inventory.setItem(1, new ItemStack(Items.DIAMOND, 7));
            inventory.setItem(2, new ItemStack(Items.NETHERRACK));
            inventory.setItem(3, new ItemStack(Items.DIAMOND_SWORD));
            inventory.setItem(4, new ItemStack(Items.DIAMOND_SWORD));
            inventory.setItem(5, new ItemStack(Items.DIAMOND_SWORD));
            inventory.setItem(6, new ItemStack(Items.NETHERITE_INGOT, 3));

            // 自产路线必须确实拥有种子，且一次复制的余量不能跨批次重复分配。
            // A self-producing route needs a real seed and cannot spend one copy's output in multiple batches.
            var unseeded = CraftingService.create(player, request, false, budget());
            helper.assertValueEqual(unseeded.code(), CraftingResultCode.MISSING_INGREDIENTS, "Missing seed did not give a material deficit");
            helper.assertTrue(unseeded.missing().stream().anyMatch(missing -> missing.count() == 1
                    && missing.alternatives().stream().anyMatch(stack -> stack.is(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE))),
                    "The deficit did not identify the missing seed template");
            helper.assertValueEqual(inventory.countItem(Items.DIAMOND), 7, "Unseeded route consumed diamonds");
            helper.assertValueEqual(inventory.countItem(Items.NETHERRACK), 1, "Unseeded route consumed netherrack");

            inventory.setItem(0, new ItemStack(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE));
            var excessive = CraftingService.create(player, request.withBatches(3), false, budget());
            helper.assertValueEqual(excessive.code(), CraftingResultCode.MISSING_INGREDIENTS, "One copy funded three upgrades");
            helper.assertValueEqual(inventory.countItem(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE), 1, "Rejected batch consumed the seed");
            helper.assertValueEqual(inventory.countItem(Items.DIAMOND), 7, "Rejected batch consumed diamonds");
            helper.assertValueEqual(inventory.countItem(Items.NETHERRACK), 1, "Rejected batch consumed netherrack");
            helper.assertValueEqual(inventory.countItem(Items.DIAMOND_SWORD), 3, "Rejected requests consumed sword bases");
            helper.assertValueEqual(inventory.countItem(Items.NETHERITE_INGOT), 3, "Rejected requests consumed ingots");
            helper.assertValueEqual(inventory.countItem(Items.NETHERITE_SWORD), 0, "Rejected requests published swords");

            // 第二次复制须重新使用第一次剩下的真实模板，并再次支付材料。
            // A second copy must use the first copy's real surplus and pay its own ingredients.
            inventory.setItem(1, new ItemStack(Items.DIAMOND, 14));
            inventory.setItem(2, new ItemStack(Items.NETHERRACK, 2));
            var funded = CraftingService.create(player, request.withBatches(2), false, budget());
            helper.assertValueEqual(funded.code(), CraftingResultCode.CREATED, "Two funded upgrades did not commit");
            helper.assertValueEqual(inventory.countItem(Items.NETHERITE_SWORD), 2, "The funded batch delivered the wrong amount");
            helper.assertValueEqual(inventory.countItem(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE), 1, "The funded batch did not retain a template");
            helper.assertValueEqual(inventory.countItem(Items.DIAMOND), 0, "The second copy did not pay for its diamonds");
            helper.assertValueEqual(inventory.countItem(Items.NETHERRACK), 0, "The second copy did not pay for its netherrack");

            inventory.setItem(7, new ItemStack(Items.DIAMOND, 6));
            inventory.setItem(8, new ItemStack(Items.NETHERRACK));
            var direct = CraftingService.create(player, request, false, budget());
            helper.assertValueEqual(direct.code(), CraftingResultCode.CREATED, "Unavailable copy displaced a valid direct upgrade");
            helper.assertValueEqual(inventory.countItem(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE), 0, "Direct upgrade did not spend its template");
            helper.assertValueEqual(inventory.countItem(Items.DIAMOND), 6, "An unfunded copy took diamonds");
            helper.assertValueEqual(inventory.countItem(Items.NETHERRACK), 1, "An unfunded copy took netherrack");
        } finally {
            helper.setBlock(table, Blocks.AIR);
            helper.setBlock(station, Blocks.AIR);
            PlanningTestSupport.remove(player);
        }
        helper.succeed();
    }

    @GameTest(templateNamespace = "minecraft", template = "bastion/mobs/empty", batch = "native_station")
    public static void coastTemplateCopyUsesVanillaIngredientsAndKeepsASeed(GameTestHelper helper) {
        var table = new BlockPos(1, 1, 1);
        var player = PlanningTestSupport.player(helper);
        var manager = player.getServer().getRecipeManager();
        var original = List.copyOf(manager.getRecipes());
        var copyId = ResourceLocation.withDefaultNamespace("coast_armor_trim_smithing_template");
        var consumerId = ResourceLocation.withDefaultNamespace("craftable_test_consume_coast_template");
        var coast = Items.COAST_ARMOR_TRIM_SMITHING_TEMPLATE;
        try {
            // 用真实复制配方检验纹饰模板及标签耗材，普通消费者只替代未纳入规划的动态纹饰操作。
            // Exercise real trim-template copying and tag inputs. A plain consumer stands in for dynamic armor trimming.
            var copy = manager.byKey(copyId).orElseThrow();
            var ingredients = NonNullList.of(Ingredient.EMPTY, Ingredient.of(coast));
            var consumer = new RecipeHolder<>(consumerId,
                    new ShapelessRecipe("", CraftingBookCategory.MISC, new ItemStack(Items.PAPER), ingredients));
            manager.replaceRecipes(List.of(copy, consumer));
            helper.setBlock(table, Blocks.CRAFTING_TABLE);
            var inventory = player.getInventory();
            inventory.setItem(0, new ItemStack(coast));
            inventory.setItem(1, new ItemStack(Items.DIAMOND, 7));
            inventory.setItem(2, new ItemStack(Items.COBBLESTONE));

            var request = CraftRequest.one(consumerId);
            var snapshot = CraftingSessions.refreshBrowsing(player);
            var recipes = new CraftingRecipes(player, snapshot.workbench());
            var plan = new CraftSearch(recipes, request, snapshot.sources(), budget(), snapshot.maxPlanSteps(), ignored -> null)
                    .run().plan().orElseThrow();
            helper.assertValueEqual(plan.steps().stream().map(step -> step.recipe().id()).toList(), List.of(copyId, consumerId),
                    "Vanilla trim-template copy did not supply its consumer");
            var witness = CraftPlan.Witness.from(plan, snapshot);
            var draft = CraftingService.preview(player, request, "0", witness, 1L, budget(), null);
            helper.assertValueEqual(draft.view().code(), CraftingResultCode.CREATED, "Coast copy witness did not replay");
            helper.assertValueEqual(PlanningTestSupport.count(draft.view().surplus(), coast), 1,
                    "Review lost the surviving Coast template");
            helper.assertValueEqual(inventory.countItem(Items.DIAMOND), 7, "Review took the diamonds");

            var result = CraftingService.confirm(player, draft.token(), witness, 2L, budget(), null);
            helper.assertValueEqual(result.code(), CraftingResultCode.CREATED, "Coast copy witness did not commit");
            helper.assertValueEqual(inventory.countItem(Items.PAPER), 1, "Consumer output was not delivered");
            helper.assertValueEqual(inventory.countItem(coast), 1, "The Coast template was not preserved");
            helper.assertValueEqual(inventory.countItem(Items.DIAMOND), 0, "Coast copy did not pay for seven diamonds");
            helper.assertValueEqual(inventory.countItem(Items.COBBLESTONE), 0, "Coast copy did not pay for its cobblestone");
        } finally {
            manager.replaceRecipes(original);
            helper.setBlock(table, Blocks.AIR);
            PlanningTestSupport.remove(player);
        }
        helper.succeed();
    }

    private static SearchBudget budget() {
        return new SearchBudget(() -> 0, 8_000_000L, SearchBudget.MAX_STATES);
    }
}
