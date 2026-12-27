package org.craftablemc.craftable.client;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.TreeMap;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import org.craftablemc.craftable.api.CraftingResultCode;
import org.craftablemc.craftable.client.PlanGraphLayout.Label;
import org.craftablemc.craftable.client.PlanGraphProjection.Cell;
import org.craftablemc.craftable.client.PlanGraphRouting.Edge;
import org.craftablemc.craftable.client.PlanGraphRouting.Link;
import org.craftablemc.craftable.client.PlanGraphRouting.Node;
import org.craftablemc.craftable.client.PlanGraphRouting.Segment;
import org.craftablemc.craftable.planner.CraftRequest;
import org.craftablemc.craftable.planner.CraftSearch;
import org.craftablemc.craftable.planner.PlanView;
import org.craftablemc.craftable.planner.ResourceLedger;
import org.craftablemc.craftable.planner.SearchBudget;
import org.craftablemc.craftable.planner.SearchResult;
import org.craftablemc.craftable.recipe.PlanningInput;

/** 中文：用用户报告的连线形状作反例，沿已有规划入口复用冻结配方、常规搜索/投影及生产控件；不授资源或另写渲染器。
 * English: User-reported routing shapes, exercised by the existing client planning
 * entry. Frozen recipes, normal search/projection and the production widget
 * are reused; these cases neither grant resources nor implement a renderer. */
final class GraphRoutingScenario {
    static void verify() throws Exception {
        var frozen = org.craftablemc.craftable.client.recipebook.ClientBrowsePlanner.class.getDeclaredField("input");
        frozen.setAccessible(true);
        var input = (PlanningInput) frozen.get(null);
        verifyLectern(input);
        verifySharedRedstone(input, "repeater");
        verifySharedRedstone(input, "crafter");
        verifySmoker(input);
        System.out.println("GRAPH_ROUTING PASS lectern/repeater/crafter missing+real smoker/fullOR/mixedWood unrelatedJunctions=0 singleInput=straight consumerPort=unique paths/authority/pan/collapse=preserved");
    }

    private static void verifyLectern(PlanningInput input) throws Exception {
        var pins = new TreeMap<String, ResourceLocation>();
        var slabs = paths(input, "0", "lectern", Items.ACACIA_SLAB);
        // 中文：只固定选择的台阶输出，不逐个固定其确定的金合欢木板输入；常规材料/生产者匹配应完成路线而不填满玩家选择表。
        // Pin the chosen slab output, not every deterministic acacia-plank
        // input below it. Ordinary material/producer matching supplies that
        // route without filling the bounded player-selection map.
        for (String slab : slabs) pins.put(slab, id("acacia_slab"));
        String shelf = paths(input, "0", "lectern", Items.BOOKSHELF).getFirst();
        pins.put(shelf, id("bookshelf"));
        var boards = paths(input, shelf, "bookshelf", Items.OAK_PLANKS);
        require(boards.size() == 6, "Lectern fixture no longer has six shelf boards");
        for (String board : boards.subList(3, 6)) pins.put(board, id("acacia_planks"));
        var leather = producer(input, Items.LEATHER, Items.RABBIT_HIDE);
        for (String book : paths(input, shelf, "bookshelf", Items.BOOK)) {
            pins.put(book, id("book"));
            // 中文：冻结原版目录中纸只有一个普通生产者，仍检查实际甘蔗成本和直链布局。
            // Paper has a unique ordinary producer in the frozen vanilla
            // catalog. The actual cane cost and straight chain remain checked.
            pinInputs(input, pins, book, "book", Items.LEATHER, leather);
        }
        require(pins.size() <= CraftRequest.MAX_SELECTIONS, "Lectern fixture over-specified deterministic routes");
        var request = request("lectern", pins);
        var stock = List.of(stack(Items.OAK_PLANKS, 3), stack(Items.SUGAR_CANE, 9), stack(Items.RABBIT_HIDE, 12));
        var missing = PlanView.from(input, request, SearchResult.blocked(CraftingResultCode.MISSING_INGREDIENTS), List.of(), stock);
        verifyView(missing, "lectern-missing", true);
        var realStock = new ArrayList<>(stock);
        realStock.add(stack(Items.ACACIA_LOG, 2));
        var real = searched(input, request, realStock);
        require(amount(real.consumed(), Items.SUGAR_CANE) == 9 && amount(real.consumed(), Items.RABBIT_HIDE) == 12
                && amount(real.consumed(), Items.OAK_PLANKS) == 3 && amount(real.consumed(), Items.ACACIA_LOG) == 2,
                "Lectern real fixture lost authoritative material quantities");
        verifyView(real, "lectern-real", true);
    }

