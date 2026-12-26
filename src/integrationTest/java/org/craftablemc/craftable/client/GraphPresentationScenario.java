package org.craftablemc.craftable.client;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import org.craftablemc.craftable.api.CraftingResultCode;
import org.craftablemc.craftable.client.PlanGraphProjection.Cell;
import org.craftablemc.craftable.planner.CraftPlan;
import org.craftablemc.craftable.planner.PlanView;
import org.craftablemc.craftable.recipe.PlanningInput;
import org.craftablemc.craftable.config.DirectPreparationPolicy;
import org.craftablemc.craftable.planner.SearchBudget;

/** 中文：由已有规划入口驱动只读显示夹具，检验数量/材质/引用不会因视觉合并而失真；不制造世界/网络授权，也不注册第二运行器。
 * English: Display-only fixtures driven by the existing planning entry check that grouping preserves quantities, materials and references. No world or
 * network authority is manufactured and no second test runner is registered. */
final class GraphPresentationScenario {
    static void verify() throws Exception {
        verifyPlayerWording();
        var pick = id("diamond_pickaxe");
        var nodes = List.of(node("0", stack(Items.DIAMOND_PICKAXE, 3), stack(Items.DIAMOND_PICKAXE, 3), pick),
                node("0.0", stack(Items.DIAMOND, 9), ItemStack.EMPTY, null),
                node("0.1", stack(Items.STICK, 6), ItemStack.EMPTY, null));
        var operations = new ArrayList<PlanView.Operation>();
        for (int i = 0; i < 3; i++) operations.add(op(pick, "0",
                List.of(stack(Items.DIAMOND, 3), stack(Items.STICK, 2)), stack(Items.DIAMOND_PICKAXE, 1), List.of()));
        var view = view(nodes, operations);
        Object identity = view.reviewIdentity();
        var graph = new PlanGraphWidget(0, 0, 400, 240, ignored -> {});
        graph.show(view);
        var root = cell(graph, "0");
        var tooltip = tooltip(graph, root);
        var step = stepTooltip(graph, root);
        require(step.stream().filter(s -> s.equals(text("recipe_inputs"))).count() == 1, "Missing or repeated input heading");
        require(step.contains(amount(9, Items.DIAMOND)) && step.contains(amount(6, Items.STICK))
                && tooltip.contains(made(3, Items.DIAMOND_PICKAXE)), "Three pickaxes lost aggregate costs/output");
        require(!tooltip.contains(text("recipe_inputs")) && !step.contains(text("recipe_outputs"))
                        && java.util.stream.Stream.concat(tooltip.stream(), step.stream()).noneMatch(s -> s.contains("minecraft:")),
                "Item and station tooltips repeated the recipe or exposed technical identifiers");
        require(view.reviewIdentity().equals(identity) && view.operations().size() == 3, "Presentation mutated the plan");

        // 中文：五棵独立但等价木板子树只显示一条链，仍须保留五条生产路径及其完整数量。
        // Five independent but equivalent plank subtrees: one displayed chain,
        // all five production paths and their full quantities are retained.
        var boatNodes = new ArrayList<PlanView.Node>();
        boatNodes.add(node("0", stack(Items.OAK_BOAT, 4), stack(Items.OAK_BOAT, 4), id("oak_boat")));
        var boatOps = new ArrayList<PlanView.Operation>();
        for (int i = 0; i < 5; i++) {
            boatNodes.add(node("0." + i, stack(Items.OAK_PLANKS, 4), stack(Items.OAK_PLANKS, 4), id("oak_planks")));
            boatNodes.add(node("0." + i + ".0", stack(Items.OAK_LOG, 1), ItemStack.EMPTY, null));
            boatOps.add(op(id("oak_planks"), "0." + i, List.of(stack(Items.OAK_LOG, 1)), stack(Items.OAK_PLANKS, 4), List.of()));
        }
        for (int i = 0; i < 4; i++) boatOps.add(new PlanView.Operation(id("oak_boat"), "0",
                java.util.Collections.nCopies(5, stack(Items.OAK_PLANKS, 1)), stack(Items.OAK_BOAT, 1), List.of(),
                List.of(0, 1, 2, 3, 4)));
        var selected = new ArrayList<String>();
        graph = new PlanGraphWidget(0, 0, 400, 240, selected::addAll);
        var boat = view(boatNodes, boatOps);
        identity = boat.reviewIdentity(); graph.show(boat);
        require(graph.items().size() == 3, "Equivalent sibling subtrees were not merged");
        var planks = cell(graph, "0.0");
        require(planks.paths.size() == 5, "Merged production lost demand paths");
        require(count(planks.needs, Items.OAK_PLANKS) == 20 && count(planks.made, Items.OAK_PLANKS) == 20
                && count(cell(graph, "0.0.0").needs, Items.OAK_LOG) == 5, "Merged quantities are not additive");
        tooltip = tooltip(graph, planks);
        require(stepTooltip(graph, planks).contains(amount(5, Items.OAK_LOG)) && tooltip.contains(made(20, Items.OAK_PLANKS)),
                "Merged costs lost batches");
        require(tooltip.contains(text("branch_use", new ItemStack(Items.OAK_BOAT).getHoverName(), 20)),
                "Merged boat slots lost their total share");
        graph.onClick(graph.x(planks) + 8, graph.y(planks) + 8, 0);
        require(selected.equals(List.of("0.0", "0.1", "0.2", "0.3", "0.4")), "Click lost represented constraints");
        require(boat.reviewIdentity().equals(identity), "Merging modified reviewed operations");

        // 中文：相同图标不能证明可合并；底层材料、配方选择、组件与解释 OR 不同者须保持独立。
        // Equal icons alone are insufficient: different underlying materials,
        // recipe selections, components, and explanatory ORs stay distinct.
        var distinct = new ArrayList<>(boatNodes);
        distinct.set(4, node("0.1.0", stack(Items.BIRCH_LOG, 1), ItemStack.EMPTY, null));
        var altered = new ArrayList<>(boatOps);
        altered.set(1, op(id("oak_planks"), "0.1", List.of(stack(Items.BIRCH_LOG, 1)), stack(Items.OAK_PLANKS, 4), List.of()));
        graph.show(view(distinct, altered));
        require(graph.items().size() == 5 && count(cell(graph, "0.1.0").needs, Items.BIRCH_LOG) == 1, "Different input routes merged");
        distinct = new ArrayList<>(boatNodes);
        distinct.set(3, node("0.1", stack(Items.OAK_PLANKS, 4), stack(Items.OAK_PLANKS, 4), id("alternate_planks")));
        altered.set(1, op(id("alternate_planks"), "0.1", List.of(stack(Items.OAK_LOG, 1)), stack(Items.OAK_PLANKS, 4), List.of()));
        graph.show(view(distinct, altered));
        require(graph.items().size() == 5 && cell(graph, "0.1").paths.equals(List.of("0.1")), "Different selected recipes merged");
        var named = stack(Items.DIAMOND, 1);
        named.set(DataComponents.CUSTOM_NAME, Component.literal("Distinct component"));
        graph.show(view(List.of(nodes.getFirst(), node("0.0", stack(Items.DIAMOND, 1), ItemStack.EMPTY, null),
                node("0.1", named, ItemStack.EMPTY, null)), List.of()));
        require(graph.items().size() == 3, "Distinct components merged");
        graph.show(view(List.of(nodes.getFirst(), node("0.0", stack(Items.DIAMOND, 1), ItemStack.EMPTY, null),
                new PlanView.Node("0.1", List.of(stack(Items.DIAMOND, 1)), List.of(), List.of(), true, true, "", ItemStack.EMPTY, 0)), List.of()));
        require(graph.items().size() == 3, "Explanatory OR merged with actual input");

        var stick = id("stick");
        graph.show(view(List.of(node("0", stack(Items.DIAMOND_PICKAXE, 1), stack(Items.DIAMOND_PICKAXE, 1), pick),
                node("0.0", stack(Items.STICK, 2), stack(Items.STICK, 4), stick),
                node("0.0.0", stack(Items.OAK_PLANKS, 2), ItemStack.EMPTY, null),
                new PlanView.Node("0.1", List.of(stack(Items.STICK, 2)), List.of(), List.of(), false, false, "0.0", ItemStack.EMPTY, 0)),
                List.of(op(stick, "0.0", List.of(stack(Items.OAK_PLANKS, 2)), stack(Items.STICK, 4), List.of()),
                        new PlanView.Operation(pick, "0", List.of(stack(Items.STICK, 2), stack(Items.STICK, 2)),
                                stack(Items.DIAMOND_PICKAXE, 1), List.of(), List.of(0, 0)))));
        require(graph.items().size() == 3 && count(cell(graph, "0.0").made, Items.STICK) == 4
                && count(cell(graph, "0.0").needs, Items.STICK) == 4
                && cell(graph, "0.0").paths.equals(List.of("0.0", "0.1")),
                "Same-batch reference duplicated production");

        var bucketOps = List.of(op(id("cake"), "0", List.of(stack(Items.MILK_BUCKET, 3)), stack(Items.CAKE, 1),
                List.of(stack(Items.BUCKET, 3))), op(id("cake"), "0", List.of(stack(Items.MILK_BUCKET, 3)),
                stack(Items.CAKE, 1), List.of(stack(Items.BUCKET, 3))));
        graph.show(view(List.of(node("0", stack(Items.CAKE, 2), stack(Items.CAKE, 2), id("cake")),
                node("0.0", stack(Items.MILK_BUCKET, 6), ItemStack.EMPTY, null)), bucketOps));
        var cake = cell(graph, "0");
        step = stepTooltip(graph, cake);
        require(step.contains(amount(6, Items.MILK_BUCKET)) && tooltip(graph, cake).contains(made(2, Items.CAKE))
                && step.contains(amount(6, Items.BUCKET)), "Aggregate remainders lost quantities");
        require(cake.secondary.size() == 1 && cake.operations.size() == 2, "Cake lost a batch or duplicated the bucket output");
        var buckets = cell(graph, cake.secondary.getFirst());
        require(buckets.primary.equals(cake.id) && buckets.operations.isEmpty() && count(buckets.made, Items.BUCKET) == 6,
                "Returned buckets acquired a separate operation or lost their count");
        GraphRoutingScenario.verifyGeometry(graph, "cake-returns");
        verifyReusedContainer();
        verifyMissingLeaves();
        verifyAlternativeEvidenceBudget();
        RecipeCardScenario.verify();
        verifyExplanationBranches();
        verifySharedBatches();
        verifyAlignmentBoundaries();
        MixedMaterialScenario.verify();
        GraphRoutingScenario.verify();
        System.out.println("GRAPH_PRESENTATION PASS batchTotals=3 siblingPaths=5 missingGold=3 candidateInputs=3+2 tooltipRows/noLF/chestOR=8 selectedWood/rawLeaf/siblingExplanation=preserved");
    }

