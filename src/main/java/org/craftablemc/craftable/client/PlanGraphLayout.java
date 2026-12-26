package org.craftablemc.craftable.client;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.ToIntFunction;
import org.craftablemc.craftable.client.PlanGraphProjection.Cell;
import org.craftablemc.craftable.client.PlanGraphRouting.Edge;
import org.craftablemc.craftable.client.PlanGraphRouting.Link;
import org.craftablemc.craftable.client.PlanGraphRouting.Mark;
import org.craftablemc.craftable.client.PlanGraphRouting.Node;

/**
 * 只在展示图或折叠状态变化时排版。所有坐标相对画布原点，视口平移不参与评分。
 * Lay out a changed projection or fold state in canvas coordinates. Viewport panning never affects the score.
 */
final class PlanGraphLayout {
    private static final int ROW = 36;
    record Label(Link link, int count, Mark mark, List<Mark> positions) {
        int x() { return mark.x(); }
        int y() { return mark.y(); }
    }

    record Result(List<Cell> cells, List<Link> connections, List<Node> nodes, List<Label> labels) {
        // 先保留焦点附近的用量，再放其他分支。选不出空位时只省略数字，连线和提示里的用量始终不变。
        // Keep focused amounts first. A crowded branch loses only its label, never its wire or tooltip amount.
        List<Label> allLabels(List<Label> direct) {
            var order = new LinkedHashSet<>(direct);
            order.retainAll(labels);
            order.addAll(labels);
            var placed = new ArrayList<Label>();
            for (var label : order) {
                for (var mark : label.positions) {
                    if (placed.stream().anyMatch(other -> mark.conflicts(other.mark))) continue;
                    placed.add(mark == label.mark ? label : new Label(label.link, label.count, mark, label.positions));
                    break;
                }
            }
            return List.copyOf(placed);
        }
    }

    private final Map<String, Cell> all;
    private final Set<String> collapsed;
    private final List<Placement> roots;
    private final Map<String, Placement> visible = new LinkedHashMap<>();
    private final List<Placement> steps = new ArrayList<>();
    private final List<List<Placement>> columns = new ArrayList<>();

    // 试排只修改本地坐标和输入顺序。选中的几何结果单独保存，绘制和命中都不再读取试排状态。
    // Trials own their coordinates and input order. Rendering and hit testing use only the winning geometry.
    private static final class Placement {
        final Cell cell;
        final List<Placement> inputs = new ArrayList<>(), destinations = new ArrayList<>();
        final List<Placement> outputs = new ArrayList<>();
        int x, y, depth;

        Placement(Cell cell) { this.cell = cell; }

        String inlet() { return cell.hasStation() || !outputs.isEmpty() ? cell.stepId() : cell.id; }
    }

    static Result arrange(Map<String, Cell> grouped, Set<String> collapsed, ToIntFunction<String> measure) {
        var layout = new PlanGraphLayout(grouped, collapsed);
        var geometry = layout.arrange();
        return new Result(layout.visible.values().stream().map(p -> p.cell).toList(),
                geometry.connections(), geometry.nodes(), layout.labels(geometry, measure));
    }

    private PlanGraphLayout(Map<String, Cell> grouped, Set<String> collapsed) {
        this.all = grouped;
        this.collapsed = collapsed;
        // 原料来自先前根批次的返还物时，同一个目标可能有多个独立的生产节点。
        // A later batch may consume an earlier root's return, so one target can have several producers.
        // 部分完成也可能留下尚未被下一步使用的产物。按折叠前的去向判断，避免展开已折叠的子树。
        // Include unused outputs of a partial plan. Count consumers before folding so hidden branches stay hidden.
        var targets = grouped.values().stream().filter(c -> c.root() || !c.operations.isEmpty() && c.parents.isEmpty()
                && c.secondary.stream().allMatch(id -> grouped.get(id).parents.isEmpty())).toList();
        var seen = new HashSet<String>();
        for (var root : targets) collect(root.id, seen);
        roots = targets.stream().map(c -> visible.get(c.id)).toList();
        for (var step : visible.values()) {
            var cell = step.cell;
            if (!cell.primary.isEmpty()) continue;
            steps.add(step);
            if (!collapsed.contains(cell.id)) for (var id : cell.children) {
                var child = visible.get(id);
                if (child == null) continue;
                step.inputs.add(child);
                child.destinations.add(step);
            }
            for (var id : cell.secondary) {
                var side = visible.get(id);
                if (side != null) step.outputs.add(side);
            }
        }
        layer();
    }

    private void collect(String id, Set<String> seen) {
        var cell = all.get(id);
        if (cell == null || !seen.add(id)) return;
        if (!cell.primary.isEmpty()) collect(cell.primary, seen);
        else if (!collapsed.contains(id)) {
            for (var child : cell.children) collect(child, seen);
            for (var side : cell.secondary) collect(side, seen);
        }
        visible.put(id, new Placement(cell));
    }

    private Placement primary(Placement item) {
        return item.cell.primary.isEmpty() ? item : visible.get(item.cell.primary);
    }

