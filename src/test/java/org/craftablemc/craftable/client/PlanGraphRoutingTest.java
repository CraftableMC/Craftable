package org.craftablemc.craftable.client;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.craftablemc.craftable.client.PlanGraphLayout.Label;
import org.craftablemc.craftable.client.PlanGraphRouting.Mark;
import org.junit.jupiter.api.Test;

/**
 * 以历史反例和真实几何边界检查连线的可读性、拓扑及调用者数据所有权，不把“有图”误当成图正确。
 * Check routing readability, topology and caller ownership using historical counterexamples and real geometry, not merely graph existence.
 */
class PlanGraphRoutingTest {
    @Test void sameRowUsesOneStraightSegment() {
        var nodes = List.of(node("a", 0, 0), node("b", 64, 0));
        var links = PlanGraphRouting.route(nodes, List.of(edge("a", "b")));
        assertEquals(List.of(segment(13, 13, 77, 13)), links.getFirst().segments());
        assertEquals(links.getFirst().segments(), links.getFirst().strokes());
        var score = PlanGraphRouting.score(nodes, links);
        assertEquals(0, score.hits()); assertEquals(0, score.bends()); assertEquals(64, score.length());
    }

    @Test void sameTargetSharesABusWithoutFalseCrossings() {
        var nodes = List.of(node("a", 0, 0), node("b", 0, 40), node("c", 64, 20));
        var links = PlanGraphRouting.route(nodes, List.of(edge("a", "c"), edge("b", "c")));
        var score = PlanGraphRouting.score(nodes, links);
        assertEquals(0, score.hits()); assertEquals(0, score.overlaps()); assertEquals(0, score.contacts());
        assertEquals(0, score.crossings()); assertEquals(0, score.outside());
        links.forEach(link -> assertEquals(link.segments(), link.strokes(), "A true bus was cut"));
    }

    @Test void stationJoinsIngredientsBeforeSplittingTheResults() {
        // 同一次接水烘干只用一个工作站。输入先汇合，从另一侧分出海绵和水桶。
        // One drying step collects water. Join all inputs before the icon and fan out sponge and water after it.
        var furnace = new PlanGraphRouting.Node("furnace", 47, 41, PlanGraphRouting.Node.Kind.STATION);
        var nodes = List.of(node("wet", 0, 0), node("fuel", 0, 36), node("bucket", 0, 72),
                furnace, node("sponge", 76, 36), node("water", 76, 72));
        var edges = List.of(edge("wet", "furnace"), edge("fuel", "furnace"), edge("bucket", "furnace"),
                edge("furnace", "sponge"), edge("furnace", "water"));
        var links = PlanGraphRouting.route(nodes, edges);
        assertEquals(edges, links.stream().map(link -> edge(link.source(), link.target())).toList());
        for (var link : links) {
            boolean input = link.target().equals("furnace");
            var port = input ? link.segments().getLast() : link.segments().getFirst();
            assertEquals(49, port.y1());
            assertEquals(49, port.y2());
            assertEquals(input ? 45 : 64, input ? port.x2() : port.x1());
            for (var stroke : link.strokes()) {
                if (input) assertTrue(Math.max(stroke.x1(), stroke.x2()) + 1 < furnace.x());
                else assertTrue(Math.min(stroke.x1(), stroke.x2()) - 1 >= furnace.x() + furnace.size());
            }
        }
        var score = PlanGraphRouting.score(nodes, links);
        assertEquals(0, score.hits()); assertEquals(0, score.contacts()); assertEquals(0, score.outside());
    }