    private static void verifySharedRedstone(PlanningInput input, String target) throws Exception {
        var pins = new TreeMap<String, ResourceLocation>();
        var split = producer(input, Items.REDSTONE, Items.REDSTONE_BLOCK);
        pinInputs(input, pins, "0", target, Items.REDSTONE, split);
        String branchRecipe = target.equals("repeater") ? "redstone_torch" : "dropper";
        Item branchItem = target.equals("repeater") ? Items.REDSTONE_TORCH : Items.DROPPER;
        for (String branch : paths(input, "0", target, branchItem)) {
            pins.put(branch, id(branchRecipe));
            pinInputs(input, pins, branch, branchRecipe, Items.REDSTONE, split);
        }
        var request = request(target, pins);
        var stock = target.equals("repeater") ? List.of(stack(Items.STICK, 2), stack(Items.STONE, 3))
                : List.of(stack(Items.IRON_INGOT, 5), stack(Items.CRAFTING_TABLE, 1), stack(Items.COBBLESTONE, 7));
        var missing = PlanView.from(input, request, SearchResult.blocked(CraftingResultCode.MISSING_INGREDIENTS), List.of(), stock);
        verifyView(missing, target + "-missing", false);
        verifyDust(missing, target);
        var realStock = new ArrayList<>(stock);
        realStock.add(stack(Items.REDSTONE_BLOCK, 1));
        var real = searched(input, request, realStock);
        require(amount(real.consumed(), Items.REDSTONE_BLOCK) == 1 && amount(real.surplus(), Items.REDSTONE) == 6,
                "Shared dust routing changed one block's cost or six-dust surplus");
        verifyView(real, target + "-real", false);
        verifyDust(real, target);
    }

    private static PlanView searched(PlanningInput input, CraftRequest request, List<ItemStack> stock) {
        var sources = new ArrayList<ResourceLedger.Source>();
        for (int i = 0; i < stock.size(); i++) sources.add(new ResourceLedger.Source("routing-fixture", i, stock.get(i)));
        var result = new CraftSearch(input, request, sources, new SearchBudget(1_000_000_000L), SearchBudget.DEFAULT_MAX_STEPS, ignored -> null).run();
        require(result.code() == CraftingResultCode.CREATED, "Routing fixture cannot craft " + request.recipe() + ": " + result);
        return PlanView.from(input, request, result, List.of(), stock);
    }

    private static void verifyView(PlanView view, String name, boolean singleInputChains) throws Exception {
        verifyView(view, name, singleInputChains, Map.of());
    }

