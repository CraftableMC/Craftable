package org.craftablemc.craftable.client;

import java.util.List;
import org.craftablemc.craftable.client.PlanGraphRouting.Link;
import org.craftablemc.craftable.client.PlanGraphRouting.Node;

/** 布局只提供逻辑像素。视口独占取景，直到真正绘制才对齐屏幕像素，避免反复缩放积累舍入误差。
 * Layout supplies logical pixels. Keep the camera in doubles until drawing so zoom round trips do not drift. */
final class PlanGraphViewport {
    private int x, y, width, height;
    private int left, right, top, bottom;
    private double originX, originY;
    private int quarters = 4;
    private Node target;

    PlanGraphViewport(int x, int y, int width, int height) {
        this.x = x;
        this.y = y;
        this.width = width;
        this.height = height;
        originX = x;
        originY = y;
    }

    double scale() { return quarters / 4.0; }
    double screenX(double world) { return originX + world * scale(); }
    double screenY(double world) { return originY + world * scale(); }
    double worldX(double screen) { return (screen - originX) / scale(); }
    double worldY(double screen) { return (screen - originY) / scale(); }
    int graphTop() { return (int) Math.floor(screenY(top)); }
    int graphBottom() { return (int) Math.ceil(screenY(bottom)); }

    // 绕行也占用画布。悬停的数字与浮窗不参与取景。
    // Include route detours in the bounds. Neither transient labels nor the popup affect framing.
    void measure(List<Node> nodes, List<Link> links, Node target) {
        this.target = target;
        left = top = Integer.MAX_VALUE;
        right = bottom = Integer.MIN_VALUE;
        for (var node : nodes) {
            left = Math.min(left, node.x()); right = Math.max(right, node.x() + node.size());
            top = Math.min(top, node.y()); bottom = Math.max(bottom, node.y() + node.size());
        }
        for (var link : links) for (var s : link.segments()) {
            left = Math.min(left, Math.min(s.x1(), s.x2()));
            right = Math.max(right, Math.max(s.x1(), s.x2()));
            top = Math.min(top, Math.min(s.y1(), s.y2()));
            bottom = Math.max(bottom, Math.max(s.y1(), s.y2()));
        }
    }

    void reset() {
        quarters = 4;
        if (target == null) return;
        int spare = width - (right - left);
        originX = x + (spare >= 24 ? spare / 2 + Math.min(width / 9, spare / 3) - left
                : width - 16 - target.size() - target.x());
        originY = y + (bottom - top <= height - 8 ? (height - bottom + top) / 2 - top
                : (height - target.size()) / 2 - target.y());
    }

    void resize(int width, int height) {
        double dx = (width - this.width) / 2.0, dy = (height - this.height) / 2.0;
        this.width = width;
        this.height = height;
        move(dx, dy);
    }

    void zoomAt(double mx, double my, int steps) {
        if (target == null) return;
        int next = Math.clamp((long) quarters + steps, 2, 6);
        if (next == quarters) return;
        double wx = worldX(mx), wy = worldY(my);
        quarters = next;
        move(mx - screenX(wx), my - screenY(wy));
    }

    // 边界处至少留出一个物品框的宽高。拖动量和滚轮步长都是屏幕像素。
    // Keep one item's extent within reach on each axis. Drag and scroll deltas are screen pixels.
    void move(double dx, double dy) {
        if (target == null) return;
        double marginX = Math.min(width / 2.0, Node.ITEM * scale());
        double marginY = Math.min(height / 2.0, Node.ITEM * scale());
        originX = Math.clamp(originX + dx, x + marginX - right * scale(), x + width - marginX - left * scale());
        originY = Math.clamp(originY + dy, y + marginY - bottom * scale(), y + height - marginY - top * scale());
    }

    void center(Node node) {
        move(x + width / 2.0 - screenX(node.x() + node.size() / 2.0),
                y + height / 2.0 - screenY(node.y() + node.size() / 2.0));
    }

    void reveal(Node node) {
        double nx = screenX(node.x()), ny = screenY(node.y()), size = node.size() * scale();
        move(Math.clamp(nx, x, x + Math.max(0, width - size)) - nx,
                Math.clamp(ny, y, y + Math.max(0, height - size)) - ny);
    }

    boolean visible(Node node) {
        return screenX(node.x() + node.size()) > x && screenX(node.x()) < x + width
                && screenY(node.y() + node.size()) > y && screenY(node.y()) < y + height;
    }
}