    @Test void sharedPlanksBranchBeforeOtherInputsJoinAtEachTable() {
        // 讲台链只有中间的木板批次共享。分流点挤到汇流线上会让三个来源像是供给了两张桌子。
        // In a lectern chain, only the middle batch is shared. A common vertical bus suggests all three feed both tables.
        var nodes = List.of(node("top", 0, 0), node("shared", 0, 36), node("bottom", 0, 72),
                new PlanGraphRouting.Node("slab", 46, 23, PlanGraphRouting.Node.Kind.STATION),
                new PlanGraphRouting.Node("shelf", 46, 59, PlanGraphRouting.Node.Kind.STATION));
        var links = PlanGraphRouting.route(nodes, List.of(edge("top", "slab"), edge("shared", "slab"),
                edge("shared", "shelf"), edge("bottom", "shelf")));
        int fork = links.get(1).segments().getFirst().x2();
        assertEquals(fork, links.get(2).segments().getFirst().x2());
        assertTrue(fork + 2 < links.getFirst().segments().getFirst().x2());
        assertTrue(fork + 2 < links.getLast().segments().getFirst().x2());
    }

    @Test void chestplateShowsBothBlockAndIngotRequirementsWithoutChangingTheRoute() {
        // 预计与实际的一批金锭都走这两段线。数字太宽放不下时，保持原来的线路和站位。
        // The estimated and actual ingot batches share this path. A wider amount cannot move the wire or the station.
        var table = new PlanGraphRouting.Node("table", 46, 5, PlanGraphRouting.Node.Kind.STATION);
        var nodes = List.of(node("block", -50, 0), node("ingots", 0, 0), table, node("chestplate", 72, 0));
        var edges = List.of(edge("block", "ingots"), edge("ingots", "table"), edge("table", "chestplate"));
        var links = PlanGraphRouting.route(nodes, edges);
        var slots = new PlanGraphRouting.LabelSlots(nodes, links);
        assertFalse(slots.positions(links.getFirst(), 7).isEmpty());
        var mark = slots.positions(links.get(1), 7).getFirst();
        assertTrue(mark.x() > 26 && mark.x() + mark.width() < table.x());
        assertTrue(mark.y() + PlanGraphRouting.Mark.HEIGHT < table.centerY() - 1);
        assertNull(firstMark(nodes, links, links.get(1), List.of(), 20),
                "A wide number cannot run into the item frame or station");
        assertEquals(0, PlanGraphRouting.score(nodes, links).bends());
    }

    @Test void sharedPlanksHaveIndependentQuantitiesAfterTheForkAndBeforeTheJoins() {
        // 木板给两个工作台各分一份，数字必须落在两条独占支线上，不能落在木板的共同出口或工作台的共同入口。
        // One plank batch supplies two tables. Each amount belongs between the common outlet and the consumer's join.
        var nodes = List.of(node("top", 0, 0), node("planks", 0, 36), node("bottom", 0, 72),
                new PlanGraphRouting.Node("first", 63, 23, PlanGraphRouting.Node.Kind.STATION),
                new PlanGraphRouting.Node("second", 63, 59, PlanGraphRouting.Node.Kind.STATION));
        var links = PlanGraphRouting.route(nodes, List.of(edge("top", "first"), edge("planks", "first"),
                edge("planks", "second"), edge("bottom", "second")));
        var marks = new ArrayList<PlanGraphRouting.Mark>();
        for (int index : new int[]{1, 2}) {
            var branch = links.get(index);
            var mark = firstMark(nodes, links, branch, marks, 7);
            assertNotNull(mark);
            int fork = branch.segments().getFirst().x2();
            int join = links.get(index == 1 ? 0 : 3).segments().getFirst().x2();
            assertTrue(mark.x() >= fork + 3 && mark.x() + mark.width() <= join - 2);
            assertTrue(mark.y() + PlanGraphRouting.Mark.HEIGHT < branch.segments().getLast().y2() - 1);
            marks.add(mark);
        }
        assertTrue(marks.getFirst().y() + PlanGraphRouting.Mark.HEIGHT < marks.getLast().y());
    }