    private static void verifyView(PlanView view, String name, boolean singleInputChains, Map<String, Object> groups) throws Exception {
        var identity = view.reviewIdentity();
        var selected = new ArrayList<String>();
        var graph = new PlanGraphWidget(0, 0, 640, 600, selected::addAll);
        graph.show(view, groups);
        GraphPresentationScenario.capture(graph, "routing-" + name);
        verifyGeometry(graph, name);
        if (name.startsWith("repeater")) verifyConsumerPorts(graph, name);
        require(PlanGraphRouting.score(graph.routingNodes(), graph.connections()).outside() == 0,
                name + " unnecessarily routed around the whole scene");
        var represented = new HashSet<String>();
        for (var cell : graph.items()) {
            represented.addAll(cell.paths);
            selected.clear();
            graph.onClick(graph.x(cell) + 8, graph.y(cell) + 8, 0);
            require(selected.equals(cell.paths), name + " lost a selectable demand path");
            if (singleInputChains && (amount(cell, Items.PAPER) > 0 || amount(cell, Items.LEATHER) > 0)) {
                require(cell.children.size() == 1, name + " did not merge the homogeneous single-input chain");
                var child = cell(graph, cell.children.getFirst());
                require(graph.y(cell) == graph.y(child), name + " gave paper/leather an unnecessary elbow");
            }
        }
        require(represented.equals(new HashSet<>(view.nodes().stream().map(PlanView.Node::path).toList())), name + " lost projection paths");
        int count = graph.items().size();
        var root = cell(graph, "0");
        int x = graph.x(root), y = graph.y(root);
        var routes = graph.connections();
        graph.onDrag(0, 0, -23, 17);
        graph.highlight(root.id);
        graph.highlight("");
        graph.show(view);
        require(graph.connections() == routes, name + " rerouted an unchanged graph on hover, drag or refresh");
        root = cell(graph, "0");
        require(graph.items().size() == count && graph.x(root) == x - 23 && graph.y(root) == y + 17,
                name + " refresh changed count or reset pan");
        var branch = graph.items().stream().filter(c -> !c.id.equals("0") && !c.children.isEmpty()).findFirst().orElse(null);
        if (branch != null) {
            var branchId = branch.id;
            selected.clear();
            // 折叠期间一直按住 Alt，不移动鼠标。新布局须自行换上当前分支的用量，不能等下一次按键。
            // Hold Alt across a fold without moving the pointer. Replacement labels cannot wait for another key press.
            graph.showAmounts(true);
            var expanded = graph.visibleLabels();
            require(graph.foldAt(graph.x(branch) + 8, graph.y(branch) + 8) && selected.isEmpty(),
                    name + " right-click failed to fold or opened recipe selection");
            graph.highlight("");
            require(graph.visibleLabels().equals(graph.layoutResult().allLabels(List.of())),
                    name + " held Alt lost amounts or left stale labels after folding");
            verifyGeometry(graph, name + "-collapsed", branchId);
            require(graph.connections().stream().noneMatch(l -> l.target().equals(branchId)),
                    name + " collapse left incoming wires visible");
            // 右键与空格操作同一处。折叠后即使遍历次序改变，焦点仍应留在该产物上。
            // Right click and space must act on the same product even after folding changes traversal order.
            require(graph.keyPressed(org.lwjgl.glfw.GLFW.GLFW_KEY_SPACE, 0, 0), name + " keyboard expansion failed");
            root = cell(graph, "0");
            require(graph.items().size() == count && graph.x(root) == x - 23 && graph.y(root) == y + 17 && selected.isEmpty(),
                    name + " expansion changed count, pan or selection");
            verifyGeometry(graph, name + "-expanded");
            graph.highlight("");
            require(graph.visibleLabels().equals(expanded), name + " held Alt failed to restore the expanded branches");
            graph.showAmounts(false);
            require(graph.visibleLabels().isEmpty(), name + " Alt release left expanded branches labeled");
        }
        require(identity.equals(view.reviewIdentity()), name + " mutated reviewed operations/costs");
    }

