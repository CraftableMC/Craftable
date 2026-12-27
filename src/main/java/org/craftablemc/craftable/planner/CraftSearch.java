package org.craftablemc.craftable.planner;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import org.craftablemc.craftable.api.CraftingResultCode;
import org.craftablemc.craftable.recipe.CraftingRecipes;
import org.craftablemc.craftable.recipe.CraftingRecipes.Entry;

/**
 * 有界需求回溯，供普通、详情和数量路径共用；搜索不访问活容器，也不授予提交权限。
 * 每个分支独占数量与未完网格；显式前沿避免配方深度/批次数变为 Java 调用深度，失败不能泄漏预留。
 * Bounded demand backtracking. Every branch owns its counts and unfinished
 * grids. The explicit frontier avoids turning recipe depth or batch size into
 * Java call-stack depth; a failed branch can never leak reservations to another.
 * Ordinary, detail and quantity paths share this solver; it neither reads live containers nor grants commit authority.
 *
 * 所有可变状态局限于所属游戏线程，切片串行续算；同范围闭包可共享，账本/前沿/结果不共享可变状态。
 * Mutable state is confined to the owning game thread and slices resume serially;
 * a scope may share its closure, but not mutable ledger/frontier/result state.
 */
public final class CraftSearch {
    private final org.craftablemc.craftable.recipe.PlanningInput recipes;
    private final CraftRequest request;
    private final int maxPlanSteps;
    private final ResourceLedger initial;
    private SearchBudget budget;
    private final SearchBudget fullBudget;
    private SearchBudget diagnosticBudget;
    private final Function<CraftPlan, CraftingResultCode> validateDelivery;
    private Set<Item> reachable = Set.of();
    private Reachability shared = new Reachability();
    private FullEvidence previousFull;
    private FullEvidence fullEvidence;
    private int fullSearches;
    private int partialSearches;
    private CraftingResultCode failure = CraftingResultCode.MISSING_INGREDIENTS;
    private List<CraftPlan.Missing> bestMissing = List.of();
    private int bestProgress = -1;
    private int bestBindings = -1;
    private CapacityDiagnosis capacityDiagnosis;
    private enum Phase { START, EXISTING, CLOSURE, FULL, PARTIAL, DONE }
    private Phase phase = Phase.START;
    private Entry root;
    private SearchResult completed;
    private final ArrayDeque<Branch> frontier = new ArrayDeque<>();
    private final Set<Object> visited = new HashSet<>();
    private final Set<Object> completedPrefixes = new HashSet<>();
    private boolean partialMode, existingOnly;
    private int initializations;
    private boolean unsupportedRelation;
    private boolean stepBoundChecked;
    private boolean wantsMaterialUpperBound, materialUpperBoundChecked;
    private java.util.OptionalInt materialUpperBound = java.util.OptionalInt.empty();
    // 这是保守的保留状态估算而非 JVM 堆测量；16 MiB 会话中两项续算还须为快照和结果留空间。
    // Conservative retained-state estimate, not a JVM heap measurement. Two
    // continuations must still leave room for snapshot/results in a 16 MiB session.
    private static final long MAX_RETAINED_BYTES = 4L * 1024 * 1024;
    private long frontierBytes, memoBytes;

    public CraftSearch(CraftingRecipes recipes, CraftRequest request, List<ResourceLedger.Source> sources,
            SearchBudget budget, int maxPlanSteps, Function<CraftPlan, CraftingResultCode> validateDelivery) {
        this(recipes.planningInput(), request, sources, budget, maxPlanSteps, validateDelivery);
    }

    /** 调用者冻结世界规则；续算切片和诊断额度均不得改变此限额或补充 CPU 预算。
     * World rules are frozen by the caller. Neither continuation slices nor a
     * diagnostic allowance may change this limit or replenish the CPU budget. */
    public CraftSearch(org.craftablemc.craftable.recipe.PlanningInput recipes, CraftRequest request, List<ResourceLedger.Source> sources,
            SearchBudget budget, int maxPlanSteps, Function<CraftPlan, CraftingResultCode> validateDelivery) {
        this.maxPlanSteps = SearchBudget.requireStepLimit(maxPlanSteps);
        this.recipes = recipes.restrict(request.policy());
        this.request = request;
        this.initial = new ResourceLedger(sources);
        this.budget = budget;
        this.fullBudget = budget;
        this.validateDelivery = validateDelivery;

    }

    /** 调用者只可在同一不可变资源视图中共享此闭包。
     * A caller may share only within one identical immutable resource view. */
    public CraftSearch withReachability(Reachability shared) {
        requireNotStarted(); this.shared = java.util.Objects.requireNonNull(shared); return this;
    }

    /** 可选 MAX 展示证明，计入同一次搜索；既不提供计划，也不证明此请求无法完整合成。
     * Optional MAX presentation certificate, charged to this same search.
     * It neither supplies a plan nor proves this request's full failure. */
    public CraftSearch withMaterialUpperBound() {
        wantsMaterialUpperBound = true;
        return this;
    }
    public java.util.OptionalInt materialUpperBound() { return materialUpperBound; }
    public boolean materialUpperBoundAttempted() { return materialUpperBoundChecked; }
    /** 范围内存在性闭包，不是数量/权限缓存；拥有者须在资源、配方或访问身份变化时更换整个范围。
     * Scope-local presence closure, not a quantity/permission cache; its owner must replace the scope
     * whenever resource, recipe or access identity changes. */
    public static final class Reachability {
        private Set<Item> value;
        private int builds;
        private int attempts;
        private long buildNanos;
        private Set<Item> working;
        private int cursor;
        private boolean changed;
        private SearchBudget budget;
        public int builds() { return builds; }
        public int attempts() { return attempts; }
        public long buildNanos() { return buildNanos; }
        /** 低成本 FULL_ONLY 排除，不是数量充分结论；未知生产语义禁用整个目录的此捷径，须绑定不可变资源身份。
         * Cheap FULL_ONLY exclusion, not a positive quantity verdict. Unknown
         * producer semantics disable this shortcut for the whole catalog. The
         * caller must bind this closure to one immutable resource identity. */
        public FullEvidence excludes(org.craftablemc.craftable.recipe.PlanningInput recipes, CraftRequest request) {
            if (value == null || !recipes.fullySupported() || !request.selections().isEmpty() || !request.inputs().isEmpty()) return null;
            var entry = recipes.find(request.recipe());
            if (recipes.unavailable(entry) != null) return null;
            for (var demand : entry.requirements()) {
                if (java.util.Arrays.stream(demand.ingredient().getItems()).noneMatch(s -> value.contains(s.getItem())))
                    return new FullEvidence(this, request);
            }
            return null;
        }
        public static Reachability resumable() {
            var result = new Reachability();
            result.budget = SearchBudget.resumable(8_000_000L);
            return result;
        }
    }

    /** 范围内证据，不可序列化为“无配方”结论；服务端只复用自己当前已验证资源/容量/访问范围内的证据。
     * 更换范围会使两端的旧证据失效，不能信任客户端标记。
     * Scope-local evidence, never a serializable "no recipe" assertion.
     * The server can reuse only its own scope's evidence, not a client's flag.
     * Its scope belongs to one verified resource/capacity/access identity;
     * a new scope makes old evidence unusable on either side. */
    public static final class FullEvidence {
        private final Reachability scope;
        private final CraftRequest target;
        // 仅按存在性排除的闭包不依赖步骤限额；完整有界搜索的证据则只属于其冻结的精确限额。
        // Presence-only closure exclusion is independent of step limits. A
        // completed bounded search belongs to its exact frozen limit instead.
        private final int stepLimit;
        private FullEvidence(Reachability scope, CraftRequest request) {
            this(scope, request, 0);
        }
        private FullEvidence(Reachability scope, CraftRequest request, int stepLimit) {
            this.scope = scope;
            this.target = request.withPartial(false);
            this.stepLimit = stepLimit == 0 ? 0 : SearchBudget.requireStepLimit(stepLimit);
        }
    }