    @Test void labelRejectsSharedTrunksAndKeepsCrossingGapsClear() {
        var nodes = List.of(node("a", 0, 0), node("b", 100, 0));
        var wire = link("a", "b", segment(13, 13, 113, 13));
        var trunk = link("a", "c", segment(13, 13, 80, 13));
        var crossing = link("d", "e", segment(58, -30, 58, 40));
        var links = List.of(wire, trunk, crossing);
        assertNull(firstMark(nodes, links, trunk, List.of(), 7));
        var mark = firstMark(nodes, links, wire, List.of(), 7);
        assertNotNull(mark);
        assertTrue(mark.x() >= 83 && mark.x() + mark.width() < 100);
        var options = PlanGraphRouting.labelPositions(nodes, List.of(wire, crossing), wire, List.of(), 13);
        assertFalse(options.isEmpty());
        for (var clear : options)
            assertTrue(clear.x() >= 61 || clear.x() + clear.width() <= 56, "Alt fallback reached a crossing gap");
        var below = firstMark(nodes, links, wire, List.of(mark), 7);
        assertNotNull(below);
        assertTrue(below.y() > 14, "A previous number already occupies the upper span");
    }

    @Test void fenceQuantitiesFitOnThePrivateSpansOfTheCompactChain() {
        // 木板直接做栅栏的那条线跨过木棍，不能把 4 标在去木棍的共同出口或最终汇流处。
        // Four planks bypass the sticks. Keep that count off the common outlet and the final shared inlet.
        var table = new PlanGraphRouting.Node("table", 96, 5, PlanGraphRouting.Node.Kind.STATION);
        var nodes = List.of(node("planks", 0, 0), node("sticks", 50, 0), table, node("fence", 122, 0));
        var links = PlanGraphRouting.route(nodes, List.of(edge("planks", "sticks"), edge("planks", "table"),
                edge("sticks", "table"), edge("table", "fence")));
        var fork = links.get(1).segments().getFirst().x2();
        var join = links.get(1).segments().getLast().x1();
        var sticks = firstMark(nodes, links, links.getFirst(), List.of(), 7);
        var used = firstMark(nodes, links, links.get(2), List.of(), 7);
        assertNotNull(sticks);
        assertNotNull(used);
        assertTrue(sticks.x() > fork && sticks.x() + sticks.width() < 50);
        assertTrue(used.x() > 76 && used.x() + used.width() <= join - 2);
        var direct = firstMark(nodes, links, links.get(1), List.of(sticks, used), 7);
        assertNotNull(direct);
        assertTrue(direct.x() > fork && direct.x() + direct.width() < join);
        assertTrue(direct.y() + PlanGraphRouting.Mark.HEIGHT < 0 || direct.y() >= 26);
        assertEquals(0, PlanGraphRouting.score(nodes, links).hits());
    }

    @Test void noPrivateSpanLeavesAmountInTooltipWithoutAddingDetours() {
        // 两端横线都共用时，保留最短的分支，不为数字另绕一圈。
        // Both horizontal ends are shared. Keep the short branch instead of routing around a number.
        var nodes = List.of(node("planks", 0, 0), node("sticks", 0, 36),
                new PlanGraphRouting.Node("first", 83, 5, PlanGraphRouting.Node.Kind.STATION),
                new PlanGraphRouting.Node("second", 83, 41, PlanGraphRouting.Node.Kind.STATION));
        var edges = List.of(edge("planks", "second"), edge("sticks", "second"), edge("planks", "first"));
        var links = PlanGraphRouting.route(nodes, edges);
        var score = PlanGraphRouting.score(nodes, links);
        assertEquals(0, score.hits()); assertEquals(0, score.contacts()); assertEquals(0, score.overlaps());
        var branch = links.getFirst();
        assertEquals(3, branch.segments().size());
        assertNull(firstMark(nodes, links, branch, List.of(), 7));
    }

