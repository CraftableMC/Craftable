package org.craftablemc.craftable.client;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** 中文：仅处理有界显示几何，输入节点/边身份由调用者提供，输出不推断配方、数量或生产关系。
 * 视觉去交叉与共享线段不能改变逻辑边；评分只决定绘制路线。
 * English: Bounded display geometry only; callers supply node/edge identities, and outputs infer no recipe, quantity or production relationship.
 * Visual crossing avoidance and shared strokes cannot change logical edges; scoring chooses only rendering routes. */
final class PlanGraphRouting {
    static final int LANE = 6;
    private static final int MAX_MARGIN = 8;
    private static final int MAX_CANDIDATES = 40;
    private static final int OVERLAP = 1, CONTACT = 2, CROSSING = 4;

    // 物品的端点藏在进度框内。工作站没有底板，线芯和 1px 描边都要停在图标之外。
    // Item endpoints sit under their frames. At a bare station, stop both the core and outline outside the icon.
    record Node(String id, int x, int y, Kind kind) {
        static final int ITEM = 26, STATION = 16, JUNCTION = 1;
        enum Kind {
            ITEM(Node.ITEM), STATION(Node.STATION), JUNCTION(Node.JUNCTION);

            final int size;
            Kind(int size) { this.size = size; }
        }
        Node(String id, int x, int y) { this(id, x, y, Kind.ITEM); }
        int size() { return kind.size; }
        int centerY() { return y + size() / 2; }
        int inlet() { return kind == Kind.STATION ? x - 2 : x + size() / 2; }
        int outlet() { return kind == Kind.STATION ? x + size() + 1 : x + size() / 2; }
    }
    record Edge(String source, String target) {}
    record Segment(int x1, int y1, int x2, int y2) {}
    record Mark(int x, int y, int width) {
        static final int HEIGHT = 10;

        boolean conflicts(Mark other) {
            return x < other.x + other.width + 2 && other.x < x + width + 2
                    && y < other.y + HEIGHT + 2 && other.y < y + HEIGHT + 2;
        }
    }
    private record Span(int start, int end) {}
    record Link(String source, String target, List<Segment> segments, List<Segment> strokes) {
        Link { segments = List.copyOf(segments); strokes = List.copyOf(strokes); }
    }
    record Score(int hits, int overlaps, int contacts, int crossings, int outside, int bends, long length)
            implements Comparable<Score> {
        @Override public int compareTo(Score other) {
            int result = Integer.compare(hits, other.hits);
            if (result == 0) result = Integer.compare(overlaps, other.overlaps);
            if (result == 0) result = Integer.compare(contacts, other.contacts);
            // 中文：清晰分隔的交叉比外围绕行更合适，避免短共享材料边绕整张图。
            // A visibly separated crossing is cheaper than a perimeter detour.
            // This avoids sending a short shared-material edge around the whole graph.
            if (result == 0) result = Long.compare(cost(), other.cost());
            if (result == 0) result = Integer.compare(outside, other.outside);
            if (result == 0) result = Integer.compare(crossings, other.crossings);
            if (result == 0) result = Integer.compare(bends, other.bends);
            if (result == 0) result = Long.compare(length, other.length);
            return result;
        }
        private long cost() { return length + bends * 12L + crossings * 8L + outside * 96L; }
        private boolean clear() { return hits == 0 && overlaps == 0 && contacts == 0; }
    }

