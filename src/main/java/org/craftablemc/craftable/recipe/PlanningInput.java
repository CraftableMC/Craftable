package org.craftablemc.craftable.recipe;

import java.util.List;
import java.util.Set;
import javax.annotation.Nullable;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import org.craftablemc.craftable.api.CraftingResultCode;
import org.craftablemc.craftable.planner.CraftPlan;
import org.craftablemc.craftable.planner.CraftRequest;
import org.craftablemc.craftable.config.DirectPreparationPolicy;
import org.craftablemc.craftable.workstation.WorkstationCapability;

/** 面向值的单代普通配方知识入口；搜索不读取玩家、Level、容器或合成钩子。
 * 所属游戏线程可以填充有界静态关系缓存，但这并非任意并发访问承诺。
 * Value-oriented access to one generation's ordinary recipe knowledge. Search
 * operations do not read players, Level, containers or crafting hooks.
 * The owning game thread may populate the index's bounded static relation cache;
 * this is not a promise of arbitrary concurrent access. */
public final class PlanningInput {
    private final CraftingRecipes.Index index;
    private final boolean workbench, limited;
    private final int furnaceMask, unavailableMask, maxFurnaceBatches;
    private final Set<ResourceLocation> unlocked;
    private final DirectPreparationPolicy directPreparation;

    PlanningInput(CraftingRecipes.Index index, boolean workbench, boolean limited, Set<ResourceLocation> unlocked,
            DirectPreparationPolicy directPreparation) {
        this(index, workbench, limited, unlocked, directPreparation, 0, 64, 0);
    }

    PlanningInput(CraftingRecipes.Index index, boolean workbench, boolean limited, Set<ResourceLocation> unlocked,
            DirectPreparationPolicy directPreparation, int furnaceMask, int maxFurnaceBatches, int unavailableMask) {
        this.index = index;
        this.workbench = workbench;
        this.limited = limited;
        this.furnaceMask = furnaceMask;
        this.unavailableMask = unavailableMask;
        this.maxFurnaceBatches = maxFurnaceBatches;
        this.unlocked = Set.copyOf(unlocked);
        this.directPreparation = java.util.Objects.requireNonNull(directPreparation, "directPreparation");
    }

    public record FuelSample(Item item, int ticks, ItemStack remainder) {}

    /** 连接范围内的静态知识，与打开菜单或动态背包版本无关；客户端控制器拥有实例。
     * bind 不授予执行或暴露本地判定的权限。
     * Connection-scoped static knowledge, independent of open menus and
     * dynamic inventory versions. The client controller owns one instance;
     * calling bind is not a grant to execute or expose local verdicts. */
    public static final class Catalog {
        public enum State { EMPTY, BUILDING, READY, LIMITED }
        private Object connection, generation;
        private CraftingRecipes.Index.Builder building;
        private CraftingRecipes.Index index;
        private State state = State.EMPTY;
        private int builds;

        public void observe(Object connection, Object generation,
                java.util.Collection<net.minecraft.world.item.crafting.RecipeHolder<?>> recipes,
                net.minecraft.core.HolderLookup.Provider registries) {
            java.util.Objects.requireNonNull(connection);
            java.util.Objects.requireNonNull(generation);
            if (this.connection == connection && this.generation == generation) return;
            clear();
            this.connection = connection;
            this.generation = generation;
            // 同一配方世代内，原始同步集合稳定；重载/标签重新绑定必须提供新世代。
            // The original synchronized collection is stable within a recipe
            // generation. Reload/tag rebinding MUST supply a new generation.
            if (recipes.size() > 65_536) { state = State.LIMITED; return; }
            building = new CraftingRecipes.Index.Builder(generation, recipes, registries);
            builds++;
            state = State.BUILDING;
        }

        public void advance(long nanos) { advance(nanos, System::nanoTime); }

        // 确定性时钟用于验证进展，不作墙钟耗时断言。
        // A deterministic clock verifies progress without wall-clock assertions.
        void advance(long nanos, java.util.function.LongSupplier clock) {
            if (state != State.BUILDING) return;
            try {
                if (!building.advance(nanos, clock)) return;
                index = building.result();
                building = null;
                state = State.READY;
            } catch (RuntimeException exception) {
                // 超限/不支持的规范化是未知，不得发布部分目录并据其证明配方不存在。
                // Limits/unsupported normalization are unknown, never a
                // partially published catalog that could prove recipes absent.
                building.cancel();
                building = null;
                state = State.LIMITED;
                org.craftablemc.craftable.Craftable.LOGGER.warn("Local recipe catalog unavailable ({})",
                        exception.getClass().getSimpleName());
            }
        }