    // 同一根配方的第二批消耗第一批的返还物。把两步合并会产生自环，只从首批遍历又会漏掉第二批。
    // A second root batch spends the first batch's return. Merging creates a cycle and walking only the first loses the second.
    private static void verifyReusedContainer() {
        var recipe = ResourceLocation.fromNamespaceAndPath("craftable_test", "reuse_bucket");
        var nodes = List.of(node("0", stack(Items.STONE, 2), stack(Items.STONE, 2), recipe),
                node("0.0", stack(Items.LAVA_BUCKET, 2), ItemStack.EMPTY, null),
                node("0.1", stack(Items.BUCKET, 2), ItemStack.EMPTY, null));
        var inputs = List.of(stack(Items.LAVA_BUCKET, 1), stack(Items.BUCKET, 1));
        var returns = List.of(stack(Items.BUCKET, 1));
        var operations = List.of(op(recipe, "0", inputs, stack(Items.STONE, 1), returns),
                new PlanView.Operation(recipe, "0", inputs, stack(Items.STONE, 1), returns, List.of(-1, 0)));
        var view = new PlanView(CraftingResultCode.CREATED, true, true, 2, nodes, operations,
                List.of(stack(Items.LAVA_BUCKET, 2), stack(Items.BUCKET, 1)), List.of(stack(Items.STONE, 2)),
                returns, List.of(), List.of());
        var reviewed = view.reviewIdentity();
        var graph = new PlanGraphWidget(0, 0, 480, 320, ignored -> {});
        graph.show(view);
        var steps = graph.items().stream().filter(c -> !c.operations.isEmpty()).toList();
        require(steps.size() == 2 && steps.stream().allMatch(c -> c.paths.equals(List.of("0")) && c.station == null
                        && count(c.needs, Items.STONE) == 1 && count(c.made, Items.STONE) == 1 && c.secondary.size() == 1),
                "The second root batch disappeared, merged into its own supplier, or acquired a guessed station");
        var first = steps.stream().filter(c -> c.operations.equals(List.of(0))).findFirst().orElseThrow();
        var second = steps.stream().filter(c -> c.operations.equals(List.of(1))).findFirst().orElseThrow();
        var reused = cell(graph, first.secondary.getFirst());
        var left = cell(graph, second.secondary.getFirst());
        require(second.children.contains(reused.id) && !first.children.contains(reused.id)
                        && second.usedFrom(reused) == 1
                        && second.incoming.get(reused.id).stream().allMatch(u -> u.origin() == 0 && u.consumer() == 1)
                        && count(reused.made, Items.BUCKET) == 1 && count(reused.needs, Items.BUCKET) == 1
                        && count(left.made, Items.BUCKET) == 1 && left.needs.isEmpty(),
                "Reused container did not come from the previous batch or was also counted as spare");
        require(graph.items().stream().filter(c -> c.made.isEmpty()).mapToInt(c -> count(c.needs, Items.BUCKET)).sum() == 1
                        && reviewed.equals(view.reviewIdentity()), "A returned container was charged as another inventory input");
        GraphRoutingScenario.verifyGeometry(graph, "reused-container");
    }