    static List<Link> route(List<Node> nodes, List<Edge> edges) {
        var byId = index(nodes);
        var order = new ArrayList<Integer>();
        var incoming = new HashMap<String, Integer>();
        var outgoing = new HashMap<String, Integer>();
        for (int i = 0; i < edges.size(); i++) {
            var edge = edges.get(i);
            if (!byId.containsKey(edge.source) || !byId.containsKey(edge.target))
                throw new IllegalArgumentException("Missing display endpoint: " + edge);
            incoming.merge(edge.target, 1, Integer::sum);
            outgoing.merge(edge.source, 1, Integer::sum);
            order.add(i);
        }
        // 中文：先建立短局部总线，返回时仍保持调用者的边顺序。
        // Establish short, local buses first. Return the caller's edge order unchanged.
        order.sort(Comparator.<Integer>comparingInt(i -> Math.abs(byId.get(edges.get(i).target).x
                - byId.get(edges.get(i).source).x)).thenComparingInt(i -> byId.get(edges.get(i).target).y)
                .thenComparingInt(i -> byId.get(edges.get(i).source).y)
                .thenComparing(i -> edges.get(i).source).thenComparing(i -> edges.get(i).target));
        var placed = new ArrayList<Link>();
        var result = new Link[edges.size()];
        int top = nodes.stream().mapToInt(Node::y).min().orElse(0);
        int bottom = nodes.stream().mapToInt(n -> n.y + n.size()).max().orElse(0);
        for (int i : order) {
            var edge = edges.get(i);
            var source = byId.get(edge.source); var target = byId.get(edge.target);
            Link best = null; Score bestScore = null;
            // 一条无碰撞的直线不可能再缩短。常见的图标到产物段不用枚举绕路。
            // A clear straight line is already minimal. Avoid detour generation for the common station-to-item span.
            if (source.centerY() == target.centerY()) {
                var segment = List.of(new Segment(source.outlet(), source.centerY(), target.inlet(), target.centerY()));
                var straight = new Link(edge.source, edge.target, segment, segment);
                var cost = assess(nodes, byId, straight, placed, top, bottom);
                if (cost.clear() && cost.crossings == 0) {
                    result[i] = straight; placed.add(straight);
                    continue;
                }
            }
            // 候选线只在两个端口之间折返。密集画布上，每条边只筛一次可能相遇的物件和旧线。
            // Candidate bends stay between the ports. Filter potential obstacles once per edge on a dense canvas.
            int min = source.outlet() - 2, max = target.inlet() + 2;
            var obstacles = nodes.stream().filter(n -> n.x + n.size() > min && n.x <= max).toList();
            var neighbors = placed.stream().filter(w -> byId.get(w.source).outlet() <= max
                    && byId.get(w.target).inlet() >= min).toList();
            boolean fork = outgoing.get(edge.source) > 1, join = incoming.get(edge.target) > 1;
            for (var segments : candidates(source, target, obstacles, top, bottom, fork, join)) {
                var link = new Link(edge.source, edge.target, segments, segments);
                var candidateScore = assess(obstacles, byId, link, neighbors, top, bottom);
                if (bestScore == null || candidateScore.compareTo(bestScore) < 0) {
                    best = link; bestScore = candidateScore;
                    if (candidateScore.clear()
                            && candidateScore.crossings == 0 && candidateScore.outside == 0 && candidateScore.bends <= 2
                            && candidateScore.length == target.inlet() - source.outlet()
                                    + Math.abs(source.centerY() - target.centerY())) break;
                }
            }
            result[i] = best; placed.add(best);
        }
        return render(List.of(result));
    }

    // 极密图的退路只走一次，不枚举更多候选。各来源的第一条线水平引出，其余横线各占预留行。
    // Dense fallback is a single pass. Start at the source height, then use one reserved row per additional outlet.
    static List<Link> reserved(List<Node> nodes, List<Edge> edges, Map<String, Integer> lanes) {
        var byId = index(nodes);
        var branches = new HashMap<String, Integer>();
        var links = new ArrayList<Link>();
        for (var edge : edges) {
            var from = byId.get(edge.source);
            var to = byId.get(edge.target);
            int left = to.x - LANE, right = left, y = from.centerY();
            if (from.kind == Node.Kind.ITEM) {
                left = from.x + Node.ITEM + LANE;
                right = lanes.get(edge.target);
                int outlet = branches.merge(edge.source, 1, Integer::sum);
                if (outlet > 1) y += 18 + (outlet - 2) * LANE;
            }
            var path = simplify(dogleg(from.outlet(), from.centerY(), to.inlet(), to.centerY(), left, right, y));
            links.add(new Link(edge.source, edge.target, path, List.of()));
        }
        return render(links);
    }

    private static List<Link> render(List<Link> logical) {
        var rendered = new ArrayList<Link>();
        for (var link : logical) rendered.add(new Link(link.source, link.target, link.segments, strokes(link, logical)));
        return List.copyOf(rendered);
    }

    // 局部查看时只需同时容纳同一来源或同一步的用量。Alt 再从预留位置里消除跨分支的冲突。
    // Local labels need room only for one source or step. Alt resolves conflicts between branches using the saved positions.
    static final class LabelSlots {
        private final List<Node> nodes;
        private final List<Link> links;
        private final Map<String, List<Mark>> outgoing = new HashMap<>(), incoming = new HashMap<>();