    private static void verifySmoker(PlanningInput input) throws Exception {
        var request = request("smoker", Map.of());
        var logPaths = paths(input, "0", "smoker", Items.OAK_LOG);
        require(logPaths.size() == 4, "Smoker fixture lost four homogeneous log demands");
        var stock = List.of(stack(Items.FURNACE, 1));
        var missing = PlanView.from(input, request, SearchResult.blocked(CraftingResultCode.MISSING_INGREDIENTS), List.of(), stock);
        verifyView(missing, "smoker-missing-four", false, missing.alternativeGroups(input));
        verifySmokerLogs(input, missing, logPaths, 4, 0, 0);
        stock = List.of(stack(Items.FURNACE, 1), stack(Items.BIRCH_LOG, 1), stack(Items.OAK_LOG, 1));
        missing = PlanView.from(input, request, SearchResult.blocked(CraftingResultCode.MISSING_INGREDIENTS), List.of(), stock);
        verifyView(missing, "smoker-missing-two", false, missing.alternativeGroups(input));
        verifySmokerLogs(input, missing, logPaths, 2, 1, 1);
        var real = searched(input, request, List.of(stack(Items.FURNACE, 1), stack(Items.BIRCH_LOG, 2), stack(Items.OAK_LOG, 2)));
        require(amount(real.consumed(), Items.FURNACE) == 1 && amount(real.consumed(), Items.BIRCH_LOG) == 2
                && amount(real.consumed(), Items.OAK_LOG) == 2, "Smoker projection changed real mixed-material costs");
        verifyView(real, "smoker-real-mixed", false);
        verifySmokerLogs(input, real, logPaths, 0, 2, 2);
        System.out.println("SMOKER_OR PASS missing4/missing2 fullSetMerge realBirchOak=separate selectionPaths=4 authority=preserved");
    }

    private static void verifySmokerLogs(PlanningInput input, PlanView view, List<String> logPaths,
            int missing, int oak, int birch) throws Exception {
        var selected = new ArrayList<String>();
        var graph = new PlanGraphWidget(0, 0, 640, 600, selected::addAll);
        var identity = view.reviewIdentity();
        graph.show(view, view.alternativeGroups(input));
        int orCells = 0, knownCells = 0, displayedOak = 0, displayedBirch = 0;
        var represented = new HashSet<String>();
        for (var c : graph.items()) {
            var paths = c.paths;
            if (paths.stream().noneMatch(logPaths::contains)) continue;
            require(logPaths.containsAll(paths), "Smoker log grouping crossed a parent/other material");
            for (String path : paths) require(represented.add(path), "Smoker log path was counted twice");
            if (c.alternatives) {
                orCells++;
                var options = c.needs;
                require(options.size() == 16 && options.stream().allMatch(s -> s.getCount() == missing)
                        && paths.size() == missing, "Complete smoker OR did not keep one independent choice per missing log");
            } else {
                knownCells++;
                require(c.needs.size() == 1, "Real oak/birch were turned into an alternative icon");
                displayedOak += amount(c, Items.OAK_LOG); displayedBirch += amount(c, Items.BIRCH_LOG);
            }
            selected.clear();
            graph.onClick(graph.x(c) + 8, graph.y(c) + 8, 0);
            require(selected.equals(paths), "Smoker merged click lost real slot constraints");
        }
        require(orCells == (missing == 0 ? 0 : 1) && knownCells == (oak > 0 ? 1 : 0) + (birch > 0 ? 1 : 0)
                && displayedOak == oak && displayedBirch == birch && represented.equals(new HashSet<>(logPaths)),
                "Smoker failed complete-set OR aggregation or merged distinct actual wood");
        require(identity.equals(view.reviewIdentity()), "Smoker OR aggregation changed executable authority");
    }

    private static void verifyConsumerPorts(PlanGraphWidget graph, String name) {
        for (var consumer : graph.routingNodes()) {
            var incoming = graph.connections().stream().filter(l -> l.target().equals(consumer.id())).toList();
            if (incoming.size() < 2) continue;
            int x = consumer.kind() == Node.Kind.STATION ? consumer.x() - 2 : consumer.x(), y = consumer.centerY();
            for (var link : incoming) {
                var ports = new HashSet<Integer>();
                for (var s : link.segments()) if (s.y1() == s.y2() && Math.min(s.x1(), s.x2()) < x
                        && Math.max(s.x1(), s.x2()) >= x) ports.add(s.y1());
                require(ports.equals(Set.of(y)), name + " gave consumer " + consumer.id() + " multiple external input ports " + ports);
                require(strokeContains(link, x - 1, y) && strokeContains(link, x + (consumer.kind() == Node.Kind.ITEM ? 1 : 0), y),
                        name + " broke a legitimate consumer inlet in the rendered strokes");
            }
        }
    }