    static void verifyPlayerWording() {
        var language = Minecraft.getInstance().options.languageCode;
        if (language.equals("zh_cn") || language.equals("en_us")) {
            var expected = language.equals("zh_cn")
                    ? List.of("所需材料", "消耗材料", "合成物品", "返还物品", "剩余物品")
                    : List.of("Ingredients", "Materials used", "Crafted items", "Returned items", "Leftover items");
            var keys = List.of("recipe_inputs", "inputs", "outputs", "remainders", "surplus");
            for (int i = 0; i < keys.size(); i++) require(text(keys.get(i)).equals(expected.get(i)), "Player wording not loaded: " + keys.get(i));
        }
        var summary = org.craftablemc.craftable.client.menu.AmbientInventoryEvents.ruleSummary();
        require(summary.getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents,
                "World settings lost translated text");
        var contents = (net.minecraft.network.chat.contents.TranslatableContents) summary.getContents();
        require(contents.getKey().equals("tooltip.craftable.rules"), "World settings unavailable in active fixture");
        var arguments = contents.getArgs();
        require(arguments.length == 3 && arguments[2] instanceof Component, "Ender chest setting still uses a raw boolean or diagnostic TTL leaked into gameplay rules");
        var enabled = ((Component) arguments[2]).getString();
        require(enabled.equals(Component.translatable("options.on").getString())
                || enabled.equals(Component.translatable("options.off").getString()), "Ender chest setting lost vanilla On/Off");
        System.out.println("PLAYER_WORDING PASS language=" + language + " headings/localizedRules");
    }

    private static void verifyMissingLeaves() throws Exception {
        var root = node("0", stack(Items.GOLDEN_PICKAXE, 1), ItemStack.EMPTY, id("golden_pickaxe"));
        var nodes = List.of(root, missing("0.0", Items.GOLD_INGOT), missing("0.1", Items.GOLD_INGOT),
                missing("0.2", Items.GOLD_INGOT), node("0.3", stack(Items.STICK, 2), ItemStack.EMPTY, null));
        var view = view(nodes, List.of());
        var identity = view.reviewIdentity();
        var selected = new ArrayList<String>();
        var graph = new PlanGraphWidget(0, 0, 400, 240, selected::addAll);
        graph.show(view);
        var gold = cell(graph, "0.0");
        require(graph.items().size() == 3 && count(gold.needs, Items.GOLD_INGOT) == 3,
                "Three identical missing ingots did not merge into count 3");
        require(gold.paths.equals(List.of("0.0", "0.1", "0.2")), "Missing leaf merge lost real demand paths");
        require(tooltip(graph, gold).contains(text("need", 3, new ItemStack(Items.GOLD_INGOT).getHoverName()))
                && !tooltip(graph, gold).contains(text("or")), "Fixed missing leaf tooltip is still presented as an OR");
        graph.onClick(graph.x(gold) + 8, graph.y(gold) + 8, 0);
        require(selected.equals(List.of("0.0", "0.1", "0.2")), "Missing leaf click lost constraints");
        require(view.reviewIdentity().equals(identity) && view.nodes().size() == 5
                && view.nodes().get(1).needs().getFirst().getCount() == 1, "Display merge rewrote true requirements");

        var or = List.of(stack(Items.GOLD_INGOT, 1), stack(Items.IRON_INGOT, 1));
        graph.show(view(List.of(root, new PlanView.Node("0.0", or, List.of(), List.of(), true, true, "", ItemStack.EMPTY, 0),
                new PlanView.Node("0.1", or, List.of(), List.of(), true, true, "", ItemStack.EMPTY, 0)), List.of()));
        require(graph.items().size() == 2 && count(cell(graph, "0.0").needs, Items.GOLD_INGOT) == 2
                && count(cell(graph, "0.0").needs, Items.IRON_INGOT) == 2
                && tooltip(graph, cell(graph, "0.0")).contains(text("or")), "Identical OR slots lost quantity or alternative semantics");
        graph.show(view(List.of(root, new PlanView.Node("0.0", or, List.of(), List.of(), true, true, "", ItemStack.EMPTY, 0),
                new PlanView.Node("0.1", List.of(stack(Items.GOLD_INGOT, 1), stack(Items.COPPER_INGOT, 1)),
                        List.of(), List.of(), true, true, "", ItemStack.EMPTY, 0)), List.of()));
        require(graph.items().size() == 3, "Different OR sets were merged");
        graph.show(view(List.of(root,
                new PlanView.Node("0.0", List.of(stack(Items.GOLD_INGOT, 1)), List.of(), List.of(id("gold_ingot_from_nuggets")), true, true, "", ItemStack.EMPTY, 0),
                new PlanView.Node("0.1", List.of(stack(Items.GOLD_INGOT, 1)), List.of(), List.of(id("gold_ingot_from_nuggets")), true, true, "", ItemStack.EMPTY, 0),
                missing("0.0.0", Items.GOLD_NUGGET), missing("0.1.0", Items.GOLD_NUGGET)), List.of()));
        require(graph.items().size() == 5, "Explanation subrecipes or leaves under different parents were merged");
        graph.show(view(List.of(root, missing("0.0", Items.GOLD_INGOT), missing("0.1", Items.GOLD_INGOT),
                new PlanView.Node("0.2", List.of(stack(Items.GOLD_INGOT, 1)), List.of(), List.of(), true, true, "0.0", ItemStack.EMPTY, 0)), List.of()));
        require(graph.items().size() == 2 && count(cell(graph, "0.0").needs, Items.GOLD_INGOT) == 3
                && cell(graph, "0.0").paths.equals(List.of("0.0", "0.1", "0.2")),
                "Equivalent sibling leaves lost quantities or paths");
        var named = stack(Items.GOLD_INGOT, 1);
        named.set(DataComponents.CUSTOM_NAME, Component.literal("Distinct missing component"));
        graph.show(view(List.of(root, missing("0.0", Items.GOLD_INGOT),
                new PlanView.Node("0.1", List.of(named), List.of(), List.of(), true, true, "", ItemStack.EMPTY, 0)), List.of()));
        require(graph.items().size() == 3, "Missing items with different components were merged");

        // 中文：相同显示前缀不证明完整 Ingredient 集合相同；当前服务端返回的投影不附完整集合身份，仍须保留截断保护，即使本地原木 OR 已可合并。
        // Equal displayed prefixes are not proof of equal complete Ingredient
        // sets. Current server-returned projections carry no full-set identity
        // and need the truncation guard even when local log ORs can aggregate.
        var truncated = List.of(Items.OAK_LOG, Items.SPRUCE_LOG, Items.BIRCH_LOG, Items.JUNGLE_LOG,
                Items.ACACIA_LOG, Items.DARK_OAK_LOG, Items.MANGROVE_LOG, Items.CHERRY_LOG,
                Items.OAK_WOOD, Items.SPRUCE_WOOD, Items.BIRCH_WOOD, Items.JUNGLE_WOOD,
                Items.ACACIA_WOOD, Items.DARK_OAK_WOOD, Items.MANGROVE_WOOD, Items.CHERRY_WOOD)
                .stream().map(item -> stack(item, 1)).toList();
        var prefixOnly = view(List.of(root, new PlanView.Node("0.0", truncated, List.of(), List.of(), true, true, "", ItemStack.EMPTY, 0),
                new PlanView.Node("0.1", truncated, List.of(), List.of(), true, true, "", ItemStack.EMPTY, 0)), List.of());
        graph.show(prefixOnly);
        require(graph.items().size() == 3, "Equal truncated prefixes invented complete OR equality");
        var fullOak = new ArrayList<>(truncated); fullOak.add(stack(Items.STRIPPED_OAK_LOG, 1));
        var fullBirch = new ArrayList<>(truncated); fullBirch.add(stack(Items.STRIPPED_BIRCH_LOG, 1));
        var oakIdentity = Set.copyOf(CraftPlan.stackKeys(fullOak));
        var birchIdentity = Set.copyOf(CraftPlan.stackKeys(fullBirch));
        graph.show(prefixOnly, java.util.Map.of("0.0", oakIdentity, "0.1", birchIdentity));
        require(graph.items().size() == 3, "Different complete OR identities merged because their first sixteen icons matched");
        graph.show(prefixOnly, java.util.Map.of("0.0", oakIdentity, "0.1", oakIdentity));
        require(graph.items().size() == 2 && cell(graph, "0.0").paths.size() == 2
                && cell(graph, "0.0").needs.stream().allMatch(s -> s.getCount() == 2),
                "Equal complete OR evidence did not retain two independent demands");
    }