        LabelSlots(List<Node> nodes, List<Link> links) {
            this.nodes = nodes;
            this.links = links;
        }

        List<Mark> positions(Link link, int width) {
            var from = outgoing.computeIfAbsent(link.source, ignored -> new ArrayList<>());
            var to = incoming.computeIfAbsent(link.target, ignored -> new ArrayList<>());
            var simultaneous = new ArrayList<>(from);
            simultaneous.addAll(to);
            var options = labelPositions(nodes, links, link, simultaneous, width);
            if (!options.isEmpty()) {
                from.add(options.getFirst());
                to.add(options.getFirst());
            }
            return options;
        }
    }

    // 在独占的一段横线上标用量。用未剪断的逻辑线扣除交叉和共享部分，数字不能盖住断口或跨到另一条支路。
    // Label only an exclusive horizontal span. Uncut geometry excludes crossings and shared trunks, including visible gaps.
    static List<Mark> labelPositions(List<Node> nodes, List<Link> links, Link link, List<Mark> placed, int width) {
        var cuts = new ArrayList<Span>();
        var options = new ArrayList<Mark>(6);
        for (int offset : new int[]{-Mark.HEIGHT - 2, 3}) {
            int widest = width - 1;
            Mark best = null;
            for (var base : link.segments) {
                if (vertical(base) || Math.abs(base.x2 - base.x1) < width + 5) continue;
                int y = base.y1 + offset;
                int top = Math.min(base.y1, y) - 2, bottom = Math.max(base.y1, y + Mark.HEIGHT - 1) + 2;
                int left = Math.min(base.x1, base.x2) + 3, right = Math.max(base.x1, base.x2) - 2;
                cuts.clear();
                for (var node : nodes) {
                    if (node.y - 3 > bottom || node.y + node.size() + 2 < top) continue;
                    // 折叠标记在物品框左边。当前线的终点有可见输入，不会折叠。
                    // The fold marker extends left of the frame. A visible input's destination cannot be folded.
                    int margin = node.kind == Node.Kind.ITEM && !node.id.equals(link.target) ? 8 : 3;
                    if (node.x - margin < right && node.x + node.size() + 3 > left)
                        cuts.add(new Span(node.x - margin, node.x + node.size() + 3));
                }
                for (var wire : links) for (var part : wire.segments) {
                    if ((wire == link && part == base) || !intersects(part, left - 3, top, right + 2, bottom)) continue;
                    cuts.add(new Span(Math.min(part.x1, part.x2) - 2, Math.max(part.x1, part.x2) + 3));
                }
                for (var mark : placed) if (mark.y <= bottom && mark.y + Mark.HEIGHT > top
                        && mark.x - 2 < right && mark.x + mark.width + 2 > left)
                    cuts.add(new Span(mark.x - 2, mark.x + mark.width + 2));
                // 区间扫描与线段的像素长度无关。实在放不下时仍可在悬停提示中查用量。
                // Scan intervals, never pixels. If neither side is clear the amount stays available in the tooltip.
                cuts.sort(Comparator.comparingInt(Span::start));
                cuts.add(new Span(right, right));
                for (var cut : cuts) {
                    int available = Math.min(right, cut.start) - left;
                    if (available > widest) {
                        widest = available;
                        best = new Mark(left + (available - width) / 2, y, width);
                    }
                    left = Math.max(left, cut.end);
                    if (left >= right) break;
                }
            }
            // 上下各保留最宽空段的中心和两端。常态首选位置不变，全量查看时无需再扫描连线。
            // Keep the center and ends of the widest span on each side. Local placement stays first, and Alt never scans wires.
            if (best == null) continue;
            options.add(best);
            int slack = widest - width;
            if (slack >= 2) options.add(new Mark(best.x - slack / 2, best.y, width));
            if (slack > 0) options.add(new Mark(best.x + slack - slack / 2, best.y, width));
        }
        return List.copyOf(options);
    }