    public CraftSearch withFullEvidence(FullEvidence evidence) { requireNotStarted(); previousFull = evidence; return this; }
    public FullEvidence fullEvidence() { return fullEvidence; }
    public int fullSearches() { return fullSearches; }
    public int partialSearches() { return partialSearches; }
    public int initializations() { return initializations; }
    public CraftSearch withDiagnosticBudget(SearchBudget value) { requireNotStarted(); diagnosticBudget = value; return this; }
    private void requireNotStarted() {
        if (phase != Phase.START) throw new IllegalStateException("Cannot rebind a running or completed search");
    }

    public SearchResult run() {
        while (completed == null) advance(Long.MAX_VALUE / 2);
        return completed;
    }

    /** 一次续算，同步服务端 run() 也共用。空值表示暂停而非失败；前沿、记忆和闭包游标归本任务/范围所有。
     * 下次切片从原状态继续，不从根重新开始。
     * One continuation, also used by synchronous server run(). Empty means
     * PAUSED, not failure. Frontier, memo sets and closure cursor stay owned by
     * this task/scope; another slice never starts from its root again. */
    public Optional<SearchResult> advance(long nanos) {
        if (completed != null) return Optional.of(completed);
        if (phase == Phase.START) {
            initializations++;
            root = recipes.find(request.recipe());
            var unavailable = recipes.unavailable(root);
            if (unavailable != null) return finish(SearchResult.blocked(unavailable));
            if (previousFull != null && previousFull.scope == shared && shared.value != null
                    && (previousFull.stepLimit == 0 || previousFull.stepLimit == maxPlanSteps)
                    && previousFull.target.equals(request.withPartial(false))) {
                fullEvidence = previousFull;
                reachable = shared.value;
                beginPartial();
            } else {
                fullSearches++;
                beginSearch(Phase.EXISTING);
            }
            if (completed != null) return Optional.of(completed);
        }
        SearchBudget charged = phase == Phase.CLOSURE && shared.budget != null ? shared.budget : budget;
        charged.beginSlice(nanos);
        try {
            if (!charged.alive()) return finish(limited());
            if (!stepBoundChecked && phase == Phase.EXISTING) {
                stepBoundChecked = true;
                if (!request.inputs().isEmpty() && !recipes.validInputs(request))
                    return finish(SearchResult.blocked(CraftingResultCode.UNSUPPORTED_RECIPE));
                if (exceedsStepLimit()) {
                    // 这是表示容量上限，不是材料不足结论，也不授权执行未完成的准备。
                    // This is a representation bound, not a material denial
                    // or permission to execute an unfinished preparation.
                    budget.truncate(); return finish(limited());
                }
            }
            if (phase == Phase.CLOSURE) {
                long start = System.nanoTime();
                boolean ready;
                try { ready = advanceClosure(charged); }
                finally { shared.buildNanos += System.nanoTime() - start; }
                if (charged.truncated()) return finish(limited());
                if (ready) { reachable = shared.value; beginSearch(Phase.FULL); }
                return Optional.empty();
            }
            if (wantsMaterialUpperBound && !materialUpperBoundChecked && phase == Phase.FULL && shared.value != null) {
                materialUpperBoundChecked = true;
                // 临时映射共用求解器的保留内存上限；预留失败仅放弃这项优化。
                // Its transient maps share the solver's retained-memory cap;
                // inability to reserve them merely omits this optimization.
                if (frontierBytes + memoBytes + MaterialUpperBound.MAX_RETAINED_BYTES <= MAX_RETAINED_BYTES)
                    materialUpperBound = MaterialUpperBound.compute(recipes, request, initial, shared.value, charged);
            }
            CraftPlan plan = search();
            if (plan != null) return finish(success(plan));
            if (budget.exhausted()) return finish(limited());
            if (!frontier.isEmpty()) return Optional.empty();
            // 遗漏备选会使否定证明不成立，但后续切片仍可在保留前沿中找到具体完整见证。
            // An omitted alternative prevents a negative proof, not a later
            // slice from finding a concrete full witness in the kept frontier.
            if (budget.truncated()) return finish(limited());
            if (phase == Phase.EXISTING) {
                failure = CraftingResultCode.MISSING_INGREDIENTS;
                bestMissing = List.of(); bestProgress = bestBindings = -1;
                phase = Phase.CLOSURE;
            } else if (phase == Phase.FULL && failure == CraftingResultCode.MISSING_INGREDIENTS) {
                // 结构/时间截断绝不产生否定证据；只有完整排除全量路线后才可进入部分准备。
                // Structural/time truncation never produces negative evidence.
                fullEvidence = new FullEvidence(shared, request, maxPlanSteps);
                beginPartial();
            } else if (phase == Phase.PARTIAL && capacityDiagnosis != null) {
                return finish(new SearchResult(capacityDiagnosis.code(), Optional.empty(), capacityDiagnosis.missing(),
                        true, visitedStates()));
            } else return finish(new SearchResult(failure, Optional.empty(), bestMissing, true, visitedStates()));
            return Optional.ofNullable(completed);
        } finally { charged.endSlice(); }
    }

    private void beginPartial() {
        if (request.partial() && request.policy() != CraftRequest.PartialPolicy.NEVER) {
            partialSearches++;
            // 独立诊断额度仅能在完整排除全量路线后选择，绝不向全量阶段借出时间/状态数。
            // A separate allowance can only be selected AFTER complete full
            // exclusion. It never lends time/states to the full phase.
            if (diagnosticBudget != null) budget = diagnosticBudget;
            beginSearch(Phase.PARTIAL);
        } else finish(new SearchResult(failure, Optional.empty(), bestMissing, true, visitedStates()));
    }

    private Optional<SearchResult> finish(SearchResult result) {
        completed = result;
        phase = Phase.DONE;
        clearSearchState();
        return Optional.of(result);
    }

    /** 释放当前搜索阶段的保留状态；不重置累计预算、范围闭包、诊断或已产生的证据。
     * Release this phase's retained search state without resetting cumulative budgets, the scope closure,
     * diagnostics or already produced evidence. */
    private void clearSearchState() {
        frontier.clear(); visited.clear(); completedPrefixes.clear();
        frontierBytes = memoBytes = 0;
    }

    /** 终止本任务并释放前沿；不撤销共享闭包，也不影响其他任务，不得复用其未完成结果。
     * Stop this task and release its frontier; do not revoke the shared closure or affect other tasks,
     * and never reuse its unfinished result. */
    public void cancel() {
        if (completed == null) finish(limited());
    }

    private SearchResult success(CraftPlan plan) {
        return new SearchResult(plan.partial() ? CraftingResultCode.PARTIAL_CREATED : CraftingResultCode.CREATED,
                Optional.of(plan), plan.missing(), !plan.partial() || !budget.truncated(), visitedStates());
    }

    private SearchResult limited() {
        return new SearchResult(unsupportedRelation ? CraftingResultCode.UNSUPPORTED_RECIPE : CraftingResultCode.SEARCH_BUDGET_EXCEEDED, Optional.empty(),
                capacityDiagnosis == null ? bestMissing : capacityDiagnosis.missing(), false, visitedStates());
    }

    public int visitedStates() { return fullBudget.states() + (budget == fullBudget ? 0 : budget.states()); }