    private static void verifyAlternativeEvidenceBudget() {
        // 中文：沿已有归一化器构造隔离普通目录，不换世界配方或造自定义 Ingredient；4096 个组件各异选项即便前 16 项相同也不能证明整集相等。
        // Build an isolated ordinary catalog through the existing normalizer;
        // do not replace the world's recipes or manufacture a custom Ingredient.
        // Distinct components make all 4096 resolved options genuinely distinct,
        // while identical first-sixteen prefixes cannot prove full-set equality.
        var recipes = new ArrayList<RecipeHolder<?>>();
        for (int recipe = 0; recipe < 5; recipe++) {
            var options = new ItemStack[4096];
            for (int option = 0; option < options.length; option++) {
                options[option] = stack(Items.STONE, 1);
                options[option].set(DataComponents.CUSTOM_NAME, Component.literal(option < 16
                        ? "Alternative prefix " + option : "Alternative " + recipe + "/" + option));
            }
            recipes.add(new RecipeHolder<>(id("alternative_budget_" + recipe),
                    new ShapelessRecipe("", CraftingBookCategory.MISC, stack(Items.PAPER, 1),
                            NonNullList.of(Ingredient.EMPTY, Ingredient.of(options)))));
        }
        var catalog = new PlanningInput.Catalog();
        var mc = Minecraft.getInstance();
        catalog.observe(new Object(), new Object(), recipes, mc.level.registryAccess());
        catalog.advance(Long.MAX_VALUE / 2);
        require(catalog.state() == PlanningInput.Catalog.State.READY, "Alternative budget fixture catalog did not finish");
        var input = catalog.bind(true, false, java.util.Set.of(), DirectPreparationPolicy.DEFAULT);

        // 中文：预算满前两次、满后一次访问同一冻结配方/槽位应复用一份 Ingredient 证明，第五个独立 Ingredient 则保守无证明。
        // The same frozen recipe/slot is reached twice before the budget is
        // full and once after it. Such paths reuse one Ingredient proof, while
        // the fifth independent Ingredient must conservatively get no proof.
        int[] route = {0, 0, 1, 2, 3, 4, 0};
        var nodes = new ArrayList<PlanView.Node>();
        nodes.add(node("0", stack(Items.BOOK, 1), ItemStack.EMPTY, null));
        for (int path = 0; path < route.length; path++) {
            var entry = input.find(recipes.get(route[path]).id());
            require(entry != null && input.unavailable(entry) == null, "Budget fixture is not ordinary frozen knowledge");
            var options = entry.requirements().getFirst().ingredient().getItems();
            require(options.length == 4096, "Fixture's component alternatives collapsed during normalization");
            var parent = "0." + path;
            nodes.add(node(parent, stack(Items.PAPER, 1), stack(Items.PAPER, 1), entry.id()));
            nodes.add(new PlanView.Node(parent + ".0", java.util.Arrays.stream(options).limit(16)
                    .map(s -> s.copyWithCount(1)).toList(), List.of(), List.of(), true, true, "", ItemStack.EMPTY, 0));
        }
        var view = view(nodes, List.of());
        var reviewed = view.reviewIdentity();
        var groups = view.alternativeGroups(input);
        require(groups.size() == 6 && !groups.containsKey("0.5.0"),
                "Total alternative evidence cap failed to leave the over-budget leaf without proof");
        for (int path : new int[]{0, 1, 2, 3, 4, 6}) {
            var options = input.find(recipes.get(route[path]).id()).requirements().getFirst().ingredient().getItems();
            var complete = java.util.Set.copyOf(CraftPlan.stackKeys(java.util.Arrays.stream(options)
                    .map(s -> s.copyWithCount(1)).toList()));
            require(complete.size() == 4096 && complete.equals(groups.get("0." + path + ".0")),
                    "Budget handling truncated or changed a retained full Ingredient identity");
        }
        require(groups.get("0.0.0") == groups.get("0.1.0") && groups.get("0.0.0") == groups.get("0.6.0"),
                "Repeated paths charged new evidence or lost the cached proof after budget exhaustion");
        require(!groups.get("0.0.0").equals(groups.get("0.2.0")),
                "Identical sixteen-option prefixes erased different full component sets");
        require(reviewed.equals(view.reviewIdentity()) && view.nodes().size() == 15,
                "Optional evidence budget changed displayed demands or review authority");
        catalog.clear();
        System.out.println("ALTERNATIVE_EVIDENCE_BUDGET PASS uniqueOptions=16384 fullKeys=4096 overBudget=conservative repeatedPaths=reused");
    }

