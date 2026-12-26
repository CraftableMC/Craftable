package org.craftablemc.craftable.client;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.annotation.Nullable;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.craftablemc.craftable.planner.CraftPlan;
import org.craftablemc.craftable.planner.PlanView;
import org.craftablemc.craftable.recipe.CraftingRecipes;
import org.craftablemc.craftable.workstation.WorkstationCapability;

/** 将一次审阅投影成物品与加工关系。路径用于改选，来源序号才指向生产批次。
 * Project one review into items and steps. Paths select recipes, origin indices identify producing batches. */
final class PlanGraphProjection {
    enum Role { MATERIAL, FUEL, CONTAINER, FUEL_CONTAINER }

    // 沿边保留原始槽路径和两端的操作序号。没有消费操作的边只表示需求，不能计入实耗。
    // Preserve slot paths and both operation indices across merges. A missing consumer denotes demand, never a debit.
    record Use(String path, int origin, int consumer, int count, Role role) {
        boolean fuel() { return role == Role.FUEL || role == Role.FUEL_CONTAINER; }
    }

    // 主产物拥有步骤，其他产物只引用它。布局可以隐藏 2×2 的图标，但不会丢掉步骤。
    // Only the primary output owns the step. Hiding a 2×2 icon does not discard its operation.
    static final class Cell {
        final String id;
        final List<String> paths = new ArrayList<>(), children = new ArrayList<>(), secondary = new ArrayList<>();
        final Set<String> parents = new LinkedHashSet<>();
        final Map<String, List<Use>> incoming = new LinkedHashMap<>();
        final List<ResourceLocation> recipes = new ArrayList<>();
        final List<Integer> operations = new ArrayList<>();
        final List<ItemStack> needs = new ArrayList<>(), made = new ArrayList<>(), inputs = new ArrayList<>();
        final List<ItemStack> required = new ArrayList<>();
        String owner, primary = "";
        boolean explanation, alternatives, deviation, sharedBatch, byproduct;
        Object alternativesKey;
        @Nullable WorkstationCapability station;
        @Nullable RecipeStepInfo step;
        @Nullable RecipeStepInfo fuelDemand;
        ItemStack estimated = ItemStack.EMPTY;
        private Role stockRole = Role.MATERIAL;
        private ItemStack fuelIcon = ItemStack.EMPTY;
        int fuelUnits;
        @Nullable ResourceLocation selectedFuel;

        Cell(String id, String owner) { this.id = id; this.owner = owner; }
        boolean root() { return paths.contains("0"); }
        String stepId() { return "@" + id; }
        boolean hasStation() { return station != null && station != WorkstationCapability.CRAFTING_2X2; }
        ItemStack icon() {
            if (fuelPlaceholder()) return fuelIcon;
            if (!estimated.isEmpty()) return estimated;
            if (!root() && made.size() == 1 && (!operations.isEmpty() || !primary.isEmpty())) return made.getFirst();
            if (!needs.isEmpty()) return needs.getFirst();
            return made.isEmpty() ? ItemStack.EMPTY : made.getFirst();
        }
        boolean fuelPlaceholder() { return fuelDemand != null; }
        int usedFrom(Cell source) {
            int total = 0;
            for (var use : incoming.getOrDefault(source.id, List.of())) {
                if (use.count == 0) return 0;
                total = Math.addExact(total, use.count);
            }
            return total;
        }
        int fuelFrom(Cell source) {
            int total = 0;
            for (var use : incoming.getOrDefault(source.id, List.of()))
                if (use.consumer >= 0 && use.fuel()) total = Math.addExact(total, use.count);
            return total;
        }
        void use(String path, ItemStack input) {
            if (!paths.contains(path)) {
                if (!paths.isEmpty() && (!made.isEmpty() || !recipes.isEmpty())) sharedBatch = true;
                paths.add(path);
            }
            merge(needs, input);
        }
        void connect(Cell source, Use use) {
            incoming.computeIfAbsent(source.id, ignored -> new ArrayList<>()).add(use);
        }
        void resolve(ItemStack output) {
            if (recipes.size() != 1 || output.isEmpty()) return;
            step = RecipeStepInfo.forStep(recipes.getFirst(), output);
            if (step != null) station = step.workstation();
        }
        Role role(int slot, ItemStack input) {
            if (step == null || !step.requiresFuel()) return Role.MATERIAL;
            if (slot >= step.ingredients().size()) return Role.FUEL;
            if (slot == 1 && step.collectsWater())
                return input.is(Items.LAVA_BUCKET) ? Role.FUEL_CONTAINER : Role.CONTAINER;
            return Role.MATERIAL;
        }
    }

