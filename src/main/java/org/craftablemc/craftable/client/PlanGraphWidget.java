package org.craftablemc.craftable.client;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import javax.annotation.Nullable;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.craftablemc.craftable.api.CraftingResultCode;
import org.craftablemc.craftable.client.PlanGraphLayout.Label;
import org.craftablemc.craftable.client.PlanGraphProjection.Cell;
import org.craftablemc.craftable.client.PlanGraphRouting.Link;
import org.craftablemc.craftable.client.PlanGraphRouting.Node;
import org.craftablemc.craftable.client.recipebook.ClientBrowsePlanner;
import org.craftablemc.craftable.planner.CraftPlan;
import org.craftablemc.craftable.planner.PlanView;
import org.craftablemc.craftable.workstation.WorkstationCapability;
import static org.craftablemc.craftable.client.CraftingPlanOverlay.text;

/** 画布只持有本次详情的视角与交互状态。点选回传原始需求路径，不授予制作权限。
 * The canvas owns the viewport and interaction state for one review. Selecting a demand never authorizes crafting. */
final class PlanGraphWidget extends AbstractWidget {
    private final Consumer<List<String>> select;
    private final PlanGraphFuelShortcut fuel = new PlanGraphFuelShortcut();
    @Nullable private BiConsumer<List<String>, ResourceLocation> selectFuel;

    void fuelSelector(BiConsumer<List<String>, ResourceLocation> callback) { selectFuel = callback; }
    @Nullable ScreenRectangle fuelShortcut() { return fuel.bounds(); }
    private final Set<String> collapsed = new HashSet<>();
    private final Map<String, List<Link>> upstream = new HashMap<>(), downstream = new HashMap<>();
    private final Set<Link> litLinks = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    private List<Cell> cells = List.of();
    private Map<String, Cell> byId = Map.of();
    private List<Link> connections = List.of();
    private List<Label> labels = List.of();
    private List<Label> visibleLabels = List.of();
    private List<Node> nodes = List.of();
    private final Map<String, Node> positions = new HashMap<>();
    private final List<Node> navigation = new ArrayList<>();
    private Set<String> layoutFolds = Set.of();
    private int focusedCell;
    private boolean navigating;
    private int lastMouseX, lastMouseY;
    private final PlanGraphViewport viewport;
    private PlanGraphLayout.Result result;
    private boolean allAmounts;
    private boolean covered;
    private boolean pending;

    // 更新库存或选择时保留锚点与折叠，不把上一笔库存的金框和燃料当成新结论。
    // Retain anchors and folds through edits, but never quote the old supply diagram as current.
    void pending(boolean value) { pending = value; fuel.clear(); }
    @Nullable private WorkstationCapability hoveredStation;
    @Nullable private WorkstationCapability highlightedStation;
    private String editing = "";
    private String highlighted = "";
    private Set<String> lit = Set.of();
    private PlanView view;
    private Map<String, Object> alternativeGroups = Map.of();
    private Map<String, ResourceLocation> fuelPins = Map.of();
    private Object geometryKey;

    PlanGraphWidget(int x, int y, int width, int height, Consumer<List<String>> select) {
        super(x, y, width, height, Component.translatable("screen.craftable.plan.graph"));
        this.select = select;
        viewport = new PlanGraphViewport(x, y, width, height);
    }

    List<Cell> items() { return cells; }
    List<Node> routingNodes() { return nodes; }
    List<Link> connections() { return connections; }
    List<Label> labels() { return labels; }
    List<Label> visibleLabels() { return visibleLabels; }
    PlanGraphLayout.Result layoutResult() { return result; }
    double scale() { return viewport.scale(); }
    double worldX(double x) { return viewport.worldX(x); }
    double worldY(double y) { return viewport.worldY(y); }
    int x(String id) { return (int) Math.round(viewport.screenX(positions.get(id).x())); }
    int y(String id) { return (int) Math.round(viewport.screenY(positions.get(id).y())); }
    int x(Cell c) { return x(c.id); }
    int y(Cell c) { return y(c.id); }

