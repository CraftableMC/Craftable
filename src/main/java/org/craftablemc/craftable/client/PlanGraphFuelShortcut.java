package org.craftablemc.craftable.client;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.annotation.Nullable;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import org.craftablemc.craftable.client.PlanGraphProjection.Cell;
import org.craftablemc.craftable.client.PlanGraphRouting.Link;
import org.craftablemc.craftable.client.PlanGraphRouting.Node;
import org.craftablemc.craftable.workstation.WorkstationCapability;

/** 快捷入口绑定燃料边的接收端，供给物品本身仍用于查做法。公共干线不猜目标。
 * A shortcut edits the receiver of a fuel edge. Leave the item selectable and never guess on a shared trunk. */
final class PlanGraphFuelShortcut {
    private record Branch(Link link, Cell step, Node source) {}
    private final List<Branch> branches = new ArrayList<>();
    @Nullable private Branch current;
    @Nullable private ScreenRectangle bounds;

    static boolean accepts(Cell cell) {
        return cell.step != null && cell.step.requiresFuel() && cell.station != WorkstationCapability.BREWING_STAND
                && cell.recipes.size() == 1 && !cell.paths.isEmpty();
    }

    void layout(List<Link> links, Map<String, Cell> cells, Map<String, Node> positions) {
        clear();
        branches.clear();
        for (var link : links) {
            Node target = positions.get(link.target());
            if (target.kind() != Node.Kind.STATION) continue;
            var step = cells.get(target.id().substring(1));
            if (accepts(step) && step.incoming.getOrDefault(link.source(), List.of()).stream()
                    .anyMatch(PlanGraphProjection.Use::fuel))
                branches.add(new Branch(link, step, positions.get(link.source())));
        }
    }

    @Nullable Cell receiver(Cell source) {
        Cell result = null;
        for (var b : branches) if (b.source.id().equals(source.id)) {
            if (result != null && result != b.step) return null;
            result = b.step;
        }
        return result;
    }

    @Nullable ScreenRectangle bounds() { return bounds; }
    @Nullable Cell hit(double x, double y) {
        return current != null && bounds != null && x >= bounds.left() && x < bounds.right()
                && y >= bounds.top() && y < bounds.bottom() ? current.step : null;
    }

    void clear() { current = null; bounds = null; }

    void point(PlanGraphViewport viewport, List<Node> nodes, @Nullable Node pointed, int mx, int my,
            int left, int top, int right, int bottom) {
        if (hit(mx, my) != null && pointed == null) return;
        clear();
        double x = viewport.worldX(mx), y = viewport.worldY(my);
        double pad = 3.5 / viewport.scale();
        for (var b : branches) {
            if (pointed != null ? pointed != b.source : !near(b.link, x, y, pad)) continue;
            if (current != null && current.step != b.step) { clear(); return; }
            current = b;
        }
        if (current == null) return;
        var source = current.source;
        int px = pointed == null ? mx - 7 : (int) Math.ceil(viewport.screenX(source.x() + source.size()));
        int py = pointed == null ? my - 7 : (int) Math.round(viewport.screenY(source.y() + source.size() / 2.0)) - 7;
        // 命中区保持屏幕像素大小，不能挤占其他节点。太密时仍可在工作站上按 F。
        // Keep a screen-sized target off other nodes. F on the station also works in dense graphs.
        for (int dy : new int[] {0, -12, 12}) {
            var box = new ScreenRectangle(px, py + dy, 14, 14);
            if (box.left() < left || box.right() > right || box.top() < top || box.bottom() > bottom) continue;
            boolean free = true;
            for (var node : nodes) if (node.kind() != Node.Kind.JUNCTION
                    && box.right() > viewport.screenX(node.x()) && box.left() < viewport.screenX(node.x() + node.size())
                    && box.bottom() > viewport.screenY(node.y()) && box.top() < viewport.screenY(node.y() + node.size())) {
                free = false;
                break;
            }
            if (free) { bounds = box; return; }
        }
        clear();
    }

    private static boolean near(Link link, double x, double y, double pad) {
        for (var s : link.strokes()) if (x >= Math.min(s.x1(), s.x2()) - pad && x <= Math.max(s.x1(), s.x2()) + pad
                && y >= Math.min(s.y1(), s.y2()) - pad && y <= Math.max(s.y1(), s.y2()) + pad) return true;
        return false;
    }
}