    private final Map<String, Cell> items = new LinkedHashMap<>();
    private final Map<String, List<Cell>> produced = new HashMap<>();
    private final Map<String, List<Cell>> inventory = new HashMap<>();
    private final List<Cell> origins = new ArrayList<>();
    private final Map<String, Object> alternatives;

    private PlanGraphProjection(Map<String, Object> alternatives) { this.alternatives = alternatives; }

    static Map<String, Cell> project(PlanView view, Map<String, Object> alternatives) {
        return project(view, alternatives, Map.of());
    }

    static Map<String, Cell> project(PlanView view, Map<String, Object> alternatives, Map<String, ResourceLocation> fuelPins) {
        var graph = new PlanGraphProjection(alternatives);
        var nodes = view.nodes().stream().sorted(Comparator.comparing(PlanView.Node::path)).toList();
        for (var op : view.operations()) {
            graph.operation(op);
            if (graph.items.size() > 2 * PlanView.MAX_NODES) return compact(nodes);
        }
        graph.explain(nodes);
        if (graph.items.size() > 2 * PlanView.MAX_NODES) return compact(nodes);
        // 只按本步原始路径区分不同指定，不将共享产物的消费路径当作生产路径。
        // Split distinct pins by producer path, never by downstream references to the same lot.
        if (!fuelPins.isEmpty()) for (var cell : graph.items.values()) {
            if (cell.step == null || !cell.step.requiresFuel()) continue;
            var path = cell.operations.isEmpty() ? cell.paths.getFirst() : view.operations().get(cell.operations.getFirst()).path();
            cell.selectedFuel = fuelPins.get(path);
        }
        graph.group();
        graph.processSupplies(nodes);
        if (graph.items.size() > PlanView.MAX_NODES) return compact(nodes);
        for (var cell : graph.items.values()) cell.paths.sort(String::compareTo);
        return attachParents(graph.items);
    }

    private static Map<String, Cell> attachParents(Map<String, Cell> items) {
        for (var cell : items.values()) {
            cell.children.addAll(cell.incoming.keySet());
            for (String id : cell.children) {
                var source = items.get(id);
                source.parents.add(cell.id);
                // 说明图汇总这一步需要的件数。分支仍区分现货和补做，合计不写入实际投入。
                // Sum the step's demand without pooling its stock and production edges or changing actual inputs.
                if (cell.operations.isEmpty() && source.needs.size() == 1) {
                    int amount = cell.usedFrom(source);
                    if (amount > 0) merge(cell.required, source.needs.getFirst().copyWithCount(amount));
                }
            }
        }
        return items;
    }

    // 分拆材质和副产物超出展示上限时，退回有界的原始需求。不能虚构分摊或把某台设备套到一组混合操作上。
    // If splitting variants and returns exceeds the display cap, retain the bounded demands without attributing mixed work to one station.
    private static Map<String, Cell> compact(List<PlanView.Node> nodes) {
        var result = new LinkedHashMap<String, Cell>();
        for (var node : nodes) {
            var cell = new Cell(node.path(), parent(node.path()));
            cell.paths.add(node.path());
            cell.needs.addAll(node.needs());
            cell.made.addAll(node.made());
            cell.recipes.addAll(node.recipes());
            cell.explanation = node.explanation();
            cell.alternatives = node.alternatives();
            cell.sharedBatch = !node.reference().isEmpty();
            result.put(cell.id, cell);
            if (result.containsKey(cell.owner))
                result.get(cell.owner).connect(cell, new Use(node.path(), -1, -1, 0, Role.MATERIAL));
        }
        return attachParents(result);
    }

    private Cell create(String path, String owner) {
        var cell = new Cell(items.containsKey(path) ? path + ":" + items.size() : path, owner);
        cell.paths.add(path);
        items.put(cell.id, cell);
        return cell;
    }