    private static void verifyDust(PlanView view, String name) {
        var graph = new PlanGraphWidget(0, 0, 640, 600, ignored -> {});
        graph.show(view);
        var dust = graph.items().stream().filter(c -> amount(c, Items.REDSTONE) > 0).toList();
        int blocks = graph.items().stream().mapToInt(c -> amount(c, Items.REDSTONE_BLOCK)).sum();
        require(dust.size() == 1 && blocks == 1, name + " copied the shared dust or its block");
        var supply = dust.getFirst();
        var paths = view.nodes().stream().filter(n -> amount(n.needs(), Items.REDSTONE) > 0)
                .map(PlanView.Node::path).collect(Collectors.toSet());
        require(amount(supply, Items.REDSTONE) == 3 && Set.copyOf(supply.paths).equals(paths) && supply.paths.size() == paths.size(),
                name + " lost independent dust demands");
        require(graph.connections().stream().filter(l -> l.source().equals(supply.id)).map(Link::target).distinct().count() == 2,
                name + " did not split the dust supply between the root and its intermediate");
        require(supply.operations.size() == (view.operations().isEmpty() ? 0 : 1)
                        && amount(supply.made, Items.REDSTONE) == (view.operations().isEmpty() ? 0 : 9),
                name + " duplicated a real unpacking operation or promoted a hypothetical batch");
    }

    // 按物品和加工关系独立还原应有的边。漏连和重复连线都不能靠布线得分掩盖。
    // Derive expected wires from the displayed production relationships. Geometry alone cannot catch missing or duplicated wires.
    static void verifyGeometry(PlanGraphWidget graph, String name) {
        verifyGeometry(graph, name, "");
    }

    private static void verifyGeometry(PlanGraphWidget graph, String name, String folded) {
        var nodes = graph.routingNodes();
        var byId = nodes.stream().collect(Collectors.toMap(Node::id, Function.identity()));
        var links = graph.connections();
        var expected = new HashSet<Edge>();
        for (var item : graph.items()) {
            require(byId.containsKey(item.id) && byId.get(item.id).kind() == Node.Kind.ITEM, name + " routing lost an item");
            if (!item.primary.isEmpty()) continue;
            if (item.id.equals(folded)) {
                require(!byId.containsKey(item.stepId()), name + " kept the hidden station after folding");
                continue;
            }
            var target = item.id;
            if (item.hasStation() || !item.secondary.isEmpty()) {
                target = item.stepId();
                var step = byId.get(target);
                require(step != null && step.kind() == (item.hasStation() ? Node.Kind.STATION : Node.Kind.JUNCTION),
                        name + " missing processing step " + target);
                if (item.hasStation()) {
                    // 两端各自取整，非整数倍率下相对距离可能差不到一像素。
                    // Each endpoint is rounded separately, so a fractional zoom can shift the distance by less than a pixel.
                    var product = byId.get(item.id);
                    double dx = (step.x() - product.x()) * graph.scale();
                    double dy = (step.y() - product.y()) * graph.scale();
                    require(Math.abs(graph.x(target) - graph.x(item) - dx) < 1
                                    && Math.abs(graph.y(target) - graph.y(item) - dy) < 1,
                            name + " drew the workstation outside its reserved space");
                }
                expected.add(new Edge(target, item.id));
                for (String output : item.secondary) expected.add(new Edge(target, output));
            }
            for (String input : item.children) expected.add(new Edge(input, target));
        }
        for (var link : links) {
            var source = byId.get(link.source());
            var target = byId.get(link.target());
            require(source != null && target != null && source.x() < target.x(), name + " missing or reversed endpoints " + link);
            require(expected.remove(new Edge(link.source(), link.target())), name + " duplicate or unrelated wire " + link);
            if (source.kind() == Node.Kind.STATION)
                require(strokeContains(link, source.x() + source.size() + 1, source.centerY()),
                        name + " disconnected station output " + source.id());
            if (target.kind() == Node.Kind.STATION)
                require(strokeContains(link, target.x() - 2, target.centerY()),
                        name + " disconnected station input " + target.id());
            for (var s : link.segments()) {
                require(s.x1() == s.x2() || s.y1() == s.y2(), name + " has a non-orthogonal wire");
                for (var c : nodes) {
                    // 物品端口藏在图框内。工作站没有图框，线及描边都要在图标外停止。
                    // Item ports sit under their frames. A station has no frame, so even its own wires must stop outside.
                    if ((c == source || c == target) && c.kind() != Node.Kind.STATION) continue;
                    require(Math.max(s.x1(), s.x2()) + 1 < c.x() || Math.min(s.x1(), s.x2()) - 1 >= c.x() + c.size()
                            || Math.max(s.y1(), s.y2()) + 1 < c.y() || Math.min(s.y1(), s.y2()) - 1 >= c.y() + c.size(),
                            name + " stroke touches " + c.id() + " along " + s);
                }
            }
        }
        require(expected.isEmpty(), name + " omitted wires " + expected);
        verifyLabels(graph, name);
        for (int i = 0; i < links.size(); i++) for (int j = i + 1; j < links.size(); j++) {
            var a = links.get(i); var b = links.get(j);
            if (sharesEndpoint(a, b)) continue;
            for (var x : a.segments()) for (var y : b.segments()) verifyGap(a, x, b, y, name);
        }
        for (int i = 0; i < nodes.size(); i++) for (int j = i + 1; j < nodes.size(); j++) {
            var a = nodes.get(i); var b = nodes.get(j);
            require(a.x() + a.size() + 2 <= b.x() || b.x() + b.size() + 2 <= a.x()
                    || a.y() + a.size() + 2 <= b.y() || b.y() + b.size() + 2 <= a.y(),
                    name + " overlaps nodes " + a.id() + " / " + b.id());
        }
    }