    @Test void altKeepsTheFocusedBranchWhenIndependentAmountsShareOneOpening() {
        // 两条线只能共用中间的窄缝。局部查看可以复用，全量查看必须给正在关注的分支让位。
        // Independent local amounts share the only opening. Under Alt, the focused branch must keep it.
        var nodes = List.of(node("above", 0, -18), node("below", 0, 35));
        var top = link("a", "b", segment(0, 13, 26, 13));
        var lower = segment(0, 29, 26, 29);
        var independent = link("c", "d", lower);
        var links = List.of(top, independent);
        var slots = new PlanGraphRouting.LabelSlots(nodes, links);
        var first = label(slots, top, 2);
        var second = label(slots, independent, 4);
        var scene = new PlanGraphLayout.Result(List.of(), links, nodes, List.of(first, second));
        assertEquals(List.of(first), scene.allLabels(List.of()));
        assertEquals(List.of(second), scene.allLabels(List.of(second)));
        assertEquals(List.of(first, second), scene.labels(), "Alt permanently hid a local amount");
        var folded = new PlanGraphLayout.Result(List.of(), List.of(top), nodes, List.of(first));
        assertEquals(List.of(first), folded.allLabels(List.of(second)), "Old focus restored a folded branch");
        for (var related : List.of(link("a", "d", lower), link("c", "b", lower))) {
            slots = new PlanGraphRouting.LabelSlots(nodes, List.of(top, related));
            assertFalse(slots.positions(top, 7).isEmpty());
            assertTrue(slots.positions(related, 7).isEmpty(), "Two simultaneous amounts would overlap");
        }
    }

    @Test void altTriesTheOtherSideOfTheWireWithoutMovingTheFocusedAmount() {
        // 上侧被遮住，第二条线首选的数字与第一条重合，但线下方仍有空位。
        // A frame forces both local amounts into the same gap, leaving room below the second wire.
        var nodes = List.of(node("above", 0, -18));
        var top = link("a", "b", segment(0, 13, 26, 13));
        var lower = link("c", "d", segment(0, 29, 26, 29));
        var links = List.of(top, lower);
        var slots = new PlanGraphRouting.LabelSlots(nodes, links);
        var first = label(slots, top, 2);
        var second = label(slots, lower, 4);
        var scene = new PlanGraphLayout.Result(List.of(), links, nodes, List.of(first, second));
        var all = scene.allLabels(List.of(first));
        assertEquals(2, all.size());
        assertEquals(first, all.getFirst());
        var moved = all.getLast();
        assertSame(lower, moved.link());
        assertEquals(4, moved.count());
        assertTrue(moved.y() > 30 && second.y() < 29 && second.positions().contains(moved.mark()));
    }

    @Test void crossingAnUnrelatedStationColumnLeavesItsWholeHitBoxClear() {
        var furnace = new PlanGraphRouting.Node("furnace", 46, 5, PlanGraphRouting.Node.Kind.STATION);
        var nodes = List.of(node("a", 0, 0), furnace, node("b", 136, 0));
        var links = PlanGraphRouting.route(nodes, List.of(edge("a", "b")));
        assertEquals(0, PlanGraphRouting.score(nodes, links).hits());
        for (var stroke : links.getFirst().strokes())
            assertTrue(Math.max(stroke.x1(), stroke.x2()) + 1 < 46 || Math.min(stroke.x1(), stroke.x2()) - 1 > 61
                    || Math.max(stroke.y1(), stroke.y2()) + 1 < 5 || Math.min(stroke.y1(), stroke.y2()) - 1 > 20);
    }