    // 折叠只控制可见连线。试排结束后，仍从完整投影读取每条边的用量。
    // Folding affects visibility only. Read allocations from the full projection after the final routing pass.
    private List<Label> labels(Geometry geometry, ToIntFunction<String> measure) {
        var targets = new HashMap<String, Cell>();
        for (var step : steps) targets.put(step.inlet(), step.cell);
        var widths = new HashMap<Integer, Integer>();
        var slots = new PlanGraphRouting.LabelSlots(geometry.nodes(), geometry.connections());
        var labels = new ArrayList<Label>();
        for (var link : geometry.connections()) {
            var target = targets.get(link.target());
            var source = all.get(link.source());
            if (source == null || target == null) continue;
            int count = target.usedFrom(source);
            if (count <= 0) continue;
            int width = widths.computeIfAbsent(count, n -> measure.applyAsInt(Integer.toString(n)) + 1);
            var positions = slots.positions(link, width);
            if (!positions.isEmpty()) labels.add(new Label(link, count, positions.getFirst(), positions));
        }
        return List.copyOf(labels);
    }

    private void layer() {
        // 同一步产物共用最长依赖深度。下游引用返还物时也要把整步移到消费者左边。
        // All outputs share the longest dependency depth, including a return used by a later consumer.
        for (int pass = 0; pass < steps.size(); pass++) {
            boolean changed = false;
            for (var step : steps) for (var child : step.inputs) {
                var producer = primary(child);
                if (producer.depth <= step.depth) {
                    producer.depth = step.depth + 1;
                    changed = true;
                }
            }
            if (!changed) break;
        }
        for (var cell : steps) {
            while (columns.size() <= cell.depth) columns.add(new ArrayList<>());
            columns.get(cell.depth).add(cell);
            for (var side : cell.outputs) side.depth = cell.depth;
        }
    }

    private Geometry arrange() {
        if (visible.isEmpty()) return new Geometry(List.of(), List.of());
        var best = position(false);
        // 接近展示上限时只评估一次紧凑排版，仍有碰撞就直接分道。
        // Near the display cap, evaluate the compact layout once and reserve lanes on conflict.
        int trials = 0, limit = visible.size() <= 64 ? 16 : visible.size() <= 128 ? 4 : 0;
        // 保留有限的同级换位。复杂图优先确保连线不碰物品、图标或无关线路。
        // Bound sibling swaps and prefer clear nodes, icons and junctions over shorter routes.
        for (var step : steps) {
            var siblings = step.inputs;
            if (siblings.size() > 8) continue;
            for (int span = 1; span < siblings.size() && trials < limit; span++)
            for (int i = 0; i + span < siblings.size() && trials < limit; i++, trials++) {
                Collections.swap(siblings, i, i + span);
                var candidate = position(false);
                if (candidate.score().compareTo(best.score()) < 0) best = candidate;
                else Collections.swap(siblings, i, i + span);
            }
            if (trials >= limit) break;
        }
        if (limit != 0 && best.score().obstructed()) {
            var wider = position(true);
            if (wider.score().compareTo(best.score()) < 0) best = wider;
        }
        return best.score().obstructed() ? separateLanes() : best.geometry();
    }

    private record Geometry(List<Link> connections, List<Node> nodes) {}
    private record Trial(Geometry geometry, SceneScore score) {}

    private Trial position(boolean wider) {
        int x = 0;
        for (var column : columns) {
            int gap = 50;
            for (var step : column) {
                step.x = x;
                for (var side : step.outputs) side.x = x;
                if (!collapsed.contains(step.cell.id) && step.cell.hasStation())
                    gap = Math.max(gap, step.outputs.isEmpty() ? 72 : 76);
                else if (step.inputs.size() > 1 || !step.outputs.isEmpty()) gap = Math.max(gap, 60);
            }
            x -= wider ? gap + 20 : gap;
        }
        var seen = new HashSet<Placement>();
        int[] next = {0};
        for (var root : roots) place(root, seen, next);
        for (var column : columns) pack(column);
        for (int pass = 0; pass < 2; pass++) for (var cell : steps) {
            if (cell.destinations.size() > 1) move(cell, median(cell.destinations));
            var children = cell.inputs;
            if (children.size() > 1) move(cell, median(children));
            else if (children.size() == 1) {
                var child = children.getFirst();
                if (!child.cell.primary.isEmpty() || child.destinations.size() > 1 || !move(child, cell.y))
                    move(cell, child.y);
            }
        }
        var result = connect(Map.of());
        return new Trial(result, score(PlanGraphRouting.score(result.nodes(), result.connections())));
    }

