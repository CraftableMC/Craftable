package org.craftablemc.craftable.client;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.ToIntFunction;
import org.craftablemc.craftable.client.PlanGraphProjection.Cell;
import org.craftablemc.craftable.client.PlanGraphRouting.Edge;
import org.craftablemc.craftable.client.PlanGraphRouting.Link;
import org.craftablemc.craftable.client.PlanGraphRouting.Node;

/**
 * 只在展示图或折叠状态变化时排版。所有坐标相对画布原点，视口平移不参与评分。
 * Lay out a changed projection or fold state in canvas coordinates. Viewport panning never affects the score.
 */
final class PlanGraphLayout {
    private static final int ROW = 36;
    record Label(Link link, int count, int x, int y) {}
    record Result(List<Cell> cells, List<Link> connections, List<Node> nodes, List<Label> labels) {}

    private final Map<String, Cell> all;
    private final Set<String> collapsed;
    private final List<Cell> roots;
    private final Map<String, Cell> visible = new LinkedHashMap<>();
    // 试排只交换本地副本，选配方时使用的原始路径和输入顺序保持不变。
    // Swap local copies only. A layout trial must preserve the actual inputs and selection paths.
    private final Map<Cell, List<Cell>> inputs = new LinkedHashMap<>();
    private final Map<Cell, List<Cell>> outputs = new HashMap<>();
    private final Map<Cell, List<Cell>> destinations = new HashMap<>();
    private final List<List<Cell>> columns = new ArrayList<>();
    private final Map<Edge, Integer> amounts = new HashMap<>();
    private final Map<Integer, Integer> widths = new HashMap<>();
    private final Map<Cell, Integer> gaps = new HashMap<>();

    static Result arrange(Map<String, Cell> grouped, Set<String> collapsed, ToIntFunction<String> measure) {
        var layout = new PlanGraphLayout(grouped, collapsed);
        layout.reserveLabels(measure);
        return layout.arrange();
    }