    @Test void reservedLanesSeparateDenseFanInAndFanOut() {
        // 每件原料同时分给三个加工步骤。退路也必须保持每步汇流、共享出口和独立交叉断口。
        // Every material feeds three steps. The fallback must preserve merges, forks and gaps at unrelated crossings.
        var nodes = new ArrayList<PlanGraphRouting.Node>();
        var edges = new ArrayList<PlanGraphRouting.Edge>();
        var lanes = new java.util.HashMap<String, Integer>();
        int row = 36 + 2 * PlanGraphRouting.LANE;
        for (int i = 0; i < 3; i++) {
            nodes.add(node("s" + i, 0, i * row));
            int y = 3 * row + i * 36;
            nodes.add(new PlanGraphRouting.Node("step" + i, 62, y + 5, PlanGraphRouting.Node.Kind.STATION));
            nodes.add(node("t" + i, 88, y));
            lanes.put("step" + i, 52 - i * 6);
            edges.add(edge("step" + i, "t" + i));
            for (int j = 0; j < 3; j++) edges.add(edge("s" + j, "step" + i));
        }
        var links = PlanGraphRouting.reserved(nodes, edges, lanes);
        var score = PlanGraphRouting.score(nodes, links);
        assertEquals(0, score.hits()); assertEquals(0, score.contacts()); assertEquals(0, score.overlaps());
        assertTrue(score.crossings() > 0 && links.stream().anyMatch(l -> l.strokes().size() > l.segments().size()));
        assertEquals(edges, links.stream().map(link -> edge(link.source(), link.target())).toList());
        assertOrthogonal(links);
        assertTrue(links.stream().anyMatch(link -> lanes.containsKey(link.target())
                && firstMark(nodes, links, link, List.of(), 13) == null),
                "Dense lanes must not be widened to fit every amount");
    }

    @Test void capturedRepeaterInputsHaveOneVisibleConsumerEntry() {
        // 保留历史 m4-sibling-repeater-real 采样，平移使方块位于首列、木棍位于首行；旧的逐边偏移端口使根节点出现两条入口线。
        // Preserve the historical m4-sibling-repeater-real capture, translated to block column zero/stick row zero;
        // old per-edge +/-6 target ports left both y=87 and y=93 horizontal strokes entering the root.
        var nodes = List.of(node("block", 0, 60), node("stick", 64, 0), node("two_dust", 64, 40),
                node("one_dust", 64, 80), node("torches", 128, 20), node("stone", 128, 93), node("repeater", 192, 80));
        var edges = List.of(edge("block", "two_dust"), edge("block", "one_dust"), edge("stick", "torches"),
                edge("two_dust", "torches"), edge("torches", "repeater"), edge("stone", "repeater"), edge("one_dust", "repeater"));
        var links = PlanGraphRouting.route(nodes, edges);
        var entries = new java.util.HashSet<Integer>();
        for (var link : links) if (link.target().equals("repeater")) {
            for (var s : link.segments())
                if (s.y1() == s.y2() && Math.min(s.x1(), s.x2()) <= 191 && Math.max(s.x1(), s.x2()) >= 191)
                    entries.add(s.y1());
            var last = link.segments().getLast();
            assertEquals(93, last.y1()); assertEquals(93, last.y2());
            assertTrue(last.x1() <= 191 && last.x2() == 205, "Root inputs do not share their final horizontal stroke");
        }
        assertEquals(java.util.Set.of(93), entries, "Same consumer has independently offset/double input lines");
        var score = PlanGraphRouting.score(nodes, links);
        assertEquals(0, score.hits()); assertEquals(0, score.overlaps()); assertEquals(0, score.contacts());
        assertEquals(edges, links.stream().map(link -> edge(link.source(), link.target())).toList());
        assertEndpoints(nodes, links);
    }

    @Test void sharedMaterialHasOneVisibleOutputPortAsWell() {
        var nodes = List.of(node("block", 0, 80), node("dust2", 64, 40), node("dust1", 64, 80),
                node("stick", 64, 0), node("torch", 128, 20), node("stone", 128, 100), node("root", 192, 80));
        var edges = List.of(edge("block", "dust2"), edge("block", "dust1"), edge("dust2", "torch"),
                edge("stick", "torch"), edge("torch", "root"), edge("stone", "root"), edge("dust1", "root"));
        var links = PlanGraphRouting.route(nodes, edges);
        var exits = new java.util.HashSet<Integer>();
        for (var link : links) if (link.source().equals("block")) for (var s : link.segments())
            if (s.y1() == s.y2() && Math.min(s.x1(), s.x2()) <= 27 && Math.max(s.x1(), s.x2()) >= 27)
                exits.add(s.y1());
        assertEquals(java.util.Set.of(93), exits, "Shared material has independently offset output ports");
        var score = PlanGraphRouting.score(nodes, links);
        assertEquals(0, score.hits()); assertEquals(0, score.overlaps()); assertEquals(0, score.contacts());
        assertEndpoints(nodes, links);
    }