    static Score score(List<Node> nodes, List<Link> links) {
        var byId = index(nodes);
        int top = nodes.stream().mapToInt(Node::y).min().orElse(0);
        int bottom = nodes.stream().mapToInt(n -> n.y + n.size()).max().orElse(0);
        int hits = 0, overlaps = 0, contacts = 0, crossings = 0, outside = 0, bends = 0;
        long length = 0;
        var previous = new ArrayList<Link>();
        for (var link : links) {
            var part = assess(nodes, byId, link, previous, top, bottom);
            hits += part.hits; overlaps += part.overlaps; contacts += part.contacts;
            crossings += part.crossings; outside += part.outside; bends += part.bends; length += part.length;
            previous.add(link);
        }
        return new Score(hits, overlaps, contacts, crossings, outside, bends, length);
    }

    private static Map<String, Node> index(List<Node> nodes) {
        var byId = new HashMap<String, Node>();
        for (var node : nodes) if (byId.put(node.id, node) != null)
            throw new IllegalArgumentException("Duplicate display node: " + node.id);
        return byId;
    }

    private static List<List<Segment>> candidates(Node source, Node target, List<Node> nodes, int top, int bottom,
            boolean sharedOutput, boolean sharedInput) {
        int x1 = source.outlet(), y1 = source.centerY(), x2 = target.inlet(), y2 = target.centerY();
        var result = new ArrayList<List<Segment>>();
        if (y1 == y2) add(result, List.of(new Segment(x1, y1, x2, y2)));
        // 汇流点靠近消费者，分流点靠近共享产物。短距离内只在两者之间的空白走线。
        // Join near the consumer and branch near a shared output. Keep bends inside the free span.
        int from = source.x + source.size(), to = target.x;
        int margin = Math.clamp((to - from) / 3, 3, MAX_MARGIN);
        int left = from + margin, right = to - margin;
        var bends = new LinkedHashSet<Integer>();
        if (sharedOutput) bends.add(left);
        bends.add(right); bends.add((from + to) / 2); bends.add(left);
        bends.add(to - 8); bends.add(from + 8);
        bends.add(to - 4); bends.add(from + 4);
        for (int x : bends) if (x > from + 1 && x < to - 2)
            add(result, List.of(new Segment(x1, y1, x, y1), new Segment(x, y1, x, y2), new Segment(x, y2, x2, y2)));
        var rows = new LinkedHashSet<Integer>();
        rows.add((y1 + y2) / 2); rows.add(y1 - 18); rows.add(y1 + 18); rows.add(y2 - 18); rows.add(y2 + 18);
        for (var node : nodes) { rows.add(node.y - 5); rows.add(node.y + node.size() + 5); }
        var local = rows.stream().filter(y -> y >= top - 8 && y <= bottom + 8)
                .sorted(Comparator.<Integer>comparingInt(y -> Math.abs(y - y1) + Math.abs(y - y2))
                        .thenComparingInt(y -> y)).limit(14).toList();
        for (int y : local) add(result, dogleg(x1, y1, x2, y2, left, right, y));
        // 中文：共享总线只有一个可见端口，避免同排需求重复进入消费者；独立边保留隐藏偏移以分隔反向总线，不合并无关横线。
        // A shared bus has one visible port, never a separate +/-6 entry per
        // edge (which made a same-row demand enter its consumer twice).
        // Keep hidden offsets for independent one-to-one edges: they separate
        // opposing buses without merging unrelated same-row horizontal lines.
        int[] starts = sharedOutput || source.kind != Node.Kind.ITEM ? new int[]{0} : new int[]{-6, 6};
        int[] ends = sharedInput || target.kind != Node.Kind.ITEM ? new int[]{0} : new int[]{-6, 6};
        for (int start : starts) for (int end : ends)
            for (int x : new int[]{right, left})
                if (x > from + 1 && x < to - 2)
                    add(result, List.of(new Segment(x1, y1, x1, y1 + start), new Segment(x1, y1 + start, x, y1 + start),
                            new Segment(x, y1 + start, x, y2 + end), new Segment(x, y2 + end, x2, y2 + end),
                            new Segment(x2, y2 + end, x2, y2)));
        // 中文：外围通道仅作最后候选，不因跨一列就绕行；不同通道可分隔无关共线连线。
        // Perimeter lanes are the final candidates, not the first response to
        // one skipped column. Distinct lanes can avoid unrelated collinear wires.
        for (int lane = 0; lane < 4; lane++) {
            int start = lane < 2 ? left : from + 5;
            int end = lane < 2 ? right : to - 5;
            add(result, dogleg(x1, y1, x2, y2, start, end, top - 16 - lane * 8));
            add(result, dogleg(x1, y1, x2, y2, start, end, bottom + 16 + lane * 8));
        }
        if (result.isEmpty()) add(result, List.of(new Segment(x1, y1, x2, y1), new Segment(x2, y1, x2, y2)));
        return result;
    }