    private void beginSearch(Phase next) {
        phase = next;
        partialMode = next == Phase.PARTIAL;
        existingOnly = next == Phase.EXISTING;
        if (partialMode) {
            // 完整搜索遇到首个缺口即停；未完成的诊断不能优先于部分阶段对全部需求的核算。
            // Full search stops at its first deficit. Its unfinished diagnostic
            // cannot outrank the whole-demand accounting of the partial phase.
            bestMissing = List.of(); bestProgress = bestBindings = -1;
        }
        clearSearchState();
        State start = new State(initial.copy());
        for (int i = 0; i < request.batches(); i++) start.tasks.addLast(new Root(root));
        push(start);
    }

    private CraftPlan search() {
        while (!frontier.isEmpty() && budget.canContinue() && budget.enter()) {
            Branch next = frontier.pop();
            frontierBytes -= next.retainedBytes();
            State state = next.materialize();
            if (state.tasks.isEmpty()) {
                if (state.rejected != null) { remember(state); continue; }
                var primary = state.ledger.delivery(true);
                if (state.steps.isEmpty() || primary.isEmpty()) {
                    remember(state);
                    continue;
                }
                boolean safe = true;
                for (var step : state.steps) {
                    if (!recipes.allowDirectPreparation(recipes.find(step.recipe().id()))) { safe = false; break; }
                }
                var plan = new CraftPlan(request.recipe(), request.batches(), state.completed,
                        state.steps, state.ledger.extractions(), primary,
                        state.ledger.delivery(false), mergeMissing(state.missing), safe);
                // 对现有物品重新装箱不算新合成；此精确核算须与见证重放共用。
                // A reboxed existing item is not a newly craftable result.
                // Keep this exact accounting check shared with witness replay.
                if (!plan.hasMaterialChange()) continue;
                CraftingResultCode invalid = validateDelivery.apply(plan);
                if (invalid == null) {
                    // 容量可以促使选择另一条真实路线，但不能把故意遗漏材料变成更好的准备。
                    // Capacity may select another real route, but cannot make
                    // deliberately omitted materials a better preparation.
                    if (partialMode && capacityDiagnosis != null
                            && addsMissing(plan.missing(), capacityDiagnosis.missing())) continue;
                    return plan;
                }
                if (partialMode && (invalid == CraftingResultCode.NO_OUTPUT_SPACE
                        || invalid == CraftingResultCode.DROP_LIMIT_EXCEEDED)) {
                    if (capacityDiagnosis == null || addsMissing(capacityDiagnosis.missing(), plan.missing()))
                        capacityDiagnosis = new CapacityDiagnosis(invalid, plan.missing());
                }
                failure = invalid;
                continue;
            }
            Task task = state.tasks.removeFirst();
            if (task instanceof Root r) {
                // 只合并等价的完整前缀，不合并未完成原料绑定；避免混合木材批次排列指数重放耗尽库存。
                // 部分准备仍保留更严格、依赖历史的身份键。
                // Collapse equivalent *complete* prefixes, not unfinished
                // ingredient assignments. Mixed wood batch permutations must
                // not replay the same exhausted inventory exponentially.
                // Partial preparation keeps its stricter history-sensitive key.
                // 第一批尚无不同路线可以汇合，给空前缀建键只会复制整份库存。
                // No routes can converge before the first batch. Skip fingerprinting the untouched inventory.
                if (!partialMode && state.completed > 0 && state.grids.isEmpty() && state.active.isEmpty()) {
                    if (!rememberIdentity(completedPrefixes,
                            () -> List.of(state.completed, state.steps.size(), state.ledger.batchBoundaryIdentity(), state.heatIdentity()),
                            state.ledger.identityBytes(), state)) continue;
                }
                expandRecipe(state, r.recipe, "0", 0, null);
                push(state);
            } else if (task instanceof Finish finish) {
                Grid grid = state.grids.get(finish.grid);
                if (!grid.missing && finish.recipe.furnace() != null && !fuelReady(state, grid, finish)) continue;
                state.grids.remove(finish.grid);
                if (grid.ownsActive) state.active.remove(finish.recipe.id());
                if (grid.missing) {
                    if (!partialMode) continue;
                    if (grid.parent != null && state.steps.size() == grid.startSteps
                            && java.util.Arrays.stream(grid.taken).allMatch(java.util.Objects::isNull)) {
                        // 没有真实输入或加工为此生产者提供起点时，应解释父需求，而非任意转换。
                        // 例如应缺两个锭而非九个无来源粒；已有四个粒的未完成生产者仍应缺五个粒。
                        // No actual input or processing seeds this producer.
                        // Explain the parent demand instead of an arbitrary
                        // conversion (two ingots, not nine unseeded nuggets).
                        // A seeded incomplete producer keeps its input deficit:
                        // four bound nuggets genuinely need five more nuggets.
                        state.ledger = grid.before.copy();
                        state.bindings = grid.startBindings;
                        state.missing.subList(grid.startMissing, state.missing.size()).clear();
                        state.missing.add(missing(grid.parent));
                    } else {
                        for (var taken : grid.taken) if (taken != null) state.ledger.reserveFrontier(taken);
                    }
                    state.results.put(finish.grid, -1);
                } else {
                    if (state.steps.size() >= maxPlanSteps) { budget.truncate(); continue; }
                    // 组装时一次冻结物品和来源。共享批次或返还物不能事后按物品 ID 重建去向。
                    // Freeze inputs with their actual origins once. Item IDs cannot reconstruct shared lots or returns.
                    CraftPlan.Step step = grid.assemble(recipes, finish.path, state.ledger);
                    if (step == null) { failure = CraftingResultCode.UNSUPPORTED_RECIPE; continue; }
                    if (!budget.alive()) break;
                    int origin = state.steps.size();
                    state.steps.add(step);
                    int lot = state.ledger.produce(step.output(), finish.root, false, finish.path, origin);
                    state.results.put(finish.grid, lot);
                    for (ItemStack remainder : step.remainders()) state.ledger.produce(remainder, false, true, finish.path, origin);
                    if (finish.root) state.completed++;
                }
                push(state);
            } else if (task instanceof Supply supply) {
                Integer lot = state.results.remove(supply.producer);
                var taken = state.ledger.producedChoice(lot == null ? -1 : lot, supply.need.ingredient);
                if (taken == null) {
                    if (!partialMode) continue;
                    state.grids.get(supply.need.grid).missing = true;
                } else {
                    bind(state, supply.need, taken);
                }
                push(state);
            } else if (task instanceof Need originalNeed) {
                var pinnedId = request.selections().get(originalNeed.path);
                var selected = pinnedId == null ? null : recipes.find(pinnedId);
                if (pinnedId != null && (selected == null || !originalNeed.ingredient.test(selected.output()))) {
                    failure = CraftingResultCode.UNSUPPORTED_RECIPE;
                    continue;
                }
                // 选择白桦木板生产者也限定此 OR 原料为白桦木板，否则其他分支的橡木余量会绕过明确选择。
                // A chosen birch-plank producer also selects birch planks as
                // this OR-ingredient's item. Otherwise another branch's oak
                // surplus could silently bypass the user's explicit choice.
                Need need = selected == null || originalNeed.ingredient.isCustom() ? originalNeed : new Need(Ingredient.of(selected.output()),
                        originalNeed.grid, originalNeed.slot, originalNeed.path, originalNeed.depth, originalNeed.producersOnly);
                var existing = need.producersOnly ? List.<ResourceLedger.Taken>of() : state.ledger.choices(need.ingredient);
                var parentGrid = state.grids.get(need.grid);
                var parent = parentGrid.recipe;
                boolean canProduce = !parentGrid.stockOnly && !recipes.requiresExistingProcessingInput(parent);
                var copy = canProduce && !partialMode && existing.size() == 1
                        ? preferredSeededProducer(state, need, existing.getFirst(), pinnedId) : null;
                // 现货阶段仅有一个绑定、也不需要保种时，没有待比较的分支。仍逐槽入队并计费。
                // A sole stock binding with no seed to preserve has no alternatives. Still charge each slot separately.
                if (existingOnly && copy == null && existing.size() == 1) {
                    bind(state, need, existing.getFirst());
                    push(state);
                    continue;
                }
                // 保留具体首选续算；备用分支从未改动前像复制，无法保留额外备用也不能丢弃首条路线。
                // Keep the concrete preferred continuation in place. Backups
                // must be copied from the untouched preimage, but inability to
                // retain another backup must never discard this first route.
                Consumer<State> preferred = copy == null ? null : s -> expandRecipe(s, copy, need.path, need.depth, need, true);
                List<Consumer<State>> branches = new ArrayList<>();
                for (var taken : existing) {
                    if (preferred == null) { preferred = s -> bind(s, need, taken); continue; }
                    if (!canFork(state, branches.size())) break;
                    branches.add(s -> bind(s, need, taken));
                }
                boolean allowProducers = !existingOnly && canProduce;
                boolean deferProducers = allowProducers && !partialMode && !existing.isEmpty();
                if (deferProducers && (!recipes.producing(need.ingredient).isEmpty() || recipes.hasUnsupportedProducer(need.ingredient))
                        && canFork(state, branches.size()))
                    branches.add(s -> s.tasks.addFirst(new Need(need.ingredient, need.grid, need.slot, need.path, need.depth, true)));
                // 不为每个已绑定余量槽立即排序全部生产者；备用分支持有相同前像，仅下游库存失败时排序。
                // Ranking every producer of every already-bound surplus slot
                // is wasteful. The fallback owns the same preimage and ranks
                // them only if existing stock really fails downstream.
                List<Entry> candidates = new ArrayList<>();
                if (allowProducers && !deferProducers && recipes.hasUnsupportedProducer(need.ingredient)) {
                    // 省略未知谓词不得证明不可能并授权部分消耗；保留的具体全量见证仍可成功，但否定未被证明。
                    // Omitting unknown predicates must not prove impossibility
                    // and thereby authorize partial consumption. A known full
                    // witness may still succeed; absence remains unproven.
                    unsupportedRelation = true;
                    budget.truncate();
                }
                // 完整合成已被排除后，准备可补缺口，但不能替换已有中间物来伪造“有生产”的前沿。
                // Once full completion was disproved, preparation may fill a
                // deficit but may not replace already-available intermediates
                // just to manufacture a superficially "productive" frontier.
                if (allowProducers && !deferProducers && !(partialMode && !existing.isEmpty())) {
                    boolean automatic = pinnedId == null && (request.selections().isEmpty() || request.selections().keySet().stream()
                            .noneMatch(path -> path.startsWith(need.path + ".")));
                    // 可达木棍不等于有竹子。先排除输入无起点的生产者，避免为它们估价或误报未解锁。
                    // Reachable sticks need not imply bamboo. Exclude unseeded producers before ranking or checking access.
                    for (var producer : recipes.producing(need.ingredient)) {
                        if (pinnedId != null && !producer.id().equals(pinnedId)) continue;
                        if (!recipes.inputsReachable(producer, reachable) || recipes.isExactInverse(producer, parent)
                                || pinnedId == null && producer.collectsWater()
                                || recipes.requiresExistingProcessingInput(producer)
                                    && !state.ledger.has(producer.requirements().getFirst().ingredient())
                                || automatic && recipes.cannotImproveDemand(producer, need.ingredient, parent)) continue;
                        candidates.add(producer);
                    }
                }
                if (candidates.size() > 1) {
                    candidates.sort(Comparator.<Entry>comparingInt(e -> estimatedMissing(e, state.ledger))
                            .thenComparing(e -> e.id().toString()));
                }
                CraftingResultCode blockedReason = null;
                int considered = 0;
                for (Entry candidate : candidates) {
                    boolean repeat = state.active.contains(candidate.id());
                    if (repeat && (partialMode || candidate.furnace() != null)) continue;
                    // 固定原料既无生产者也无可能返还来源时，库存耗尽后此分支无法补足；只排除此具体生产者。
                    // 其他预留方式仍在前沿中，不能连带排除。
                    // A fixed raw input with neither producer nor possible
                    // return cannot be supplied by this branch after its stock
                    // runs out. This excludes only that concrete producer;
                    // alternate reservations still live in the frontier.
                    if (!partialMode && hasUnsourcedInput(candidate, state.ledger)) continue;
                    var denied = recipes.unavailable(candidate);
                    if (denied != null) {
                        // 无已绑定炉料的假设路线不应掩盖已有配方的真实缺料。
                        // A hypothetical furnace route without its input in the ledger must not eclipse a concrete material deficit.
                        if (candidate.furnace() != null && (denied == CraftingResultCode.MISSING_WORKSTATION
                                || denied == CraftingResultCode.FURNACE_BUSY)
                                && !state.ledger.has(candidate.requirements().getFirst().ingredient())) continue;
                        blockedReason = denied;
                        continue;
                    }
                    if (!reachable.contains(candidate.output().getItem())) continue;
                    boolean stockCountsCoverInputs = repeat && stockCoversInputGroups(candidate, state.ledger);
                    // 多槽可选原料的计数可能重叠；首轮重入允许正常搜寻补足可选项。
                    // Counts may overlap across alternative slots. The first re-entry may prepare a missing choice.
                    boolean allowPreparation = repeat && (!stockCountsCoverInputs || candidate.requirements().size() > 1
                            && candidate.requirements().stream().anyMatch(r -> r.ingredient().getItems().length > 1));
                    if (allowPreparation && !stockCountsCoverInputs && !canPrepareRepeat(candidate, state, need.depth)) continue;
                    boolean alreadyReentered = allowPreparation && state.grids.values().stream()
                            .anyMatch(grid -> !grid.ownsActive && grid.recipe.id().equals(candidate.id()));
                    if (alreadyReentered) {
                        budget.truncate();
                        if (!stockCountsCoverInputs) continue;
                    }
                    boolean stockOnly = repeat && (!allowPreparation || alreadyReentered);
                    if (++considered > SearchBudget.MAX_CANDIDATES || need.depth >= SearchBudget.MAX_DEPTH) {
                        budget.truncate();
                        break;
                    }
                    if (preferred == null) {
                        preferred = s -> expandRecipe(s, candidate, need.path, need.depth, need, stockOnly);
                        continue;
                    }
                    if (!canFork(state, branches.size())) break;
                    branches.add(s -> expandRecipe(s, candidate, need.path, need.depth, need, stockOnly));
                }
                if ((partialMode && existing.isEmpty()) || preferred == null) {
                    var rejected = preferred == null && state.ledger.hasProtected(need.ingredient)
                            ? CraftingResultCode.PROTECTED_INGREDIENTS : blockedReason;
                    // 部分诊断须完成全部同级及根需求；中途失败尚无最终物品或数量结论。
                    // Partial diagnostics must finish all sibling/root demands;
                    // an intermediate failure has neither final items nor counts.
                    if (preferred == null) {
                        if (partialMode) preferred = s -> markMissing(s, need, rejected);
                        else { markMissing(state, need, rejected); remember(state); continue; }
                    } else if (canFork(state, branches.size())) {
                        branches.add(s -> markMissing(s, need, null));
                    }
                }
                // 单材料 FULL 余量槽不必逐次复制完整历史；省略优化键只会增加状态，不会删除备选或授予证明。
                // 多材料绑定和部分准备仍用完整键；完整批次前缀另行记忆。
                // Avoid copying the entire history for every single-material
                // FULL surplus slot. Omitting this optimization key may spend
                // extra states, never remove an alternative or grant a proof.
                // Multi-material assignments/partial preparation keep the full
                // key; complete batch prefixes are memoized independently.
                if (!branches.isEmpty() && (partialMode || existing.size() > 1)
                        && !rememberIdentity(visited, () -> state.identity(need),
                        state.ledger.identityBytes() + state.tasks.size() * 128L
                                + state.grids.size() * 256L + state.steps.size() * 128L, state)) continue;
                // 所有延后备选共享不可变前像，仅复制和展开实际访问的分支，不预先展开每个现有原料槽的全部生产者。
                // All deferred alternatives share one immutable preimage.
                // Clone/expand only the branch actually visited, rather than
                // all producers of every already-available ingredient slot.
                choose(state, preferred, branches);
            }
        }
        return null;
    }

