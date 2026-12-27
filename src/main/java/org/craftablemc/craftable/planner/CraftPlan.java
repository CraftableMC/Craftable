package org.craftablemc.craftable.planner;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.function.BooleanSupplier;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;

/**
 * 一条值不可变的合成链。源使用稳定 ID，不将活容器带入搜索；可变 ItemStack 在输入/访问边界复制。
 * One value-immutable chain. Sources use stable IDs and no live container enters search state;
 * mutable ItemStacks are copied at input/access boundaries.
 */
public record CraftPlan(ResourceLocation target, int requestedBatches, int completedBatches,
        List<Step> steps, List<Extraction> extractions, List<ItemStack> primary,
        List<ItemStack> surplus, List<Missing> missing, boolean safePartial) {
    public CraftPlan {
        if (requestedBatches < 1 || completedBatches < 0 || completedBatches > requestedBatches
                || steps.isEmpty() || steps.size() > SearchBudget.HARD_MAX_STEPS) {
            throw new IllegalArgumentException("Invalid chain");
        }
        steps = List.copyOf(steps);
        for (int i = 0; i < steps.size(); i++) {
            for (int origin : steps.get(i).inputOrigins())
                if (origin < -1 || origin >= i) throw new IllegalArgumentException("Non-topological ingredient origin");
        }
        extractions = List.copyOf(extractions);
        primary = copies(primary);
        surplus = copies(surplus);
        missing = List.copyOf(missing);
    }

    public boolean partial() { return completedBatches < requestedBatches; }

    /** 只看实际执行的步骤，包括部分准备。 / Only committed steps count, including those in partial preparation. */
    public boolean requiresTimedOrder(boolean timeCompression) {
        return !timeCompression && steps.stream().anyMatch(step -> step.gridSize() == 1
                && org.craftablemc.craftable.recipe.FurnaceRecipe.of(step.recipe().value()) != null);
    }

    /** 不论配方 ID 或源槽位如何，拒绝物料恒等变换；搜索、非可信见证重放和提交边界共用此规则。
     * 比较实际提取数量与全部交付（含余料/返还物及组件），真实压缩仍是变化。
     * Reject identity transformations regardless of recipe IDs or source slot.
     * Compare actual extracted counts with ALL delivered items, including
     * surplus/remainders and components. Genuine compression is still a change.
     * Shared by search, untrusted witness replay and the commit boundary. */
    public boolean hasMaterialChange() {
        var delta = new java.util.HashMap<ResourceLedger.Key, Long>();
        for (var extraction : extractions)
            count(delta, extraction.expected(), -extraction.count());
        for (var stack : primary)
            if (!stack.isEmpty()) count(delta, stack, stack.getCount());
        for (var stack : surplus)
            if (!stack.isEmpty()) count(delta, stack, stack.getCount());
        for (long count : delta.values()) if (count != 0) return true;
        return false;
    }

    private static void count(HashMap<ResourceLedger.Key, Long> delta, ItemStack stack, int change) {
        var key = ResourceLedger.Key.of(stack);
        delta.put(key, delta.getOrDefault(key, 0L) + change);
    }

    /** 这里只承载非可信路线：不传成品、制造数量、世界坐标或容器写入指令。
     * Untrusted route only: no output, count of manufactured items, world
     * coordinates or container write instruction crosses this boundary. */
    public record Witness(java.util.UUID session, long recipes, long resources, List<WitnessStep> steps) {
        public Witness {
            java.util.Objects.requireNonNull(session);
            if (recipes < 0 || resources < 0 || steps.isEmpty() || steps.size() > SearchBudget.HARD_MAX_STEPS)
                throw new IllegalArgumentException("Invalid witness size/version");
            steps = List.copyOf(steps);
            for (int i = 0; i < steps.size(); i++) for (int origin : steps.get(i).origins())
                if (origin < -1 || origin >= i) throw new IllegalArgumentException("Non-topological witness");
        }

        /** 将完整计划导出为快照内不透明绑定；服务端仍须按当前资源与规则重放，不能信任此导出。
         * Export a full plan as snapshot-scoped opaque bindings; the server must still replay against
         * current resources and rules rather than trust this export. */
        public static Witness from(CraftPlan plan, org.craftablemc.craftable.environment.BrowsingSnapshot snapshot) {
            if (plan.partial() || plan.steps().size() > snapshot.maxPlanSteps())
                throw new IllegalArgumentException("Partial or step-limited witness");
            if (repeatsAncestorRecipe(plan.steps()))
                throw new IllegalArgumentException("Repeated recipes need server-side planning");
            var ledger = new ResourceLedger(snapshot.sources());
            var steps = new ArrayList<WitnessStep>();
            int[] usedOutputs = new int[plan.steps().size()];
            for (var step : plan.steps()) {
                var refs = new ArrayList<java.util.UUID>();
                var inputs = step.inputs();
                for (int slot = 0; slot < inputs.size(); slot++) {
                    String ref = null;
                    if (!inputs.get(slot).isEmpty()) {
                        int origin = step.inputOrigins().get(slot);
                        var binding = ledger.consume(inputs.get(slot), origin, null);
                        ref = binding.reference();
                        if (origin >= 0 && !binding.remainder()) usedOutputs[origin]++;
                    }
                    refs.add(ref == null ? new java.util.UUID(0, 0) : java.util.UUID.fromString(ref));
                }
                int origin = steps.size();
                ledger.produce(step.output(), step.path().equals("0"), false, step.path(), origin);
                for (var remainder : step.remainders()) ledger.produce(remainder, false, true, step.path(), origin);
                steps.add(new WitnessStep(step.recipe().id(), step.path(), inputs, step.inputOrigins(), refs));
            }
            if (!intermediateOutputsFit(plan.steps(), usedOutputs, () -> true))
                throw new IllegalArgumentException("Plan needs server-side planning");
            return new Witness(snapshot.session(), snapshot.recipes(), snapshot.resources(), steps);
        }

        /** 当前见证没有表达重入步骤的库存前置条件；此类计划交回服务端搜索。
         * The current witness format lacks the stock-only re-entry condition; request server planning for these routes. */
        private static boolean repeatsAncestorRecipe(List<Step> steps) {
            var paths = new HashMap<ResourceLocation, HashSet<String>>();
            for (var step : steps)
                paths.computeIfAbsent(step.recipe().id(), id -> new HashSet<>()).add(step.path());
            for (var step : steps) {
                var sameRecipe = paths.get(step.recipe().id());
                if (sameRecipe.size() == 1) continue;
                String path = step.path();
                for (int i = path.lastIndexOf('.'); i >= 0; i = path.lastIndexOf('.', i - 1)) {
                    if (sameRecipe.contains(path.substring(0, i))) return true;
                }
            }
            return false;
        }

        /** 同一精确产物的中间批次余量必须小于该产物的最小批量。导出与权威重放共用此检查。
         * For each exact intermediate output, pooled surplus must be smaller than its smallest batch.
         * Export and authoritative replay share this check. */
        public static boolean intermediateOutputsFit(List<Step> steps, int[] usedOutputs, BooleanSupplier alive) {
            var groupsByItem = new HashMap<Item, List<OutputGroup>>();
            for (int i = 0; i < steps.size(); i++) {
                var step = steps.get(i);
                if (!alive.getAsBoolean()) return false;
                if (step.path().equals("0")) continue;
                var output = step.output();
                var groups = groupsByItem.computeIfAbsent(output.getItem(), item -> new ArrayList<>());
                OutputGroup group = null;
                for (var candidate : groups) {
                    if (!alive.getAsBoolean()) return false;
                    if (ItemStack.isSameItemSameComponents(candidate.output, output)) {
                        group = candidate;
                        break;
                    }
                }
                if (group == null) {
                    group = new OutputGroup(output);
                    groups.add(group);
                }
                group.spare = Math.addExact(group.spare, output.getCount() - usedOutputs[i]);
                group.minimum = Math.min(group.minimum, output.getCount());
            }
            for (var groups : groupsByItem.values()) {
                for (var group : groups) {
                    if (group.spare >= group.minimum || !alive.getAsBoolean()) return false;
                }
            }
            return true;
        }

        private static final class OutputGroup {
            final ItemStack output;
            int spare;
            int minimum = Integer.MAX_VALUE;

            OutputGroup(ItemStack output) { this.output = output; }
        }
    }

    public record WitnessStep(ResourceLocation recipe, String path, List<ItemStack> inputs,
            List<Integer> origins, List<java.util.UUID> references) {
        public WitnessStep {
            if (!path.matches("0(?:\\.[0-8]){0,12}") || (inputs.size() != 4 && inputs.size() != 9)
                    || origins.size() != inputs.size() || references.size() != inputs.size())
                throw new IllegalArgumentException("Invalid witness grid");
            inputs = copies(inputs); origins = List.copyOf(origins); references = List.copyOf(references);
            for (int i = 0; i < inputs.size(); i++) {
                boolean noRef = references.get(i).equals(new java.util.UUID(0, 0));
                if (inputs.get(i).isEmpty() ? origins.get(i) != -1 || !noRef
                        : inputs.get(i).getCount() != 1 || (origins.get(i) >= 0) != noRef)
                    throw new IllegalArgumentException("Invalid witness binding");
            }
        }
        @Override public List<ItemStack> inputs() { return copies(inputs); }
    }
    /** 精确值身份，不是可能碰撞的哈希，也不是缓存的可执行计划。
     * Exact value identity, not a collision-prone hash or retained executable plan. */
    public Object fingerprint() {
        return List.of(target, requestedBatches, completedBatches,
                steps.stream().map(s -> List.of(s.recipe().id(), s.path(), stackKeys(s.inputs()),
                        stackKey(s.output()), stackKeys(s.remainders()), s.inputOrigins())).toList(),
                extractions.stream().map(e -> List.of(e.endpointId(), e.slot(), e.count(), stackKey(e.expected()))).toList(),
                stackKeys(primary), stackKeys(surplus),
                missing.stream().map(m -> List.of(m.path(), m.count(), stackKeys(m.alternatives()))).toList(), safePartial);
    }

    public static List<Object> stackKeys(List<ItemStack> stacks) {
        if (stacks.isEmpty()) return List.of();
        var keys = new ArrayList<Object>(stacks.size());
        for (var stack : stacks) keys.add(stackKey(stack));
        return List.copyOf(keys);
    }
    private static Object stackKey(ItemStack stack) {
        return List.of(stack.getItem(), stack.getComponentsPatch(), stack.getCount());
    }
    @Override public List<ItemStack> primary() { return copies(primary); }
    @Override public List<ItemStack> surplus() { return copies(surplus); }

    public static List<ItemStack> copies(List<ItemStack> values) {
        if (values.isEmpty()) return List.of();
        var copies = new ArrayList<ItemStack>(values.size());
        for (var stack : values) copies.add(stack.copy());
        return List.copyOf(copies);
    }

    public record Step(RecipeHolder<?> recipe, String path, int gridSize,
            List<ItemStack> inputs, ItemStack output, List<ItemStack> remainders, List<Integer> inputOrigins) {
        public Step(RecipeHolder<?> recipe, String path, int gridSize,
                List<ItemStack> inputs, ItemStack output, List<ItemStack> remainders) {
            this(recipe, path, gridSize, inputs, output, remainders,
                    java.util.Collections.nCopies(inputs.size(), -1));
        }
        public Step {
            boolean validInputs = gridSize == 1
                    ? !inputs.isEmpty() && inputs.size() <= 9 && inputs.stream().allMatch(s -> s.getCount() == 1)
                    : (gridSize == 2 || gridSize == 3) && inputs.size() == gridSize * gridSize;
            if (!validInputs || output.isEmpty()
                    || inputOrigins.size() != inputs.size()) {
                throw new IllegalArgumentException("Invalid recipe step");
            }
            inputs = copies(inputs);
            output = output.copy();
            var returns = new ArrayList<ItemStack>();
            for (var stack : remainders) if (!stack.isEmpty()) returns.add(stack.copy());
            remainders = List.copyOf(returns);
            inputOrigins = List.copyOf(inputOrigins);
        }
        @Override public List<ItemStack> inputs() { return copies(inputs); }
        @Override public ItemStack output() { return output.copy(); }
        @Override public List<ItemStack> remainders() { return copies(remainders); }
    }

    public record Extraction(String endpointId, int slot, int count, ItemStack expected) {
        public Extraction {
            if (slot < 0 || count < 1 || expected.isEmpty() || expected.getCount() < count) {
                throw new IllegalArgumentException("Invalid extraction");
            }
            expected = expected.copy();
        }
        @Override public ItemStack expected() { return expected.copy(); }
    }

    /** 缺料备选是 OR，而不是可相加的多个独立缺口。
     * Missing alternatives are OR, not several independent deficits to add together. */
    public record Missing(String path, List<ItemStack> alternatives, int count) {
        public Missing {
            if (count <= 0) throw new IllegalArgumentException("Missing quantity must be positive");
            alternatives = copies(alternatives);
        }
        @Override public List<ItemStack> alternatives() { return copies(alternatives); }
    }
}