        /** 将静态知识绑定到本次冻结的工作台/解锁/确认规则；这些动态限制从不写入共享静态索引。
         * Bind static knowledge to this operation's frozen workstation/unlock/consent rules;
         * dynamic restrictions never enter the shared static index. */
        public PlanningInput bind(boolean workbench, boolean limited, Set<ResourceLocation> unlocked,
                DirectPreparationPolicy directPreparation) {
            return bind(workbench, limited, unlocked, directPreparation, 0, 64);
        }

        public PlanningInput bind(boolean workbench, boolean limited, Set<ResourceLocation> unlocked,
                DirectPreparationPolicy directPreparation, int furnaceMask, int maxFurnaceBatches) {
            return bind(workbench, limited, unlocked, directPreparation, furnaceMask, maxFurnaceBatches, 0);
        }

        public PlanningInput bind(boolean workbench, boolean limited, Set<ResourceLocation> unlocked,
                DirectPreparationPolicy directPreparation, int furnaceMask, int maxFurnaceBatches, int unavailableMask) {
            if (state != State.READY) throw new IllegalStateException("Catalog is not ready");
            return new PlanningInput(index, workbench, limited, unlocked, directPreparation, furnaceMask, maxFurnaceBatches, unavailableMask);
        }

        public State state() { return state; }
        public int builds() { return builds; }
        int processed() { return building == null ? 0 : building.processed(); }

        /** 列表和轮播共用同一代冻结的炉型燃料表，仅暴露不可变的物品集合。
         * The picker and rotation share one frozen station table. Expose only its immutable item keys. */
        public Set<Item> fuelItems(WorkstationCapability station) {
            var table = index == null ? null : index.fuels.get(station);
            return table == null ? Set.of() : table.values().keySet();
        }

        /** 按物品或轮播位置读取当代炉型的冻结值。返还物给副本，不把目录中的物品栈交给界面。
         * Read this generation's station-specific fuel by item or rotation index. Never expose a catalog stack. */
        @Nullable
        public FuelSample fuelSample(WorkstationCapability station, @Nullable Item item, long frame) {
            var table = index == null ? null : index.fuels.get(station);
            if (table == null) return null;
            if (item == null) {
                var options = table.options().getItems();
                if (options.length == 0) return null;
                item = options[Math.floorMod(frame, options.length)].getItem();
            }
            var fuel = table.values().get(item);
            return fuel == null ? null : new FuelSample(item, fuel.ticks(), fuel.remainder().copy());
        }

        /** 连接/世代所有者调用以丢弃构建或已发布索引；取消的未完成索引永不发布。
         * The connection/generation owner discards building or published knowledge here;
         * a cancelled incomplete index is never published. */
        public void clear() {
            if (building != null) building.cancel();
            building = null;
            index = null;
            connection = generation = null;
            state = State.EMPTY;
        }
    }

    public CraftingRecipes.Entry find(ResourceLocation id) { return index.byId.get(id); }
    /** 仅重新绑定不可变确认元数据；静态知识仍共享，个人偏好只能收紧。
     * Rebind only immutable consent metadata; static knowledge remains shared and personal preference only restricts. */
    public PlanningInput restrict(org.craftablemc.craftable.planner.CraftRequest.PartialPolicy preference) {
        var restricted = directPreparation.restrict(preference);
        return restricted == directPreparation ? this
                : new PlanningInput(index, workbench, limited, unlocked, restricted, furnaceMask, maxFurnaceBatches, unavailableMask);
    }
    public List<CraftingRecipes.Entry> entries() { return index.valueOrdered; }
    public List<CraftingRecipes.Entry> reachableEntries() { return index.reachableEntries(furnaceMask); }
    public List<CraftingRecipes.Entry> producing(Ingredient ingredient) {
        if (fullySupported()) return index.producing(ingredient);
        return index.producing(ingredient).stream().filter(e -> index.valueRecipes.contains(e.id())).toList();
    }
    public boolean hasUnsupportedProducer(Ingredient ingredient) {
        return !fullySupported() && index.producing(ingredient).stream().anyMatch(e -> !index.valueRecipes.contains(e.id()));
    }
    public Object generation() { return index; }
    public String fingerprint() { return index.planningFingerprint; }
    public boolean fullySupported() { return index.valueRecipes.size() == index.ordered.size(); }
    public boolean workbench() { return workbench; }
    public int maxFurnaceBatches() { return maxFurnaceBatches; }
    public Ingredient fuels(FurnaceRecipe furnace) { return index.fuels.get(furnace.station()).options(); }
    public int fuelTicks(FurnaceRecipe furnace, ItemStack stack) {
        var fuel = index.fuels.get(furnace.station()).values().get(stack.getItem());
        return fuel == null ? 0 : fuel.ticks();
    }