    private PlanGraphLayout(Map<String, Cell> grouped, Set<String> collapsed) {
        this.all = grouped;
        this.collapsed = collapsed;
        // 原料来自先前根批次的返还物时，同一个目标可能有多个独立的生产节点。
        // A later batch may consume an earlier root's return, so one target can have several producers.
        // 部分完成也可能留下尚未被下一步使用的产物。按折叠前的去向判断，避免展开已折叠的子树。
        // Include unused outputs of a partial plan. Count consumers before folding so hidden branches stay hidden.
        roots = grouped.values().stream().filter(c -> c.root() || !c.operations.isEmpty() && c.parents.isEmpty()
                && c.secondary.stream().allMatch(id -> grouped.get(id).parents.isEmpty())).toList();
        var seen = new HashSet<String>();
        for (var root : roots) collect(root.id, seen);
        for (var cell : visible.values()) {
            cell.depth = 0;
            if (!cell.primary.isEmpty()) continue;
            var children = new ArrayList<Cell>();
            if (!collapsed.contains(cell.id)) for (var id : cell.children) {
                var child = visible.get(id);
                if (child == null) continue;
                children.add(child);
                destinations.computeIfAbsent(child, ignored -> new ArrayList<>()).add(cell);
            }
            inputs.put(cell, children);
            outputs.put(cell, cell.secondary.stream().map(visible::get).filter(java.util.Objects::nonNull).toList());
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
        visible.put(id, cell);
    }

    private Cell primary(Cell cell) {
        return cell.primary.isEmpty() ? cell : visible.get(cell.primary);
    }

    // 折叠只影响哪些线可见。用量来自完整投影，试排前只量一次字宽，连同阴影、分叉和汇合点一起留空。
    // Folding only hides links. Measure the full projection's amounts once, reserving space for shadows, forks and joins.
    private void reserveLabels(ToIntFunction<String> measure) {
        for (var entry : inputs.entrySet()) {
            var cell = entry.getKey();
            for (var source : entry.getValue()) {
                int count = cell.labelCount(source);
                if (count <= 0) continue;
                amounts.put(new Edge(source.id, inlet(cell)), count);
                int width = widths.computeIfAbsent(count, n -> measure.applyAsInt(Integer.toString(n)) + 1);
                int step = inlet(cell).equals(cell.id) ? 0 : stepOffset(cell);
                int fork = destinations.get(source).size() > 1 ? PlanGraphRouting.MAX_MARGIN : 0;
                int join = entry.getValue().size() > 1 ? PlanGraphRouting.MAX_MARGIN : 0;
                gaps.merge(cell, Node.ITEM + step + fork + join + width + 6, Math::max);
            }
        }
    }

    private void layer() {
        // 同一步产物共用最长依赖深度。下游引用返还物时也要把整步移到消费者左边。
        // All outputs share the longest dependency depth, including a return used by a later consumer.
        for (int pass = 0; pass < inputs.size(); pass++) {
            boolean changed = false;
            for (var entry : inputs.entrySet()) for (var child : entry.getValue()) {
                var producer = primary(child);
                if (producer.depth <= entry.getKey().depth) {
                    producer.depth = entry.getKey().depth + 1;
                    changed = true;
                }
            }
            if (!changed) break;
        }
        for (var cell : inputs.keySet()) {
            while (columns.size() <= cell.depth) columns.add(new ArrayList<>());
            columns.get(cell.depth).add(cell);
            for (var side : outputs.get(cell)) side.depth = cell.depth;
        }
    }

    private Result arrange() {
        if (visible.isEmpty()) return new Result(List.of(), List.of(), List.of(), List.of());
        var best = position(false);
        // 接近展示上限时只评估一次紧凑排版，仍有碰撞就直接分道。
        // Near the display cap, evaluate the compact layout once and reserve lanes on conflict.
        int trials = 0, limit = visible.size() <= 64 ? 16 : visible.size() <= 128 ? 4 : 0;
        // 保留有限的同级换位。复杂图优先确保连线不碰物品、图标或无关线路。
        // Bound sibling swaps and prefer clear nodes, icons and junctions over shorter routes.
        for (var siblings : inputs.values()) {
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
        if (limit != 0 && (best.score().obstructed() || best.score().missingLabels > 0)) {
            var wider = position(true);
            if (wider.score().compareTo(best.score()) < 0) best = wider;
        }
        var result = best.score().obstructed() ? separateLanes() : best.result();
        // 几何快照与连接一起恢复。最后一次试排未必入选。
        // Restore coordinates and links together. The last trial need not be the best one.
        for (var node : result.nodes()) if (node.size() == Node.ITEM) {
            var cell = visible.get(node.id());
            cell.x = node.x(); cell.y = node.y();
            cell.stationX = cell.x - stepOffset(cell); cell.stationY = cell.y + (Node.ITEM - Node.STATION) / 2;
        }
        return result;
    }

    private record Trial(Result result, SceneScore score) {}

    private Trial position(boolean wider) {
        int x = 0;
        for (var column : columns) {
            int gap = 50;
            for (var cell : column) {
                cell.x = x;
                for (var side : outputs.get(cell)) side.x = x;
                gap = Math.max(gap, gaps.getOrDefault(cell, 0));
                if (!collapsed.contains(cell.id) && cell.hasStation()) gap = Math.max(gap, outputs.get(cell).isEmpty() ? 72 : 76);
                else if (inputs.get(cell).size() > 1 || !outputs.get(cell).isEmpty()) gap = Math.max(gap, 60);
            }
            x -= wider ? gap + 20 : gap;
        }
        var seen = new HashSet<Cell>();
        int[] next = {0};
        for (var root : roots) place(root, seen, next);
        for (var column : columns) pack(column);
        for (int pass = 0; pass < 2; pass++) for (var entry : inputs.entrySet()) {
            var cell = entry.getKey();
            var consumers = destinations.getOrDefault(cell, List.of());
            if (consumers.size() > 1) move(cell, median(consumers));
            var children = entry.getValue();
            if (children.size() > 1) move(cell, median(children));
            else if (children.size() == 1) {
                var child = children.getFirst();
                if (!child.primary.isEmpty() || destinations.get(child).size() > 1 || !move(child, cell.y))
                    move(cell, child.y);
            }
        }
        var result = connect(Map.of(), wider);
        return new Trial(result, score(PlanGraphRouting.score(result.nodes(), result.connections()),
                amounts.size() - result.labels().size()));
    }

    // 仅在加宽后仍有碰撞时退回分道图。每个消费者一条竖线，分流的额外横线放在来源下方。
    // If widening still leaves a conflict, reserve one vertical lane per consumer and extra rows below branching sources.
    private Result separateLanes() {
        int y = 0;
        for (var cell : inputs.keySet().stream().sorted(Comparator.comparingInt(c -> c.y)).toList()) {
            y = reserveRows(cell, y);
            for (var side : outputs.get(cell)) y = reserveRows(side, y);
        }
        var lanes = new HashMap<String, Integer>();
        int x = 0;
        int reserve = widths.values().stream().mapToInt(Integer::intValue).max().orElse(0);
        for (var column : columns) {
            int lane = x - 36;
            for (var cell : column) {
                cell.x = x;
                for (var side : outputs.get(cell)) side.x = x;
                if (!inputs.get(cell).isEmpty()) {
                    lanes.put(inlet(cell), lane);
                    lane -= PlanGraphRouting.LANE;
                }
            }
            x = lane - Node.ITEM - PlanGraphRouting.LANE - reserve;
        }
        return connect(lanes, false);
    }

    private int reserveRows(Cell cell, int top) {
        cell.y = top;
        return top + ROW + Math.max(0, destinations.getOrDefault(cell, List.of()).size() - 1) * branchSpacing();
    }

    private int branchSpacing() {
        return amounts.isEmpty() ? PlanGraphRouting.LANE : PlanGraphRouting.Mark.HEIGHT + 6;
    }

    private String inlet(Cell cell) {
        return cell.hasStation() || !outputs.get(cell).isEmpty() ? cell.stepId() : cell.id;
    }

    private Result connect(Map<String, Integer> lanes, boolean wider) {
        var nodes = new ArrayList<Node>();
        var edges = new ArrayList<Edge>();
        for (var cell : visible.values()) {
            nodes.add(new Node(cell.id, cell.x, cell.y));
            if (!cell.primary.isEmpty() || collapsed.contains(cell.id)) continue;
            String inlet = inlet(cell);
            // 先汇流再加工，最后从同一出口分出成品与返还物。无图标的多产出也保留汇合点。
            // Join inputs before processing, then split results from one port, even for a step without an icon.
            if (!inlet.equals(cell.id)) {
                int size = cell.hasStation() ? Node.STATION : Node.JUNCTION;
                nodes.add(new Node(inlet, cell.x - stepOffset(cell), cell.y + Node.ITEM / 2 - size / 2, size));
                edges.add(new Edge(inlet, cell.id));
                for (var side : outputs.get(cell)) edges.add(new Edge(inlet, side.id));
            }
            for (var child : inputs.get(cell)) edges.add(new Edge(child.id, inlet));
        }
        List<Link> links;
        if (!lanes.isEmpty()) links = PlanGraphRouting.reserved(nodes, edges, lanes, branchSpacing());
        else if (wider && !amounts.isEmpty()) links = PlanGraphRouting.route(nodes, edges, amounts.keySet());
        else links = PlanGraphRouting.route(nodes, edges);
        var labels = new ArrayList<Label>();
        var placed = new ArrayList<PlanGraphRouting.Mark>();
        for (int i = 0; i < edges.size(); i++) {
            var count = amounts.get(edges.get(i));
            if (count == null) continue;
            var link = links.get(i);
            var mark = PlanGraphRouting.placeLabel(nodes, links, link, placed, widths.get(count));
            if (mark == null) continue;
            placed.add(mark);
            labels.add(new Label(link, count, mark.x(), mark.y()));
        }
        return new Result(List.copyOf(visible.values()), links, List.copyOf(nodes), List.copyOf(labels));
    }

    private static int stepOffset(Cell cell) {
        if (!cell.hasStation()) return 12;
        return cell.secondary.isEmpty() ? 26 : 29;
    }

    private void place(Cell cell, Set<Cell> seen, int[] next) {
        if (!seen.add(cell)) return;
        var children = inputs.get(cell);
        for (var child : children) place(primary(child), seen, next);
        setRow(cell, children.isEmpty() ? next[0] : median(children));
        if (children.isEmpty()) next[0] += ROW * (1 + outputs.get(cell).size());
    }

    private static int median(List<Cell> cells) {
        var ys = cells.stream().mapToInt(c -> c.y).sorted().toArray();
        return (ys[(ys.length - 1) / 2] + ys[ys.length / 2]) / 2;
    }

    // 多产物整组挪动，避免无关物品插在成品和副产物之间。
    // Keep outputs together so an unrelated item cannot split a product from its byproduct.
    private void setRow(Cell cell, int y) {
        cell.y = y;
        for (var side : outputs.get(cell)) {
            y += ROW;
            side.y = y;
        }
    }

    private void pack(List<Cell> column) {
        if (column.isEmpty()) return;
        column.sort(Comparator.<Cell>comparingInt(c -> c.y).thenComparing(c -> c.id));
        int next = column.getFirst().y, shift = 0;
        for (var cell : column) {
            int top = Math.max(next, cell.y);
            shift += top - cell.y;
            setRow(cell, top);
            next = top + ROW * (1 + outputs.get(cell).size());
        }
        for (var cell : column) setRow(cell, cell.y - shift / column.size());
    }

    private boolean move(Cell cell, int y) {
        for (var other : columns.get(cell.depth)) if (cell != other
                && other.y < y + ROW * (outputs.get(cell).size() + 1)
                && y < other.y + ROW * (outputs.get(other).size() + 1)) return false;
        setRow(cell, y);
        return true;
    }

    private SceneScore score(PlanGraphRouting.Score route, int missingLabels) {
        long chain = 0;
        for (var entry : inputs.entrySet()) if (entry.getValue().size() == 1) {
            var child = entry.getValue().getFirst();
            if (destinations.get(child).size() == 1) chain += Math.abs(child.y - entry.getKey().y) * 2L;
        }
        return new SceneScore(route.hits(), route.overlaps(), route.contacts(), missingLabels,
                route.outside() * 160L + route.length() + route.bends() * 12L + route.crossings() * 8L + chain);
    }

    private record SceneScore(int hits, int overlaps, int contacts, int missingLabels, long cost) implements Comparable<SceneScore> {
        boolean obstructed() { return hits != 0 || overlaps != 0 || contacts != 0; }
        @Override public int compareTo(SceneScore other) {
            int value = Integer.compare(hits, other.hits);
            if (value == 0) value = Integer.compare(overlaps, other.overlaps);
            if (value == 0) value = Integer.compare(contacts, other.contacts);
            if (value == 0) value = Integer.compare(missingLabels, other.missingLabels);
            return value == 0 ? Long.compare(cost, other.cost) : value;
        }
    }
}
