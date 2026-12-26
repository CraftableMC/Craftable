package org.craftablemc.craftable.client;

import static org.craftablemc.craftable.client.GraphStationScenario.id;
import static org.craftablemc.craftable.client.GraphSummaryScenario.capture;
import static org.craftablemc.craftable.client.PlanningClientFixture.field;
import static org.craftablemc.craftable.client.PlanningClientFixture.require;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.world.item.Items;
import org.craftablemc.craftable.client.PlanGraphProjection.Cell;
import org.craftablemc.craftable.planner.PlanView;
import org.lwjgl.glfw.GLFW;

/** 在同一份栅栏预览上改变取景。只替换修饰键的读数，仍走详情的输入分派和实际绘制。
 * Reframe one fence preview. Substitute only modifier readings and exercise the review's own input and rendering. */
final class GraphViewportScenario {
    static void verify(Minecraft mc, PlanView fence) throws Exception {
        var screen = GraphSummaryScenario.review(mc, id("oak_fence"));
        GraphSummaryScenario.project(screen, fence);
        screen.init(mc, mc.screen.width, mc.screen.height);
        var graph = (PlanGraphWidget) field(screen, "graph");
        var alt = new AtomicBoolean();
        screen.graphModifiers(() -> true, alt::get);
        var boards = graph.items().stream().filter(c -> c.icon().is(Items.OAK_PLANKS)).findFirst().orElseThrow();
        var target = graph.items().stream().filter(Cell::root).findFirst().orElseThrow();
        var routes = graph.connections();
        var geometry = graph.routingNodes();
        var labels = graph.labels();
        int x = graph.x(target), y = graph.y(target);
        require(graph.scale() == 1, "A new review inherited an earlier zoom level");
        capture(mc, screen, "graph-zoom-100", -1, -1);

        // 非整数的鼠标位置可以暴露每次缩放都舍入平移量造成的累积偏移。
        // A fractional pointer exposes drift from rounding the pan offset on every wheel event.
        double mx = (graph.items().stream().mapToInt(graph::x).min().orElseThrow() + x) / 2.0 + 13.25;
        double my = y + 12.75;
        double wx = graph.worldX(mx), wy = graph.worldY(my);
        for (int percent : new int[]{75, 50, 75, 100, 125, 150}) {
            double scale = percent / 100.0;
            boolean zoomingIn = scale > graph.scale();
            require(screen.mouseScrolled(mx, my, 0, zoomingIn ? 1 : -1) && graph.scale() == scale,
                    "Ctrl-wheel missed " + percent + "%");
            require(Math.abs(graph.worldX(mx) - wx) < 1e-6 && Math.abs(graph.worldY(my) - wy) < 1e-6,
                    "The point under the pointer drifted at " + percent + "%");
            for (var n : geometry) {
                require(Math.abs(graph.worldX(graph.x(n.id())) - n.x()) * scale < 1
                                && Math.abs(graph.worldY(graph.y(n.id())) - n.y()) * scale < 1,
                        "Screen coordinates missed " + n.id() + " at " + percent + "%");
            }
            if (percent == 100) require(graph.x(target) == x && graph.y(target) == y, "Round trip moved the fence");
            if (!zoomingIn || percent > 100)
                capture(mc, screen, "graph-zoom-" + percent, -1, -1);
            if (percent == 50 || percent == 150) {
                screen.mouseScrolled(mx, my, 0, zoomingIn ? 1 : -1);
                require(graph.scale() == scale, "Scrolled past the last zoom level");
                alt.set(true);
                capture(mc, screen, "graph-zoom-" + percent + "-alt", -1, -1);
                verifyAll(mc, graph, boards, target);
                alt.set(false);
            }
        }
        var hint = capture(mc, screen, "graph-zoom-150-boards", graph.x(boards) + 30, graph.y(boards) + 30);
        require(hint.contains(Items.OAK_PLANKS.getDescription().getString()) && graph.visibleLabels().size() == 2
                        && graph.visibleLabels().stream().allMatch(l -> l.link().source().equals(boards.id)),
                "Releasing Alt failed to return to the magnified plank under the cursor: " + hint);
        reset(screen);
        alt.set(true);
        capture(mc, screen, "graph-zoom-100-alt", -1, -1);
        verifyAll(mc, graph, boards, target);
        alt.set(false);
        capture(mc, screen, "graph-zoom-released", -1, -1);
        require(graph.visibleLabels().isEmpty(), "All branch amounts stuck after Alt release");

        for (int i = 0; i < 32; i++) {
            screen.mouseScrolled(mx, my, 0, 1);
            screen.mouseScrolled(mx, my, 0, -1);
        }
        fixedControls(screen, graph);
        require(graph.x(target) == x && graph.y(target) == y && graph.scale() == 1,
                "Zoom cycles or covered controls displaced the graph");
        dragToEdges(graph, target, mx, my);
        screen.graphModifiers(() -> false, alt::get);
        screen.keyPressed(GLFW.GLFW_KEY_0, 0, 0);
        require(graph.scale() == 1.25, "A bare 0 reset the camera without Ctrl");
        reset(screen);
        require(graph.x(target) == x && graph.y(target) == y && graph.scale() == 1,
                "Ctrl+0 failed to restore the opening view after panning");
        require(geometry == graph.routingNodes() && routes == graph.connections() && labels == graph.labels()
                        && field(screen, "displayedView") == fence,
                "Viewport input rebuilt the plan, node positions, routes or label slots");
        foldAndResize(mc, screen, graph, target);
        // 平移到旧图最右侧，切换成只有目标的说明图，旧路径已经不能用来定位。
        // At the right edge, a root-only sketch has lost the original editing path and its horizontal extent.
        graph.editing(boards.paths.getFirst());
        graph.mouseDragged(80, 80, 0, -10000, 0);
        var root = new PlanView.Node("0", List.of(target.icon()), List.of(), List.of(), true, false, "",
                net.minecraft.world.item.ItemStack.EMPTY, 0);
        graph.show(new PlanView(org.craftablemc.craftable.api.CraftingResultCode.MISSING_INGREDIENTS, true, false, 0,
                List.of(root), List.of(), List.of(), List.of(), List.of(), List.of(), List.of()));
        var only = graph.items().getFirst();
        require(graph.scale() == .75 && graph.isMouseOver(graph.x(only) + 9, graph.y(only) + 9),
                "A shortened route left its only node outside the old viewport");
        System.out.println("GRAPH_VIEWPORT PASS zoom/anchor, Ctrl+0, Alt/release, controls, pan bounds, fold/resize");
    }

