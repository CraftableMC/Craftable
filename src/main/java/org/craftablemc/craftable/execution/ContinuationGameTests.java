package org.craftablemc.craftable.execution;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.craftablemc.craftable.Craftable;
import org.craftablemc.craftable.api.CraftingResultCode;
import org.craftablemc.craftable.planner.*;
import org.craftablemc.craftable.recipe.CraftingRecipes;
import org.craftablemc.craftable.planner.SearchBudget;

/** 检查切片续算和范围内证据复用不重启根搜索、不借新预算；资源或权限变化须使旧证据失效。
 * Checks that slices and scope-local evidence neither restart the root nor
 * borrow fresh budget; changed resources or authority must invalidate evidence. */
@GameTestHolder(Craftable.MOD_ID)
@PrefixGameTestTemplate(false)
public final class ContinuationGameTests {
    private static final String EMPTY = "bastion/mobs/empty";
    private static CraftRequest pick() { return CraftRequest.one(ResourceLocation.withDefaultNamespace("diamond_pickaxe")); }
    private static SearchBudget logical() { return new SearchBudget(() -> 0, 1, SearchBudget.MAX_STATES); }

    @GameTest(templateNamespace = "minecraft", template = EMPTY)
    public static void closureExclusionFeedsDiagnosticWithoutRepeatingFullSearch(GameTestHelper helper) {
        var player = PlanningTestSupport.player(helper);
        try {
            var catalog = new CraftingRecipes(player, true).planningInput();
            var sources = List.of(new ResourceLedger.Source("fixture", 0, new ItemStack(Items.OAK_LOG)));
            var closure = new CraftSearch.Reachability();
            new CraftSearch(catalog, pick(), sources, logical(), SearchBudget.DEFAULT_MAX_STEPS, plan -> null).withReachability(closure).run();
            var proof = closure.excludes(catalog, pick());
            helper.assertTrue(proof != null, "missing diamond must be excluded by a complete ordinary closure");
            var diagnostic = new CraftSearch(catalog, pick().withPartial(true), sources, logical(), SearchBudget.DEFAULT_MAX_STEPS, plan -> null)
                    .withReachability(closure).withFullEvidence(proof).withDiagnosticBudget(logical());
            var result = diagnostic.run();
            helper.assertTrue(result.plan().isPresent() && result.plan().orElseThrow().partial(), "lost partial preparation");
            helper.assertValueEqual(diagnostic.fullSearches(), 0, "diagnostic repeated full exclusion");
            helper.assertValueEqual(closure.builds(), 1, "diagnostic rebuilt closure");
            // 存在性仅用于排除：原木可达木板/木棍，不代表一根原木足够制作木镐。
            // Presence is only an exclusion tool: a log reaches planks/sticks,
            // but does not prove that one log suffices for a wooden pickaxe.
            var wooden = CraftRequest.one(ResourceLocation.withDefaultNamespace("wooden_pickaxe"));
            helper.assertTrue(closure.excludes(catalog, wooden) == null, "quantity claim escaped coarse closure");
            var exact = new CraftSearch(catalog, wooden, sources, logical(), SearchBudget.DEFAULT_MAX_STEPS, plan -> null).withReachability(closure).run();
            helper.assertTrue(exact.plan().isEmpty(), "one log was counted twice");
        } finally { PlanningTestSupport.remove(player); }
        helper.succeed();
    }