    @Test void skippedColumnUsesALocalEmptyRowInsteadOfThePerimeter() {
        var nodes = List.of(node("a", 0, 40), node("obstacle", 64, 40), node("b", 192, 40));
        var links = PlanGraphRouting.route(nodes, List.of(edge("a", "b")));
        var score = PlanGraphRouting.score(nodes, links);
        assertEquals(0, score.hits()); assertEquals(0, score.outside());
        assertTrue(links.getFirst().segments().size() <= 5);
        assertTrue(score.length() <= 240, "One icon caused a whole-scene detour");
        assertOrthogonal(links);
    }

    @Test void consecutiveProductionEdgesMeetNormallyAtTheirSharedIcon() {
        var nodes = List.of(node("a", 0, 0), node("b", 64, 0), node("c", 128, 0));
        var links = PlanGraphRouting.route(nodes, List.of(edge("a", "b"), edge("b", "c")));
        var score = PlanGraphRouting.score(nodes, links);
        assertEquals(0, score.hits()); assertEquals(0, score.contacts()); assertEquals(0, score.crossings());
        assertEquals(0, score.bends()); assertEquals(0, score.outside());
        links.forEach(link -> assertEquals(link.segments(), link.strokes(), "A production-chain endpoint was cut"));
    }

    @Test void independentOpposingBusesDoNotBecomeOneWhiteConnection() {
        var nodes = List.of(node("a", 0, 0), node("b", 64, 80), node("c", 0, 80), node("d", 64, 0));
        var links = PlanGraphRouting.route(nodes, List.of(edge("a", "b"), edge("c", "d")));
        var score = PlanGraphRouting.score(nodes, links);
        assertEquals(0, score.hits()); assertEquals(0, score.overlaps()); assertEquals(0, score.contacts());
        assertEquals(0, score.outside());
        assertOrthogonal(links); assertEndpoints(nodes, links);
    }

    @Test void unavoidableCrossingHasAThreePixelOutlineSafeBreak() {
        var nodes = List.of(node("a", 0, 0), node("b", 192, 0), node("c", 64, -40), node("d", 128, 40));
        var links = PlanGraphRouting.route(nodes, List.of(edge("a", "b"), edge("c", "d")));
        var score = PlanGraphRouting.score(nodes, links);
        assertEquals(0, score.hits()); assertEquals(0, score.overlaps()); assertEquals(0, score.contacts());
        assertEquals(1, score.crossings()); assertEquals(0, score.outside());
        var crossing = links.stream().filter(link -> link.source().equals("c")).findFirst().orElseThrow();
        assertTrue(crossing.strokes().size() > crossing.segments().size());
        var vertical = crossing.segments().stream().filter(s -> s.x1() == s.x2() && Math.min(s.y1(), s.y2()) < 13
                && Math.max(s.y1(), s.y2()) > 13).findFirst().orElseThrow();
        assertTrue(crossing.strokes().stream().filter(s -> s.x1() == s.x2() && s.x1() == vertical.x1())
                .noneMatch(s -> Math.min(s.y1(), s.y2()) - 1 <= 13 && Math.max(s.y1(), s.y2()) + 1 >= 13),
                "The black outline can fill the crossing gap");
        assertEquals(crossing.segments().getFirst().x1(), 77);
        assertEndpoints(nodes, links);
    }