    // 先用输入来源还原真实边，再看能否合批。尤其不能将递归中供给下一次操作的产物合回自身。
    // Resolve actual inputs before batching. Never fold a recursive producer into its own consumer.
    private void operation(PlanView.Operation op) {
        var inputs = op.inputs();
        var sources = new Cell[inputs.size()];
        for (int i = 0; i < inputs.size(); i++) {
            int origin = op.inputOrigins().get(i);
            if (origin < 0 || inputs.get(i).isEmpty()) continue;
            sources[i] = outputOf(origins.get(origin), inputs.get(i));
        }
        var output = op.output();
        var variants = produced.computeIfAbsent(op.path(), ignored -> new ArrayList<>());
        Cell batch = null;
        for (var prior : variants) {
            if (!prior.recipes.contains(op.recipe()) || !same(prior.made.getFirst(), output)) continue;
            boolean cycle = false;
            for (var source : sources) if (source != null && reaches(source, prior, new HashSet<>())) { cycle = true; break; }
            if (!cycle) { batch = prior; break; }
        }
        if (batch == null) {
            batch = create(op.path(), parent(op.path()));
            batch.recipes.add(op.recipe());
            batch.resolve(output);
            batch.deviation = !variants.isEmpty();
            variants.add(batch);
        }
        batch.operations.add(origins.size());
        origins.add(batch);
        merge(batch.made, output);
        for (var remainder : op.remainders()) if (!remainder.isEmpty()) {
            var side = secondary(batch, remainder);
            merge(side.made, remainder);
        }
        for (int i = 0; i < inputs.size(); i++) {
            var input = inputs.get(i);
            if (input.isEmpty()) continue;
            String path = op.path() + "." + i;
            var role = batch.role(i, input);
            var source = sources[i];
            if (source == null) {
                var stock = inventory.computeIfAbsent(path, ignored -> new ArrayList<>());
                for (var cell : stock) if (cell.owner.equals(batch.id) && same(cell.icon(), input)) { source = cell; break; }
                if (source == null) {
                    source = create(path, batch.id);
                    source.stockRole = role;
                    source.deviation = batch.deviation || !stock.isEmpty();
                    source.explanation = op.inputOrigins().get(i) >= 0;
                    stock.add(source);
                }
            }
            source.use(path, input);
            batch.connect(source, new Use(path, op.inputOrigins().get(i), origins.size() - 1, input.getCount(), role));
            merge(batch.inputs, input);
        }
    }

    @Nullable
    private Cell outputOf(Cell batch, ItemStack input) {
        if (same(batch.made.getFirst(), input)) return batch;
        for (var id : batch.secondary) if (same(items.get(id).made.getFirst(), input)) return items.get(id);
        return null;
    }

    private Cell secondary(Cell batch, ItemStack remainder) {
        for (var id : batch.secondary) if (same(items.get(id).made.getFirst(), remainder)) return items.get(id);
        var side = new Cell(batch.id + "/" + batch.secondary.size(), batch.id);
        side.primary = batch.id;
        side.byproduct = batch.recipes.contains(CraftingRecipes.DRY_SPONGE_WITH_WATER)
                && remainder.is(Items.WATER_BUCKET);
        batch.secondary.add(side.id);
        items.put(side.id, side);
        return side;
    }

    // 未执行的父配方只提供需求。先建规范来源，再解析引用，路径顺序不能决定谁拥有该批产物。
    // Unexecuted parents describe demand only. Build canonical sources before resolving references in either path order.
    private void explain(List<PlanView.Node> nodes) {
        var demands = new HashMap<String, List<Cell>>();
        for (var node : nodes) {
            String path = node.path();
            if (produced.containsKey(parent(path))) continue;
            var actual = produced.get(path);
            if (actual != null) {
                demands.put(path, actual);
                for (var need : node.needs()) {
                    int remaining = need.getCount();
                    Cell last = null;
                    for (var cell : actual) if (same(need, cell.made.getFirst()) && remaining > 0) {
                        int count = Math.min(remaining, cell.made.getFirst().getCount());
                        cell.use(path, need.copyWithCount(count));
                        remaining -= count;
                        last = cell;
                    }
                    if (last != null && remaining > 0) last.use(path, need.copyWithCount(remaining));
                }
            } else if (!node.estimated().isEmpty()) {
                var batch = create(path, parent(path));
                batch.estimated = node.estimated();
                batch.recipes.addAll(node.recipes());
                batch.explanation = true;
                batch.resolve(batch.estimated);
                demands.put(path, allocation(node, batch));
            } else if (node.reference().isEmpty()) demands.put(path, describe(node));
        }
        for (var node : nodes) {
            if (node.reference().isEmpty() || produced.containsKey(parent(node.path()))) continue;
            if (node.toProduce() > 0) {
                var canonical = demands.get(node.reference());
                if (canonical != null && !canonical.isEmpty() && !canonical.getFirst().estimated.isEmpty()) {
                    demands.put(node.path(), allocation(node, canonical.getFirst()));
                    continue;
                }
            }
            // 说明分支也能使用实际步骤剩下的物品，后者未必在说明树中。
            // A sketch may draw on leftovers from an actual step outside the explanatory tree.
            var source = referenced(node, demands.getOrDefault(node.reference(), produced.getOrDefault(node.reference(), List.of())));
            if (source == null) demands.put(node.path(), describe(node));
            else {
                source.use(node.path(), node.needs().getFirst());
                demands.put(node.path(), List.of(source));
            }
        }
        for (var node : nodes) {
            var parents = demands.get(parent(node.path()));
            if (parents == null || parents.isEmpty() || !parents.getFirst().operations.isEmpty()
                    || parents.size() > 1 && parents.getFirst().recipes.isEmpty()) continue;
            var consumer = parents.getFirst();
            var sources = demands.getOrDefault(node.path(), List.of());
            var needs = node.needs();
            int slot = slot(node.path());
            for (var source : sources) {
                if (reaches(source, consumer, new HashSet<>())) continue;
                int count = !sources.getFirst().estimated.isEmpty()
                        ? (source == sources.getFirst() ? node.toProduce() : source.needs.getFirst().getCount())
                        : demand(needs, node.alternatives(), sources, source);
                consumer.connect(source, new Use(node.path(), -1, -1, count, consumer.role(slot, source.icon())));
            }
        }
    }