    @GameTest(templateNamespace = "minecraft", template = EMPTY)
    public static void freshAuthorizationDoesNotRenumberUnchangedResources(GameTestHelper helper) {
        var player = PlanningTestSupport.player(helper);
        try {
            player.getInventory().setItem(0, new ItemStack(Items.OAK_LOG));
            var first = CraftingSessions.refreshBrowsing(player);
            for (int check = 0; check < 100; check++) {
                var renewed = CraftingSessions.refreshBrowsing(player);
                helper.assertTrue(first == renewed, "unchanged authorization rebuilt resource snapshot");
                helper.assertValueEqual(CraftingSessions.browsingLease(player), player.level().getGameTime() + 10,
                        "authorization did not renew independently");
            }
            var reference = first.inputs().stream().filter(input -> input.inventorySlot() == 0).findFirst().orElseThrow().reference();
            player.getInventory().getItem(0).grow(1);
            var changed = CraftingSessions.refreshBrowsing(player);
            helper.assertTrue(changed.resources() > first.resources(), "quantity change did not update version");
            helper.assertValueEqual(changed.inputs().stream().filter(input -> input.inventorySlot() == 0).findFirst().orElseThrow().reference(),
                    reference, "same slot changed reference after quantity change");
            player.getInventory().setItem(1, new ItemStack(Items.COBBLESTONE, 64));
            helper.assertTrue(CraftingSessions.refreshBrowsing(player).resources() > changed.resources(), "capacity change lost");
            CraftingSessions.closeBrowsing(player);
            var reopened = CraftingSessions.refreshBrowsing(player);
            helper.assertFalse(reopened.session().equals(first.session()), "menu reopening reused revoked session");
            helper.assertValueEqual(reopened.recipes(), first.recipes(), "menu reopening changed the static recipe generation");
            helper.assertFalse(reopened.inputs().stream().anyMatch(input -> input.reference().equals(reference)), "revoked reference reused");
            player.setGameMode(net.minecraft.world.level.GameType.CREATIVE);
            boolean rejected = false;
            try { CraftingSessions.refreshBrowsing(player); }
            catch (IllegalStateException expected) { rejected = true; }
            helper.assertTrue(rejected, "creative mode captured browsing resources");
        } finally { PlanningTestSupport.remove(player); }
        helper.succeed();
    }

    @GameTest(templateNamespace = "minecraft", template = EMPTY)
    public static void doubleChestWrappersKeepReferencesButReplacementAndOcclusionRevoke(GameTestHelper helper) {
        var player = PlanningTestSupport.player(helper);
        var level = player.serverLevel();
        var left = player.blockPosition().east();
        var right = left.east();
        var previousLeft = level.getBlockState(left);
        var previousRight = level.getBlockState(right);
        var previousAbove = level.getBlockState(left.above());
        var leftState = net.minecraft.world.level.block.Blocks.CHEST.defaultBlockState()
                .setValue(net.minecraft.world.level.block.ChestBlock.FACING, net.minecraft.core.Direction.NORTH)
                .setValue(net.minecraft.world.level.block.ChestBlock.TYPE, net.minecraft.world.level.block.state.properties.ChestType.LEFT);
        var rightState = leftState.setValue(net.minecraft.world.level.block.ChestBlock.TYPE,
                net.minecraft.world.level.block.state.properties.ChestType.RIGHT);
        try {
            level.setBlock(left, leftState, 2);
            level.setBlock(right, rightState, 2);
            level.setBlock(left.above(), net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 2);
            ((net.minecraft.world.Container) level.getBlockEntity(left)).setItem(0, new ItemStack(Items.OAK_LOG));
            var first = CraftingSessions.refreshBrowsing(player);
            var reference = first.inputs().stream().filter(input -> input.inventorySlot() == -1 && input.stack().is(Items.OAK_LOG))
                    .findFirst().orElseThrow().reference();
            for (int check = 0; check < 10; check++) helper.assertTrue(first == CraftingSessions.refreshBrowsing(player),
                    "new CompoundContainer wrapper changed stable identity");
            level.setBlock(left, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 2);
            level.setBlock(left, leftState, 2);
            ((net.minecraft.world.Container) level.getBlockEntity(left)).setItem(0, new ItemStack(Items.OAK_LOG));
            var replaced = CraftingSessions.refreshBrowsing(player);
            helper.assertTrue(replaced.resources() > first.resources(), "same contents in replacement endpoint did not revoke");
            helper.assertFalse(replaced.inputs().stream().anyMatch(input -> input.reference().equals(reference)), "replaced chest kept reference");
            level.setBlock(left.above(), net.minecraft.world.level.block.Blocks.STONE.defaultBlockState(), 2);
            var occluded = CraftingSessions.refreshBrowsing(player);
            helper.assertTrue(occluded.resources() > replaced.resources(), "occlusion did not change resources");
            helper.assertFalse(occluded.inputs().stream().anyMatch(input -> input.stack().is(Items.OAK_LOG)), "occluded chest leaked resource");
            level.setBlock(left.above(), net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 2);
            var restored = CraftingSessions.refreshBrowsing(player);
            var revoked = replaced.inputs().stream().map(org.craftablemc.craftable.environment.BrowsingSnapshot.Input::reference).toList();
            helper.assertFalse(restored.inputs().stream().anyMatch(input -> revoked.contains(input.reference()) && input.inventorySlot() == -1),
                    "regrant reused revoked external references");
        } finally {
            level.setBlock(left, previousLeft, 2); level.setBlock(right, previousRight, 2);
            level.setBlock(left.above(), previousAbove, 2);
            PlanningTestSupport.remove(player);
        }
        helper.succeed();
    }