    private static void verifyExplanationBranches() throws Exception {
        var inputField = org.craftablemc.craftable.client.recipebook.ClientBrowsePlanner.class.getDeclaredField("input");
        inputField.setAccessible(true);
        var input = (org.craftablemc.craftable.recipe.PlanningInput) inputField.get(null);
        var blocked = org.craftablemc.craftable.planner.SearchResult.blocked(CraftingResultCode.MISSING_INGREDIENTS);
        var boat = PlanView.from(input, org.craftablemc.craftable.planner.CraftRequest.one(id("oak_boat")), blocked, List.of(), List.of());
        require(boat.nodes().stream().noneMatch(n -> n.recipes().contains(id("oak_wood")))
                && boat.nodes().stream().anyMatch(n -> n.needs().stream().anyMatch(s -> s.is(Items.OAK_LOG))),
                "Blocked boat explanation needlessly processed logs to wood");
        var selected = new ArrayList<String>();
        var graph = new PlanGraphWidget(0, 0, 400, 240, selected::addAll);
        var identity = boat.reviewIdentity();
        graph.show(boat);
        require(graph.items().size() == 3 && count(cell(graph, "0.0").needs, Items.OAK_PLANKS) == 5
                && count(cell(graph, "0.0.0").needs, Items.OAK_LOG) == 2,
                "Merged plank demands lost quantity or duplicated logs");
        var planks = cell(graph, "0.0");
        graph.onClick(graph.x(planks) + 8, graph.y(planks) + 8, 0);
        require(selected.equals(boat.nodes().stream().filter(n -> n.needs().size() == 1
                        && n.needs().getFirst().is(Items.OAK_PLANKS)).map(PlanView.Node::path).toList())
                && selected.size() == 5 && boat.reviewIdentity().equals(identity) && boat.operations().isEmpty()
                && boat.consumed().isEmpty(), "Explanation aliases lost paths or fabricated operations/cost");
        // 中文：路径按归一化器的规范网格（木棍为 2x2）编码，不是选择器视觉 3x3 列表的相邻索引。
        // Paths use the normalizer's canonical grid size (stick is 2x2),
        // not adjacent indices in the chooser's visual 3x3 ingredient list.
        var pins = new java.util.TreeMap<String, ResourceLocation>();
        input.find(id("stick")).requirements().forEach(r -> pins.put("0." + r.slot(), id("birch_planks")));
        var pinned = new org.craftablemc.craftable.planner.CraftRequest(id("stick"), 1, false, false,
                org.craftablemc.craftable.planner.CraftRequest.PartialPolicy.EXPLICIT_SAFE,
                pins);
        var birch = PlanView.from(input, pinned, blocked, List.of(), List.of());
        require(birch.nodes().stream().filter(n -> pins.containsKey(n.path())).count() == 2
                && birch.nodes().stream().filter(n -> pins.containsKey(n.path()))
                .allMatch(n -> !n.alternatives() && n.needs().size() == 1 && n.needs().getFirst().is(Items.BIRCH_PLANKS)),
                "Pinned birch recipe retained the first oak candidate icon");
        graph.show(birch);
        require(graph.items().size() == 3 && count(cell(graph, "0.0").needs, Items.BIRCH_PLANKS) == 2
                && cell(graph, "0.0").paths.size() == 2
                && count(cell(graph, "0.0.0").needs, Items.BIRCH_LOG) == 1,
                "Equivalent pinned birch demands lost selection paths or rounded the log twice");
        // 中文：不改正在显示的详情；夹具复用其不可变归一化目录，不另建索引或伪造授权。
        // Leave the live detail untouched: fixtures consume its immutable
        // normalized catalog, not a second index or a manufactured grant.
    }