    private void choose(State state, Consumer<State> preferred, List<Consumer<State>> alternatives) {
        State preimage = alternatives.isEmpty() ? null : state.copy();
        preferred.accept(state);
        // 先为首选路线保留空间，略过备选时只能保留已证明的成功，不能证明无解。
        // Reserve the preferred route first. Omitted alternatives invalidate a denial, not proven success.
        if (!makeRoom(state)) return;
        int kept = 0;
        long room = MAX_RETAINED_BYTES - frontierBytes - memoBytes - state.retainedBytes();
        while (kept < alternatives.size() && kept < SearchBudget.MAX_FRONTIER - frontier.size() - 1) {
            long bytes = new Branch(preimage, alternatives.get(kept)).retainedBytes();
            if (bytes > room) break;
            room -= bytes;
            kept++;
        }
        if (kept < alternatives.size()) budget.truncate();
        for (int slot = kept - 1; slot >= 0; slot--) retain(new Branch(preimage, alternatives.get(slot)));
        retain(new Branch(state, null));
    }

    private boolean rememberIdentity(Set<Object> identities, Supplier<Object> identity, long bytes, State current) {
        if (frontierBytes + memoBytes + current.retainedBytes() + bytes > MAX_RETAINED_BYTES) {
            // 记忆是优化而非具体路线完成的前提；连注定被拒的大键分配也应避免。
            // Memoization is an optimization, not a prerequisite for completing
            // a concrete route. Avoid even allocating a large rejected key.
            budget.truncate(); return true;
        }
        Object key = identity.get();
        if (!identities.add(key)) return false;
        memoBytes += bytes;
        return true;
    }