    /** 即使现货足够而不运行该步骤，也先拒绝无效的投入路径。工位可用性和实际库存由搜索另验。
     * Reject stale input paths even when stock skips the step. Search independently checks stations and stock. */
    public boolean validInputs(CraftRequest request) {
        for (var selection : request.inputs().entrySet()) {
            var key = selection.getKey();
            var child = find(key.owner());
            if (child == null || !index.valueRecipes.contains(child.id()) || child.furnace() == null
                    || !child.furnace().requiresFuel() || child.station() == WorkstationCapability.BREWING_STAND)
                return false;
            var fuels = index.fuels.get(child.station());
            var id = selection.getValue();
            if (fuels == null || !BuiltInRegistries.ITEM.containsKey(id)
                    || !fuels.values().containsKey(BuiltInRegistries.ITEM.get(id))) return false;
            var path = key.path();
            while (!path.equals("0")) {
                int slot = path.charAt(path.length() - 1) - '0';
                path = path.substring(0, path.lastIndexOf('.'));
                var parent = find(path.equals("0") ? request.recipe() : request.selections().get(path));
                if (parent == null || !index.valueRecipes.contains(parent.id())) return false;
                boolean matches = false;
                for (var demand : parent.requirements()) {
                    if (demand.slot() == slot && CraftingRecipes.matchesInput(demand.ingredient(), child.output())) {
                        matches = true;
                        break;
                    }
                }
                if (!matches) return false;
                child = parent;
            }
        }
        return true;
    }
    public boolean allowDirectPreparation(CraftingRecipes.Entry entry) {
        return entry != null && directPreparation.allowsWithoutConfirmation(entry.id());
    }

    public List<SeededProducer> seededProducers(Item item) {
        var producers = index.seededProducers.get(item);
        return producers == null ? List.of() : java.util.Collections.unmodifiableList(producers);
    }

    public record InputCount(Ingredient ingredient, int count) {}
    public record SeededProducer(CraftingRecipes.Entry recipe, Ingredient seed, int seedCount, List<InputCount> inputs) {}

    /** 每代只识别已支持的即时定值配方。固定种子必须与主产物精确相同；标签辅料在实际搜索中联合绑定。
     * Classify supported instant value recipes per generation. Mandatory seeds match the primary output exactly;
     * the search still has to fund all side inputs together, including tag alternatives. */
    static SeededProducer seededProducer(CraftingRecipes.Entry entry) {
        var output = entry.output();
        if (entry.furnace() != null || output.getCount() < 2 || CraftingRecipes.protectedStack(output)) return null;
        Ingredient seed = null;
        int seedCount = 0;
        for (var requirement : entry.requirements()) {
            var options = requirement.ingredient().getItems();
            if (options.length == 1 && ItemStack.isSameItemSameComponents(options[0], output)) {
                seed = requirement.ingredient();
                seedCount++;
            }
        }
        if (seedCount == 0 || output.getCount() <= seedCount) return null;
        var grouped = new java.util.LinkedHashMap<List<String>, InputCount>();
        for (var requirement : entry.requirements()) {
            var ingredient = requirement.ingredient();
            grouped.merge(CraftingRecipes.key(ingredient), new InputCount(ingredient, 1),
                    (previous, next) -> new InputCount(previous.ingredient(), previous.count() + next.count()));
        }
        return new SeededProducer(entry, seed, seedCount, List.copyOf(grouped.values()));
    }

    /** 普通单件产出且无返还物时，若已经需要一件当前需求接受的原料，直接使用该原料就能满足需求。
     * For a one-item ordinary producer without remainders, an input that always satisfies the current demand can supply it directly. */
    public boolean cannotImproveDemand(CraftingRecipes.Entry producer, Ingredient demand, CraftingRecipes.Entry consumer) {
        if (!isSingleWithoutRemainders(producer) || demand.isCustom()) return false;
        // 相邻的单件无返还转换也不能先拆掉消费者的成品，再消耗额外材料把它做回来。
        // A pair of single-output, remainder-free steps cannot improve stock by first consuming the consumer's own result.
        var consumerOutput = isSingleWithoutRemainders(consumer) ? consumer.output() : ItemStack.EMPTY;
        for (var requirement : producer.requirements()) {
            var options = requirement.ingredient().getItems();
            if (options.length > 0 && java.util.Arrays.stream(options).allMatch(option -> demand.test(option)
                    || !consumerOutput.isEmpty() && ItemStack.isSameItemSameComponents(option, consumerOutput))) return true;
        }
        return false;
    }