    private static void verifySharedBatches() throws Exception {
        var inputField = org.craftablemc.craftable.client.recipebook.ClientBrowsePlanner.class.getDeclaredField("input");
        inputField.setAccessible(true);
        var input = (org.craftablemc.craftable.recipe.PlanningInput) inputField.get(null);
        for (String target : List.of("diamond_pickaxe", "repeater")) {
            var item = target.equals("repeater") ? Items.REDSTONE : Items.DIAMOND;
            var block = target.equals("repeater") ? Items.REDSTONE_BLOCK : Items.DIAMOND_BLOCK;
            var split = input.producing(Ingredient.of(item)).stream()
                    .filter(e -> e.requirements().size() == 1 && e.requirements().getFirst().ingredient().test(stack(block, 1)))
                    .findFirst().orElseThrow();
            var pins = new java.util.TreeMap<String, ResourceLocation>();
            for (var r : input.find(id(target)).requirements()) {
                String path = "0." + r.slot();
                if (r.ingredient().test(stack(item, 1))) pins.put(path, split.id());
                else if (r.ingredient().test(stack(Items.REDSTONE_TORCH, 1))) {
                    var torch = input.find(id("redstone_torch"));
                    pins.put(path, torch.id());
                    torch.requirements().stream().filter(t -> t.ingredient().test(stack(item, 1)))
                            .forEach(t -> pins.put(path + "." + t.slot(), split.id()));
                }
            }
            var req = new org.craftablemc.craftable.planner.CraftRequest(id(target), 1, false, false,
                    org.craftablemc.craftable.planner.CraftRequest.PartialPolicy.EXPLICIT_SAFE, pins);
            var missing = PlanView.from(input, req, org.craftablemc.craftable.planner.SearchResult.blocked(
                    CraftingResultCode.MISSING_INGREDIENTS), List.of(), List.of(stack(Items.STICK, 2), stack(Items.STONE, 3)));
            var selected = new ArrayList<String>();
            var graph = new PlanGraphWidget(0, 0, 480, 400, selected::addAll);
            var identity = missing.reviewIdentity();
            graph.show(missing);
            verifySharedGeometry(graph, missing, item, block, selected);
            capture(graph, target + "-missing");
            require(missing.operations().isEmpty() && missing.consumed().isEmpty() && missing.reviewIdentity().equals(identity),
                    "Shared geometry mutated explanation authority");
            // 中文：运行同一冻结值求解器，再投影其真实生产批次。
            // Run the same frozen solver, then project its real producing batch.
            var sources = List.of(new org.craftablemc.craftable.planner.ResourceLedger.Source("fixture", 0, stack(block, 1)),
                    new org.craftablemc.craftable.planner.ResourceLedger.Source("fixture", 1, stack(Items.STICK, 2)),
                    new org.craftablemc.craftable.planner.ResourceLedger.Source("fixture", 2, stack(Items.STONE, 3)));
            var result = new org.craftablemc.craftable.planner.CraftSearch(input, req, sources,
                    new org.craftablemc.craftable.planner.SearchBudget(1_000_000_000L), SearchBudget.DEFAULT_MAX_STEPS, ignored -> null).run();
            require(result.code() == CraftingResultCode.CREATED, "Shared real fixture cannot craft: " + result);
            var real = PlanView.from(input, req, result, List.of(), sources.stream().map(s -> s.stack()).toList());
            var realIdentity = real.reviewIdentity();
            graph.show(real); selected.clear();
            verifySharedGeometry(graph, real, item, block, selected);
            capture(graph, target + "-real");
            require(real.consumed().stream().filter(s -> s.is(block)).mapToInt(ItemStack::getCount).sum() == 1
                    && real.surplus().stream().filter(s -> s.is(item)).mapToInt(ItemStack::getCount).sum() == 6
                    && real.reviewIdentity().equals(realIdentity),
                    "Shared real geometry hid the block cost or surplus");
            if (item == Items.REDSTONE) {
                var torch = onlyNeed(graph, Items.REDSTONE_TORCH);
                var stick = onlyNeed(graph, Items.STICK);
                var dust = onlyNeed(graph, Items.REDSTONE);
                var stone = onlyNeed(graph, Items.STONE);
                var product = cell(graph, "0");
                require(dust.icon().getCount() == 9 && torch.usedFrom(dust) == 2 && product.usedFrom(dust) == 1
                                && tooltip(graph, dust).contains(text("branch_use", torch.icon().getHoverName(), 2)),
                        "Dust tooltip or branches lost the split between the two torches and repeater");
                // 沿着火把向前找材料、向后找成品。不能走到成品后再回头点亮无关的石头。
                // Follow the torch upstream and downstream independently. Never walk back through the result to light sibling inputs.
                var lit = graph.highlight(torch.id);
                require(lit.containsAll(List.of(stick.id, dust.id, onlyNeed(graph, Items.REDSTONE_BLOCK).id, product.id))
                                && !lit.contains(stone.id),
                        "Torch highlight lost an ancestor or crossed into a sibling input");
                var direct = graph.connections().stream().filter(e -> e.source().equals(dust.id)
                        && e.target().equals(product.stepId())).findFirst().orElseThrow();
                require(!graph.lit(direct), "The direct dust branch bypasses the torch");
                var work = graph.highlight(product.stepId());
                require(graph.lit(direct) && work.containsAll(List.of(product.id, product.stepId(), torch.id, dust.id, stone.id))
                                && !work.contains(stick.id) && !work.contains(onlyNeed(graph, Items.REDSTONE_BLOCK).id),
                        "Workstation highlight escaped its direct inputs");
                capture(graph, "repeater-focus-torch", torch.id);
                capture(graph, "repeater-focus-table", product.stepId());
                selected.clear();
                require(graph.foldAt(graph.x(torch) + 8, graph.y(torch) + 8), "Torch did not fold on right click");
                require(graph.items().stream().noneMatch(c -> count(c.needs, Items.STICK) > 0)
                                && count(onlyNeed(graph, item).needs, item) == 3 && selected.isEmpty()
                                && graph.labels().stream().anyMatch(l -> l.link().source().equals(dust.id)
                                        && l.link().target().equals(product.stepId()) && l.count() == 1)
                                && tooltip(graph, dust).contains(text("branch_use", torch.icon().getHoverName(), 2)),
                        "Collapse hid shared dust, kept an exclusive input, or selected a recipe");
                require(graph.keyPressed(org.lwjgl.glfw.GLFW.GLFW_KEY_SPACE, 0, 0) && selected.isEmpty(),
                        "Keyboard did not reopen the right-clicked branch");
                verifySharedGeometry(graph, real, item, block, selected);
            }
        }
        // 中文：显式选择的不同输出变体必须拆分供给，不能视觉合并丢掉选项。
        // Different explicitly chosen output variants must split the supply.
        var pins = new java.util.TreeMap<String, ResourceLocation>();
        var slots = input.find(id("stick")).requirements();
        pins.put("0." + slots.getFirst().slot(), id("oak_planks"));
        pins.put("0." + slots.getLast().slot(), id("birch_planks"));
        var req = new org.craftablemc.craftable.planner.CraftRequest(id("stick"), 1, false, false,
                org.craftablemc.craftable.planner.CraftRequest.PartialPolicy.EXPLICIT_SAFE, pins);
        var view = PlanView.from(input, req, org.craftablemc.craftable.planner.SearchResult.blocked(
                CraftingResultCode.MISSING_INGREDIENTS), List.of(), List.of());
        require(view.nodes().stream().filter(n -> pins.containsKey(n.path())).allMatch(n -> n.reference().isEmpty()),
                "Different pinned recipes shared a hypothetical batch");
        var graph = new PlanGraphWidget(0, 0, 480, 400, ignored -> {});
        graph.show(view);
        require(onlyNeed(graph, Items.OAK_PLANKS) != onlyNeed(graph, Items.BIRCH_PLANKS), "Different pinned routes merged in display");
        System.out.println("SHARED_BATCHES PASS diamond/repeater missing+real block=1 surplus=6 fanout/highlight/collapse pinSplit");
    }

    private static Cell onlyNeed(PlanGraphWidget graph, net.minecraft.world.item.Item item) {
        var matches = graph.items().stream().filter(c -> count(c.needs, item) > 0).toList();
        require(matches.size() == 1, "Expected one display source for " + item + ", got " + matches.size());
        return matches.getFirst();
    }

