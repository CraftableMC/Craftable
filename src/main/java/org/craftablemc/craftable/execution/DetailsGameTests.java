package org.craftablemc.craftable.execution;

import java.util.List;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.network.connection.ConnectionType;
import org.craftablemc.craftable.Craftable;
import org.craftablemc.craftable.network.CraftingDetailPayloads;
import org.craftablemc.craftable.planner.CraftRequest;
import org.craftablemc.craftable.planner.PlanView;
import org.craftablemc.craftable.planner.SearchBudget;
import org.craftablemc.craftable.recipe.CraftingRecipes;

/** 核对解释图与真实有序成本分离：共享展示不得制造材料、已完成根或截断后仍可执行的令牌。
 * Keeps explanations separate from actual ordered costs: shared display nodes
 * must not fabricate stock, completed roots or executable tokens after truncation. */
@GameTestHolder(Craftable.MOD_ID)
@PrefixGameTestTemplate(false)
public final class DetailsGameTests {
    private static final String EMPTY = "bastion/mobs/empty";

    @GameTest(templateNamespace = "minecraft", template = EMPTY)
    public static void oversizedDetailsReplaceBothGraphAndConfirmationToken(GameTestHelper helper) {
        // 不能只验证包大小；被隐藏的超大视图若仍带真实令牌，玩家便可能确认未见过的计划。
        // Size alone is insufficient: a hidden oversized view retaining a real
        // token could let the player confirm a plan they never reviewed.
        var player = PlanningTestSupport.player(helper);
        var buffer = new net.minecraft.network.RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), player.registryAccess(), ConnectionType.OTHER);
        try {
            var large = new ItemStack(Items.DIAMOND);
            large.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                    net.minecraft.network.chat.Component.literal("x".repeat(30000)));
            var view = new PlanView(org.craftablemc.craftable.api.CraftingResultCode.CREATED, true, true, 1,
                    List.of(), List.of(), List.of(large, large, large), List.of(new ItemStack(Items.STICK)),
                    List.of(), List.of(), List.of());
            var payload = new org.craftablemc.craftable.network.CraftingDetailPayloads.PreviewResponse(0, 7,
                    new CraftingService.Draft(java.util.UUID.randomUUID(), view, new PlanView.Choices(List.of(), false), false));
            org.craftablemc.craftable.network.CraftingDetailPayloads.PreviewResponse.CODEC.encode(buffer, payload);
            helper.assertTrue(buffer.readableBytes() < 65536, "oversized detail escaped byte cap");
            var decoded = org.craftablemc.craftable.network.CraftingDetailPayloads.PreviewResponse.CODEC.decode(buffer);
            helper.assertValueEqual(decoded.draft().token(), org.craftablemc.craftable.network.CraftingDetailPayloads.NO_TOKEN,
                    "hidden plan retained executable token");
            helper.assertValueEqual(decoded.draft().view().code(),
                    org.craftablemc.craftable.api.CraftingResultCode.SEARCH_BUDGET_EXCEEDED, "oversize not explicit");
            helper.assertFalse(decoded.draft().view().complete(), "truncated view called complete");
            var local = org.craftablemc.craftable.network.CraftingDetailPayloads.boundedLocal(payload.draft(), player.registryAccess());
            helper.assertValueEqual(local.view().code(), org.craftablemc.craftable.api.CraftingResultCode.SEARCH_BUDGET_EXCEEDED,
                    "local display bypassed the wire size bound");
        } finally { buffer.release(); PlanningTestSupport.remove(player); }
        helper.succeed();
    }

    @GameTest(templateNamespace = "minecraft", template = EMPTY)
    public static void graphKeepsActualSharedOriginsAndNetCosts(GameTestHelper helper) {
        var player = PlanningTestSupport.player(helper);
        try {
            var result = PlanningTestSupport.search(player, "diamond_pickaxe", 1, false, true,
                    new ItemStack(Items.OAK_LOG), new ItemStack(Items.DIAMOND, 3));
            var view = PlanView.from(new CraftingRecipes(player, true), request("diamond_pickaxe"), result, List.of(), java.util.List.of());
            helper.assertTrue(view.complete(), "incomplete ordinary display");
            helper.assertValueEqual(view.operations().size(), 3, "operation count");
            helper.assertValueEqual(PlanningTestSupport.count(view.consumed(), Items.OAK_LOG), 1, "net log cost");
            helper.assertValueEqual(PlanningTestSupport.count(view.consumed(), Items.OAK_PLANKS), 0, "intermediate counted as stock");
            helper.assertValueEqual(view.operations().get(2).inputOrigins().stream().filter(i -> i == 1).count(),
                    2L, "both stick inputs must reference the same producing batch");
            view.consumed().getFirst().setCount(60);
            helper.assertValueEqual(PlanningTestSupport.count(view.consumed(), Items.OAK_LOG), 1, "mutable display cost escaped");
            var stickPath = result.plan().orElseThrow().steps().get(1).path();
            var choices = view.choices(new CraftingRecipes(player, true), request("diamond_pickaxe"), stickPath);
            helper.assertTrue(choices.candidates().stream().anyMatch(c -> c.recipe().getPath().equals("stick"))
                    && choices.candidates().stream().anyMatch(c -> c.recipe().getPath().equals("stick_from_bamboo_item")),
                    "missing alternative stick recipes");
            helper.assertTrue(view.choices(new CraftingRecipes(player, true), request("diamond_pickaxe"), "0.8.8.8")
                    .candidates().isEmpty(), "undisplayed demand exposed candidates");
            var buffer = new net.minecraft.network.RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), player.registryAccess(), ConnectionType.OTHER);
            try {
                var payload = new org.craftablemc.craftable.network.CraftingDetailPayloads.PreviewResponse(0, 1,
                        new CraftingService.Draft(java.util.UUID.randomUUID(), view, choices, true));
                org.craftablemc.craftable.network.CraftingDetailPayloads.PreviewResponse.CODEC.encode(buffer, payload);
                helper.assertTrue(buffer.readableBytes() < 65536, "ordinary graph exceeds byte cap");
                var decoded = org.craftablemc.craftable.network.CraftingDetailPayloads.PreviewResponse.CODEC.decode(buffer);
                helper.assertTrue(decoded.draft().timedOrder(), "wire lost timed order requirement");
                helper.assertValueEqual(decoded.draft().view().operations().get(2).inputOrigins(),
                        view.operations().get(2).inputOrigins(), "wire lost shared origins");
                helper.assertValueEqual(org.craftablemc.craftable.planner.CraftPlan.stackKeys(decoded.draft().view().consumed()),
                        org.craftablemc.craftable.planner.CraftPlan.stackKeys(view.consumed()), "wire changed costs");
                helper.assertValueEqual(decoded.draft().view().reviewIdentity(), view.reviewIdentity(),
                        "new stack objects or wire token changed the reviewed values");
                var changed = new PlanView(view.code(), view.workbench(), view.complete(), view.completedBatches(),
                        view.nodes(), view.operations(), view.consumed(), view.primary(), view.surplus(),
                        List.of(new ItemStack(Items.OAK_PLANKS)), view.missing());
                helper.assertFalse(changed.reviewIdentity().equals(view.reviewIdentity()),
                        "new overflow must require another explicit review");
            } finally { buffer.release(); }
        } finally { PlanningTestSupport.remove(player); }
        helper.succeed();
    }

    @GameTest(templateNamespace = "minecraft", template = EMPTY)
    public static void cappedWoolChoicesKeepTheDisplayedRecipe(GameTestHelper helper) {
        // 画的中间一格能用任意羊毛。16 种染色配方按 ID 都排在线织白色羊毛之前。
        // Every dye recipe sorts before the string route that actually supplies this painting.
        var player = PlanningTestSupport.player(helper);
        try {
            var catalog = new CraftingRecipes(player, true);
            var result = PlanningTestSupport.search(player, "painting", 1, false, true,
                    new ItemStack(Items.STICK, 8), new ItemStack(Items.STRING, 4));
            var request = request("painting");
            var view = PlanView.from(catalog, request, result, List.of(), List.of());
            var wool = ResourceLocation.withDefaultNamespace("white_wool_from_string");
            var node = view.nodes().stream().filter(n -> n.recipes().contains(wool)).findFirst().orElseThrow();
            var choices = view.choices(catalog, request, node.path());
            var ids = choices.candidates().stream().map(PlanView.Candidate::recipe).toList();
            helper.assertTrue(choices.truncated(), "a partial wool catalog was presented as complete");
            helper.assertValueEqual(ids.stream().distinct().count(), (long) SearchBudget.MAX_CANDIDATES,
                    "reserving the active recipe changed the candidate budget or duplicated a card");
            helper.assertTrue(ids.contains(wool), "the card limit hid the active string-to-wool recipe");
        } finally { PlanningTestSupport.remove(player); }
        helper.succeed();
    }

    @GameTest(templateNamespace = "minecraft", template = EMPTY)
    public static void blockedExplanationNeverFabricatesCostsOrCompletedRoot(GameTestHelper helper) {
        var player = PlanningTestSupport.player(helper);
        try {
            var result = PlanningTestSupport.search(player, "diamond_pickaxe", 1, true, true,
                    new ItemStack(Items.OAK_LOG));
            var view = PlanView.from(new CraftingRecipes(player, true), request("diamond_pickaxe").withPartial(true), result, List.of(), java.util.List.of());
            helper.assertTrue(view.complete(), "bounded partial display");
            helper.assertValueEqual(view.completedBatches(), 0, "invented completed root");
            helper.assertValueEqual(PlanningTestSupport.count(view.primary(), Items.STICK), 4, "partial frontier");
            helper.assertValueEqual(PlanningTestSupport.count(view.consumed(), Items.DIAMOND), 0, "explanation consumed diamonds");
            helper.assertTrue(view.nodes().stream().anyMatch(n -> n.path().equals("0") && n.explanation()),
                    "blocked root shown as actual operation");
            helper.assertValueEqual(view.operations().size(), 2, "explanation appended fake operations");
            helper.assertTrue(view.nodes().stream().filter(n -> !n.explanation())
                    .allMatch(n -> n.toProduce() == 0 && n.estimated().isEmpty()),
                    "a real partial frontier also acquired an estimated supply");
            helper.assertTrue(view.nodes().stream().anyMatch(n -> !n.reference().isEmpty()),
                    "partial explanation did not share actual stick frontier");
            helper.assertTrue(view.nodes().stream().noneMatch(n -> n.recipes().stream().anyMatch(id -> id.getPath().equals("diamond_block"))),
                    "missing diamonds explained as a redundant conversion cycle");
        } finally { PlanningTestSupport.remove(player); }
        helper.succeed();
    }

    @GameTest(templateNamespace = "minecraft", template = EMPTY)
    public static void missingWoodExplanationUsesRawDemandAndSelectedOutput(GameTestHelper helper) {
        var player = PlanningTestSupport.player(helper);
        try {
            var catalog = new CraftingRecipes(player, true);
            var blocked = org.craftablemc.craftable.planner.SearchResult.blocked(
                    org.craftablemc.craftable.api.CraftingResultCode.MISSING_INGREDIENTS);
            var boat = PlanView.from(catalog, request("oak_boat"), blocked, List.of(), java.util.List.of());
            helper.assertTrue(boat.nodes().stream().noneMatch(n -> n.recipes().stream()
                    .anyMatch(id -> id.getPath().equals("oak_wood"))), "default missing log was processed into wood first");
            helper.assertTrue(boat.operations().isEmpty() && boat.consumed().isEmpty(), "explanation fabricated execution costs");
            var explicitWood = new CraftRequest(ResourceLocation.withDefaultNamespace("oak_planks"), 1, false, false,
                    CraftRequest.PartialPolicy.EXPLICIT_SAFE, java.util.Map.of("0.0", ResourceLocation.withDefaultNamespace("oak_wood")));
            var wood = PlanView.from(catalog, explicitWood, blocked, List.of(), java.util.List.of());
            var selected = wood.nodes().stream().filter(n -> n.path().equals("0.0")).findFirst().orElseThrow();
            helper.assertTrue(selected.needs().size() == 1 && selected.needs().getFirst().is(Items.OAK_WOOD)
                    && !selected.alternatives(), "explicit wood recipe was still labeled as an oak log");
            helper.assertTrue(selected.recipes().contains(ResourceLocation.withDefaultNamespace("oak_wood")),
                    "display simplification suppressed an explicit selection");
            helper.assertValueEqual(wood.nodes().stream().filter(n -> n.path().startsWith("0.0."))
                    .flatMap(n -> n.needs().stream()).filter(s -> s.is(Items.OAK_LOG)).mapToInt(ItemStack::getCount).sum(),
                    4, "explicit wood inputs are not four logs");
            var birchRequest = new CraftRequest(ResourceLocation.withDefaultNamespace("stick"), 1, false, false,
                    CraftRequest.PartialPolicy.EXPLICIT_SAFE, java.util.Map.of("0.0", ResourceLocation.withDefaultNamespace("birch_planks")));
            var birch = PlanView.from(catalog, birchRequest, blocked, List.of(), java.util.List.of());
            var planks = birch.nodes().stream().filter(n -> n.path().equals("0.0")).findFirst().orElseThrow();
            helper.assertTrue(planks.needs().size() == 1 && planks.needs().getFirst().is(Items.BIRCH_PLANKS),
                    "changing planks recipe did not change its displayed output");
            helper.assertTrue(ItemStack.matches(planks.estimated(), new ItemStack(Items.BIRCH_PLANKS, 4)),
                    "the projected batch ignored the selected planks variant");
            helper.assertTrue(birch.operations().isEmpty() && birch.consumed().isEmpty()
                    && birch.code() == blocked.code(), "selection explanation became an executable plan");
        } finally { PlanningTestSupport.remove(player); }
        helper.succeed();
    }

    @GameTest(templateNamespace = "minecraft", template = EMPTY)
    public static void goldBlockSketchSharesOutputWithoutSettlingIt(GameTestHelper helper) {
        // 八格共用一批。两件胸甲加一锭现货时，首格同时有库存和补做，不能靠分支总需求倒推产量。
        // Eight slots share a batch. For two chestplates the first slot mixes loose gold and a top-up.
        var player = PlanningTestSupport.player(helper);
        var buffer = new net.minecraft.network.RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(),
                player.registryAccess(), ConnectionType.OTHER);
        try {
            var catalog = new CraftingRecipes(player, true);
            var split = producer(catalog, Items.GOLD_INGOT, Items.GOLD_BLOCK);
            var root = request("golden_chestplate").recipe();
            var pins = new java.util.TreeMap<String, ResourceLocation>();
            catalog.find(root).requirements().forEach(r -> pins.put("0." + r.slot(), split.id()));
            var blocked = org.craftablemc.craftable.planner.SearchResult.blocked(
                    org.craftablemc.craftable.api.CraftingResultCode.MISSING_INGREDIENTS);
            for (int batches : List.of(1, 2)) {
                var req = new CraftRequest(root, batches, false, false, CraftRequest.PartialPolicy.EXPLICIT_SAFE, pins);
                var view = PlanView.from(catalog, req, blocked, List.of(),
                        batches == 1 ? List.of() : List.of(new ItemStack(Items.GOLD_INGOT)));
                var draft = new CraftingService.Draft(CraftingDetailPayloads.NO_TOKEN, view, new PlanView.Choices(List.of(), false), false);
                var local = CraftingDetailPayloads.boundedLocal(draft, player.registryAccess());
                CraftingDetailPayloads.PreviewResponse.CODEC.encode(buffer, new CraftingDetailPayloads.PreviewResponse(0, 1, draft));
                var remote = CraftingDetailPayloads.PreviewResponse.CODEC.decode(buffer).draft();
                for (var displayed : List.of(local, remote)) {
                    var sketch = displayed.view();
                    var ingots = sketch.nodes().stream().filter(n -> pins.containsKey(n.path())).toList();
                    var source = ingots.stream().filter(n -> !n.estimated().isEmpty()).findFirst().orElseThrow();
                    source.estimated().setCount(1);
                    helper.assertTrue(ItemStack.matches(source.estimated(), new ItemStack(Items.GOLD_INGOT, 9 * batches))
                            && source.toProduce() == 1 && source.needs().getFirst().getCount() == batches,
                            "whole output, loose stock and first branch allocation were conflated");
                    helper.assertValueEqual(ingots.stream().filter(n -> n.reference().equals(source.path())
                            && n.estimated().isEmpty() && n.toProduce() == batches).count(), 7L, "shared batch lost its allocation");
                    helper.assertValueEqual(displayed.token(), CraftingDetailPayloads.NO_TOKEN, "a forecast authorized production");
                    helper.assertTrue(sketch.operations().isEmpty() && sketch.consumed().isEmpty()
                            && sketch.surplus().isEmpty() && sketch.primary().isEmpty(), "a forecast became real goods");
                    helper.assertValueEqual(sketch.reviewIdentity(), new PlanView(sketch.code(), sketch.workbench(), true,
                            0, List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of()).reviewIdentity(),
                            "explanatory quantities entered confirmation identity");
                }
                buffer.clear();
            }
        } finally { buffer.release(); PlanningTestSupport.remove(player); }
        helper.succeed();
    }

    @GameTest(templateNamespace = "minecraft", template = EMPTY)
    public static void missingDiamondBranchesShareRoundedBatchesWithoutExecution(GameTestHelper helper) {
        // 变化批数和现有零散钻石以暴露逐需求取整的重复块成本；共享仅用于解释，不能生成真实操作。
        // Vary batches and loose stock to expose duplicated per-demand rounding;
        // explanation sharing must never manufacture actual operations.
        var player = PlanningTestSupport.player(helper);
        try {
            var catalog = new CraftingRecipes(player, true);
            var split = producer(catalog, Items.DIAMOND, Items.DIAMOND_BLOCK);
            var pins = new java.util.TreeMap<String, ResourceLocation>();
            catalog.find(ResourceLocation.withDefaultNamespace("diamond_pickaxe")).requirements().stream()
                    .filter(r -> r.ingredient().test(new ItemStack(Items.DIAMOND)))
                    .forEach(r -> pins.put("0." + r.slot(), split.id()));
            for (int batches : List.of(1, 6)) for (int existing : List.of(0, 1, 4)) {
                var req = new CraftRequest(ResourceLocation.withDefaultNamespace("diamond_pickaxe"), batches,
                        false, false, CraftRequest.PartialPolicy.EXPLICIT_SAFE, pins);
                var view = PlanView.from(catalog, req, org.craftablemc.craftable.planner.SearchResult.blocked(
                        org.craftablemc.craftable.api.CraftingResultCode.MISSING_INGREDIENTS), List.of(),
                        existing == 0 ? List.of() : List.of(new ItemStack(Items.DIAMOND, existing)));
                int expected = (Math.max(0, batches * 3 - existing) + 8) / 9;
                helper.assertValueEqual(view.nodes().stream().flatMap(n -> n.needs().stream())
                        .filter(s -> s.is(Items.DIAMOND_BLOCK)).mapToInt(ItemStack::getCount).sum(), expected,
                        "per-demand rounding duplicated diamond blocks (batches=" + batches + ", existing=" + existing + ")");
                helper.assertValueEqual(view.nodes().stream().filter(n -> pins.containsKey(n.path()))
                        .flatMap(n -> n.needs().stream()).filter(s -> s.is(Items.DIAMOND)).mapToInt(ItemStack::getCount).sum(),
                        batches * 3, "shared production lost individual diamond demands");
                helper.assertTrue(view.operations().isEmpty() && view.consumed().isEmpty() && view.primary().isEmpty()
                        && view.code() == org.craftablemc.craftable.api.CraftingResultCode.MISSING_INGREDIENTS,
                        "hypothetical batch authorized execution");
                if (batches == 1 && existing == 0) helper.assertValueEqual(view.nodes().stream()
                        .filter(n -> pins.containsKey(n.path()) && !n.reference().isEmpty()).count(), 2L, "shared demands lost references");
            }
        } finally { PlanningTestSupport.remove(player); }
        helper.succeed();
    }

    @GameTest(templateNamespace = "minecraft", template = EMPTY)
    public static void repeaterExplanationSharesBlockAcrossTreeDepths(GameTestHelper helper) {
        var player = PlanningTestSupport.player(helper);
        try {
            var catalog = new CraftingRecipes(player, true);
            var split = producer(catalog, Items.REDSTONE, Items.REDSTONE_BLOCK);
            var pins = redstonePins(catalog, split.id());
            var req = new CraftRequest(ResourceLocation.withDefaultNamespace("repeater"), 1,
                    false, false, CraftRequest.PartialPolicy.EXPLICIT_SAFE, pins);
            var view = PlanView.from(catalog, req, org.craftablemc.craftable.planner.SearchResult.blocked(
                    org.craftablemc.craftable.api.CraftingResultCode.MISSING_INGREDIENTS), List.of(),
                    List.of(new ItemStack(Items.STICK, 2), new ItemStack(Items.STONE, 3)));
            helper.assertValueEqual(view.nodes().stream().flatMap(n -> n.needs().stream())
                    .filter(s -> s.is(Items.REDSTONE_BLOCK)).mapToInt(ItemStack::getCount).sum(), 1,
                    "torch and direct dust demands duplicated a redstone block");
            helper.assertValueEqual(view.nodes().stream().filter(n -> n.recipes().contains(split.id()))
                    .flatMap(n -> n.needs().stream()).filter(s -> s.is(Items.REDSTONE)).mapToInt(ItemStack::getCount).sum(), 3,
                    "three dust demands lost their quantities");
            helper.assertTrue(view.operations().isEmpty() && view.consumed().isEmpty(), "missing block fabricated real steps");
            var boat = PlanView.from(catalog, request("oak_boat"), org.craftablemc.craftable.planner.SearchResult.blocked(
                    org.craftablemc.craftable.api.CraftingResultCode.MISSING_INGREDIENTS), List.of(), java.util.List.of());
            helper.assertValueEqual(boat.nodes().stream().flatMap(n -> n.needs().stream())
                    .filter(s -> s.is(Items.OAK_LOG)).mapToInt(ItemStack::getCount).sum(), 2,
                    "five plank demands should use two batches, not five logs");
        } finally { PlanningTestSupport.remove(player); }
        helper.succeed();
    }

    @GameTest(templateNamespace = "minecraft", template = EMPTY)
    public static void sharedBlockPlansKeepExactTransactionCostsAndSurplus(GameTestHelper helper) {
        for (String target : List.of("diamond_pickaxe", "repeater")) {
            var player = PlanningTestSupport.player(helper);
            var block = target.equals("repeater") ? Items.REDSTONE_BLOCK : Items.DIAMOND_BLOCK;
            var loose = target.equals("repeater") ? Items.REDSTONE : Items.DIAMOND;
            var output = target.equals("repeater") ? Items.REPEATER : Items.DIAMOND_PICKAXE;
            var source = new net.minecraft.world.SimpleContainer(new ItemStack(block), new ItemStack(Items.STICK, 2),
                    target.equals("repeater") ? new ItemStack(Items.STONE, 3) : ItemStack.EMPTY);
            try {
                var result = PlanningTestSupport.search(player, target, 1, false, true,
                        List.of(source.getItem(0), source.getItem(1), source.getItem(2)).stream()
                                .filter(s -> !s.isEmpty()).toArray(ItemStack[]::new));
                var plan = result.plan().orElseThrow(() -> new AssertionError(result));
                var view = PlanView.from(new CraftingRecipes(player, true), request(target), result, List.of(), java.util.List.of());
                helper.assertValueEqual(PlanningTestSupport.count(view.consumed(), block), 1, "actual block cost");
                helper.assertValueEqual(PlanningTestSupport.count(plan.surplus(), loose), 6, "shared batch surplus");
                var snapshot = TransactionTestSupport.snapshot(player, source);
                var delivery = MainInventoryInsertion.simulate(player.getInventory(), plan, snapshot, false);
                helper.assertValueEqual(CraftingTransaction.execute(player, plan, snapshot, delivery),
                        org.craftablemc.craftable.api.CraftingResultCode.CREATED, "shared batch transaction");
                helper.assertTrue(source.isEmpty(), "transaction left input behind");
                helper.assertValueEqual(player.getInventory().countItem(output), 1, "target quantity");
                helper.assertValueEqual(player.getInventory().countItem(loose), 6, "transaction lost surplus");
            } finally { PlanningTestSupport.remove(player); }
        }
        helper.succeed();
    }

    @GameTest(templateNamespace = "minecraft", template = EMPTY)
    public static void defaultExplanationStopsInverseButKeepsExplicitAndRealConversion(GameTestHelper helper) {
        // 同时检查默认解释、明确固定选择和真实可执行路线，防止展示去环被误用成求解器的全局裁剪。
        // Compare default explanation, explicit pins and executable routes so
        // display cycle simplification cannot become global solver pruning.
        var player = PlanningTestSupport.player(helper);
        try {
            var catalog = new CraftingRecipes(player, true);
            var split = producer(catalog, Items.IRON_INGOT, Items.IRON_BLOCK);
            var pins = new java.util.TreeMap<String, ResourceLocation>();
            catalog.find(ResourceLocation.withDefaultNamespace("iron_pickaxe")).requirements().stream()
                    .filter(r -> r.ingredient().test(new ItemStack(Items.IRON_INGOT)))
                    .forEach(r -> pins.put("0." + r.slot(), split.id()));
            var req = new CraftRequest(ResourceLocation.withDefaultNamespace("iron_pickaxe"), 1,
                    false, false, CraftRequest.PartialPolicy.EXPLICIT_SAFE, pins);
            var blocked = org.craftablemc.craftable.planner.SearchResult.blocked(
                    org.craftablemc.craftable.api.CraftingResultCode.MISSING_INGREDIENTS);
            var view = PlanView.from(catalog, req, blocked, List.of(), List.of(new ItemStack(Items.STICK, 2)));
            helper.assertValueEqual(view.nodes().stream().flatMap(n -> n.needs().stream())
                    .filter(s -> s.is(Items.IRON_BLOCK)).mapToInt(ItemStack::getCount).sum(), 1, "missing block rounded twice");
            helper.assertTrue(view.nodes().stream().noneMatch(n -> n.recipes().contains(ResourceLocation.withDefaultNamespace("iron_block"))),
                    "default display rebuilt the block it proposed breaking");
            helper.assertTrue(view.operations().isEmpty() && view.consumed().isEmpty(), "explanation authorized a conversion");
            var source = view.nodes().stream().filter(n -> n.needs().stream().anyMatch(s -> s.is(Items.IRON_BLOCK)))
                    .findFirst().orElseThrow();
            pins.put(source.path(), ResourceLocation.withDefaultNamespace("iron_block"));
            var explicit = PlanView.from(catalog, new CraftRequest(req.recipe(), 1, false, false,
                    CraftRequest.PartialPolicy.EXPLICIT_SAFE, pins), blocked, List.of(), java.util.List.of());
            helper.assertTrue(explicit.nodes().stream().anyMatch(n -> n.path().equals(source.path())
                    && n.recipes().contains(ResourceLocation.withDefaultNamespace("iron_block"))),
                    "default simplification suppressed explicit block choice");
            for (String target : List.of("iron_pickaxe", "iron_block")) {
                var result = PlanningTestSupport.search(player, target, 1, false, true,
                        target.equals("iron_block") ? new ItemStack(Items.IRON_INGOT, 9) : new ItemStack(Items.IRON_BLOCK),
                        new ItemStack(Items.STICK, 2));
                helper.assertTrue(result.plan().isPresent(), "real conversion was incorrectly pruned: " + target);
                var real = PlanView.from(catalog, request(target), result, List.of(), java.util.List.of());
                helper.assertTrue(real.operations().stream().anyMatch(o -> o.recipe().equals(
                        target.equals("iron_block") ? ResourceLocation.withDefaultNamespace("iron_block") : split.id())),
                        "display hid executable conversion");
            }
        } finally { PlanningTestSupport.remove(player); }
        helper.succeed();
    }

    @GameTest(templateNamespace = "minecraft", template = EMPTY)
    public static void unknownColorSketchStopsRecoloringWithoutChangingMissingEvidence(GameTestHelper helper) {
        var player = PlanningTestSupport.player(helper);
        try {
            var catalog = new CraftingRecipes(player, true);
            var request = request("red_carpet").withBatches(3);
            var missing = List.of(new org.craftablemc.craftable.planner.CraftPlan.Missing("0.0",
                    List.of(new ItemStack(Items.RED_WOOL)), 6));
            var unknown = new org.craftablemc.craftable.planner.SearchResult(
                    org.craftablemc.craftable.api.CraftingResultCode.SEARCH_BUDGET_EXCEEDED,
                    java.util.Optional.empty(), missing, false, 1);
            var view = PlanView.from(catalog, request, unknown, List.of(), List.of());
            // 无料草图可留下羊毛缺项或沿线做白羊毛的短路，不能把换色环画成不断增加的材料需求。
            // With no stock, keep a wool leaf or the short string-to-white-wool route, never an expanding recoloring loop.
            var dye = ResourceLocation.withDefaultNamespace("dye_red_wool");
            helper.assertTrue(view.nodes().stream().anyMatch(n -> n.recipes().contains(dye)),
                    "target wool coloring disappeared from the sketch");
            helper.assertTrue(view.nodes().stream().flatMap(n -> n.recipes().stream())
                    .filter(id -> id.getPath().startsWith("dye_") && id.getPath().endsWith("_wool"))
                    .allMatch(dye::equals), "default sketch recursively recolored missing wool");
            var displayedColor = view.nodes().stream().filter(n -> n.recipes().contains(dye)).findFirst().orElseThrow();
            var colored = displayedColor.reference().isEmpty() ? displayedColor : view.nodes().stream()
                    .filter(n -> n.path().equals(displayedColor.reference())).findFirst().orElse(null);
            helper.assertTrue(colored != null && colored.recipes().contains(dye),
                    "shared color demand did not reference its producing node");
            var woolRequirement = catalog.find(dye).requirements().stream()
                    .filter(r -> r.ingredient().test(new ItemStack(Items.WHITE_WOOL))).findFirst().orElse(null);
            helper.assertTrue(woolRequirement != null, "vanilla coloring fixture has no wool input");
            int woolSlot = woolRequirement.slot();
            var wool = view.nodes().stream().filter(n -> n.path().equals(colored.path() + "." + woolSlot))
                    .findFirst().orElse(null);
            helper.assertTrue(wool != null, "color producer lost its actual wool demand node");
            helper.assertTrue(!wool.needs().isEmpty() && wool.needs().stream().allMatch(s -> s.getCount() == 6),
                    "wool alternatives or the selected output lost their six-item demand");
            helper.assertValueEqual(view.missing(), missing, "sketch rewrote the search's missing evidence");
            helper.assertValueEqual(view.code(), unknown.code(), "unknown sketch invented a definite result");
            helper.assertTrue(view.operations().isEmpty() && view.consumed().isEmpty() && view.primary().isEmpty(),
                    "unknown sketch fabricated execution or delivery");
        } finally { PlanningTestSupport.remove(player); }
        helper.succeed();
    }

    @GameTest(templateNamespace = "minecraft", template = EMPTY)
    public static void defaultSketchPrefersStockBackedBatchesOverAlphabeticalWood(GameTestHelper helper) {
        var player = PlanningTestSupport.player(helper);
        try {
            var catalog = new CraftingRecipes(player, true);
            var blocked = org.craftablemc.craftable.planner.SearchResult.blocked(
                    org.craftablemc.craftable.api.CraftingResultCode.MISSING_INGREDIENTS);
            var view = PlanView.from(catalog, request("stick").withBatches(3), blocked,
                    List.of(), List.of(new ItemStack(Items.BIRCH_LOG, 2)));
            helper.assertTrue(view.nodes().stream().anyMatch(n -> n.recipes()
                    .contains(ResourceLocation.withDefaultNamespace("birch_planks"))),
                    "sketch ignored available birch logs for an alphabetical wood route");
            helper.assertTrue(view.nodes().stream().noneMatch(n -> n.recipes()
                    .contains(ResourceLocation.withDefaultNamespace("acacia_planks"))),
                    "sketch selected unavailable alphabetical planks");
            helper.assertValueEqual(view.nodes().stream().flatMap(n -> n.needs().stream())
                    .filter(s -> s.is(Items.BIRCH_LOG)).mapToInt(ItemStack::getCount).sum(), 2,
                    "six planks did not share exactly two four-plank batches");
            helper.assertValueEqual(view.nodes().stream().filter(n -> n.path().equals("0"))
                    .flatMap(n -> n.needs().stream()).mapToInt(ItemStack::getCount).sum(), 12,
                    "three stick batches were mislabeled as three items");
            helper.assertTrue(view.operations().isEmpty() && view.consumed().isEmpty(),
                    "stock-backed sketch became an actual plan");
        } finally { PlanningTestSupport.remove(player); }
        helper.succeed();
    }

    @GameTest(templateNamespace = "minecraft", template = EMPTY)
    public static void metalScrapSketchNeedsExistingGearButPreservesExplicitChoice(GameTestHelper helper) {
        var player = PlanningTestSupport.player(helper);
        try {
            var catalog = new CraftingRecipes(player, true, org.craftablemc.craftable.config.DirectPreparationPolicy.DEFAULT,
                    org.craftablemc.craftable.workstation.WorkstationCapability.FURNACE.bit(), 64);
            var blocked = org.craftablemc.craftable.planner.SearchResult.blocked(
                    org.craftablemc.craftable.api.CraftingResultCode.MISSING_INGREDIENTS);
            var request = request("iron_ingot_from_nuggets");
            var recycle = ResourceLocation.withDefaultNamespace("iron_nugget_from_smelting");
            var empty = PlanView.from(catalog, request, blocked, List.of(), List.of());
            helper.assertTrue(empty.nodes().stream().noneMatch(n -> n.recipes().contains(recycle)),
                    "missing nuggets expanded into equipment manufactured for recycling");
            helper.assertValueEqual(empty.nodes().stream().flatMap(n -> n.needs().stream())
                    .filter(s -> s.is(Items.IRON_NUGGET)).mapToInt(ItemStack::getCount).sum(), 9,
                    "unexpanded nugget demand was multiplied by a fabricated equipment route");
            var stocked = PlanView.from(catalog, request, blocked, List.of(), List.of(new ItemStack(Items.IRON_BOOTS)));
            helper.assertTrue(stocked.nodes().stream().anyMatch(n -> n.recipes().contains(recycle)),
                    "existing recyclable equipment disappeared from the sketch");
            helper.assertTrue(stocked.nodes().stream().filter(n -> !n.path().equals("0"))
                            .flatMap(n -> n.needs().stream()).noneMatch(s -> s.is(Items.IRON_INGOT)),
                    "reusing the first scrap route manufactured more equipment");
            var pinned = new CraftRequest(request.recipe(), 1, false, false,
                    CraftRequest.PartialPolicy.EXPLICIT_SAFE, java.util.Map.of("0.0", recycle));
            var explicit = PlanView.from(catalog, pinned, blocked, List.of(), List.of());
            helper.assertTrue(explicit.nodes().stream().anyMatch(n -> n.path().equals("0.0") && n.recipes().contains(recycle)),
                    "default recycling guard suppressed an explicit recipe choice");
            helper.assertTrue(explicit.operations().isEmpty() && explicit.consumed().isEmpty(),
                    "explicit sketch fabricated a real recycling operation");
        } finally { PlanningTestSupport.remove(player); }
        helper.succeed();
    }

    private static org.craftablemc.craftable.recipe.CraftingRecipes.Entry producer(CraftingRecipes catalog,
            net.minecraft.world.item.Item output, net.minecraft.world.item.Item input) {
        return catalog.producing(net.minecraft.world.item.crafting.Ingredient.of(output)).stream()
                .filter(e -> e.requirements().size() == 1 && e.requirements().getFirst().ingredient().test(new ItemStack(input)))
                .findFirst().orElseThrow();
    }

    private static java.util.Map<String, ResourceLocation> redstonePins(CraftingRecipes catalog, ResourceLocation split) {
        var pins = new java.util.TreeMap<String, ResourceLocation>();
        var torch = catalog.find(ResourceLocation.withDefaultNamespace("redstone_torch"));
        for (var r : catalog.find(ResourceLocation.withDefaultNamespace("repeater")).requirements()) {
            String path = "0." + r.slot();
            if (r.ingredient().test(new ItemStack(Items.REDSTONE))) pins.put(path, split);
            else if (r.ingredient().test(new ItemStack(Items.REDSTONE_TORCH))) {
                pins.put(path, torch.id());
                torch.requirements().stream().filter(t -> t.ingredient().test(new ItemStack(Items.REDSTONE)))
                        .forEach(t -> pins.put(path + "." + t.slot(), split));
            }
        }
        return pins;
    }

    private static CraftRequest request(String id) {
        return CraftRequest.one(ResourceLocation.withDefaultNamespace(id));
    }
}