    private boolean isSingleWithoutRemainders(CraftingRecipes.Entry entry) {
        return entry.station() == null && entry.output().getCount() == 1
                && index.valueRecipes.contains(entry.id()) && !index.returningRecipes.contains(entry.id());
    }

    /** 铁粒和金粒的装备回收使用已在账本中的装备，避免为了回收而现造一件新装备。
     * Iron and gold equipment recycling draws from stock already in the ledger instead of manufacturing gear for scrap. */
    public boolean requiresExistingProcessingInput(CraftingRecipes.Entry producer) {
        if (producer.furnace() == null) return false;
        var output = producer.output();
        if (!output.is(net.minecraft.world.item.Items.IRON_NUGGET) && !output.is(net.minecraft.world.item.Items.GOLD_NUGGET)) return false;
        var options = producer.requirements().getFirst().ingredient().getItems();
        return options.length > 0 && java.util.Arrays.stream(options).allMatch(stack -> stack.getMaxStackSize() == 1);
    }

    /** 仅为保守调度提示；其他输入返还的桶不得移至返还操作之前。未知行为禁用提示，不能证明不存在。
     * Conservative scheduling hint only. A bucket returned by another input
     * must not be moved before the operation that can return it. Unknown
     * behavior disables the hint rather than becoming an absence proof. */
    public boolean mayReturn(Ingredient ingredient) {
        if (!fullySupported()) return true;
        for (var option : ingredient.getItems()) if (index.returnedItems.contains(option.getItem())) return true;
        return false;
    }

    /** 冻结普通模型上的存在性松弛，含返还容器及主产物；两者均不证明材料数量或执行权限。
     * Presence-only relaxation over the frozen ordinary model. Include
     * returned containers as well as the main output; neither implies that
     * enough material exists or that this recipe may execute. */
    public boolean addReachableOutputs(CraftingRecipes.Entry entry, Set<net.minecraft.world.item.Item> reachable) {
        if (entry.station() != null && (furnaceMask & entry.station().bit()) == 0) return false;
        if (entry.furnace() != null) {
            // 忽略热量的存在性松弛仍需把可产生的燃料容器算入候选。
            // Heat is relaxed here, but fuel containers must remain reachable candidates.
            if (entry.requirements().stream().noneMatch(requirement ->
                    java.util.Arrays.stream(requirement.ingredient().getItems()).anyMatch(item -> reachable.contains(item.getItem()))))
                return false;
            boolean changed = reachable.add(entry.output().getItem());
            if (index.returningRecipes.contains(entry.id()))
                for (var remainder : entry.processingRemainders()) changed |= reachable.add(remainder.getItem());
            if (!entry.furnace().requiresFuel()) return changed;
            var options = index.fuels.get(entry.furnace().station()).returning();
            for (var fuel : options)
                if (reachable.contains(fuel.getKey())) changed |= reachable.add(fuel.getValue().remainder().getItem());
            return changed;
        }
        if (reachable.contains(entry.output().getItem()) && !index.returningRecipes.contains(entry.id())) return false;
        if (!inputsReachable(entry, reachable)) return false;
        boolean changed = reachable.add(entry.output().getItem());
        for (var requirement : entry.requirements()) for (var option : requirement.ingredient().getItems()) {
            if (!reachable.contains(option.getItem())) continue;
            var remainder = index.remainders.get(option.getItem());
            if (remainder != null && !remainder.isEmpty()) changed |= reachable.add(remainder.getItem());
        }
        return changed;
    }

    /** 每组原料至少有一种可达。数量、权限和实际占用留给逐槽绑定与复验。
     * Each ingredient has a reachable option. Binding and validation still check quantities, permissions and use. */
    public boolean inputsReachable(CraftingRecipes.Entry entry, Set<Item> reachable) {
        for (var requirement : entry.requirements()) {
            boolean any = false;
            for (var option : requirement.ingredient().getItems()) {
                if (reachable.contains(option.getItem())) { any = true; break; }
            }
            if (!any) return false;
        }
        return true;
    }