    private static void verifySharedGeometry(PlanGraphWidget graph, PlanView view, net.minecraft.world.item.Item item,
            net.minecraft.world.item.Item block, List<String> selected) {
        var demands = view.nodes().stream().filter(n -> n.needs().size() == 1 && n.needs().getFirst().is(item))
                .map(PlanView.Node::path).collect(java.util.stream.Collectors.toSet());
        require(demands.size() == 3, "Three independent demands disappeared");
        var shared = onlyNeed(graph, item);
        require(count(shared.needs, item) == 3 && Set.copyOf(shared.paths).equals(demands) && shared.paths.size() == 3,
                "Shared output lost or duplicated a demand");
        var supply = onlyNeed(graph, block);
        require(count(supply.needs, block) == 1 && shared.children.equals(List.of(supply.id)),
                "Shared product no longer comes from a single block");
        boolean actual = !view.operations().isEmpty();
        require(shared.icon().getCount() == 9 && shared.estimated.isEmpty() == actual
                        && count(shared.made, item) == (actual ? 9 : 0) && shared.operations.size() == (actual ? 1 : 0),
                "A shared batch was repeated or an explanatory batch was charged");
        require(tooltip(graph, shared).contains(text("extra_count", 6)) == actual,
                "Surplus should be shown only when the reviewed operation leaves six items");
        graph.onClick(graph.x(shared) + 8, graph.y(shared) + 8, 0);
        require(selected.equals(shared.paths), "Click lost shared constraints");
        var consumers = graph.items().stream().filter(c -> c.children.contains(shared.id))
                .map(c -> c.id).collect(java.util.stream.Collectors.toSet());
        if (item == Items.REDSTONE) {
            var torch = onlyNeed(graph, Items.REDSTONE_TORCH);
            require(count(torch.needs, Items.REDSTONE_TORCH) == 2 && torch.paths.size() == 2
                            && consumers.equals(Set.of(torch.id, "0")),
                    "Shared dust must feed both torches and the repeater");
        } else require(consumers.equals(Set.of("0")), "Diamonds acquired an unrelated consumer");
        GraphRoutingScenario.verifyGeometry(graph, "shared-" + item);
    }

    private static void verifyAlignmentBoundaries() throws Exception {
        // 中文：小型不可变投影复用真实控件，不因测试新增索引、求解器、图渲染器或客户端入口。
        // A tiny immutable projection reuses the real widget. No extra index,
        // solver, graph renderer or client entry is introduced by these cases.
        var nodes = new ArrayList<>(List.of(
                node("0", stack(Items.REPEATER, 1), ItemStack.EMPTY, id("repeater")),
                node("0.0", stack(Items.REDSTONE_TORCH, 2), ItemStack.EMPTY, id("redstone_torch")),
                node("0.0.0", stack(Items.REDSTONE, 2), stack(Items.REDSTONE, 9), id("redstone_from_block")),
                node("0.0.0.0", stack(Items.REDSTONE_BLOCK, 1), ItemStack.EMPTY, null),
                node("0.0.1", stack(Items.STICK, 2), ItemStack.EMPTY, null),
                new PlanView.Node("0.1", List.of(stack(Items.REDSTONE, 1)), List.of(), List.of(), false, false, "0.0.0", ItemStack.EMPTY, 0),
                node("0.2", stack(Items.STONE, 3), ItemStack.EMPTY, null)));
        var graph = new PlanGraphWidget(0, 0, 480, 400, ignored -> {});
        graph.show(view(nodes, List.of()));
        verifySharedOutput(graph, "0.0.0", "0.1", Items.REDSTONE);
        var distinct = new ArrayList<>(nodes);
        distinct.set(5, new PlanView.Node("0.1", List.of(stack(Items.REDSTONE, 1)), List.of(),
                List.of(id("other_redstone")), false, false, "0.0.0", ItemStack.EMPTY, 0));
        graph.show(view(distinct, List.of()));
        require(cell(graph, "0.0.0") != cell(graph, "0.1"), "Different recipes shared a producer");
        var named = stack(Items.REDSTONE, 1);
        named.set(DataComponents.CUSTOM_NAME, Component.literal("Distinct dust"));
        distinct.set(5, new PlanView.Node("0.1", List.of(named), List.of(), List.of(), false, false, "0.0.0", ItemStack.EMPTY, 0));
        graph.show(view(distinct, List.of()));
        require(cell(graph, "0.0.0") != cell(graph, "0.1"), "Different components shared a producer");
        distinct.set(5, node("0.1", stack(Items.REDSTONE, 1), stack(Items.REDSTONE, 9), id("redstone_from_block")));
        distinct.add(node("0.1.0", stack(Items.REDSTONE_BLOCK, 1), ItemStack.EMPTY, null));
        graph.show(view(distinct, List.of()));
        require(cell(graph, "0.0.0") != cell(graph, "0.1"), "Equal icons invented shared supply");

        var multiple = new ArrayList<>(nodes);
        multiple.add(node("0.3", stack(Items.DIAMOND_PICKAXE, 1), ItemStack.EMPTY, id("diamond_pickaxe")));
        multiple.add(node("0.3.0", stack(Items.DIAMOND, 2), stack(Items.DIAMOND, 9), id("diamond_from_block")));
        multiple.add(node("0.3.0.0", stack(Items.DIAMOND_BLOCK, 1), ItemStack.EMPTY, null));
        multiple.add(new PlanView.Node("0.4", List.of(stack(Items.DIAMOND, 1)), List.of(), List.of(), false, false, "0.3.0", ItemStack.EMPTY, 0));
        graph.show(view(multiple, List.of()));
        verifyRoutingSafety(graph);
        verifySharedOutput(graph, "0.0.0", "0.1", Items.REDSTONE);
        verifySharedOutput(graph, "0.3.0", "0.4", Items.DIAMOND);

        // 中文：无关来源共用绘制列时仍须可见，统一布局不能执意保留坏基线的交叉。
        // An unrelated source shares the same drawing column. The unified
        // layout must keep it visible, not preserve a bad baseline's crossing.
        nodes.add(node("0.2.0", stack(Items.COBBLESTONE, 3), ItemStack.EMPTY, id("fixture_stone")));
        nodes.add(node("0.2.0.0", stack(Items.COAL, 1), ItemStack.EMPTY, null));
        var view = view(nodes, List.of());
        var identity = view.reviewIdentity();
        graph.show(view);
        verifyRoutingSafety(graph);
        require(identity.equals(view.reviewIdentity()), "Layout changed authority");
        System.out.println("GRAPH_LAYOUT_BOUNDARIES PASS recipe/component/source isolation multiGroup/obstacle paths/authority=preserved");
    }