    // 整批预计产量只保存在来源上。每条路径只连接分到的份额，同材质现货也另列，不能算成补做。
    // Store the estimate once. Each path draws its own share and keeps stock separate even for identical items.
    private List<Cell> allocation(PlanView.Node node, Cell batch) {
        var sources = new ArrayList<Cell>();
        batch.use(node.path(), batch.estimated.copyWithCount(node.toProduce()));
        sources.add(batch);
        int index = node.demandIndex(batch.estimated);
        var needs = node.needs();
        for (int i = 0; i < needs.size(); i++) {
            var stock = needs.get(i);
            if (i == index) stock.shrink(node.toProduce());
            if (stock.isEmpty()) continue;
            var cell = create(node.path(), parent(node.path()));
            cell.needs.add(stock);
            cell.deviation = !same(stock, batch.estimated);
            sources.add(cell);
        }
        return sources;
    }

    // 每个原始槽只取一次需求。备选材料不能相加，同材质有多个可能的来源时也不能平分。
    // Count a slot once. Alternatives aren't cumulative and identical candidate sources don't imply an even split.
    private static int demand(List<ItemStack> needs, boolean alternatives, List<Cell> sources, Cell source) {
        if (needs.isEmpty()) return 0;
        if (alternatives) {
            int count = needs.getFirst().getCount();
            return sources.size() == 1 && needs.stream().allMatch(s -> s.getCount() == count) ? count : 0;
        }
        if (needs.size() > 1 && sources.size() == 1) return 0;
        for (var other : sources) if (other != source && same(other.icon(), source.icon())) return 0;
        for (var stack : needs) if (same(stack, source.icon())) return stack.getCount();
        return 0;
    }

    private static int slot(String path) { return path.charAt(path.length() - 1) - '0'; }

    // 只有说明图缺少燃料分配。真实操作没有追加燃料时可能沿用余热，不能凭炉型再补一份。
    // Only sketches lack allocation data. A real step without extra fuel may reuse heat from an earlier step.
    private void processSupplies(List<PlanView.Node> nodes) {
        var supplies = new HashMap<String, PlanView.FuelPreview>();
        var unresolved = new HashSet<String>();
        for (var node : nodes) {
            if (node.fuel() != null) supplies.put(node.path(), node.fuel());
            else if (node.reference().isEmpty()) unresolved.add(node.path());
        }
        for (var cell : List.copyOf(items.values())) {
            if (!cell.operations.isEmpty() || cell.step == null || !cell.step.requiresFuel()) continue;
            int units = 0;
            boolean unknown = false, heatsContainer = false;
            for (var entry : cell.incoming.entrySet()) for (var use : entry.getValue()) {
                if (slot(use.path) == 0) {
                    unknown |= use.count == 0;
                    units = Math.addExact(units, use.count);
                }
                if (use.role == Role.FUEL_CONTAINER && !items.get(entry.getKey()).alternatives) heatsContainer = true;
            }
            // 共享产物只由规范来源供热。重复路径的去向不能再领取一份说明用燃料。
            // A batch is heated once at its canonical path, never again at a reference to that batch.
            var reserved = new ArrayList<ItemStack>();
            boolean assigned = false;
            var shortages = new ArrayList<ItemStack>();
            for (var path : cell.paths) {
                var preview = supplies.get(path);
                if (preview == null) continue;
                assigned = true;
                for (var stack : preview.stock()) merge(reserved, stack);
                if (!preview.shortage().isEmpty()) merge(shortages, preview.shortage());
            }
            for (var stack : reserved) {
                var supply = new Cell(cell.id + "#supply" + items.size(), cell.id);
                supply.stockRole = Role.FUEL;
                supply.needs.add(stack);
                items.put(supply.id, supply);
                cell.connect(supply, new Use("", -1, -1, stack.getCount(), Role.FUEL));
            }
            if (heatsContainer || assigned && shortages.isEmpty() && cell.paths.stream().noneMatch(unresolved::contains)) continue;
            var fuel = new Cell(cell.id + "#fuel", cell.id);
            fuel.explanation = true;
            fuel.fuelDemand = cell.step;
            fuel.fuelUnits = unknown ? 0 : units;
            if (shortages.size() == 1) fuel.fuelIcon = shortages.getFirst();
            else if (cell.station == WorkstationCapability.BREWING_STAND)
                fuel.fuelIcon = new ItemStack(Items.BLAZE_POWDER);
            items.put(fuel.id, fuel);
            cell.connect(fuel, new Use("", -1, -1, 0, Role.FUEL));
        }
    }