    private boolean canFork(State state, int staged) {
        if (frontierBytes + memoBytes + state.retainedBytes() * (staged + 2L) > MAX_RETAINED_BYTES) {
            budget.truncate(); return false;
        }
        return true;
    }

    private void push(State state) {
        if (makeRoom(state)) retain(new Branch(state, null));
    }

    private boolean makeRoom(State state) {
        long bytes = state.retainedBytes();
        while (!frontier.isEmpty() && (frontier.size() >= SearchBudget.MAX_FRONTIER
                || frontierBytes + memoBytes + bytes > MAX_RETAINED_BYTES)) {
            frontierBytes -= frontier.removeLast().retainedBytes();
            budget.truncate();
        }
        if (memoBytes + bytes > MAX_RETAINED_BYTES) {
            // 配方完成后当前保留状态可能增长；释放优化键以守住内存硬上限，累计 CPU/状态/深度限制仍负责终止。
            // The retained current state may grow after a recipe finishes.
            // Releasing optimization keys preserves the hard memory bound;
            // the same cumulative CPU/state/depth limits still terminate it.
            visited.clear(); completedPrefixes.clear(); memoBytes = 0;
            budget.truncate();
        }
        if (frontier.size() >= SearchBudget.MAX_FRONTIER || frontierBytes + memoBytes + bytes > MAX_RETAINED_BYTES) {
            budget.truncate(); return false;
        }
        return true;
    }

    private void retain(Branch branch) {
        frontier.push(branch);
        frontierBytes += branch.retainedBytes();
    }

    private record Branch(State preimage, Consumer<State> choice) {
        long retainedBytes() {
            // 对共享不可变前像重复计费以避免低估；物化前还须预留生产者网格、账本与任务展开空间。
            // Repeatedly charge the shared immutable preimage. Also reserve a
            // producer grid/ledger/task expansion before it is materialized.
            return preimage.retainedBytes() + (choice == null ? 0 : 4096L + preimage.ledger.retainedBytes());
        }
        State materialize() {
            if (choice == null) return preimage;
            State state = preimage.copy();
            choice.accept(state);
            return state;
        }
    }

    private void expandRecipe(State state, Entry recipe, String path, int depth, Need parent) {
        expandRecipe(state, recipe, path, depth, parent, false);
    }

    private void expandRecipe(State state, Entry recipe, String path, int depth, Need parent, boolean stockOnly) {
        int id = state.nextGrid++;
        Grid grid = new Grid(recipe, stockOnly, state.active.add(recipe.id()));
        grid.parent = parent;
        // 只有部分准备中没有任何投入的中间步骤需要回到展开前的账本。
        // Only an unseeded intermediate in partial preparation can roll back to this ledger.
        if (partialMode && parent != null) grid.before = state.ledger.copy();
        grid.startSteps = state.steps.size();
        grid.startMissing = state.missing.size();
        grid.startBindings = state.bindings;
        state.grids.put(id, grid);
        if (parent != null) state.tasks.addFirst(new Supply(parent, id));
        state.tasks.addFirst(new Finish(recipe, id, path, parent == null));
        var requirements = recipe.requirements();
        // 在无关中间生产者回溯前发现固定原料缺口，仅改变访问顺序，不证明数量或存在性；返还物仍可能补足需求。
        // Detect a fixed raw-material deficit before backtracking through
        // unrelated intermediate producers. This changes only visit order;
        // it is not a quantity/presence proof (remainders may supply a need).
        boolean rankProducers = phase == Phase.FULL && !stockOnly;
        if (requirements.size() > 1 && (rankProducers || !orderedByOptions(requirements))) {
            requirements = new ArrayList<>(requirements);
            var producerless = new HashSet<Integer>();
            if (rankProducers) for (var r : requirements) {
                if (recipes.producing(r.ingredient()).isEmpty() && !recipes.hasUnsupportedProducer(r.ingredient())
                        && !recipes.mayReturn(r.ingredient()))
                    producerless.add(r.slot());
            }
            requirements.sort(Comparator.<CraftingRecipes.Requirement>comparingInt(r -> r.ingredient().getItems().length)
                    .thenComparingInt(r -> producerless.contains(r.slot()) ? 0 : 1));
        }
        for (int i = requirements.size() - 1; i >= 0; i--) {
            var requirement = requirements.get(i);
            var ingredient = requirement.ingredient();
            if (recipe.collectsWater() && requirement.slot() == 1) {
                int heat = state.heat == null ? 0 : state.heat.getOrDefault(recipe.furnace().station(), 0);
                ingredient = waterContainer(request, path, recipe, ingredient, heat);
            }
            state.tasks.addFirst(new Need(ingredient, id, requirement.slot(),
                    path + "." + requirement.slot(), depth + 1));
        }
    }

    // 现货阶段的等价槽已按备选数排好时无需复制排序。完整搜索仍须比较生产者。
    // An already ordered stock grid needs no copy or sort. Full search still ranks producers on ties.
    private static boolean orderedByOptions(List<CraftingRecipes.Requirement> requirements) {
        int previous = 0;
        for (var slot : requirements) {
            int size = slot.ingredient().getItems().length;
            if (size < previous) return false;
            previous = size;
        }
        return true;
    }