    @Test void scoringDistinguishesOverlapCornerContactAndProperCrossing() {
        var nodes = List.of(node("a", 0, 0), node("b", 192, 0), node("c", 64, -40), node("d", 128, 40));
        var horizontal = link("a", "b", segment(13, 13, 205, 13));
        var crossing = link("c", "d", segment(100, -27, 100, 53));
        var touching = link("c", "d", segment(100, -27, 100, 13));
        var overlapping = link("c", "d", segment(77, 13, 141, 13));
        assertEquals(1, PlanGraphRouting.score(nodes, List.of(horizontal, crossing)).crossings());
        assertEquals(1, PlanGraphRouting.score(nodes, List.of(horizontal, touching)).contacts());
        assertEquals(1, PlanGraphRouting.score(nodes, List.of(horizontal, overlapping)).overlaps());
        var shortCross = new PlanGraphRouting.Score(0, 0, 0, 1, 0, 2, 120);
        var outside = new PlanGraphRouting.Score(0, 0, 0, 0, 1, 4, 220);
        assertTrue(shortCross.compareTo(outside) < 0, "A distinguishable crossing should not force a perimeter route");
    }

    @Test void nearParallelCoresAndNearCornerCrossingsAreAmbiguousContacts() {
        var nodes = List.of(node("a", 0, 0), node("b", 192, 0), node("c", 64, 1), node("d", 256, 1));
        var a = new PlanGraphRouting.Link("a", "b", List.of(segment(13, 13, 38, 13), segment(38, 13, 38, -7),
                segment(38, -7, 180, -7), segment(180, -7, 180, 13), segment(180, 13, 205, 13)), List.of());
        var b = new PlanGraphRouting.Link("c", "d", List.of(segment(77, 14, 102, 14), segment(102, 14, 102, -8),
                segment(102, -8, 244, -8), segment(244, -8, 244, 14), segment(244, 14, 269, 14)), List.of());
        assertEquals(0, PlanGraphRouting.score(nodes, List.of(a, b)).hits());
        assertEquals(1, PlanGraphRouting.score(nodes, List.of(a, b)).contacts(), "Adjacent white pixels become a false bus");
        var horizontal = link("a", "b", segment(13, 13, 205, 13));
        var corner = link("c", "d", segment(100, -27, 100, 14));
        assertEquals(1, PlanGraphRouting.score(nodes, List.of(horizontal, corner)).contacts(), "A gap cannot safely end at a corner");
    }

    @Test void orderTopologyAndCallerListsRemainStable() {
        var nodes = new ArrayList<>(List.of(node("a", 0, 0), node("b", 64, 40), node("c", 128, 80)));
        var edges = new ArrayList<>(List.of(edge("a", "c"), edge("b", "c"), edge("a", "b")));
        var originalNodes = List.copyOf(nodes); var originalEdges = List.copyOf(edges);
        var first = PlanGraphRouting.route(nodes, edges);
        assertEquals(first, PlanGraphRouting.route(nodes, edges));
        assertEquals(edges, first.stream().map(link -> edge(link.source(), link.target())).toList());
        assertEquals(originalNodes, nodes); assertEquals(originalEdges, edges);
        var reversed = new ArrayList<>(edges); java.util.Collections.reverse(reversed);
        var reordered = PlanGraphRouting.route(nodes, reversed);
        for (var link : first) assertEquals(link, reordered.stream().filter(other -> other.source().equals(link.source())
                && other.target().equals(link.target())).findFirst().orElseThrow(), "Edge traversal changed routing geometry");
        assertThrows(UnsupportedOperationException.class, () -> first.clear());
        assertThrows(UnsupportedOperationException.class, () -> first.getFirst().segments().clear());
        assertThrows(UnsupportedOperationException.class, () -> first.getFirst().strokes().clear());
        assertEndpoints(nodes, first);
        assertEquals(1, PlanGraphRouting.score(List.of(node("a", 64, 0), node("b", 0, 0)),
                List.of(link("a", "b", segment(77, 13, 13, 13)))).hits());
        assertThrows(IllegalArgumentException.class, () -> PlanGraphRouting.route(nodes, List.of(edge("missing", "a"))));
    }