    private static void verifySharedOutput(PlanGraphWidget graph, String producer, String demand, net.minecraft.world.item.Item item) {
        var output = onlyNeed(graph, item);
        require(Set.copyOf(output.paths).equals(Set.of(producer, demand)) && count(output.needs, item) == 3
                        && count(output.made, item) == 9 && graph.items().stream().filter(c -> c.children.contains(output.id)).count() == 2,
                "Shared output lost a distinct demand or duplicated its batch");
        require(!tooltip(graph, output).contains(text("extra_count", 6)),
                "Made minus demand alone cannot prove six spare items without net surplus evidence");
    }

    private static void verifyRoutingSafety(PlanGraphWidget graph) {
        GraphRoutingScenario.verifyGeometry(graph, "alignment-boundaries");
        var score = PlanGraphRouting.score(graph.routingNodes(), graph.connections());
        require(score.hits() == 0 && score.overlaps() == 0 && score.contacts() == 0,
                "Routing retained an ambiguous/obstructed baseline: " + score);
    }

    private static PlanView.Node missing(String path, net.minecraft.world.item.Item item) {
        return new PlanView.Node(path, List.of(stack(item, 1)), List.of(), List.of(), true, true, "", ItemStack.EMPTY, 0);
    }

    static void capture(PlanGraphWidget graph, String name) throws Exception {
        capture(graph, name, "");
    }

    static void capture(PlanGraphWidget graph, String name, String hoverId) throws Exception {
        // 中文：离屏绘制已有控件，不引入替代渲染器，也不改实际嵌入层、世界库存或网络请求。
        // Render the existing widget offscreen: no alternate renderer, live
        // overlay mutation, world stock, network request or extra test entry.
        var mc = Minecraft.getInstance();
        var window = mc.getWindow();
        var rendered = new PlanGraphWidget(0, 0, window.getGuiScaledWidth(), window.getGuiScaledHeight(), ignored -> {});
        @SuppressWarnings("unchecked") var groups = (java.util.Map<String, Object>) field(graph, "alternativeGroups");
        rendered.show((PlanView) field(graph, "view"), groups);
        var projection = new org.joml.Matrix4f(com.mojang.blaze3d.systems.RenderSystem.getProjectionMatrix());
        var sorting = com.mojang.blaze3d.systems.RenderSystem.getVertexSorting();
        var target = new com.mojang.blaze3d.pipeline.TextureTarget(window.getWidth(), window.getHeight(), true,
                Minecraft.ON_OSX);
        try {
            target.bindWrite(true);
            com.mojang.blaze3d.systems.RenderSystem.setProjectionMatrix(new org.joml.Matrix4f()
                    .setOrtho(0, window.getGuiScaledWidth(), window.getGuiScaledHeight(), 0, 1000, 21000),
                    com.mojang.blaze3d.vertex.VertexSorting.ORTHOGRAPHIC_Z);
            var graphics = new net.minecraft.client.gui.GuiGraphics(mc, mc.renderBuffers().bufferSource());
            graphics.pose().translate(0, 0, -11000);
            int mouseX = -1, mouseY = -1;
            if (!hoverId.isEmpty()) {
                var hover = rendered.routingNodes().stream().filter(n -> n.id().equals(hoverId)).findFirst().orElseThrow();
                mouseX = rendered.x(hover.id()) + hover.size() / 2;
                mouseY = rendered.y(hover.id()) + hover.size() / 2;
                require(rendered.isMouseOver(mouseX, mouseY), "Hovered graph item outside viewport " + hoverId);
            }
            rendered.render(graphics, mouseX, mouseY, 0);
            graphics.flush();
            var directory = mc.gameDirectory.toPath().resolve("screenshots");
            java.nio.file.Files.createDirectories(directory);
            try (var pixels = net.minecraft.client.Screenshot.takeScreenshot(target)) {
                pixels.writeToFile(directory.resolve("graph-sibling-" + name + ".png"));
            }
        } finally {
            com.mojang.blaze3d.systems.RenderSystem.setProjectionMatrix(projection, sorting);
            target.destroyBuffers(); mc.getMainRenderTarget().bindWrite(true);
        }
    }

    private static PlanView view(List<PlanView.Node> nodes, List<PlanView.Operation> ops) {
        int batches = (int) ops.stream().filter(op -> op.path().equals("0")).count();
        return new PlanView(CraftingResultCode.CREATED, true, true, batches, nodes, ops, List.of(), List.of(), List.of(), List.of(), List.of());
    }
    private static PlanView.Node node(String path, ItemStack need, ItemStack made, ResourceLocation recipe) {
        return new PlanView.Node(path, List.of(need), made.isEmpty() ? List.of() : List.of(made),
                recipe == null ? List.of() : List.of(recipe), false, false, "", ItemStack.EMPTY, 0);
    }
    private static PlanView.Operation op(ResourceLocation recipe, String path, List<ItemStack> inputs, ItemStack output,
            List<ItemStack> remainders) {
        return new PlanView.Operation(recipe, path, inputs, output, remainders, java.util.Collections.nCopies(inputs.size(), -1));
    }
    private static ItemStack stack(net.minecraft.world.item.Item item, int count) { return new ItemStack(item, count); }
    private static ResourceLocation id(String id) { return ResourceLocation.withDefaultNamespace(id); }
    private static String text(String key, Object... args) { return Component.translatable("screen.craftable.plan." + key, args).getString(); }
    private static String amount(int count, net.minecraft.world.item.Item item) { return text("item_count", count, new ItemStack(item).getHoverName()); }
    private static String made(int count, net.minecraft.world.item.Item item) {
        return text("made", count, new ItemStack(item).getHoverName());
    }
    private static Cell cell(PlanGraphWidget graph, String id) {
        return graph.items().stream().filter(c -> id.equals(c.id)).findFirst()
                .orElseThrow(() -> new AssertionError("Missing graph cell " + id));
    }
    private static int count(List<ItemStack> stacks, net.minecraft.world.item.Item item) {
        return stacks.stream().filter(s -> s.is(item)).mapToInt(ItemStack::getCount).sum();
    }
    private static List<String> tooltip(PlanGraphWidget graph, Cell cell) {
        return graph.tooltip(cell).stream().map(Component::getString).toList();
    }
    private static List<String> stepTooltip(PlanGraphWidget graph, Cell cell) {
        return graph.stepTooltip(cell).stream().map(Component::getString).toList();
    }
    private static Object field(Object obj, String name) throws Exception {
        var field = obj.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(obj);
    }
    private static void require(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}