    void resize(int width, int height) {
        setWidth(width);
        setHeight(height);
        fuel.clear();
        viewport.resize(width, height);
        var edited = editingCell();
        if (edited != null) viewport.reveal(positions.get(edited.id));
        else if (navigating && !navigation.isEmpty()) viewport.reveal(navigation.get(focusedCell));
    }

    void zoomAt(double x, double y, int steps) {
        navigating = false;
        fuel.clear();
        viewport.zoomAt(x, y, steps);
    }

    void resetView() {
        navigating = false;
        fuel.clear();
        viewport.reset();
    }

    void show(PlanView view) {
        show(view, this.view == view ? alternativeGroups : Map.of());
    }

    // 缺料草图可能没有真实操作。仅比较审阅身份会漏掉改选或补料后发生变化的说明路径。
    // A missing-material sketch can have no operations. Review identity alone misses changes to explanatory paths.
    private static Object geometryKey(PlanView view) {
        return List.of(view.nodes().stream().map(n -> List.of(n.path(), n.recipes(), n.explanation(), n.reference(),
                        n.alternatives(), n.toProduce(), CraftPlan.stackKeys(List.of(n.estimated())),
                        CraftPlan.stackKeys(n.needs()), CraftPlan.stackKeys(n.made()),
                        n.fuel() == null ? false : List.of(CraftPlan.stackKeys(n.fuel().stock()),
                                CraftPlan.stackKeys(List.of(n.fuel().shortage()))))).toList(),
                view.operations().stream().map(o -> List.of(o.recipe(), o.path(), o.inputOrigins(), CraftPlan.stackKeys(o.inputs()),
                        CraftPlan.stackKeys(List.of(o.output())), CraftPlan.stackKeys(o.remainders()))).toList());
    }

    void editing(String path) { editing = path; }

    void show(PlanView view, Map<String, Object> alternativeGroups) {
        show(view, alternativeGroups, this.view == view ? fuelPins : Map.of());
    }

    void show(PlanView view, Map<String, Object> alternativeGroups, Map<String, ResourceLocation> pins) {
        var key = view == this.view ? geometryKey : geometryKey(view);
        boolean changed = !key.equals(geometryKey) || !this.alternativeGroups.equals(alternativeGroups) || !fuelPins.equals(pins);
        this.view = view;
        if (!changed && layoutFolds.equals(collapsed)) return;
        var anchor = editingCell();
        var old = anchor == null ? null : positions.get(anchor.id);
        boolean first = cells.isEmpty();
        String focus = first ? "" : navigation.get(focusedCell).id();
        if (changed) {
            this.alternativeGroups = Map.copyOf(alternativeGroups);
            geometryKey = key;
            fuelPins = Map.copyOf(pins);
            byId = PlanGraphProjection.project(view, this.alternativeGroups, fuelPins);
            collapsed.removeIf(id -> !byId.containsKey(id) || byId.get(id).children.isEmpty());
        }
        layout(focus);
        if (first) viewport.reset();
        else if (anchor != null) {
            var next = editingCell();
            if (next != null) {
                anchor(old, positions.get(next.id));
                focus(next.id);
            }
        }
        // 更短的路线可能已没有原来的编辑对象。等锚点移动结束后，再用新图的边界约束旧视野。
        // A shorter route may have lost the edit target. Clamp the old camera only after applying any anchor delta.
        viewport.move(0, 0);
    }

    @Nullable
    private Cell editingCell() {
        if (editing.isEmpty()) return null;
        if (!navigation.isEmpty()) {
            var focused = owner(navigation.get(focusedCell));
            if (focused.paths.contains(editing)) return focused;
        }
        for (var cell : cells) if (cell.paths.contains(editing)) return cell;
        return null;
    }