    // 用游戏字体和实际描边核对文字占位，避免只在等宽的几何样例里放得下。
    // Check the real font and outlined wires as well as the synthetic fixed-width routing cases.
    private static void verifyLabels(PlanGraphWidget graph, String name) {
        var layout = graph.layoutResult();
        verifyLabels(graph, name, graph.labels(), false);
        verifyLabels(graph, name + "-alt", layout.allLabels(List.of()), true);
        // 逐个让真实分支优先。所有被关注的数字都应保留原位，其他分支可以换位或退回提示。
        // Give each real branch priority. Focused amounts stay put while other branches may move or fall back to tooltips.
        for (var group : graph.labels().stream().collect(Collectors.groupingBy(l -> l.link().target())).values()) {
            var all = layout.allLabels(group);
            require(all.containsAll(group), name + " Alt moved or lost a focused input amount");
            verifyLabels(graph, name + "-focused-alt", all, true);
        }
    }

    private static void verifyLabels(PlanGraphWidget graph, String name, List<Label> labels, boolean together) {
        var font = net.minecraft.client.Minecraft.getInstance().font;
        var labeled = new HashSet<Edge>();
        for (var label : labels) {
            int x = label.x(), y = label.y(), right = x + font.width(Integer.toString(label.count())), bottom = y + 9;
            require(labeled.add(new Edge(label.link().source(), label.link().target())), name + " labeled a wire twice");
            for (var other : labels) if (other != label && (together || other.link().source().equals(label.link().source())
                    || other.link().target().equals(label.link().target())))
                require(right < other.x() || other.x() + font.width(Integer.toString(other.count())) < x
                                || bottom < other.y() || other.y() + 9 < y, name + " overlapping amounts");
            for (var node : graph.routingNodes())
                require(right < node.x() || node.x() + node.size() <= x || bottom < node.y() || node.y() + node.size() <= y,
                        name + " amount covers " + node.id());
            for (var link : graph.connections()) for (var s : link.segments())
                require(right < Math.min(s.x1(), s.x2()) - 1 || Math.max(s.x1(), s.x2()) + 1 < x
                                || bottom < Math.min(s.y1(), s.y2()) - 1 || Math.max(s.y1(), s.y2()) + 1 < y,
                        name + " amount touches a wire or crossing gap " + label);
        }
    }