    private static List<Segment> dogleg(int x1, int y1, int x2, int y2, int left, int right, int y) {
        return List.of(new Segment(x1, y1, left, y1), new Segment(left, y1, left, y),
                new Segment(left, y, right, y), new Segment(right, y, right, y2), new Segment(right, y2, x2, y2));
    }

    private static void add(List<List<Segment>> candidates, List<Segment> raw) {
        if (candidates.size() >= MAX_CANDIDATES) return;
        var path = simplify(raw);
        if (!candidates.contains(path)) candidates.add(path);
    }

    private static List<Segment> simplify(List<Segment> raw) {
        var segments = new ArrayList<Segment>();
        for (var segment : raw) {
            if (segment.x1 == segment.x2 && segment.y1 == segment.y2) continue;
            if (!segments.isEmpty()) {
                var last = segments.getLast();
                if (last.x2 == segment.x1 && last.y2 == segment.y1
                        && (last.x1 == last.x2 && segment.x1 == segment.x2
                        || last.y1 == last.y2 && segment.y1 == segment.y2)) {
                    segments.set(segments.size() - 1, new Segment(last.x1, last.y1, segment.x2, segment.y2));
                    continue;
                }
            }
            segments.add(segment);
        }
        return List.copyOf(segments);
    }

    private static Score assess(List<Node> nodes, Map<String, Node> byId, Link link, List<Link> previous, int top, int bottom) {
        int hits = 0, overlaps = 0, contacts = 0, crossings = 0, outside = 0;
        var source = byId.get(link.source); var target = byId.get(link.target);
        if (source == null || target == null || source.x >= target.x) hits++;
        for (var node : nodes) if (!node.id.equals(link.source) && !node.id.equals(link.target)) {
            for (var segment : link.segments) if (intersects(segment, node.x - 2, node.y - 2,
                    node.x + node.size() + 1, node.y + node.size() + 1)) {
                hits++; break;
            }
        }
        for (var other : previous) if (!shared(link, other)) {
            int relation = relation(link, other);
            if ((relation & OVERLAP) != 0) overlaps++;
            if ((relation & CONTACT) != 0) contacts++;
            if ((relation & CROSSING) != 0) crossings++;
        }
        long length = 0;
        for (var segment : link.segments) {
            if (segment.x1 != segment.x2 && segment.y1 != segment.y2) hits++;
            length += Math.abs((long) segment.x2 - segment.x1) + Math.abs((long) segment.y2 - segment.y1);
            if (Math.min(segment.y1, segment.y2) < top - 8 || Math.max(segment.y1, segment.y2) > bottom + 8) outside = 1;
        }
        return new Score(hits, overlaps, contacts, crossings, outside, Math.max(0, link.segments.size() - 1), length);
    }

    private static boolean shared(Link a, Link b) {
        // 中文：连续边也在同一生产图标相遇；从左到右路由时该共同端点是真实连接点。
        // Consecutive edges meet at the same production icon as well. With
        // left-to-right routing their common endpoint is a true junction.
        return a.source.equals(b.source) || a.target.equals(b.target)
                || a.source.equals(b.target) || a.target.equals(b.source);
    }