    // 仅在加宽后仍有碰撞时退回分道图。每个消费者一条竖线，分流的额外横线放在来源下方。
    // If widening still leaves a conflict, reserve one vertical lane per consumer and extra rows below branching sources.
    private Geometry separateLanes() {
        int y = 0;
        for (var cell : steps.stream().sorted(Comparator.comparingInt(c -> c.y)).toList()) {
            y = reserveRows(cell, y);
            for (var side : cell.outputs) y = reserveRows(side, y);
        }
        var lanes = new HashMap<String, Integer>();
        int x = 0;
        for (var column : columns) {
            int lane = x - 36;
            for (var cell : column) {
                cell.x = x;
                for (var side : cell.outputs) side.x = x;
                if (!cell.inputs.isEmpty()) {
                    lanes.put(cell.inlet(), lane);
                    lane -= PlanGraphRouting.LANE;
                }
            }
            x = lane - Node.ITEM - PlanGraphRouting.LANE;
        }
        return connect(lanes);
    }

    private static int reserveRows(Placement cell, int top) {
        cell.y = top;
        return top + ROW + Math.max(0, cell.destinations.size() - 1) * PlanGraphRouting.LANE;
    }

    private Geometry connect(Map<String, Integer> lanes) {
        var nodes = new ArrayList<Node>();
        var edges = new ArrayList<Edge>();
        for (var position : visible.values()) {
            var cell = position.cell;
            nodes.add(new Node(cell.id, position.x, position.y));
            if (!cell.primary.isEmpty() || collapsed.contains(cell.id)) continue;
            String inlet = position.inlet();
            // 先汇流再加工，最后从同一出口分出成品与返还物。无图标的多产出也保留汇合点。
            // Join inputs before processing, then split results from one port, even for a step without an icon.
            if (!inlet.equals(cell.id)) {
                var kind = cell.hasStation() ? Node.Kind.STATION : Node.Kind.JUNCTION;
                nodes.add(new Node(inlet, position.x - stepOffset(cell), position.y + Node.ITEM / 2 - kind.size / 2, kind));
                edges.add(new Edge(inlet, cell.id));
                for (var side : position.outputs) edges.add(new Edge(inlet, side.cell.id));
            }
            for (var child : position.inputs) edges.add(new Edge(child.cell.id, inlet));
        }
        var links = lanes.isEmpty() ? PlanGraphRouting.route(nodes, edges) : PlanGraphRouting.reserved(nodes, edges, lanes);
        return new Geometry(links, List.copyOf(nodes));
    }

    private static int stepOffset(Cell cell) {
        if (!cell.hasStation()) return 12;
        return cell.secondary.isEmpty() ? 26 : 29;
    }

    private void place(Placement cell, Set<Placement> seen, int[] next) {
        if (!seen.add(cell)) return;
        var children = cell.inputs;
        for (var child : children) place(primary(child), seen, next);
        setRow(cell, children.isEmpty() ? next[0] : median(children));
        if (children.isEmpty()) next[0] += ROW * (1 + cell.outputs.size());
    }

    private static int median(List<Placement> cells) {
        var ys = cells.stream().mapToInt(c -> c.y).sorted().toArray();
        return (ys[(ys.length - 1) / 2] + ys[ys.length / 2]) / 2;
    }

    // 多产物整组挪动，避免无关物品插在成品和副产物之间。
    // Keep outputs together so an unrelated item cannot split a product from its byproduct.
    private static void setRow(Placement cell, int y) {
        cell.y = y;
        for (var side : cell.outputs) {
            y += ROW;
            side.y = y;
        }
    }

    private static void pack(List<Placement> column) {
        if (column.isEmpty()) return;
        column.sort(Comparator.<Placement>comparingInt(c -> c.y).thenComparing(c -> c.cell.id));
        int next = column.getFirst().y, shift = 0;
        for (var cell : column) {
            int top = Math.max(next, cell.y);
            shift += top - cell.y;
            setRow(cell, top);
            next = top + ROW * (1 + cell.outputs.size());
        }
        for (var cell : column) setRow(cell, cell.y - shift / column.size());
    }

    private boolean move(Placement cell, int y) {
        for (var other : columns.get(cell.depth)) if (cell != other
                && other.y < y + ROW * (cell.outputs.size() + 1)
                && y < other.y + ROW * (other.outputs.size() + 1)) return false;
        setRow(cell, y);
        return true;
    }

    private SceneScore score(PlanGraphRouting.Score route) {
        long chain = 0;
        for (var step : steps) if (step.inputs.size() == 1) {
            var child = step.inputs.getFirst();
            if (child.destinations.size() == 1) chain += Math.abs(child.y - step.y) * 2L;
        }
        return new SceneScore(route.hits(), route.overlaps(), route.contacts(),
                route.outside() * 160L + route.length() + route.bends() * 12L + route.crossings() * 8L + chain);
    }

    private record SceneScore(int hits, int overlaps, int contacts, long cost) implements Comparable<SceneScore> {
        boolean obstructed() { return hits != 0 || overlaps != 0 || contacts != 0; }
        @Override public int compareTo(SceneScore other) {
            int value = Integer.compare(hits, other.hits);
            if (value == 0) value = Integer.compare(overlaps, other.overlaps);
            if (value == 0) value = Integer.compare(contacts, other.contacts);
            return value == 0 ? Long.compare(cost, other.cost) : value;
        }
    }
}
