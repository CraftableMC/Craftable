package org.craftablemc.craftable.client;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import javax.annotation.Nullable;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.network.chat.Component;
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
    private int panX, panY;
    private int left, right, top, bottom;
    private String editing = "";
    private String highlighted = "";
    private Set<String> lit = Set.of();
    private PlanView view;
    private Map<String, Object> alternativeGroups = Map.of();
    private Object geometryKey;

    PlanGraphWidget(int x, int y, int width, int height, Consumer<List<String>> select) {
        super(x, y, width, height, Component.translatable("screen.craftable.plan.graph"));
        this.select = select;
    }

    List<Cell> items() { return cells; }
    List<Node> routingNodes() { return nodes; }
    List<Link> connections() { return connections; }
    List<Label> labels() { return labels; }
    List<Label> visibleLabels() { return visibleLabels; }
    int x(String id) { return getX() + positions.get(id).x() + panX; }
    int y(String id) { return getY() + positions.get(id).y() + panY; }
    int x(Cell c) { return x(c.id); }
    int y(Cell c) { return y(c.id); }

    void show(PlanView view) {
        show(view, this.view == view ? alternativeGroups : Map.of());
    }

    // 缺料草图可能没有真实操作。仅比较审阅身份会漏掉改选或补料后发生变化的说明路径。
    // A missing-material sketch can have no operations. Review identity alone misses changes to explanatory paths.
    private static Object geometryKey(PlanView view) {
        return List.of(view.nodes().stream().map(n -> List.of(n.path(), n.recipes(), n.explanation(), n.reference(),
                        n.alternatives(), n.toProduce(), CraftPlan.stackKeys(List.of(n.estimated())),
                        CraftPlan.stackKeys(n.needs()), CraftPlan.stackKeys(n.made()))).toList(),
                view.operations().stream().map(o -> List.of(o.recipe(), o.path(), o.inputOrigins(), CraftPlan.stackKeys(o.inputs()),
                        CraftPlan.stackKeys(List.of(o.output())), CraftPlan.stackKeys(o.remainders()))).toList());
    }

    void editing(String path) { editing = path; }

    void show(PlanView view, Map<String, Object> alternativeGroups) {
        var key = view == this.view ? geometryKey : geometryKey(view);
        boolean changed = !key.equals(geometryKey) || !this.alternativeGroups.equals(alternativeGroups);
        this.view = view;
        if (!changed && layoutFolds.equals(collapsed)) return;
        var anchor = editingCell();
        int oldX = anchor == null ? 0 : x(anchor), oldY = anchor == null ? 0 : y(anchor);
        boolean first = cells.isEmpty();
        String focus = first ? "" : navigation.get(focusedCell).id();
        if (changed) {
            this.alternativeGroups = Map.copyOf(alternativeGroups);
            geometryKey = key;
            byId = PlanGraphProjection.project(view, this.alternativeGroups);
            collapsed.removeIf(id -> !byId.containsKey(id) || byId.get(id).children.isEmpty());
        }
        layout(focus);
        if (first) center();
        else if (anchor != null) {
            var next = editingCell();
            if (next != null) {
                panX += oldX - x(next);
                panY += oldY - y(next);
                focus(next.id);
            }
        }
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
        var result = PlanGraphLayout.arrange(byId, collapsed, Minecraft.getInstance().font::width);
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
            if (step != null && step.size() == Node.STATION) navigation.add(step);
        }
        visibleLabels = List.of();
        measure();
        layoutFolds = Set.copyOf(collapsed);
        highlighted = "";
        lit = Set.of();
        litLinks.clear();
        upstream.clear();
        downstream.clear();
        for (var link : connections) {
            upstream.computeIfAbsent(link.target(), ignored -> new ArrayList<>()).add(link);
            downstream.computeIfAbsent(link.source(), ignored -> new ArrayList<>()).add(link);
        }
        focus(focus);
    }

    // 连同绕行的线一起居中。大图先展示目标及其输入，窗口和鼠标的位置不参与排版。
    // Center the occupied region including detours. Large graphs open on the target, independently of the popup and pointer.
    private void measure() {
        left = top = Integer.MAX_VALUE;
        right = bottom = Integer.MIN_VALUE;
        for (var node : nodes) {
            left = Math.min(left, node.x()); right = Math.max(right, node.x() + node.size());
            top = Math.min(top, node.y()); bottom = Math.max(bottom, node.y() + node.size());
        }
        for (var link : connections) for (var s : link.segments()) {
            left = Math.min(left, Math.min(s.x1(), s.x2()));
            right = Math.max(right, Math.max(s.x1(), s.x2()));
            top = Math.min(top, Math.min(s.y1(), s.y2()));
            bottom = Math.max(bottom, Math.max(s.y1(), s.y2()));
        }
    }

    private void center() {
        if (cells.isEmpty()) return;
        var target = cells.stream().filter(Cell::root).map(c -> positions.get(c.id))
                .max(java.util.Comparator.comparingInt(Node::x)).orElse(positions.get(cells.getLast().id));
        int spare = width - (right - left);
        panX = spare >= 24 ? (spare / 2 + Math.min(width / 9, spare / 3)) - left : width - 16 - Node.ITEM - target.x();
        panY = bottom - top <= height - 8 ? (height - bottom + top) / 2 - top
                : (height - Node.ITEM) / 2 - target.y();
    }

    void reveal(String path) {
        var cell = editingCell();
        if (cell == null || !cell.paths.contains(path)) return;
        panX += Math.clamp(x(cell), getX(), getRight() - Node.ITEM) - x(cell);
        panY += Math.clamp(y(cell), getY(), getBottom() - Node.ITEM) - y(cell);
    }

    // 分别逆向和正向走，不在消费者处折回其他原料。工作站只取紧邻的两侧。
    // Walk each direction separately so a consumer never lights its other inputs. A station stops at its neighbors.
    Set<String> highlight(String id) {
        if (highlighted.equals(id)) return lit;
        highlighted = id;
        visibleLabels = directLabels(id);
        litLinks.clear();
        if (id.isEmpty()) return lit = Set.of();
        var result = new HashSet<String>();
        for (var edges : List.of(upstream, downstream)) {
            var queue = new ArrayDeque<String>();
            queue.add(id);
            while (!queue.isEmpty()) {
                for (var link : edges.getOrDefault(queue.removeFirst(), List.of())) {
                    litLinks.add(link);
                    String next = edges == upstream ? link.source() : link.target();
                    if (result.add(next) && !id.startsWith("@")) queue.addLast(next);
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
        if (!isMouseOver(mx, my)) return null;
        double localX = mx - getX() - panX, localY = my - getY() - panY;
        for (var node : nodes) if (node.size() != Node.JUNCTION && localX >= node.x() && localX < node.x() + node.size()
                && localY >= node.y() && localY < node.y() + node.size()) return node;
        return null;
    }

    private Cell owner(Node node) {
        return byId.get(node.size() == Node.STATION ? node.id().substring(1) : node.id());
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
        if (mouseX != lastMouseX || mouseY != lastMouseY) navigating = false;
        lastMouseX = mouseX;
        lastMouseY = mouseY;
        var edited = editingCell();
        var focus = navigating && isFocused() && !navigation.isEmpty() && edited == null ? navigation.get(focusedCell) : null;
        var hovered = focus == null ? hit(mouseX, mouseY) : null;
        highlight(hovered != null ? hovered.id() : edited != null ? edited.id : focus != null ? focus.id() : "");
        // 所有描边先画完，再画线芯。共用主干上明亮的分支应覆盖暗线。
        // Draw outlines before cores. The highlighted branch wins on shared trunks.
        drawConnections(g, true, false);
        if (!lit.isEmpty()) drawConnections(g, false, true);
        drawConnections(g, false, false);
        for (var label : visibleLabels) {
            g.drawString(font, Integer.toString(label.count()), getX() + panX + label.x(), getY() + panY + label.y(),
                    0xffffffff, true);
        }
        for (var node : nodes) {
            int x = getX() + node.x() + panX, y = getY() + node.y() + panY;
            if (node.size() == Node.JUNCTION || x + node.size() < getX() || x >= getRight()
                    || y + node.size() < getY() || y >= getBottom()) continue;
            var c = owner(node);
            if (focus == node) g.renderOutline(x - 1, y - 1, node.size() + 2, node.size() + 2, 0xFFFFFFFF);
            boolean dim = !lit.isEmpty() && !lit.contains(node.id());
            if (node.size() == Node.STATION) {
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
        g.disableScissor();
        var active = hovered != null ? hovered : focus;
        if (active != null) renderHint(g, active);
    }

    // 短链先用图外的留白。大图两侧优先避开标数的分支，保留已有的画布位置。
    // Prefer empty space around a short graph. For larger graphs favor the side opposite the marked branches.
    private void renderHint(GuiGraphics g, Node node) {
        var font = Minecraft.getInstance().font;
        var cell = owner(node);
        var hint = node.size() == Node.STATION ? stepTooltip(cell) : tooltip(cell);
        var lines = hint.stream().flatMap(c -> font.split(c, Math.max(20, g.guiWidth() - 16)).stream()).toList();
        boolean incoming = node.size() == Node.STATION || cell.root();
        g.renderTooltip(font, lines, (w, h, x, y, tw, th) -> {
            int tx = x + (node.size() - tw) / 2;
            int below = getY() + panY + bottom + 8;
            int above = getY() + panY + top - th - 9;
            for (var label : visibleLabels) {
                below = Math.max(below, getY() + panY + label.y() + 18);
                above = Math.min(above, getY() + panY + label.y() - th - 9);
            }
            int ty;
            if (below + th + 5 <= getBottom()) ty = below;
            else if (above >= getY() + 5) ty = above;
            else {
                int side = incoming ? x + node.size() + 9 : x - tw - 9;
                if (side >= 6 && side + tw <= w - 6) {
                    tx = side;
                    ty = y + (node.size() - th) / 2;
                } else ty = y + node.size() + th + 16 <= h ? y + node.size() + 10 : y - th - 14;
            }
            return new org.joml.Vector2i(Math.max(6, Math.min(tx, w - tw - 6)), Math.max(6, Math.min(ty, h - th - 6)));
        }, x(node.id()), y(node.id()));
    }

    private void drawConnections(GuiGraphics g, boolean outline, boolean dim) {
        int pad = outline ? 1 : 0;
        int color = outline ? 0xff000000 : dim ? 0xff929292 : 0xffffffff;
        int x = getX() + panX, y = getY() + panY;
        for (var link : connections) {
            boolean muted = !lit(link);
            if (!outline && muted != dim) continue;
            for (var s : link.strokes()) g.fill(x + Math.min(s.x1(), s.x2()) - pad, y + Math.min(s.y1(), s.y2()) - pad,
                    x + Math.max(s.x1(), s.x2()) + pad + 1, y + Math.max(s.y1(), s.y2()) + pad + 1, color);
        }
    }

    @Override public void onClick(double mouseX, double mouseY, int button) {
        navigating = false;
        if (button == 1) foldAt(mouseX, mouseY);
        else if (button == 0) selectAt(mouseX, mouseY);
    }

    boolean selectAt(double mouseX, double mouseY) {
        var node = hit(mouseX, mouseY);
        if (node == null) return false;
        var cell = owner(node);
        focus(cell.id);
        choose(cell);
        return true;
    }

    private void choose(Cell cell) {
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
        int beforeX = x(cell), beforeY = y(cell);
        if (!collapsed.remove(cell.id)) collapsed.add(cell.id);
        layout(cell.id);
        panX += beforeX - x(cell);
        panY += beforeY - y(cell);
    }

    @Override protected void onDrag(double mouseX, double mouseY, double dx, double dy) {
        move((int) dx, (int) dy);
    }

    private void move(int dx, int dy) {
        if (cells.isEmpty()) return;
        panX = Math.clamp((long) panX + dx, Node.ITEM - right, width - Node.ITEM - left);
        panY = Math.clamp((long) panY + dy, Node.ITEM - bottom, height - Node.ITEM - top);
    }

    @Override public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        if (!isMouseOver(x, y)) return false;
        navigating = false;
        if (net.minecraft.client.gui.screens.Screen.hasShiftDown()) move((int) (vertical * 24), 0);
        else move(0, (int) (vertical * 24));
        return true;
    }

    @Override public void setFocused(boolean focused) {
        if (focused != isFocused()) navigating = focused && Minecraft.getInstance().getLastInputType().isKeyboard();
        super.setFocused(focused);
    }

    @Override public boolean keyPressed(int key, int scan, int modifiers) {
        if (cells.isEmpty()) return false;
        if (key >= 262 && key <= 265 || key == 32) navigating = true;
        if (key == 264 || key == 265) {
            focusedCell = Math.floorMod(focusedCell + (key == 264 ? 1 : -1), navigation.size());
            var node = navigation.get(focusedCell);
            panX = (width - node.size()) / 2 - node.x();
            panY = (height - node.size()) / 2 - node.y();
            return true;
        }
        if (key == 262 || key == 263) { move(key == 262 ? -24 : 24, 0); return true; }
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
        if (cell.fuelPlaceholder()) return fuelTooltip(cell);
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
            if (target.fuelFrom(cell) == 0) continue;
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
        if (!cell.icon().isEmpty()) return List.of(text("brew_supply"));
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