    @Test void boundedFullSizeSceneDoesNotExplode() {
        // 在声明的整图规模检查算法爆炸，不是运行环境的性能基准；端点和碰撞检查仍需全部成立。
        // Detect algorithmic explosion at the declared full-scene size, not host benchmarking; endpoint/collision invariants must still hold.
        var nodes = new ArrayList<PlanGraphRouting.Node>();
        var edges = new ArrayList<PlanGraphRouting.Edge>();
        for (int row = 0; row < 32; row++) for (int column = 0; column < 8; column++) {
            String id = row + ":" + column;
            nodes.add(node(id, column * 64, row * 40));
            if (column > 0) edges.add(edge(row + ":" + (column - 1), id));
        }
        assertTimeout(Duration.ofSeconds(3), () -> {
            var links = PlanGraphRouting.route(nodes, edges);
            assertEquals(224, links.size()); assertOrthogonal(links); assertEndpoints(nodes, links);
            var slots = new PlanGraphRouting.LabelSlots(nodes, links);
            var labels = new ArrayList<Label>();
            for (var link : links) {
                var positions = slots.positions(link, 13);
                assertFalse(positions.isEmpty(), "Missing two-digit amount on " + link);
                labels.add(new Label(link, 42, positions.getFirst(), positions));
            }
            var scene = new PlanGraphLayout.Result(List.of(), links, nodes, labels);
            assertEquals(labels, scene.allLabels(List.of()));
            assertEquals(labels.size(), scene.allLabels(List.of(labels.getLast())).size());
            var score = PlanGraphRouting.score(nodes, links);
            assertEquals(0, score.hits()); assertEquals(0, score.overlaps()); assertEquals(0, score.contacts());
            assertEquals(0, score.crossings()); assertEquals(0, score.outside()); assertEquals(0, score.bends());
        });
    }

    private static Label label(PlanGraphRouting.LabelSlots slots, PlanGraphRouting.Link link, int amount) {
        var positions = slots.positions(link, 7);
        return new Label(link, amount, positions.getFirst(), positions);
    }
    private static Mark firstMark(List<PlanGraphRouting.Node> nodes, List<PlanGraphRouting.Link> links,
            PlanGraphRouting.Link link, List<Mark> placed, int width) {
        var positions = PlanGraphRouting.labelPositions(nodes, links, link, placed, width);
        return positions.isEmpty() ? null : positions.getFirst();
    }
    private static PlanGraphRouting.Node node(String id, int x, int y) { return new PlanGraphRouting.Node(id, x, y); }
    private static PlanGraphRouting.Edge edge(String source, String target) { return new PlanGraphRouting.Edge(source, target); }
    private static PlanGraphRouting.Segment segment(int x1, int y1, int x2, int y2) { return new PlanGraphRouting.Segment(x1, y1, x2, y2); }
    private static PlanGraphRouting.Link link(String source, String target, PlanGraphRouting.Segment segment) {
        return new PlanGraphRouting.Link(source, target, List.of(segment), List.of(segment));
    }
    private static void assertOrthogonal(List<PlanGraphRouting.Link> links) {
        for (var link : links) for (var s : link.segments()) assertTrue(s.x1() == s.x2() || s.y1() == s.y2());
    }
    private static void assertEndpoints(List<PlanGraphRouting.Node> nodes, List<PlanGraphRouting.Link> links) {
        for (var link : links) {
            var source = nodes.stream().filter(n -> n.id().equals(link.source())).findFirst().orElseThrow();
            var target = nodes.stream().filter(n -> n.id().equals(link.target())).findFirst().orElseThrow();
            assertEquals(source.x() + 13, link.segments().getFirst().x1());
            assertEquals(source.y() + 13, link.segments().getFirst().y1());
            assertEquals(target.x() + 13, link.segments().getLast().x2());
            assertEquals(target.y() + 13, link.segments().getLast().y2());
        }
    }
}