    private List<Cell> describe(PlanView.Node node) {
        var needs = node.needs();
        var cells = new ArrayList<Cell>();
        boolean split = !node.alternatives() && node.made().isEmpty() && needs.size() > 1;
        // 缺料草图中已有的其他材质仍是现货，只有匹配所选产物的分支接上游。
        // Only the selected output gets the upstream recipe. Other variants in a sketch are already in stock.
        if (split && !node.recipes().isEmpty()) {
            var output = node.recipes().size() != 1 ? null : needs.stream()
                    .filter(s -> RecipeStepInfo.forStep(node.recipes().getFirst(), s) != null).findFirst().orElse(null);
            if (output == null) split = false;
            else {
                needs = new ArrayList<>(needs);
                needs.remove(output);
                needs.addFirst(output);
            }
        }
        for (int i = 0; i < (split ? needs.size() : 1); i++) {
            var cell = create(node.path(), parent(node.path()));
            cell.needs.addAll(split ? List.of(needs.get(i)) : needs);
            cell.made.addAll(node.made());
            if (i == 0) cell.recipes.addAll(node.recipes());
            cell.explanation = node.explanation() && (i == 0 || node.recipes().isEmpty());
            cell.alternatives = node.alternatives();
            cell.alternativesKey = alternatives.get(node.path());
            cell.deviation = i > 0;
            cell.resolve(cell.icon());
            cells.add(cell);
        }
        return cells;
    }

    @Nullable
    private Cell referenced(PlanView.Node node, List<Cell> candidates) {
        if (node.needs().size() != 1 || node.alternatives()) return null;
        var need = node.needs().getFirst();
        for (var cell : candidates) {
            if (!node.recipes().isEmpty() && !node.recipes().equals(cell.recipes)) continue;
            if (same(need, cell.icon())) return cell;
            if (!cell.made.isEmpty() && outputOf(cell, need) != null) return outputOf(cell, need);
        }
        return null;
    }