    private void layout(String focus) {
        result = PlanGraphLayout.arrange(byId, collapsed, Minecraft.getInstance().font::width);
        cells = result.cells();
        connections = result.connections();
        labels = result.labels();
        nodes = result.nodes();
        positions.clear();
        navigation.clear();
        for (var node : nodes) positions.put(node.id(), node);
        for (var cell : cells) {
            navigation.add(positions.get(cell.id));
            var step = positions.get(cell.stepId());
            if (step != null && step.kind() == Node.Kind.STATION) navigation.add(step);
        }
        var target = cells.stream().filter(Cell::root).map(c -> positions.get(c.id))
                .max(java.util.Comparator.comparingInt(Node::x)).orElse(cells.isEmpty() ? null : positions.get(cells.getLast().id));
        viewport.measure(nodes, connections, target);
        layoutFolds = Set.copyOf(collapsed);
        highlighted = "";
        highlightedStation = null;
        updateLabels();
        lit = Set.of();
        litLinks.clear();
        upstream.clear();
        downstream.clear();
        for (var link : connections) {
            upstream.computeIfAbsent(link.target(), ignored -> new ArrayList<>()).add(link);
            downstream.computeIfAbsent(link.source(), ignored -> new ArrayList<>()).add(link);
        }
        fuel.layout(connections, byId, positions);
        focus(focus);
    }

    private void anchor(Node before, Node after) {
        viewport.move((before.x() - after.x()) * scale(), (before.y() - after.y()) * scale());
    }

    void reveal(String path) {
        var cell = editingCell();
        if (cell != null && cell.paths.contains(path)) viewport.reveal(positions.get(cell.id));
    }

    void stationHover(@Nullable WorkstationCapability station) { hoveredStation = station; }
    void covered(boolean covered) { this.covered = covered; }
    Set<String> highlightedNodes() { return lit; }

    void showAmounts(boolean held) {
        if (held == allAmounts) return;
        allAmounts = held;
        updateLabels();
    }

    private void updateLabels() {
        var direct = directLabels(highlighted);
        visibleLabels = allAmounts && result != null ? result.allLabels(direct) : direct;
    }

    // 分别逆向和正向走，不在消费者处折回其他原料。工作站只取紧邻的两侧。
    // Walk each direction separately so a consumer never lights its other inputs. A station stops at its neighbors.
    Set<String> highlight(String id) {
        if (highlighted.equals(id) && highlightedStation == hoveredStation) return lit;
        highlighted = id;
        highlightedStation = hoveredStation;
        updateLabels();
        litLinks.clear();
        if (highlightedStation != null) {
            var matches = new HashSet<String>();
            for (var step : navigation)
                if (step.kind() == Node.Kind.STATION && owner(step).station == highlightedStation) matches.add(step.id());
            return lit = Set.copyOf(matches);
        }
        if (id.isEmpty()) return lit = Set.of();
        boolean station = positions.containsKey(id) && positions.get(id).kind() == Node.Kind.STATION;
        var result = new HashSet<String>();
        for (var edges : List.of(upstream, downstream)) {
            var queue = new ArrayDeque<String>();
            queue.add(id);
            while (!queue.isEmpty()) {
                for (var link : edges.getOrDefault(queue.removeFirst(), List.of())) {
                    litLinks.add(link);
                    String next = edges == upstream ? link.source() : link.target();
                    if (result.add(next) && !station) queue.addLast(next);
                }
            }
        }
        result.add(id);
        return lit = Set.copyOf(result);
    }

    // 高亮可跨多步，数字只回答眼前这件物品去了哪，或这一步用了什么。只筛选已经排好的位置。
    // Highlight whole paths but show amounts for one source or inlet only. Never reroute on focus changes.
    private List<Label> directLabels(String id) {
        if (id.isEmpty()) return List.of();
        var cell = byId.get(id);
        if (cell != null && !cell.root())
            return labels.stream().filter(l -> l.link().source().equals(id)).toList();
        String inlet = cell != null && positions.containsKey(cell.stepId()) ? cell.stepId() : id;
        return labels.stream().filter(l -> l.link().target().equals(inlet)).toList();
    }

    // 两端都亮的捷径也可能绕过当前物品，只点亮实际走过的边。
    // A shortcut between two lit nodes may bypass the hovered item. Highlight only traversed links.
    boolean lit(Link link) { return lit.isEmpty() || litLinks.contains(link); }