    private void bind(State state, Need need, ResourceLedger.Taken taken) {
        state.ledger.take(taken);
        state.grids.get(need.grid).taken[need.slot] = taken;
        state.bindings++;
    }

    private boolean hasUnsourcedInput(Entry candidate, ResourceLedger ledger) {
        for (var requirement : candidate.requirements()) {
            var ingredient = requirement.ingredient();
            if (!ledger.has(ingredient) && recipes.producing(ingredient).isEmpty()
                    && !recipes.hasUnsupportedProducer(ingredient) && !recipes.mayReturn(ingredient)) return true;
        }
        return false;
    }

    /** 合并相同原料组的数量。重叠的组仍须由同一账本逐槽绑定，不能把各组的可用数量相加。
     * Count identical ingredient groups together. Overlapping groups still have to bind against one ledger. */
    private boolean stockCoversInputGroups(Entry recipe, ResourceLedger ledger) {
        var counts = new HashMap<Ingredient, Integer>();
        for (var requirement : recipe.requirements()) {
            var ingredient = requirement.ingredient();
            int count = counts.merge(ingredient, 1, Integer::sum);
            if (ledger.availableUpTo(ingredient, count) < count) return false;
        }
        return true;
    }

    /** 从当前账本找一条回补投入的依赖路径。探测不扣料，只允许之后由正常搜索核对整批数量。
     * Look for an input path from current stock. The probe reserves nothing; ordinary search must fund the whole batch. */
    private boolean canPrepareRepeat(Entry recipe, State state, int depth) {
        var path = new HashSet<ResourceLocation>();
        path.add(recipe.id());
        return canPrepareInputs(recipe, state.ledger, path, depth, new int[]{SearchBudget.MAX_CANDIDATES});
    }

    private boolean canPrepareInputs(Entry recipe, ResourceLedger ledger, Set<ResourceLocation> path, int depth, int[] remaining) {
        var counts = new HashMap<Ingredient, Integer>();
        for (var requirement : recipe.requirements()) {
            var ingredient = requirement.ingredient();
            int count = counts.merge(ingredient, 1, Integer::sum);
            if (ledger.availableUpTo(ingredient, count) == count) continue;
            if (recipes.hasUnsupportedProducer(ingredient)) {
                unsupportedRelation = true;
                budget.truncate();
            }
            boolean supplied = false;
            for (var producer : recipes.producing(ingredient)) {
                if (producer.furnace() != null || recipes.unavailable(producer) != null || path.contains(producer.id())) continue;
                if (depth >= SearchBudget.MAX_DEPTH || remaining[0]-- <= 0 || !budget.alive()) {
                    budget.truncate();
                    break;
                }
                path.add(producer.id());
                supplied = stockCoversInputGroups(producer, ledger)
                        || canPrepareInputs(producer, ledger, path, depth + 1, remaining);
                path.remove(producer.id());
                if (supplied) break;
            }
            if (!supplied) return false;
        }
        return true;
    }

    /** 直接取料会使种子少于再次开工所需的数量时，先尝试一批可用现有库存支付的自产。
     * 数量预检不证明相交原料组可同时支付，后续仍用同一账本绑定并保留直接取料分支。
     * Try one stock-funded reproduction before taking a unit that would leave too few seeds to start again.
     * Count checks do not prove that overlapping groups can be funded together; bind through the same ledger and retain stock use. */
    private Entry preferredSeededProducer(State state, Need need, ResourceLedger.Taken existing, ResourceLocation pinnedId) {
        if (need.depth >= SearchBudget.MAX_DEPTH
                || state.steps.size() + request.batches() - state.completed >= maxPlanSteps) return null;
        var producers = recipes.seededProducers(existing.stack().getItem());
        if (producers.isEmpty()) return null;
        // 首选自产也必须为直接取料留一个分支，并给新网格及其账本前像留空间。
        // A reproduction preference must leave room for direct stock use and the new grid's preimage.
        if (frontier.size() + 2 > SearchBudget.MAX_FRONTIER
                || frontierBytes + memoBytes + 2 * (state.retainedBytes() + state.ledger.retainedBytes() + 4096L)
                        > MAX_RETAINED_BYTES) return null;
        int considered = 0;
        for (var producer : producers) {
            if (++considered > SearchBudget.MAX_CANDIDATES || !budget.alive()) break;
            var copy = producer.recipe();
            if (pinnedId != null && !pinnedId.equals(copy.id()) || state.active.contains(copy.id())
                    || recipes.unavailable(copy) != null || !ItemStack.isSameItemSameComponents(existing.stack(), copy.output())) continue;
            int seeds = producer.seedCount();
            // 只为当前唯一可用的材料变体保种；仍有其他可用物品时，沿用常规材料选择。
            // Preserve a seed only for the sole available input variant; ordinary substitution keeps its existing priority.
            if (state.ledger.availableUpTo(need.ingredient, seeds + 1) != seeds
                    || state.ledger.availableUpTo(producer.seed(), seeds) != seeds) continue;
            if (producer.inputs().stream().allMatch(input ->
                    state.ledger.availableUpTo(input.ingredient(), input.count()) == input.count())) return copy;
        }
        return null;
    }

    /** 每种炉型在同一条路线内共用余火，燃料从材料账本实际预留。
     * Heat stays within one route and furnace type; fuel is reserved from the material ledger. */
    private boolean fuelReady(State state, Grid grid, Finish finish) {
        if (state.cookingBatches >= recipes.maxFurnaceBatches()) {
            state.rejected = CraftingResultCode.FURNACE_BATCH_LIMIT;
            remember(state);
            return false;
        }
        var furnace = finish.recipe.furnace();
        if (!furnace.requiresFuel()) {
            state.cookingBatches++;
            return true;
        }
        if (state.heat == null) state.heat = new java.util.EnumMap<>(org.craftablemc.craftable.workstation.WorkstationCapability.class);
        int heat = state.heat.getOrDefault(furnace.station(), 0);
        // 捕获路线的熔岩桶已在原料账本中扣除。只在炉步骤完成时结转一次热量。
        // The water route's lava bucket is already debited. Carry its heat forward exactly once, at step completion.
        if (finish.recipe.collectsWater() && grid.taken[1].stack().is(net.minecraft.world.item.Items.LAVA_BUCKET)) {
            int lavaHeat = recipes.fuelTicks(furnace, grid.taken[1].stack());
            if (lavaHeat == 0) { state.rejected = CraftingResultCode.MISSING_FUEL; remember(state); return false; }
            heat += lavaHeat;
        }
        if (heat >= furnace.ticks()) {
            state.heat.put(furnace.station(), heat - furnace.ticks());
            state.cookingBatches++;
            return true;
        }
        if (grid.fuels.size() >= 9 - finish.recipe.inputSlots()) {
            budget.truncate();
            return false;
        }
        // 先使用同炉余热。只有确实要添火才约束这一批的新投入，绝不回退到自动。
        // Reuse heat before constraining new fuel. A missing pin never falls back to another item.
        var pin = request.fuel(finish.path, finish.recipe.id());
        var options = state.ledger.choices(pin == null ? recipes.fuels(furnace)
                : Ingredient.of(net.minecraft.core.registries.BuiltInRegistries.ITEM.get(pin)));
        if (options.isEmpty()) {
            state.rejected = CraftingResultCode.MISSING_FUEL;
            remember(state);
            return false;
        }
        // 只有一个来源时无需比较或创建备选，续算仍照常入队并计费。
        // A sole source needs no ranking or branch. Queue and charge the continuation as usual.
        if (options.size() == 1) {
            burnFuel(state, finish, options.getFirst());
            push(state);
            return false;
        }
        int deficit = furnace.ticks() - heat;
        var ranked = new ArrayList<FuelChoice>(options.size());
        for (var fuel : options)
            ranked.add(new FuelChoice(finish, fuel, fuelRank(recipes.fuelTicks(furnace, fuel.stack()), deficit)));
        ranked.sort(null);
        var alternatives = new ArrayList<Consumer<State>>();
        for (int i = 1; i < ranked.size() && canFork(state, alternatives.size()); i++)
            alternatives.add(ranked.get(i));
        choose(state, ranked.getFirst(), alternatives);
        return false;
    }