    /** 嵌套精确逆变换无法补缺口，因为它先需要父配方将产出的材料；已有库存由搜索直接消耗。
     * 仅规范化固定、无组件、无返还物的普通转换；损耗/增益或替代输入必须保留正常有界搜索语义。
     * A nested exact inverse cannot supply a deficit: it first needs the very
     * material its parent would produce. Existing stock is consumed directly
     * by search instead. Only normalize fixed, component-free, remainder-free
     * ordinary conversions; lossy/gaining or alternative-input recipes are NOT
     * equivalent and must keep their normal bounded search semantics. */
    public boolean isExactInverse(CraftingRecipes.Entry first, CraftingRecipes.Entry second) {
        return first != null && second != null
                && first.station() == null && second.station() == null
                && index.valueRecipes.contains(first.id()) && index.valueRecipes.contains(second.id())
                && homogeneousInputs(first, second.output()) && homogeneousInputs(second, first.output());
    }

    private boolean homogeneousInputs(CraftingRecipes.Entry recipe, ItemStack oppositeOutput) {
        var remainder = index.remainders.get(oppositeOutput.getItem());
        if (!oppositeOutput.getComponentsPatch().isEmpty() || remainder == null || !remainder.isEmpty()
                || recipe.requirements().size() != oppositeOutput.getCount()) return false;
        for (var requirement : recipe.requirements()) {
            var options = requirement.ingredient().getItems();
            if (options.length != 1 || !ItemStack.isSameItemSameComponents(options[0], oppositeOutput)) return false;
        }
        return true;
    }

    public CraftingResultCode unavailable(CraftingRecipes.Entry entry) {
        if (entry == null || !index.valueRecipes.contains(entry.id())) return CraftingResultCode.UNSUPPORTED_RECIPE;
        if (limited && !unlocked.contains(entry.id())) return CraftingResultCode.RECIPE_LOCKED;
        if (entry.station() != null && (furnaceMask & entry.station().bit()) == 0)
            return (unavailableMask & entry.station().bit()) != 0
                    ? CraftingResultCode.FURNACE_BUSY : CraftingResultCode.MISSING_WORKSTATION;
        if (entry.gridSize() == 3 && !workbench) return CraftingResultCode.MISSING_WORKSTATION;
        return null;
    }

    /** 只组装已证明支持的规范网格，并复制步骤值；这是纯模型一致性检查，不能代替服务端活配方复验。
     * Assemble only a supported canonical grid into copied step values; this pure model consistency
     * check never replaces live server recipe revalidation. */
    public CraftPlan.Step assemble(CraftingRecipes.Entry entry, String path, List<ItemStack> grid, List<Integer> origins) {
        if (entry.station() != null) {
            if (unavailable(entry) != null || !entry.validProcessingInputs(grid)) return null;
            var remainders = entry.processingRemainders();
            for (int i = entry.inputSlots(); i < grid.size(); i++) {
                var fuel = index.fuels.get(entry.station()).values().get(grid.get(i).getItem());
                if (fuel == null) return null;
                if (!fuel.remainder().isEmpty()) remainders.add(fuel.remainder());
            }
            return new CraftPlan.Step(entry.holder(), path, 1, grid, entry.output(), remainders, origins);
        }
        if (unavailable(entry) != null || grid.size() != entry.gridSize() * entry.gridSize()) return null;
        // 搜索始终绑定规范配方网格；镜像/玩家网格属于服务端匹配职责，不在本地再造配方匹配器。
        // Search always binds a recipe's canonical grid. Mirrored/player grids
        // are a server matching concern, not a second local recipe matcher.
        var required = new boolean[grid.size()];
        for (var demand : entry.requirements()) {
            var stack = grid.get(demand.slot());
            if (stack.getCount() != 1 || CraftingRecipes.protectedStack(stack) || !demand.ingredient().test(stack)) return null;
            required[demand.slot()] = true;
        }
        var remainders = new java.util.ArrayList<ItemStack>();
        for (int slot = 0; slot < grid.size(); slot++) {
            var stack = grid.get(slot);
            if (!required[slot] && !stack.isEmpty()) return null;
            if (!stack.isEmpty()) {
                var remainder = index.remainders.get(stack.getItem());
                if (remainder == null) return null; // 未知行为不能当作无返还物。 / Unknown behavior is not an empty remainder.
                if (!remainder.isEmpty()) remainders.add(remainder.copy());
            }
        }
        return new CraftPlan.Step(entry.holder(), path, entry.gridSize(), grid, entry.output(), remainders, origins);
    }
}