    @GameTest(templateNamespace = "minecraft", template = EMPTY)
    public static void browsingValuesRoundTripAndRenewalPreservesContent(GameTestHelper helper) {
        var inventory = new java.util.ArrayList<ItemStack>(java.util.Collections.nCopies(36, ItemStack.EMPTY));
        inventory.set(0, new ItemStack(Items.OAK_LOG));
        var named = new ItemStack(Items.DIAMOND, 3);
        named.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME, net.minecraft.network.chat.Component.literal("Own protected stack"));
        inventory.set(1, named);
        var sources = List.of(new org.craftablemc.craftable.environment.BrowsingSnapshot.Input(java.util.UUID.randomUUID(), 0, inventory.get(0)),
                new org.craftablemc.craftable.environment.BrowsingSnapshot.Input(java.util.UUID.randomUUID(), -1, new ItemStack(Items.DIAMOND, 3)));
        var value = browsing(inventory, sources, 1);
        var bytes = org.craftablemc.craftable.network.CraftingWire.snapshot(value, helper.getLevel().registryAccess());
        var decoded = org.craftablemc.craftable.network.CraftingWire.snapshot(bytes, helper.getLevel().registryAccess());
        helper.assertValueEqual(decoded.contentIdentity(), value.contentIdentity(), "snapshot codec changed values");
        helper.assertValueEqual(decoded.session(), value.session(), "snapshot session changed");
        try (var sliced = new org.craftablemc.craftable.network.CraftingWire.SnapshotDecoder(bytes, helper.getLevel().registryAccess())) {
            int calls = 0;
            while (!sliced.advance(1) && ++calls < 5000) { }
            helper.assertValueEqual(sliced.result().contentIdentity(), value.contentIdentity(), "sliced decode changed values");
            helper.assertTrue(calls > 1 && calls < 5000, "decoder did not retain bounded progress");
        }
        helper.assertValueEqual(browsing(inventory, sources, 2).contentIdentity(), value.contentIdentity(),
                "transport/version metadata changed mathematical content");
        inventory.get(0).setCount(5);
        named.setCount(1);
        decoded.inventory().get(0).setCount(7);
        decoded.inputs().getFirst().stack().setCount(9);
        helper.assertValueEqual(decoded.contentIdentity(), value.contentIdentity(), "snapshot leaked mutable stacks");
        boolean protectedRejected = false;
        try { new org.craftablemc.craftable.environment.BrowsingSnapshot.Input(java.util.UUID.randomUUID(), -1, named); }
        catch (IllegalArgumentException expected) { protectedRejected = true; }
        helper.assertTrue(protectedRejected, "protected external components entered source projection");
        boolean trailingRejected = false;
        try { org.craftablemc.craftable.network.CraftingWire.snapshot(java.util.Arrays.copyOf(bytes, bytes.length + 1), helper.getLevel().registryAccess()); }
        catch (IllegalArgumentException expected) { trailingRejected = true; }
        helper.assertTrue(trailingRejected, "trailing snapshot bytes accepted");
        helper.succeed();
    }

    @GameTest(templateNamespace = "minecraft", template = EMPTY)
    public static void browsingCapacityUsesTheSamePlayerVersusExternalArithmetic(GameTestHelper helper) {
        var player = PlanningTestSupport.player(helper);
        try {
            var inventory = new java.util.ArrayList<ItemStack>();
            for (int slot = 0; slot < 36; slot++) inventory.add(new ItemStack(Items.COBBLESTONE, 64));
            inventory.set(0, new ItemStack(Items.OAK_PLANKS, 2));
            var recipe = new CraftingRecipes(player, true);
            for (int sourceSlot : new int[]{0, -1}) {
                var values = browsing(inventory, List.of(new org.craftablemc.craftable.environment.BrowsingSnapshot.Input(
                        java.util.UUID.randomUUID(), sourceSlot, new ItemStack(Items.OAK_PLANKS, 2))), 1);
                var result = new CraftSearch(recipe.planningInput(), CraftRequest.one(ResourceLocation.withDefaultNamespace("stick")),
                        values.sources(), logical(), SearchBudget.DEFAULT_MAX_STEPS, plan -> MainInventoryInsertion.simulate(values.inventory(), values.inventoryMaximum(),
                                plan, values.playerReferences(), values.references(), false).failure()).run();
                helper.assertTrue(sourceSlot == 0 ? result.code() == CraftingResultCode.CREATED
                        : result.code() == CraftingResultCode.NO_OUTPUT_SPACE, "source provenance changed delivery capacity");
            }
        } finally { player.getServer().getPlayerList().remove(player); }
        helper.succeed();
    }

    private static org.craftablemc.craftable.environment.BrowsingSnapshot browsing(List<ItemStack> inventory,
            List<org.craftablemc.craftable.environment.BrowsingSnapshot.Input> inputs, long version) {
        return new org.craftablemc.craftable.environment.BrowsingSnapshot(new java.util.UUID(1, 2), 1, version, true,
                false, java.util.Set.of(), false, 64, SearchBudget.DEFAULT_MAX_STEPS,
                org.craftablemc.craftable.config.DirectPreparationPolicy.DEFAULT, 64, inventory, inputs);
    }

    @GameTest(templateNamespace = "minecraft", template = EMPTY)
    public static void manySlicesKeepOneRootAndExactlyTheSynchronousPlan(GameTestHelper helper) {
        var player = PlanningTestSupport.player(helper);
        try {
            var recipes = new CraftingRecipes(player, true);
            var sources = List.of(new ResourceLedger.Source("a", 0, new ItemStack(Items.OAK_LOG)),
                    new ResourceLedger.Source("a", 1, new ItemStack(Items.DIAMOND, 3)));
            var expected = new CraftSearch(recipes, pick(), sources, logical(), SearchBudget.DEFAULT_MAX_STEPS, p -> null).run();
            var clock = new AtomicLong();
            var allowance = SearchBudget.resumable(clock::getAndIncrement, 1_000_000, 2048);
            var scope = new CraftSearch.Reachability();
            var sliced = new CraftSearch(recipes.planningInput(), pick(), sources, allowance, SearchBudget.DEFAULT_MAX_STEPS, p -> null).withReachability(scope);
            java.util.Optional<SearchResult> actual = java.util.Optional.empty();
            int slices = 0, lastStates = 0;
            long lastRemaining = allowance.remainingNanos();
            while (actual.isEmpty() && slices++ < 10_000) {
                actual = sliced.advance(64);
                helper.assertTrue(allowance.states() >= lastStates && allowance.remainingNanos() <= lastRemaining, "slice reset allowance");
                lastStates = allowance.states(); lastRemaining = allowance.remainingNanos();
                clock.addAndGet(10_000_000); // 长空闲间隔不计活跃 CPU。 / Long idle intervals are not active CPU.
            }
            helper.assertTrue(slices > 10 && actual.isPresent(), "continuation fixture did not slice/finish");
            helper.assertValueEqual(actual.get().plan().orElseThrow().fingerprint(), expected.plan().orElseThrow().fingerprint(), "sliced plan drift");
            helper.assertValueEqual(actual.get().visitedStates(), expected.visitedStates(), "replayed state exploration");
            helper.assertValueEqual(sliced.initializations(), 1, "root restarted");
            helper.assertValueEqual(scope.attempts(), 1, "closure restarted after pause");
            helper.assertTrue(recipes.validate(actual.get().plan().orElseThrow()), "pure plan failed authoritative recipe replay");
            Craftable.LOGGER.info("M48_CONTINUATION slices={} states={} rootInitializations=1 closureAttempts=1", slices, actual.get().visitedStates());
        } finally { PlanningTestSupport.remove(player); }
        helper.succeed();
    }

    @GameTest(templateNamespace = "minecraft", template = EMPTY)
    public static void unsupportedProducerCannotBecomeNegativeEvidence(GameTestHelper helper) {
        var player = PlanningTestSupport.player(helper);
        var manager = player.getServer().getRecipeManager();
        var original = List.copyOf(manager.getRecipes());
        try {
            // 相同序列化器不证明普通语义；子类可任意改变依赖世界的匹配或产物行为。
            // Same serializer does not establish ordinary semantics: a subclass
            // may add arbitrary world-dependent matching or output behavior.
            var opaque = new net.minecraft.world.item.crafting.ShapelessRecipe("",
                    net.minecraft.world.item.crafting.CraftingBookCategory.MISC, new ItemStack(Items.DIAMOND),
                    net.minecraft.core.NonNullList.of(net.minecraft.world.item.crafting.Ingredient.EMPTY,
                            net.minecraft.world.item.crafting.Ingredient.of(Items.OAK_LOG))) {};
            var all = new java.util.ArrayList<net.minecraft.world.item.crafting.RecipeHolder<?>>(original);
            all.add(new net.minecraft.world.item.crafting.RecipeHolder<>(ResourceLocation.withDefaultNamespace("m48_opaque_diamond"), opaque));
            manager.replaceRecipes(all);
            var search = new CraftSearch(new CraftingRecipes(player, true), pick().withPartial(true),
                    List.of(new ResourceLedger.Source("a", 0, new ItemStack(Items.OAK_LOG))), logical(), SearchBudget.DEFAULT_MAX_STEPS, p -> null);
            var result = search.run();
            helper.assertValueEqual(result.code(), CraftingResultCode.UNSUPPORTED_RECIPE, "omitted producer misreported as material deficit");
            helper.assertTrue(!result.completeSearch() && result.plan().isEmpty() && search.fullEvidence() == null,
                    "unsupported production authorized partial preparation");
        } finally { manager.replaceRecipes(original); PlanningTestSupport.remove(player); }
        helper.succeed();
    }

    @GameTest(templateNamespace = "minecraft", template = EMPTY)
    public static void largeRetainedStateCanKeepAConcreteFullWitness(GameTestHelper helper) {
        var player = PlanningTestSupport.player(helper);
        var manager = player.getServer().getRecipeManager();
        var original = List.copyOf(manager.getRecipes());
        try {
            // 完整路线不再为每层网格复制回滚账本。用 40 种真实木材绑定压满备用分支，来源仍为 16384 个。
            // Full routes no longer copy rollback ledgers per grid. Stress backups with 40 wood variants at the same source cap.
            net.minecraft.world.item.Item[] wood = {Items.OAK_LOG, Items.BIRCH_LOG, Items.SPRUCE_LOG, Items.JUNGLE_LOG,
                    Items.ACACIA_LOG, Items.DARK_OAK_LOG, Items.MANGROVE_LOG, Items.CHERRY_LOG,
                    Items.CRIMSON_STEM, Items.WARPED_STEM,
                    Items.OAK_WOOD, Items.BIRCH_WOOD, Items.SPRUCE_WOOD, Items.JUNGLE_WOOD, Items.ACACIA_WOOD,
                    Items.DARK_OAK_WOOD, Items.MANGROVE_WOOD, Items.CHERRY_WOOD, Items.CRIMSON_HYPHAE, Items.WARPED_HYPHAE,
                    Items.STRIPPED_OAK_LOG, Items.STRIPPED_BIRCH_LOG, Items.STRIPPED_SPRUCE_LOG, Items.STRIPPED_JUNGLE_LOG,
                    Items.STRIPPED_ACACIA_LOG, Items.STRIPPED_DARK_OAK_LOG, Items.STRIPPED_MANGROVE_LOG, Items.STRIPPED_CHERRY_LOG,
                    Items.STRIPPED_CRIMSON_STEM, Items.STRIPPED_WARPED_STEM,
                    Items.STRIPPED_OAK_WOOD, Items.STRIPPED_BIRCH_WOOD, Items.STRIPPED_SPRUCE_WOOD, Items.STRIPPED_JUNGLE_WOOD,
                    Items.STRIPPED_ACACIA_WOOD, Items.STRIPPED_DARK_OAK_WOOD, Items.STRIPPED_MANGROVE_WOOD, Items.STRIPPED_CHERRY_WOOD,
                    Items.STRIPPED_CRIMSON_HYPHAE, Items.STRIPPED_WARPED_HYPHAE};
            var plankRecipe = new net.minecraft.world.item.crafting.RecipeHolder<>(ResourceLocation.withDefaultNamespace("oak_planks"),
                    new net.minecraft.world.item.crafting.ShapelessRecipe("", net.minecraft.world.item.crafting.CraftingBookCategory.BUILDING,
                            new ItemStack(Items.OAK_PLANKS, 4), net.minecraft.core.NonNullList.of(
                                    net.minecraft.world.item.crafting.Ingredient.EMPTY,
                                    net.minecraft.world.item.crafting.Ingredient.of(wood))));
            manager.replaceRecipes(List.<net.minecraft.world.item.crafting.RecipeHolder<?>>of(manager.byKey(pick().recipe()).orElseThrow(),
                    manager.byKey(ResourceLocation.withDefaultNamespace("stick")).orElseThrow(), plankRecipe));
            var sources = new java.util.ArrayList<ResourceLedger.Source>();
            for (int i = 0; i < 16383; i++) sources.add(new ResourceLedger.Source("a", i, new ItemStack(Items.OAK_LOG)));
            for (int i = 1; i < wood.length; i++) {
                int slot = 16383 - i;
                sources.set(slot, new ResourceLedger.Source("a", slot, new ItemStack(wood[i])));
            }
            sources.add(new ResourceLedger.Source("a", 16383, new ItemStack(Items.DIAMOND, 3)));
            var before = CraftPlan.stackKeys(sources.stream().map(ResourceLedger.Source::stack).toList());
            var recipes = new CraftingRecipes(player, true);
            var budget = logical();
            var search = new CraftSearch(recipes, pick().withPartial(true), sources, budget, SearchBudget.DEFAULT_MAX_STEPS, p -> null);
            var result = search.run();
            helper.assertTrue(budget.truncated() && !budget.exhausted(), "fixture did not omit memory-limited backups within its existing state allowance");
            helper.assertValueEqual(result.code(), CraftingResultCode.CREATED, "memory-limited backups discarded the reachable preferred witness");
            helper.assertTrue(result.completeSearch() && result.plan().isPresent() && !result.plan().orElseThrow().partial(),
                    "memory-limited preferred route became a partial/incomplete authorization");
            helper.assertTrue(search.fullEvidence() == null && search.partialSearches() == 0,
                    "omitted backups produced a negative proof or entered preparation");
            var plan = result.plan().orElseThrow();
            helper.assertTrue(recipes.validate(plan), "retained concrete witness failed authoritative recipe replay");
            helper.assertValueEqual(plan.extractions().stream().filter(e -> e.expected().is(Items.OAK_LOG))
                    .mapToInt(CraftPlan.Extraction::count).sum(), 1, "preferred witness consumed extra logs");
            helper.assertValueEqual(plan.extractions().stream().filter(e -> e.expected().is(Items.DIAMOND))
                    .mapToInt(CraftPlan.Extraction::count).sum(), 3, "preferred witness lost exact diamond accounting");
            helper.assertValueEqual(PlanningTestSupport.count(plan.primary(), Items.DIAMOND_PICKAXE), 1, "preferred witness output");
            helper.assertValueEqual(PlanningTestSupport.count(plan.surplus(), Items.OAK_PLANKS), 2, "preferred witness plank surplus");
            helper.assertValueEqual(PlanningTestSupport.count(plan.surplus(), Items.STICK), 2, "preferred witness stick surplus");
            helper.assertValueEqual(CraftPlan.stackKeys(sources.stream().map(ResourceLedger.Source::stack).toList()), before,
                    "large-source preview mutated a source item, component or count");
            helper.assertValueEqual(sources.getLast().stack().getCount(), 3, "large-source preview mutated diamonds");
            helper.assertTrue(player.getInventory().isEmpty(), "large-source planning delivered or consumed real inventory");
            helper.assertValueEqual(search.initializations(), 1, "memory-limited preferred search restarted its root");
        } finally { manager.replaceRecipes(original); PlanningTestSupport.remove(player); }
        helper.succeed();
    }

    @GameTest(templateNamespace = "minecraft", template = EMPTY)
    public static void frozenOrdinaryCatalogMatchesAuthoritativeAssembly(GameTestHelper helper) {
        var player = PlanningTestSupport.player(helper);
        try {
            var recipes = new CraftingRecipes(player, true);
            var input = recipes.planningInput();
            int checked = 0;
            for (var entry : input.entries()) {
                if (input.unavailable(entry) != null) continue;
                var grid = new java.util.ArrayList<ItemStack>(java.util.Collections.nCopies(entry.gridSize() * entry.gridSize(), ItemStack.EMPTY));
                for (var requirement : entry.requirements())
                    grid.set(requirement.slot(), requirement.ingredient().getItems()[0].copyWithCount(1));
                var predicted = input.assemble(entry, "0", grid, java.util.Collections.nCopies(grid.size(), -1));
                var actual = recipes.assemble(entry, "0", grid);
                helper.assertTrue(predicted != null && actual != null, "ordinary assembly rejected: " + entry.id());
                helper.assertTrue(ItemStack.matches(predicted.output(), actual.output()), "output mismatch: " + entry.id());
                helper.assertValueEqual(CraftPlan.stackKeys(predicted.remainders()), CraftPlan.stackKeys(actual.remainders()), "remainder mismatch: " + entry.id());
                checked++;
            }
            helper.assertTrue(checked > 800, "catalog differential was not broad enough");
            Craftable.LOGGER.info("M48_VALUE_CATALOG checked={} output/remainder agreement", checked);
        } finally { PlanningTestSupport.remove(player); }
        helper.succeed();
    }

    @GameTest(templateNamespace = "minecraft", template = EMPTY)
    public static void exhaustionAndCancellationNeverRestartOrBorrowDiagnosis(GameTestHelper helper) {
        var player = PlanningTestSupport.player(helper);
        try {
            var recipes = new CraftingRecipes(player, true);
            var full = SearchBudget.resumable(() -> 0, 100, 1);
            var diagnostic = SearchBudget.resumable(() -> 0, 100, 2048);
            var search = new CraftSearch(recipes, pick().withPartial(true), List.of(), full, SearchBudget.DEFAULT_MAX_STEPS, p -> null).withDiagnosticBudget(diagnostic);
            var result = search.run();
            helper.assertValueEqual(result.code(), CraftingResultCode.SEARCH_BUDGET_EXCEEDED, "exhaustion fabricated absence");
            for (int i = 0; i < 100; i++) helper.assertValueEqual(search.advance(1).orElseThrow(), result, "completed exhaustion restarted");
            helper.assertValueEqual(search.initializations(), 1, "unknown retried its root");
            helper.assertValueEqual(search.partialSearches(), 0, "diagnosis borrowed for full search");
            helper.assertValueEqual(diagnostic.states(), 0, "diagnosis budget was spent");
            helper.assertTrue(search.fullEvidence() == null, "unknown issued negative evidence");
            var canceled = new CraftSearch(recipes, pick(), List.of(), logical(), SearchBudget.DEFAULT_MAX_STEPS, p -> null);
            canceled.cancel();
            helper.assertValueEqual(canceled.run().code(), CraftingResultCode.SEARCH_BUDGET_EXCEEDED, "canceled work restarted");
            helper.assertValueEqual(canceled.initializations(), 0, "canceled task initialized a root");
        } finally { PlanningTestSupport.remove(player); }
        helper.succeed();
    }

    @GameTest(templateNamespace = "minecraft", template = EMPTY)
    public static void diagnosticExhaustionPreservesFullFailureEvidence(GameTestHelper helper) {
        var player = PlanningTestSupport.player(helper);
        try {
            var recipes = new CraftingRecipes(player, true);
            var source = List.of(new ResourceLedger.Source("a", 0, new ItemStack(Items.OAK_LOG)));
            var scope = new CraftSearch.Reachability();
            var diagnostic = SearchBudget.resumable(() -> 0, 100, 1);
            var search = new CraftSearch(recipes, pick().withPartial(true), source, logical(), SearchBudget.DEFAULT_MAX_STEPS, p -> null)
                    .withReachability(scope).withDiagnosticBudget(diagnostic);
            helper.assertValueEqual(search.run().code(), CraftingResultCode.SEARCH_BUDGET_EXCEEDED, "partial exhaustion hidden");
            helper.assertTrue(search.fullEvidence() != null, "diagnostic exhaustion erased full failure");
            helper.assertValueEqual(search.fullSearches(), 1, "diagnostic restarted full search");
            helper.assertValueEqual(search.partialSearches(), 1, "diagnostic stage not reached");
            var filter = new CraftSearch(recipes, pick(), source, logical(), SearchBudget.DEFAULT_MAX_STEPS, p -> null)
                    .withReachability(scope).withFullEvidence(search.fullEvidence());
            helper.assertValueEqual(filter.run().code(), CraftingResultCode.MISSING_INGREDIENTS, "lost full conclusion");
            helper.assertValueEqual(filter.fullSearches(), 0, "filter re-searched completed full failure");
        } finally { PlanningTestSupport.remove(player); }
        helper.succeed();
    }
}