    // 相同的同级需求可以合并。跨分支必须有相同批次供给同一路径的证据，不能按图标全局去重。
    // Fold equivalent siblings. Across branches require evidence of shared demand, never just an equal icon.
    private void group() {
        for (int pass = 0; pass < PlanView.MAX_NODES; pass++) {
            var shapes = new HashMap<Cell, Integer>();
            var keys = new HashMap<Object, Integer>();
            var first = new HashMap<Object, Cell>();
            var aliases = new HashMap<String, String>();
            for (var cell : items.values()) {
                if (cell.root() || !cell.primary.isEmpty() || !cell.secondary.isEmpty()) continue;
                int shape = shape(cell, shapes, keys);
                var previous = first.putIfAbsent(List.of(cell.owner, shape), cell);
                if (!cell.operations.isEmpty()) for (var path : cell.paths) {
                    var shared = first.putIfAbsent(List.of("batch", path, shape), cell);
                    if (previous == null) previous = shared;
                }
                if (previous != null && previous != cell && !aliases.containsKey(previous.id))
                    aliases.put(cell.id, previous.id);
            }
            if (aliases.isEmpty()) return;
            for (var alias : aliases.entrySet()) {
                var from = items.remove(alias.getKey());
                var to = items.get(alias.getValue());
                if (to == null) throw new IllegalStateException("Missing projection destination");
                for (var path : from.paths) if (!to.paths.contains(path)) to.paths.add(path);
                from.incoming.forEach((id, uses) -> to.incoming.computeIfAbsent(id, ignored -> new ArrayList<>()).addAll(uses));
                to.operations.addAll(from.operations);
                from.inputs.forEach(s -> merge(to.inputs, s));
                from.needs.forEach(s -> merge(to.needs, s));
                from.made.forEach(s -> merge(to.made, s));
                if (!from.estimated.isEmpty())
                    to.estimated.setCount(Math.addExact(to.estimated.getCount(), from.estimated.getCount()));
                to.sharedBatch |= from.sharedBatch;
                to.deviation |= from.deviation;
            }
            for (var cell : items.values()) {
                String next = aliases.get(cell.owner);
                // 两个独立分支复用一组下游产物，不代表它们的上游加工也是同一批。
                // Pooling a common output across branches does not pool independent upstream production.
                if (next != null && (cell.operations.isEmpty() || parent(cell.owner).equals(parent(next))))
                    cell.owner = next;
                if (cell.incoming.keySet().stream().noneMatch(aliases::containsKey)) continue;
                var original = new LinkedHashMap<>(cell.incoming);
                cell.incoming.clear();
                original.forEach((id, uses) -> cell.incoming.computeIfAbsent(aliases.getOrDefault(id, id),
                        ignored -> new ArrayList<>()).addAll(uses));
            }
        }
    }

    // 子图签名只保存本轮的小整数，避免共享图递归展开。截断的备选集合须有完整目录证据。
    // Intern child shapes per pass to bound work on shared graphs. Capped alternatives need full catalog evidence.
    private int shape(Cell cell, Map<Cell, Integer> memo, Map<Object, Integer> keys) {
        var known = memo.get(cell);
        if (known != null) return known;
        if (cell.needs.size() != 1 && !cell.alternatives || !cell.primary.isEmpty() || !cell.secondary.isEmpty()
                || cell.alternatives && (!cell.incoming.isEmpty() || !cell.recipes.isEmpty() || !cell.made.isEmpty()
                || cell.needs.size() >= 16 && cell.alternativesKey == null)) {
            return keys.computeIfAbsent(cell, ignored -> keys.size());
        }
        var children = new ArrayList<Integer>();
        for (String id : cell.incoming.keySet()) {
            var child = items.get(id);
            // 同炉同原料的后续加工可能只用余火。只在比较做法时略去额外燃料，合批仍保留实际投入和连线。
            // Later operations may reuse heat. Ignore extra stock fuel only for grouping, retaining every input and edge.
            if (child.stockRole == Role.FUEL) continue;
            int childShape = shape(child, memo, keys);
            children.add(childShape);
            if (cell.explanation) for (int i = 1; i < child.paths.size(); i++) children.add(childShape);
        }
        Object material = cell.alternatives && cell.alternativesKey != null ? cell.alternativesKey
                : Set.copyOf(CraftPlan.stackKeys(cell.needs.stream().map(s -> s.copyWithCount(1)).toList()));
        Object inputs = cell.operations.isEmpty() ? children : Set.copyOf(children);
        var key = List.of(material, cell.recipes, cell.explanation, cell.alternatives, cell.operations.isEmpty(),
                cell.stockRole, cell.estimated.isEmpty(), inputs, cell.selectedFuel == null ? false : cell.selectedFuel);
        int result = keys.computeIfAbsent(key, ignored -> keys.size());
        memo.put(cell, result);
        return result;
    }

    private boolean reaches(Cell source, Cell target, Set<String> seen) {
        if (!source.primary.isEmpty()) source = items.get(source.primary);
        if (source == target) return true;
        if (!seen.add(source.id)) return false;
        for (String id : source.incoming.keySet()) if (reaches(items.get(id), target, seen)) return true;
        return false;
    }

    private static String parent(String path) {
        int dot = path.lastIndexOf('.');
        return dot < 0 ? "" : path.substring(0, dot);
    }

    private static boolean same(ItemStack a, ItemStack b) { return ItemStack.isSameItemSameComponents(a, b); }

    private static void merge(List<ItemStack> values, ItemStack stack) {
        for (var value : values) if (same(value, stack)) {
            value.setCount(Math.addExact(value.getCount(), stack.getCount()));
            return;
        }
        values.add(stack.copy());
    }
}