    private static int relation(Link a, Link b) {
        int relation = 0;
        for (var x : a.segments) for (var y : b.segments) {
            if (vertical(x) == vertical(y)) {
                int distance = Math.abs(vertical(x) ? x.x1 - y.x1 : x.y1 - y.y1);
                int start = Math.max(vertical(x) ? Math.min(x.y1, x.y2) : Math.min(x.x1, x.x2),
                        vertical(y) ? Math.min(y.y1, y.y2) : Math.min(y.x1, y.x2));
                int end = Math.min(vertical(x) ? Math.max(x.y1, x.y2) : Math.max(x.x1, x.x2),
                        vertical(y) ? Math.max(y.y1, y.y2) : Math.max(y.x1, y.x2));
                // 中文：不同中心线仍可能因 1px 描边相接，不能把相邻线芯误当作分离总线。
                // Distinct center lines can still touch after the one-pixel
                // outline. Do not accept two adjacent cores as a separated bus.
                if (distance > 0 && distance <= 2 && start < end) relation |= CONTACT;
            }
            if (!intersects(x, Math.min(y.x1, y.x2), Math.min(y.y1, y.y2), Math.max(y.x1, y.x2), Math.max(y.y1, y.y2))) continue;
            if (vertical(x) == vertical(y)) {
                int start = Math.max(vertical(x) ? Math.min(x.y1, x.y2) : Math.min(x.x1, x.x2),
                        vertical(y) ? Math.min(y.y1, y.y2) : Math.min(y.x1, y.x2));
                int end = Math.min(vertical(x) ? Math.max(x.y1, x.y2) : Math.max(x.x1, x.x2),
                        vertical(y) ? Math.max(y.y1, y.y2) : Math.max(y.x1, y.x2));
                relation |= start < end ? OVERLAP : CONTACT;
            } else {
                var v = vertical(x) ? x : y; var h = vertical(x) ? y : x;
                boolean interior = v.x1 > Math.min(h.x1, h.x2) + 2 && v.x1 < Math.max(h.x1, h.x2) - 2
                        && h.y1 > Math.min(v.y1, v.y2) + 2 && h.y1 < Math.max(v.y1, v.y2) - 2;
                relation |= interior ? CROSSING : CONTACT;
            }
        }
        return relation;
    }

    private static boolean vertical(Segment segment) { return segment.x1 == segment.x2; }
    private static boolean intersects(Segment s, int x1, int y1, int x2, int y2) {
        return Math.max(s.x1, s.x2) >= x1 && Math.min(s.x1, s.x2) <= x2
                && Math.max(s.y1, s.y2) >= y1 && Math.min(s.y1, s.y2) <= y2;
    }

    private static List<Segment> strokes(Link link, List<Link> links) {
        var strokes = new ArrayList<Segment>();
        for (var segment : link.segments) {
            var gaps = new java.util.TreeSet<Integer>();
            for (var other : links) if (other != link && !shared(link, other)) for (var crossed : other.segments) {
                if (!intersects(segment, Math.min(crossed.x1, crossed.x2), Math.min(crossed.y1, crossed.y2),
                        Math.max(crossed.x1, crossed.x2), Math.max(crossed.y1, crossed.y2))) continue;
                if (vertical(segment) && !vertical(crossed)) gaps.add(crossed.y1);
                // 中文：退化拐角/端点接触同样需要可见断口，黑色描边不能把它重新画成 T 形。
                // Degenerate corner/endpoint contacts also need a visible break;
                // they must not turn back into a T when drawing black outlines.
                else if (vertical(segment) == vertical(crossed)) {
                    int at = vertical(segment) ? crossed.y1 : crossed.x1;
                    int end = vertical(segment) ? crossed.y2 : crossed.x2;
                    int low = vertical(segment) ? Math.min(segment.y1, segment.y2) : Math.min(segment.x1, segment.x2);
                    int high = vertical(segment) ? Math.max(segment.y1, segment.y2) : Math.max(segment.x1, segment.x2);
                    if (Math.max(low, Math.min(at, end)) == Math.min(high, Math.max(at, end)))
                        gaps.add(Math.max(low, Math.min(at, end)));
                }
            }
            if (gaps.isEmpty()) { strokes.add(segment); continue; }
            int low = vertical(segment) ? Math.min(segment.y1, segment.y2) : Math.min(segment.x1, segment.x2);
            int high = vertical(segment) ? Math.max(segment.y1, segment.y2) : Math.max(segment.x1, segment.x2);
            int next = low;
            for (int gap : gaps) {
                // 中文：线芯省去 5px 后，两端各 1px 描边仍留 3px 间隙；两次绘制都必须使用这些断口。
                // Five omitted core pixels leave three pixels after the one-pixel
                // outline on each end. Rendering must use these for BOTH passes.
                if (next <= gap - 3) strokes.add(piece(segment, next, gap - 3));
                next = Math.max(next, gap + 3);
            }
            if (next <= high) strokes.add(piece(segment, next, high));
        }
        return List.copyOf(strokes);
    }

    private static Segment piece(Segment original, int low, int high) {
        return vertical(original) ? new Segment(original.x1, low, original.x1, high)
                : new Segment(low, original.y1, high, original.y1);
    }
}