    private static void verifyAll(Minecraft mc, PlanGraphWidget graph, Cell boards, Cell target) {
        var visible = graph.visibleLabels();
        require(visible.size() == graph.labels().size() && graph.labels().stream().allMatch(mark ->
                        visible.stream().anyMatch(l -> l.link() == mark.link() && l.count() == mark.count())),
                "The open fence graph has room for every assigned branch: " + visible);
        require(visible.stream().filter(l -> l.link().source().equals(boards.id)).map(PlanGraphLayout.Label::count)
                        .sorted().toList().equals(List.of(2, 4))
                        && visible.stream().anyMatch(l -> l.link().target().equals(target.stepId())
                                && !l.link().source().equals(boards.id) && l.count() == 2),
                "Alt omitted or duplicated a branch of the shared plank batch: " + visible);
        for (var a : visible) for (var b : visible) if (a != b) {
            require(a.y() + PlanGraphRouting.Mark.HEIGHT <= b.y() || b.y() + PlanGraphRouting.Mark.HEIGHT <= a.y()
                            || a.x() + mc.font.width(Integer.toString(a.count())) + 1 <= b.x()
                            || b.x() + mc.font.width(Integer.toString(b.count())) + 1 <= a.x(),
                    "Alt placed simultaneous quantities in the same space: " + a + " / " + b);
        }
    }

    private static void fixedControls(CraftingPlanOverlay screen, PlanGraphWidget graph) throws Exception {
        screen.stationBar().show(WorkstationIcon.ICONS);
        require(screen.stationBar().over(28, 24), "No station at the interception point");
        screen.mouseScrolled(28, 24, 0, 1);
        require(graph.scale() == 1, "Station strip leaked Ctrl-wheel into the canvas");
        screen.mouseScrolled(20, screen.height - 44, 0, 1);
        require(graph.scale() == 1, "Material summary leaked Ctrl-wheel into the canvas");
        for (String name : List.of("refresh", "slider", "create")) {
            var button = (AbstractWidget) field(screen, name);
            screen.mouseScrolled(button.getX() + 6, button.getY() + 6, 0, 1);
            require(graph.scale() == 1, "Fixed UI leaked Ctrl-wheel into the canvas near " + name);
        }
    }

    private static void dragToEdges(PlanGraphWidget graph, Cell target, double mx, double my) {
        graph.zoomAt(mx, my, 1);
        for (int sign : new int[]{-1, 1}) {
            graph.mouseDragged(mx, my, 0, sign * 10000, sign * 10000);
            int x = graph.x(target), y = graph.y(target);
            graph.mouseDragged(mx, my, 0, sign * 10000, sign * 10000);
            require(graph.x(target) == x && graph.y(target) == y, "Graph has no pan limit");
            graph.mouseDragged(mx, my, 0, -sign * 12, -sign * 12);
            require(graph.x(target) == x - sign * 12 && graph.y(target) == y - sign * 12,
                    "Dragging back from the edge stuck or applied zoom to the mouse delta");
        }
    }

    private static void foldAndResize(Minecraft mc, CraftingPlanOverlay screen, PlanGraphWidget graph, Cell target)
            throws Exception {
        // 从缩小后的工作台折叠，改变窗口后用键盘展开。两次操作都必须落在同一件产物上。
        // Fold through the scaled table and reopen from the keyboard after a resize. Both must target the same item.
        graph.zoomAt(graph.x(target), graph.y(target), -1);
        int x = graph.x(target), y = graph.y(target);
        require(screen.mouseClicked(graph.x(target.stepId()) + 6, graph.y(target.stepId()) + 6, 1)
                        && graph.items().size() == 1 && graph.x(target) == x && graph.y(target) == y,
                "Scaled station hit missed the fence or shifted the folded node");
        screen.resize(mc, 320, 240);
        graph = (PlanGraphWidget) field(screen, "graph");
        require(graph.scale() == .75 && graph.items().size() == 1 && graph.isFocused()
                        && screen.keyPressed(GLFW.GLFW_KEY_SPACE, 0, 0) && graph.items().size() > 1,
                "Resize discarded zoom, focus or the folded production step");
        require(screen.keyPressed(GLFW.GLFW_KEY_DOWN, 0, 0)
                        && Math.abs(graph.x(target.stepId()) + 6 - (graph.getX() + graph.getWidth() / 2)) <= 1
                        && Math.abs(graph.y(target.stepId()) + 6 - (graph.getY() + graph.getHeight() / 2)) <= 1,
                "Keyboard did not center the scaled station");
    }

    private static void reset(CraftingPlanOverlay screen) {
        require(screen.keyPressed(GLFW.GLFW_KEY_0, 0, GLFW.GLFW_MOD_CONTROL), "Ctrl+0 was ignored");
    }
}