    @Nullable
    private Node hit(double mx, double my) {
        if (pending || !isMouseOver(mx, my)) return null;
        double localX = worldX(mx), localY = worldY(my);
        for (var node : nodes) if (node.kind() != Node.Kind.JUNCTION && localX >= node.x() && localX < node.x() + node.size()
                && localY >= node.y() && localY < node.y() + node.size()) return node;
        return null;
    }

    private Cell owner(Node node) {
        return byId.get(node.kind() == Node.Kind.STATION ? node.id().substring(1) : node.id());
    }

    @Override protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        var font = Minecraft.getInstance().font;
        g.fill(getX(), getY(), getRight(), getBottom(), 0xFF555555);
        g.enableScissor(getX(), getY(), getRight(), getBottom());
        var stone = net.minecraft.resources.ResourceLocation.withDefaultNamespace("textures/block/stone.png");
        for (int x = getX(); x < getRight(); x += 16) for (int y = getY(); y < getBottom(); y += 16)
            g.blit(stone, x, y, 0, 0, 16, 16, 16, 16);
        // 键盘会移动画布，让其他节点经过静止的指针。原版的键盘标记在移动鼠标时不会自动清除。
        // Keyboard panning moves nodes under a stationary cursor. Vanilla retains its keyboard flag on pointer motion.
        // 路过空白处去查看工作站时保留键盘焦点。移动到另一节点才交回鼠标。
        // Preserve keyboard focus across empty space on the way to the strip. A pointed node takes over on motion.
        if (pending) { g.disableScissor(); return; }
        var pointed = covered ? null : hit(mouseX, mouseY);
        if (covered || selectFuel == null || !isMouseOver(mouseX, mouseY)) fuel.clear();
        else fuel.point(viewport, nodes, pointed, mouseX, mouseY, getX(), getY(), getRight(), getBottom());
        if (!covered) {
            if (pointed != null && (mouseX != lastMouseX || mouseY != lastMouseY)) navigating = false;
            lastMouseX = mouseX;
            lastMouseY = mouseY;
        }
        var edited = editingCell();
        var focus = hoveredStation == null && navigating && isFocused() && !navigation.isEmpty() && edited == null ? navigation.get(focusedCell) : null;
        var hovered = focus == null ? pointed : null;
        highlight(hoveredStation != null ? "" : hovered != null ? hovered.id() : edited != null ? edited.id : focus != null ? focus.id() : "");
        // 裁剪和提示用屏幕像素。连线、数字、图标共享同一次变换。
        // Clip and tooltips stay in screen pixels. Wires, labels and items share one transform.
        g.pose().pushPose();
        g.pose().translate(viewport.screenX(0), viewport.screenY(0), 0);
        g.pose().scale((float) scale(), (float) scale(), 1);
        // 所有描边先画完，再画线芯。共用主干上明亮的分支应覆盖暗线。
        // Draw outlines before cores. The highlighted branch wins on shared trunks.
        drawConnections(g, true, false);
        if (!lit.isEmpty()) drawConnections(g, false, true);
        drawConnections(g, false, false);
        for (var label : visibleLabels) {
            g.drawString(font, Integer.toString(label.count()), label.x(), label.y(),
                    0xffffffff, true);
        }
        for (var node : nodes) {
            if (node.kind() == Node.Kind.JUNCTION || !viewport.visible(node)) continue;
            int x = node.x(), y = node.y();
            var c = owner(node);
            if (focus == node) g.renderOutline(x - 1, y - 1, node.size() + 2, node.size() + 2, 0xFFFFFFFF);
            boolean dim = !lit.isEmpty() && !lit.contains(node.id());
            if (node.kind() == Node.Kind.STATION) {
                if (hoveredStation != null && lit.contains(node.id()))
                    g.renderOutline(x - 1, y - 1, node.size() + 2, node.size() + 2, 0xffffdc73);
                WorkstationIcon.forStation(c.station).draw(g, x, y, dim, 0x75787878);
                continue;
            }
            boolean root = c.root();
            var style = !root && !c.explanation
                    ? net.minecraft.client.gui.screens.advancements.AdvancementWidgetType.OBTAINED
                    : net.minecraft.client.gui.screens.advancements.AdvancementWidgetType.UNOBTAINED;
            g.blitSprite(style.frameSprite(root ? net.minecraft.advancements.AdvancementType.CHALLENGE
                    : net.minecraft.advancements.AdvancementType.TASK), x, y, 26, 26);
            var icon = c.icon();
            if (c.fuelPlaceholder() && icon.isEmpty()) g.blitSprite(RecipeCardDiagram.FLAME, x + 6, y + 6, 14, 14);
            else {
                g.renderItem(icon, x + 5, y + 5);
                g.renderItemDecorations(font, icon, x + 5, y + 5);
            }
            g.pose().pushPose();
            g.pose().translate(0, 0, 250);
            if (dim && !root && edited != c) g.fill(x, y, x + 26, y + 26, 0x77787878);
            if (edited == c) g.hLine(x + 4, x + 21, y + 27, 0xffffffff);
            if (additionalMaterial(c)) g.drawString(font, "!", x + 22, y - 3, 0xFFFFFF55, false);
            if (collapsed.contains(c.id)) g.drawString(font, "+", x - 7, y + 6, 0xFFFFFFFF, false);
            g.pose().popPose();
        }
        g.pose().popPose();
        var shortcut = fuel.bounds();
        if (shortcut != null) g.blitSprite(RecipeCardDiagram.FLAME, shortcut.left(), shortcut.top(), 14, 14);
        g.disableScissor();
        if (fuel.hit(mouseX, mouseY) != null) {
            g.renderTooltip(font, text("fuel_shortcut"), mouseX, mouseY);
            return;
        }
        var active = hovered != null ? hovered : focus;
        if (active != null && !covered) renderHint(g, active);
    }

    // 短链先用图外的留白。大图两侧优先避开标数的分支，保留已有的画布位置。
    // Prefer empty space around a short graph. For larger graphs favor the side opposite the marked branches.
    private void renderHint(GuiGraphics g, Node node) {
        var font = Minecraft.getInstance().font;
        var cell = owner(node);
        var hint = node.kind() == Node.Kind.STATION ? stepTooltip(cell) : tooltip(cell);
        var lines = hint.stream().flatMap(c -> font.split(c, Math.max(20, g.guiWidth() - 16)).stream()).toList();
        boolean incoming = node.kind() == Node.Kind.STATION || cell.root();
        int size = (int) Math.ceil(node.size() * scale());
        g.renderTooltip(font, lines, (w, h, x, y, tw, th) -> {
            int tx = x + (size - tw) / 2;
            int below = viewport.graphBottom() + 8;
            int above = viewport.graphTop() - th - 9;
            for (var label : visibleLabels) {
                below = Math.max(below, (int) Math.ceil(viewport.screenY(label.y() + 10)) + 8);
                above = Math.min(above, (int) Math.floor(viewport.screenY(label.y())) - th - 9);
            }
            int ty;
            if (below + th + 5 <= getBottom()) ty = below;
            else if (above >= getY() + 5) ty = above;
            else {
                int side = incoming ? x + size + 9 : x - tw - 9;
                if (side >= 6 && side + tw <= w - 6) {
                    tx = side;
                    ty = y + (size - th) / 2;
                } else ty = y + size + th + 16 <= h ? y + size + 10 : y - th - 14;
            }
            return new org.joml.Vector2i(Math.max(6, Math.min(tx, w - tw - 6)), Math.max(6, Math.min(ty, h - th - 6)));
        }, x(node.id()), y(node.id()));
    }

    private void drawConnections(GuiGraphics g, boolean outline, boolean dim) {
        int pad = outline ? 1 : 0;
        int color = outline ? 0xff000000 : dim ? 0xff929292 : 0xffffffff;
        for (var link : connections) {
            boolean muted = !lit(link);
            if (!outline && muted != dim) continue;
            for (var s : link.strokes()) g.fill(Math.min(s.x1(), s.x2()) - pad, Math.min(s.y1(), s.y2()) - pad,
                    Math.max(s.x1(), s.x2()) + pad + 1, Math.max(s.y1(), s.y2()) + pad + 1, color);
        }
    }

    @Override public void onClick(double mouseX, double mouseY, int button) {
        navigating = false;
        if (button == 1) foldAt(mouseX, mouseY);
        else if (button == 0) selectAt(mouseX, mouseY);
    }

    boolean selectAt(double mouseX, double mouseY) {
        var step = fuel.hit(mouseX, mouseY);
        if (step != null) return openFuel(step);
        var node = hit(mouseX, mouseY);
        if (node == null) return false;
        var cell = owner(node);
        focus(cell.id);
        choose(cell);
        return true;
    }

    boolean openHoveredFuel() {
        if (pending || covered || navigating) return false;
        var step = fuel.hit(lastMouseX, lastMouseY);
        if (step != null) return openFuel(step);
        var node = hit(lastMouseX, lastMouseY);
        if (node == null) return false;
        var cell = owner(node);
        return openFuel(PlanGraphFuelShortcut.accepts(cell) ? cell : fuel.receiver(cell));
    }

    private boolean openFuel(@Nullable Cell cell) {
        if (cell == null || selectFuel == null || !PlanGraphFuelShortcut.accepts(cell)) return false;
        // 一批供多处时，只有实际生产者拥有燃料选择。合批时同时约束所有体现的生产路径。
        // Only the producer owns the fuel. For a grouped step bind all represented production paths.
        var paths = cell.operations.isEmpty()
                ? cell.paths.stream().filter(path -> view.nodes().stream().anyMatch(n -> n.path().equals(path)
                        && (n.reference().isEmpty() || n.toProduce() > 0)
                        && n.recipes().contains(cell.recipes.getFirst()))).toList()
                : cell.operations.stream().map(i -> view.operations().get(i).path()).distinct().toList();
        if (paths.isEmpty()) return false;
        fuel.clear();
        selectFuel.accept(paths, cell.recipes.getFirst());
        return true;
    }

    private void choose(Cell cell) {
        if (cell.fuelPlaceholder()) { openFuel(fuel.receiver(cell)); return; }
        if (!cell.paths.isEmpty()) select.accept(List.copyOf(cell.paths));
    }

    boolean foldAt(double mouseX, double mouseY) {
        var node = hit(mouseX, mouseY);
        if (node == null) return false;
        fold(owner(node));
        return true;
    }

    private void fold(Cell cell) {
        if (cell.children.isEmpty()) return;
        var before = positions.get(cell.id);
        if (!collapsed.remove(cell.id)) collapsed.add(cell.id);
        layout(cell.id);
        anchor(before, positions.get(cell.id));
    }

    @Override protected void onDrag(double mouseX, double mouseY, double dx, double dy) {
        fuel.clear();
        viewport.move(dx, dy);
    }

    @Override public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        if (!isMouseOver(x, y)) return false;
        navigating = false;
        fuel.clear();
        if (net.minecraft.client.gui.screens.Screen.hasShiftDown()) viewport.move(vertical * 24, 0);
        else viewport.move(0, vertical * 24);
        return true;
    }

    @Override public void setFocused(boolean focused) {
        if (focused != isFocused()) navigating = focused && Minecraft.getInstance().getLastInputType().isKeyboard();
        super.setFocused(focused);
    }

    @Override public boolean keyPressed(int key, int scan, int modifiers) {
        if (pending || cells.isEmpty()) return false;
        if (key == org.lwjgl.glfw.GLFW.GLFW_KEY_F) {
            var cell = owner(navigation.get(focusedCell));
            return openFuel(PlanGraphFuelShortcut.accepts(cell) ? cell : fuel.receiver(cell));
        }
        if (key >= 262 && key <= 265 || key == 32) { navigating = true; fuel.clear(); }
        if (key == 264 || key == 265) {
            focusedCell = Math.floorMod(focusedCell + (key == 264 ? 1 : -1), navigation.size());
            var node = navigation.get(focusedCell);
            viewport.center(node);
            return true;
        }
        if (key == 262 || key == 263) { viewport.move(key == 262 ? -24 : 24, 0); return true; }
        if (key == 257 || key == 335) { choose(owner(navigation.get(focusedCell))); return true; }
        if (key == 32) { fold(owner(navigation.get(focusedCell))); return true; }
        return false;
    }

    @Override protected void updateWidgetNarration(NarrationElementOutput narration) {
        if (cells.isEmpty()) narration.add(NarratedElementType.TITLE, getMessage());
        if (!cells.isEmpty()) {
            var cell = owner(navigation.get(focusedCell));
            narration.add(NarratedElementType.TITLE, cell.fuelPlaceholder() ? text("needs_fuel") : cell.icon().getHoverName());
            var hint = Component.empty();
            for (var line : tooltip(cell)) hint.append(line).append(" ");
            if (cell.hasStation()) for (var line : stepTooltip(cell)) hint.append(line).append(" ");
            narration.add(NarratedElementType.HINT, hint);
        }
        narration.add(NarratedElementType.USAGE, text("graph_help"));
    }

    List<Component> tooltip(Cell cell) {
        if (cell.fuelPlaceholder()) {
            var hints = new ArrayList<>(fuelTooltip(cell));
            if (selectFuel != null && fuel.receiver(cell) != null) hints.add(text("fuel_shortcut"));
            return hints;
        }
        var lines = new ArrayList<Component>();
        if (!cell.primary.isEmpty()) lines.add(text(cell.byproduct ? "byproduct" : "remainder"));
        if (cell.alternatives && cell.needs.size() > 1) lines.add(text("or"));
        if (!cell.estimated.isEmpty()) {
            var source = cell.children.size() == 1 ? byId.get(cell.children.getFirst()) : null;
            if (source != null && source.needs.size() == 1 && !source.icon().isEmpty() && cell.usedFrom(source) > 0)
                lines.add(text("possible_batch", cell.usedFrom(source), source.icon().getHoverName(),
                        cell.estimated.getCount(), cell.estimated.getHoverName()));
            else lines.add(text("estimate", cell.estimated.getCount(), cell.estimated.getHoverName()));
        } else if (cell.made.isEmpty() || cell.needs.size() > 1) {
            for (var stack : cell.needs) lines.add(text("need", stack.getCount(), stack.getHoverName()));
        }
        // 折叠只改变可见的线。提示中的用量始终来自整张图，放不下数字的支线也包括在内。
        // Use the full graph for tooltips, including folded branches and routes with no space for a number.
        for (var stack : cell.made) lines.add(text("made", stack.getCount(), stack.getHoverName()));
        if (cell.needs.size() <= 1) for (var id : cell.parents) {
            var target = byId.get(id);
            int used = target.usedFrom(cell);
            if (used > 0 && !target.icon().isEmpty() && !target.alternatives)
                lines.add(text(target.operations.isEmpty() ? "branch_need" : "branch_use", target.icon().getHoverName(), used));
            if (lines.size() >= 16) { lines.add(Component.literal("…")); break; }
        }
        if (cell.root()) addDirectInputs(lines, cell);
        if (view.code() == CraftingResultCode.PARTIAL_CREATED && !cell.root() && !cell.operations.isEmpty()
                && cell.parents.isEmpty() && cell.needs.isEmpty()) lines.add(text("prepared_only"));
        // 只有完整计划、去向明确且净余料确实可见时才报多出量。说明图不会承诺交付。
        // Only show excess backed by a complete plan and matching net surplus. Sketches promise no delivery.
        if (view.complete() && view.code() == CraftingResultCode.CREATED && !cell.operations.isEmpty() && !cell.root()
                && cell.needs.size() == 1 && cell.made.size() == 1) {
            var stack = cell.made.getFirst();
            int extra = stack.getCount() - cell.needs.getFirst().getCount();
            if (extra > 0 && view.surplus().stream().anyMatch(s -> ItemStack.isSameItemSameComponents(s, stack)
                    && s.getCount() >= extra)) lines.add(text("extra_count", extra));
        }
        if (cell.explanation && cell.estimated.isEmpty() && !cell.recipes.isEmpty()) lines.add(text("suggested_step"));
        if (cell.station == WorkstationCapability.CRAFTING_2X2) lines.add(text("candidate_inventory_grid"));
        if (cell.sharedBatch && cell.parents.isEmpty()) lines.add(text("shared_batch"));
        for (var id : cell.parents) {
            var target = byId.get(id);
            if (target.fuelFrom(cell) == 0) {
                if (!cell.explanation && target.incoming.get(cell.id).stream().anyMatch(u -> u.consumer() < 0 && u.fuel()))
                    lines.add(text("fuel_available"));
                continue;
            }
            boolean container = target.incoming.get(cell.id).stream()
                    .anyMatch(u -> u.role() == PlanGraphProjection.Role.FUEL_CONTAINER);
            lines.add(text(container ? "fuel_bucket" : "as_fuel"));
            break;
        }
        if (additionalMaterial(cell)) lines.add(text("additional_material"));
        if (!cell.explanation && !cell.sharedBatch && cell.made.isEmpty() && cell.recipes.isEmpty()) lines.add(text("existing"));
        if (lines.isEmpty()) lines.add(cell.icon().getHoverName());
        return lines;
    }

    // 只用同步目录中的本炉型数据举例。整单失败码没有标出哪一步缺燃料。
    // Use the synchronized fuel table for this station only. A plan-level failure cannot identify a shortfall here.
    private static List<Component> fuelTooltip(Cell cell) {
        if (!cell.icon().isEmpty()) return List.of(cell.fuelDemand.station() == WorkstationCapability.BREWING_STAND
                ? text("brew_supply") : text("missing", cell.icon().getCount(), cell.icon().getHoverName()));
        var pattern = cell.fuelDemand;
        var need = cell.fuelUnits > 1 ? text("heat_supply", cell.fuelUnits)
                : text(cell.fuelUnits == 1 ? "heat_single" : "needs_fuel");
        if (pattern.collectsWater()) return List.of(need, text("fuel_bucket"));
        var coal = ClientBrowsePlanner.fuelSample(pattern.station(), Items.COAL, 0);
        if (cell.fuelUnits == 0 || coal == null) return List.of(need);
        long count = Math.ceilDiv((long) cell.fuelUnits * pattern.cooking().ticks(), coal.ticks());
        return List.of(need, text("coal_example", count));
    }

    List<Component> stepTooltip(Cell cell) {
        var lines = new ArrayList<Component>();
        if (cell.station != null) lines.add(WorkstationIcon.forStation(cell.station).name());
        if (cell.operations.isEmpty()) lines.add(text("suggested_step"));
        else lines.add(text("step_count", cell.operations.size()));
        if (cell.step != null && cell.step.cooking() != null) lines.addAll(RecipeProcessingCost.timeTooltip(cell.step.cooking()));
        if (cell.operations.isEmpty()) addDirectInputs(lines, cell);
        else addAmounts(lines, "recipe_inputs", cell.inputs);
        for (var side : cell.secondary) {
            var item = byId.get(side);
            addAmounts(lines, item.byproduct ? "byproduct" : "remainders", item.made);
        }
        return lines;
    }

    private static void addDirectInputs(List<Component> lines, Cell cell) {
        for (var input : cell.operations.isEmpty() ? cell.required : cell.inputs) {
            lines.add(text("need", input.getCount(), input.getHoverName()));
            if (lines.size() >= 16) { lines.add(Component.literal("…")); break; }
        }
    }

    private static void addAmounts(List<Component> lines, String title, List<ItemStack> stacks) {
        if (stacks.isEmpty() || lines.size() >= 40) return;
        lines.add(text(title));
        for (var stack : stacks) {
            if (lines.size() >= 40) { lines.add(Component.literal("…")); return; }
            lines.add(text("item_count", stack.getCount(), stack.getHoverName()));
        }
    }

    private void focus(String id) {
        for (int i = 0; i < navigation.size(); i++) if (navigation.get(i).id().equals(id)) { focusedCell = i; return; }
        focusedCell = Math.min(focusedCell, Math.max(0, navigation.size() - 1));
    }

    static boolean additionalMaterial(Cell cell) {
        return cell.deviation || !cell.root() && cell.recipes.size() > 1 || cell.needs.size() > 1 && !cell.alternatives;
    }
}