    // 随搜索类型预加载排序和分支操作。每种燃料只算一次，同分保留账本顺序。
    // Link with the search types at startup. Rank each option once and preserve ledger order on ties.
    private final class FuelChoice implements Consumer<State>, Comparable<FuelChoice> {
        private final Finish finish;
        private final ResourceLedger.Taken fuel;
        private final int rank;

        FuelChoice(Finish finish, ResourceLedger.Taken fuel, int rank) {
            this.finish = finish;
            this.fuel = fuel;
            this.rank = rank;
        }

        @Override public int compareTo(FuelChoice other) { return Integer.compare(rank, other.rank); }
        @Override public void accept(State state) { burnFuel(state, finish, fuel); }
    }

    static int fuelRank(int ticks, int deficit) {
        return ticks >= deficit ? ticks - deficit : 32_000 + deficit - ticks;
    }

    // 接水的熔岩桶同时占用容器和燃料两个角色。禁止另加一份，或借容器烧掉未指定的燃料。
    // One lava bucket fills both roles. Do not charge a second bucket or bypass a pin through the container slot.
    static Ingredient waterContainer(CraftRequest request, String path, Entry recipe, Ingredient fallback, int heat) {
        var pin = request.fuel(path, recipe.id());
        if (pin == null) return fallback;
        return Ingredient.of(heat < recipe.furnace().ticks()
                && net.minecraft.core.registries.BuiltInRegistries.ITEM.get(pin) == net.minecraft.world.item.Items.LAVA_BUCKET
                ? net.minecraft.world.item.Items.LAVA_BUCKET : net.minecraft.world.item.Items.BUCKET);
    }

    private void burnFuel(State state, Finish finish, ResourceLedger.Taken fuel) {
        var furnace = finish.recipe.furnace();
        state.ledger.take(fuel);
        state.grids.get(finish.grid).fuels.add(fuel);
        int previous = state.heat.getOrDefault(furnace.station(), 0);
        state.heat.put(furnace.station(), Math.addExact(previous, recipes.fuelTicks(furnace, fuel.stack())));
        state.tasks.addFirst(finish);
    }

    /** 仅为必要操作数下界：每个根需一次操作，固定重复材料至少再需 ceil(缺口/最大产量) 次。
     * 返还物/未知生产者会禁用该下界，重叠材料组只各自检查不相加；通过不证明材料或交付可行。
     * Necessary operation count only. Each root needs one operation; a fixed
     * repeated ingredient needs at least ceil(shortfall / largest output) more.
     * Returns/unknown producers disable the bound, and overlapping ingredient
     * groups are checked separately, never added. No route is constructed and
     * passing this test proves neither materials nor delivery feasibility. */
    private boolean exceedsStepLimit() {
        if (request.batches() > maxPlanSteps) return true; // 每个根批次至少执行一次。 / Every root batch executes at least once.
        // 此下界至多为一次根操作加每个根槽一个直接生产者；小请求无需在此枚举生产者或扫描来源。
        // 实际搜索仍核算全部上游步骤，通过此检查本身不授予任何权限。
        // This particular lower bound cannot exceed one root operation plus
        // one direct producer per root slot. Small requests need no producer
        // enumeration/source scan here; the actual search still enforces all
        // upstream steps and passing this check authorizes nothing.
        if ((long) request.batches() * (1 + root.requirements().size()) <= maxPlanSteps) return false;
        var groups = new LinkedHashMap<Object, Ingredient>();
        var counts = new HashMap<Object, Integer>();
        for (var demand : root.requirements()) {
            Object key = Set.copyOf(java.util.Arrays.stream(demand.ingredient().getItems()).map(ResourceLedger.Key::of).toList());
            groups.putIfAbsent(key, demand.ingredient());
            counts.merge(key, 1, Math::addExact);
        }
        for (var group : groups.entrySet()) {
            var ingredient = group.getValue();
            if (recipes.hasUnsupportedProducer(ingredient) || recipes.mayReturn(ingredient)) continue;
            int largest = recipes.producing(ingredient).stream().mapToInt(e -> e.output().getCount()).max().orElse(0);
            if (largest == 0) continue;
            long shortfall = (long) counts.get(group.getKey()) * request.batches() - initial.quantity(ingredient);
            long operations = request.batches() + (Math.max(0, shortfall) + largest - 1) / largest;
            if (operations > maxPlanSteps) return true;
        }
        return false;
    }

    private int estimatedMissing(Entry entry, ResourceLedger ledger) {
        // 一粒铁粒不能让九粒合锭排到现成矿石前。只在材料完全同类时用整批数量来排序。
        // One nugget cannot make a batch of nine appear as cheap as smelting available ore. Count identical slots jointly.
        var requirements = entry.requirements();
        if (requirements.size() > 1) {
            var first = requirements.getFirst().ingredient();
            var items = first.getItems();
            if (items.length == 1 && requirements.stream().allMatch(r -> {
                var options = r.ingredient().getItems();
                return options.length == 1 && ItemStack.isSameItem(items[0], options[0]);
            })) return requirements.size() - ledger.availableUpTo(first, requirements.size());
        }
        int result = 0;
        for (var requirement : requirements) if (!ledger.has(requirement.ingredient())) result++;
        return result;
    }

    private boolean advanceClosure(SearchBudget allowance) {
        // 存在性松弛可排除无种子的转换环，但不证明数量足够；精确数量仍由账本求解。
        // 它也避免把缺钻石解释为无从启动的钻石块往返所需九颗钻石。
        // Presence-only relaxation can reject unseeded conversion cycles, but
        // never claims sufficient quantities. Exact quantities are still solved
        // by the ledger. It also keeps missing diamonds as diamonds instead of
        // explaining an impossible diamond-block round trip as nine diamonds.
        if (shared.value != null) return true;
        if (shared.working == null) {
            shared.working = initial.availableItems();
            shared.attempts++;
        }
        Set<Item> result = shared.working;
        var entries = recipes.reachableEntries();
        while (true) {
            while (shared.cursor < entries.size()) {
                if (!allowance.canContinue()) return false;
                Entry entry = entries.get(shared.cursor++);
                // 松弛忽略权限以保留对真实被锁中间物的诊断；实际展开时逐配方校验，此集合从不授权。
                // This relaxation ignores permissions so a genuinely needed
                // locked intermediate can still be diagnosed by search. Every
                // expanded recipe is checked there; this set never authorizes it.
                shared.changed |= recipes.addReachableOutputs(entry, result);
            }
            if (!shared.changed) {
                shared.value = Set.copyOf(result);
                shared.working = null;
                shared.builds++;
                return true;
            }
            shared.changed = false;
            shared.cursor = 0;
        }
    }

    private void remember(State state) {
        int progress = state.completed * maxPlanSteps + state.steps.size();
        // 先比较真实生产、再比较实际绑定输入；可达闭包不能代证材料存在，并列时保留首条路线而非最后失败。
        // Prefer real production, then actual assigned inputs. Never use the
        // reachability closure as evidence that a candidate's materials exist.
        // Stable ties keep the first route rather than the last visited failure.
        if (progress > bestProgress || progress == bestProgress && state.bindings > bestBindings) {
            bestProgress = progress;
            bestBindings = state.bindings;
            bestMissing = mergeMissing(state.missing);
            if (state.rejected != null) failure = state.rejected;
        }
    }