    private static boolean sharesEndpoint(Link a, Link b) {
        return a.source().equals(b.source()) || a.target().equals(b.target())
                || a.source().equals(b.target()) || a.target().equals(b.source());
    }

    private static void verifyGap(Link a, Segment x, Link b, Segment y, String name) {
        boolean vertical = x.x1() == x.x2();
        if (vertical == (y.x1() == y.x2())) {
            if (vertical ? x.x1() != y.x1() : x.y1() != y.y1()) return;
            int i = vertical ? x.y1() : x.x1(), j = vertical ? x.y2() : x.x2();
            int k = vertical ? y.y1() : y.x1(), l = vertical ? y.y2() : y.x2();
            int low = Math.max(Math.min(i, j), Math.min(k, l)), high = Math.min(Math.max(i, j), Math.max(k, l));
            require(low >= high, name + " overlapped unrelated wires " + a.source() + " and " + b.source());
            if (low == high) {
                int tx = vertical ? x.x1() : low, ty = vertical ? low : x.y1();
                require(!strokeContains(a, tx, ty) || !strokeContains(b, tx, ty), name + " joined unrelated collinear endpoints");
            }
            return;
        }
        if (vertical) { verifyGap(b, y, a, x, name); return; }
        if (y.x1() < Math.min(x.x1(), x.x2()) || y.x1() > Math.max(x.x1(), x.x2())
                || x.y1() < Math.min(y.y1(), y.y2()) || x.y1() > Math.max(y.y1(), y.y2())) return;
        // 交叉双方各有 1 像素描边。只挖去相交的线芯仍会让两个描边相连。
        // Each wire has a one-pixel outline. Removing just the crossing core leaves a false junction.
        for (int d = -2; d <= 2; d++) require(!strokeContains(b, y.x1(), x.y1() + d),
                name + " rendered a false junction between " + a.source() + " and " + b.source());
    }

    private static boolean strokeContains(Link link, int x, int y) {
        for (var s : link.strokes())
            if (x >= Math.min(s.x1(), s.x2()) && x <= Math.max(s.x1(), s.x2())
                    && y >= Math.min(s.y1(), s.y2()) && y <= Math.max(s.y1(), s.y2())) return true;
        return false;
    }

    private static List<String> paths(PlanningInput input, String path, String recipe, Item item) {
        var entry = input.find(id(recipe));
        require(entry != null, "Missing routing fixture recipe " + recipe);
        return entry.requirements().stream().filter(r -> r.ingredient().test(stack(item, 1)))
                .map(r -> path + "." + r.slot()).toList();
    }
    private static void pinInputs(PlanningInput input, Map<String, ResourceLocation> pins, String path,
            String recipe, Item item, ResourceLocation producer) {
        for (String child : paths(input, path, recipe, item)) pins.put(child, producer);
    }
    private static ResourceLocation producer(PlanningInput input, Item output, Item material) {
        return input.producing(Ingredient.of(output)).stream().filter(e -> e.requirements().stream()
                .allMatch(r -> r.ingredient().test(stack(material, 1)))).findFirst().orElseThrow().id();
    }
    private static CraftRequest request(String recipe, Map<String, ResourceLocation> pins) {
        return new CraftRequest(id(recipe), 1, false, false, CraftRequest.PartialPolicy.EXPLICIT_SAFE, pins);
    }
    private static int amount(List<ItemStack> stacks, Item item) { return stacks.stream().filter(s -> s.is(item)).mapToInt(ItemStack::getCount).sum(); }
    private static int amount(Cell cell, Item item) { return amount(cell.needs, item); }
    private static Cell cell(PlanGraphWidget graph, String id) {
        return graph.items().stream().filter(c -> c.id.equals(id)).findFirst()
                .orElseThrow(() -> new AssertionError("Missing routing cell " + id));
    }
    private static ItemStack stack(Item item, int count) { return new ItemStack(item, count); }
    private static ResourceLocation id(String name) { return ResourceLocation.withDefaultNamespace(name); }
    private static void require(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}