    private static void markMissing(State state, Need need, CraftingResultCode rejected) {
        state.grids.get(need.grid).missing = true;
        state.missing.add(missing(need));
        if (rejected != null) state.rejected = rejected;
    }

    private static CraftPlan.Missing missing(Need need) {
        var options = need.ingredient.getItems();
        var alternatives = new ArrayList<ItemStack>(Math.min(16, options.length));
        for (int i = 0; i < Math.min(16, options.length); i++) alternatives.add(options[i].copyWithCount(1));
        return new CraftPlan.Missing(need.path, alternatives, 1);
    }

    private static List<CraftPlan.Missing> mergeMissing(List<CraftPlan.Missing> source) {
        // 首个缺口没有合并对象，保留原有备选和路径即可。
        // A single deficit has nothing to merge. Keep its path and alternatives intact.
        if (source.size() < 2) return List.copyOf(source);
        Map<Object, CraftPlan.Missing> result = new LinkedHashMap<>();
        for (var item : source) {
            var identity = item.alternatives().stream().map(ResourceLedger.Key::of).toList();
            var old = result.get(identity);
            result.put(identity, old == null ? item : new CraftPlan.Missing(old.path(), old.alternatives(),
                    Math.addExact(old.count(), item.count())));
        }
        return List.copyOf(result.values());
    }

    /** 相同缺口严格增加（也可能多出材料）才可比较；不同原料选择仍不可比，因为其余量可能更适合容量。
     * Strictly more of the same shortages, possibly with extra materials.
     * Different ingredient choices remain incomparable: they can still be a
     * legitimate route whose surplus fits when the preferred route does not. */
    private static boolean addsMissing(List<CraftPlan.Missing> candidate, List<CraftPlan.Missing> baseline) {
        var next = missingCounts(candidate);
        var previous = missingCounts(baseline);
        boolean additional = next.size() > previous.size();
        for (var entry : previous.entrySet()) {
            int count = next.getOrDefault(entry.getKey(), 0);
            if (count < entry.getValue()) return false;
            additional |= count > entry.getValue();
        }
        return additional;
    }

    private static Map<Object, Integer> missingCounts(List<CraftPlan.Missing> missing) {
        var counts = new HashMap<Object, Integer>();
        for (var item : missing) counts.merge(Set.copyOf(item.alternatives().stream().map(ResourceLedger.Key::of).toList()),
                item.count(), Math::addExact);
        return counts;
    }

    private record CapacityDiagnosis(CraftingResultCode code, List<CraftPlan.Missing> missing) {}

    private sealed interface Task permits Root, Need, Finish, Supply {}
    private record Root(Entry recipe) implements Task {}
    private record Need(Ingredient ingredient, int grid, int slot, String path, int depth, boolean producersOnly) implements Task {
        Need(Ingredient ingredient, int grid, int slot, String path, int depth) { this(ingredient, grid, slot, path, depth, false); }
    }
    private record Finish(Entry recipe, int grid, String path, boolean root) implements Task {}
    private record Supply(Need need, int producer) implements Task {}

    private static final class Grid {
        final Entry recipe;
        final boolean stockOnly;
        final boolean ownsActive;
        final ResourceLedger.Taken[] taken;
        final List<ResourceLedger.Taken> fuels = new ArrayList<>();
        boolean missing;
        Need parent;
        ResourceLedger before;
        int startSteps;
        int startMissing;
        int startBindings;
        Grid(Entry recipe, boolean stockOnly, boolean ownsActive) {
            this.recipe = recipe;
            this.stockOnly = stockOnly;
            this.ownsActive = ownsActive;
            taken = new ResourceLedger.Taken[recipe.inputSlots()];
        }
        Grid copy() {
            Grid copy = new Grid(recipe, stockOnly, ownsActive);
            System.arraycopy(taken, 0, copy.taken, 0, taken.length);
            copy.fuels.addAll(fuels);
            copy.missing = missing;
            copy.parent = parent;
            copy.before = before;
            copy.startSteps = startSteps;
            copy.startMissing = startMissing;
            copy.startBindings = startBindings;
            return copy;
        }
        CraftPlan.Step assemble(org.craftablemc.craftable.recipe.PlanningInput input, String path, ResourceLedger ledger) {
            int size = taken.length + fuels.size();
            var stacks = new ArrayList<ItemStack>(size);
            var origins = new ArrayList<Integer>(size);
            for (var slot : taken) {
                stacks.add(slot == null ? ItemStack.EMPTY : slot.stack().copy());
                origins.add(ledger.origin(slot));
            }
            for (var fuel : fuels) {
                stacks.add(fuel.stack());
                origins.add(ledger.origin(fuel));
            }
            return input.assemble(recipe, path, stacks, origins);
        }
        Object identity() {
            return List.of(stockOnly, ownsActive, missing, java.util.Arrays.stream(taken).map(t -> t == null ? List.of()
                    : List.of(t.source(), t.lot(), ResourceLedger.Key.of(t.stack()))).toList(), fuels);
        }
    }

    private static final class State {
        ResourceLedger ledger;
        final ArrayDeque<Task> tasks = new ArrayDeque<>();
        final Map<Integer, Grid> grids = new HashMap<>();
        final Map<Integer, Integer> results = new HashMap<>();
        final Set<ResourceLocation> active = new HashSet<>();
        final List<CraftPlan.Step> steps = new ArrayList<>();
        final List<CraftPlan.Missing> missing = new ArrayList<>();
        int nextGrid;
        int completed;
        int bindings;
        int cookingBatches;
        java.util.EnumMap<org.craftablemc.craftable.workstation.WorkstationCapability, Integer> heat;
        CraftingResultCode rejected;

        State(ResourceLedger ledger) { this.ledger = ledger; }
        long retainedBytes() {
            long bytes = 256L + ledger.retainedBytes() + tasks.size() * 128L + steps.size() * 2048L
                    + missing.size() * 2048L + results.size() * 64L;
            // 对共享前像重复计费以免低估。 / Count shared preimages repeatedly rather than undercounting them.
            for (var grid : grids.values()) bytes += 512L + (grid.before == null ? 0 : grid.before.retainedBytes());
            return bytes;
        }
        State copy() {
            State copy = new State(ledger.copy());
            copy.tasks.addAll(tasks);
            for (var grid : grids.entrySet()) copy.grids.put(grid.getKey(), grid.getValue().copy());
            copy.results.putAll(results);
            copy.active.addAll(active);
            copy.steps.addAll(steps);
            copy.missing.addAll(missing);
            copy.nextGrid = nextGrid;
            copy.completed = completed;
            copy.bindings = bindings;
            copy.cookingBatches = cookingBatches;
            if (heat != null) copy.heat = new java.util.EnumMap<>(heat);
            copy.rejected = rejected;
            return copy;
        }
        Object identity(Need current) {
            var gridKeys = new java.util.TreeMap<Integer, Object>();
            grids.forEach((id, grid) -> gridKeys.put(id, grid.identity()));
            return List.of(current, List.copyOf(tasks), ledger.identity(), gridKeys, Set.copyOf(active), heatIdentity(),
                    completed, bindings, steps.stream().map(s -> List.of(s.recipe().id(), s.path())).toList(), Map.copyOf(results));
        }
        Object heatIdentity() { return heat == null ? List.of() : List.of(Map.copyOf(heat), cookingBatches); }
    }
}
