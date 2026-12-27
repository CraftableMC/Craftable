package org.craftablemc.craftable.client;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import javax.annotation.Nullable;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import org.craftablemc.craftable.api.CraftingResultCode;
import org.craftablemc.craftable.client.recipebook.ClientBrowsePlanner;
import org.craftablemc.craftable.client.recipebook.ClientBrowsePlanner.StationStatus;
import org.craftablemc.craftable.planner.PlanView;
import org.craftablemc.craftable.workstation.WorkstationCapability;

import static org.craftablemc.craftable.client.CraftingPlanOverlay.text;
import static org.craftablemc.craftable.client.RecipeStationTabs.TAB_HEIGHT;
import static org.lwjgl.glfw.GLFW.*;

/** 位置和环境筛选属于详情会话，分类及页码属于当前节点。翻页不会发起探测。
 * Position and filtering live for the detail session. Tabs and pages belong to a node and never request probes. */
final class RecipeChoicePage extends AbstractWidget {
    private static final int INSET = 8, GAP = 4;
    private static final int HEADER = 28, ARROW_HIT = 14, GRIP = 8;
    private static final ResourceLocation PANEL_TEXTURE =
            ResourceLocation.withDefaultNamespace("textures/gui/container/creative_inventory/tab_items.png");
    private final Runnable automatic;
    private final Consumer<PlanView.Candidate> choose;
    private final Map<ResourceLocation, CraftingResultCode> probes;
    private final RecipeStationTabs tabs = new RecipeStationTabs();
    private List<RecipeChoiceCard> candidates = List.of(), cards = List.of();
    private Set<ResourceLocation> selected = Set.of();
    private ScreenRectangle viewport, filter, reset;
    private boolean placed, moving, mixed, partlyOutside;
    private int counterWidth, rowHeight, rowGap;
    private int offsetX, offsetY;
    private boolean currentOnly, stockedOnly, truncated, loaded, refreshing;
    @Nullable private WorkstationCapability category;
    private int screenWidth, screenHeight, hidden, capacity, focus;
    // -1 是当前配方，标签之后依次为自动和筛选。 / -1 targets a recipe. Auto and filter follow the tabs.
    private int header = -1;
    private boolean navigating;
    private int lastX, lastY;
    @Nullable private Component problem;
    private Function<ResourceLocation, ResourceLocation> selectedFuel = id -> null;
    private BiPredicate<PlanView.Candidate, ResourceLocation> applyFuel = (candidate, item) -> false;
    @Nullable private ResourceLocation pendingFuel;
    @Nullable private RecipeFuelPicker picker;
    private int fuelBatches;
    private boolean root;

    RecipeChoicePage(Consumer<PlanView.Candidate> choose, Map<ResourceLocation, CraftingResultCode> probes, Runnable automatic) {
        super(0, 0, 0, 0, text("choose_recipe"));
        this.choose = choose;
        this.automatic = automatic;
        this.probes = probes;
    }

    void resize(int screenWidth, int screenHeight) {
        // 鼠标翻页只定位到整页。缩窄时优先保住这一页上可见的选择，键盘导航则跟随焦点。
        // A mouse page turn targets the page. On resize keep a visible selection, or follow explicit keyboard focus.
        if (!navigating) {
            for (int i = 0; i < cards.size(); i++) if (cardBounds(i) != null && selected(cards.get(i).candidate().recipe())) {
                focus = i;
                break;
            }
        }
        moving = false;
        this.screenWidth = screenWidth;
        this.screenHeight = screenHeight;
        layout();
    }

    void open() {
        backFromFuel();
        fuelBatches = 0;
        root = false;
        selected = Set.of();
        category = null;
        candidates = List.of();
        problem = null;
        truncated = loaded = refreshing = false;
        header = -1;
        layout();
    }

    void target(Component target, Set<ResourceLocation> selection) {
        setMessage(target);
        selected = Set.copyOf(selection);
        updateFuel();
    }

    void fuelActions(Function<ResourceLocation, ResourceLocation> selected,
            BiPredicate<PlanView.Candidate, ResourceLocation> apply) {
        selectedFuel = selected;
        applyFuel = apply;
    }

    void fuelBatches(int batches, boolean root) {
        fuelBatches = Math.max(0, batches);
        this.root = root;
    }

    // 根配方的次数由滑块指定。换中间做法后批次数需重新规划，这时只估一次。
    // The slider fixes the root batch count. Another intermediate route needs replanning, so estimate one run.
    private int batches(ResourceLocation recipe) {
        return root || selected(recipe) ? fuelBatches : 0;
    }
    @Nullable RecipeFuelPicker fuelPicker() { return picker; }

    // 火苗入口只记录做法身份。等当前节点的候选到达后再打开，绝不借用上一节点的配方。
    // A graph shortcut holds just the recipe ID until this node's own candidates arrive.
    void requestFuel(ResourceLocation recipe) {
        pendingFuel = recipe;
        if (loaded && !refreshing) updateFuel();
    }

    private void updateFuel() {
        for (var card : candidates) card.selectFuel(selectedFuel.apply(card.candidate().recipe()));
        if (!loaded || refreshing) return;
        if (picker != null) {
            if (candidates.stream().noneMatch(card -> picker.matches(card, selected(card.candidate().recipe())))) backFromFuel();
            else picker.refreshStock(batches(picker.recipe()));
        }
        if (pendingFuel == null) return;
        for (var card : candidates) if (card.candidate().recipe().equals(pendingFuel)) {
            openFuel(card);
            break;
        }
        pendingFuel = null;
    }

    private void openFuel(RecipeChoiceCard card) {
        if (card.pattern() == null || !card.pattern().selectableFuel()
                || card.candidate().rejection() == CraftingResultCode.UNSUPPORTED_RECIPE) return;
        var id = card.candidate().recipe();
        picker = new RecipeFuelPicker(card, selected(id), batches(id), stockedOnly, applyFuel);
        picker.position(viewport, bodyBounds(), filter);
        moving = false;
    }

    boolean backFromFuel() {
        boolean active = pendingFuel != null || picker != null;
        if (picker != null) stockedOnly = picker.stockedOnly();
        pendingFuel = null;
        picker = null;
        if (active) {
            moving = false;
            // Esc 后的按键跟随原做法。上帧指针还在燃料列表上，不能用它覆盖配方焦点。
            // After Esc, keep the recipe focus until pointer motion. The previous frame belonged to the picker.
            navigating = true;
        }
        return active;
    }

    void show(PlanView.Choices choices) {
        boolean first = !loaded;
        loaded = true;
        problem = null;
        refreshing = false;
        truncated = choices.truncated();
        // 先排可直接对比的原料组，避免零散的单一做法把成对的炉类配方挤到两页。
        // Place comparable groups first so isolated recipes don't split pairs across pages.
        // 同一节点连续切换时，跳过现货的证据要和探测结论一起保留。
        // Switching within one demand must retain the stock-skip observation with its probe verdict.
        var previous = candidates.stream().filter(card -> probes.containsKey(card.candidate().recipe()))
                .collect(Collectors.toMap(card -> card.candidate().recipe(), card -> card));
        var groups = choices.candidates().stream().map(candidate -> {
            var card = previous.get(candidate.recipe());
            return card != null && card.candidate().rejection() == candidate.rejection()
                    && card.candidate().gridSize() == candidate.gridSize()
                    && ItemStack.matches(card.candidate().output(), candidate.output()) ? card : new RecipeChoiceCard(candidate);
        })
                .collect(Collectors.groupingBy(RecipeChoiceCard::inputKey, TreeMap::new, Collectors.toList()));
        var byStation = Comparator.comparing(RecipeChoiceCard::station, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(card -> card.candidate().recipe());
        candidates = groups.values().stream().sorted(Comparator.comparingInt(List<RecipeChoiceCard>::size).reversed())
                .flatMap(group -> group.stream().sorted(byStation)).toList();
        layout();
        if (first) locateSelection();
        updateFuel();
    }

    void observe(ResourceLocation recipe, PlanView view, List<String> paths) {
        for (var card : candidates) if (card.candidate().recipe().equals(recipe)) card.observe(view, paths);
    }

    void report(Component message) { problem = message; }
    void invalidate() { refreshing = true; }

    RecipeChoiceCard.Verdict result(RecipeChoiceCard card) {
        if (refreshing || !ClientBrowsePlanner.ready()) return RecipeChoiceCard.Verdict.UNKNOWN;
        return new RecipeChoiceCard.Verdict(card.candidate().rejection(), probes.get(card.candidate().recipe()));
    }

    /** 仅已确认缺少的工作环境可隐藏。探测回复不经过布局，不能把鼠标下的图样换掉。
     * Only confirmed absence hides a station. Probe replies never affect layout or the recipe under the pointer. */
    private int hiddenStations() {
        int mask = 0;
        if (currentOnly) for (var card : candidates)
            if (RecipeChoiceCard.environment(card.station()) == StationStatus.ABSENT) mask |= card.station().bit();
        return mask;
    }

    void updateEnvironment() {
        if (hidden != hiddenStations()) layout();
    }

    private void layout() {
        var focusedId = cards.isEmpty() ? null : cards.get(focus).candidate().recipe();
        int control = header - tabs.size();
        var focusedStation = header < 0 || control >= 0 ? null : tabs.station(header);
        hidden = hiddenStations();
        var stations = EnumSet.noneOf(WorkstationCapability.class);
        for (var card : candidates) if (card.station() != null && (card.station().bit() & hidden) == 0)
            stations.add(card.station());
        if (category != null && !stations.contains(category)) category = null;
        cards = candidates.stream().filter(card -> category != null ? card.station() == category
                : card.station() == null || stations.contains(card.station())).toList();

        // 以节点全部候选决定面板大小。只有一两张图样时收紧面板，切换标签、翻页和筛选时控件留在原处。
        // Size to the node, not the filtered subset. Small sets stay compact and controls stay put across tabs and pages.
        int count = Math.max(1, candidates.size());
        mixed = category == null && stations.size() > 1;
        width = Math.min(192, screenWidth);
        int step = RecipeChoiceCard.MIN_HEIGHT + GAP;
        int fixed = TAB_HEIGHT + HEADER + INSET - GAP;
        capacity = Math.clamp((screenHeight - fixed) / step, 1, count);
        // 初次打开尽量让出底部的缺口和消耗栏。紧凑模式只收起留白，槽位尺寸和页容量不变。
        // Initially leave the graph footer readable. Compact only the padding, never the slots or page capacity.
        int canvas = screenHeight - 62;
        int frame = TAB_HEIGHT + HEADER + INSET;
        boolean compact = fixed + capacity * step > canvas
                && frame + capacity * RecipeCardDiagram.HEIGHT + (capacity - 1) * 2 <= canvas;
        rowHeight = compact ? RecipeCardDiagram.HEIGHT : RecipeChoiceCard.MIN_HEIGHT;
        rowGap = compact ? 2 : GAP;
        height = frame + capacity * rowHeight + (capacity - 1) * rowGap;
        if (!placed) {
            setPosition(Math.max(6, (screenWidth / 2 - width) / 2), Math.max(0, (canvas - height) / 2));
            placed = loaded;
        }
        if (partlyOutside || moving) clampToGrip(getX(), getY());
        else setPosition(Mth.clamp(getX(), 0, screenWidth - width), Mth.clamp(getY(), 0, screenHeight - height));

        tabs.layout(stations, width);
        if (header >= 0) header = control >= 0 ? tabs.size() + control : Math.max(0, tabs.indexOf(focusedStation));
        if (navigating) tabs.reveal(header);
        // 按本组最宽的页码留位，翻页时标题和箭头不动。
        // Reserve the widest counter in this group so neither the title nor the arrows move on a page turn.
        counterWidth = 0;
        for (int i = 1; i <= pageCount(); i++)
            counterWidth = Math.max(counterWidth, Minecraft.getInstance().font.width(i + "/" + pageCount()));
        positionControls();
        focus = 0;
        for (int i = 0; i < cards.size(); i++) if (cards.get(i).candidate().recipe().equals(focusedId)) {
            focus = i;
            break;
        }
    }

    private void positionControls() {
        tabs.position(getX(), getY(), width);
        int top = getY() + TAB_HEIGHT;
        filter = new ScreenRectangle(getRight() - 34, top + 6, 26, 16);
        reset = new ScreenRectangle(filter.left() - 24, top + 4, 20, 20);
        viewport = new ScreenRectangle(getX() + INSET, top + HEADER, width - 2 * INSET,
                getBottom() - INSET - top - HEADER);
        if (picker != null) picker.position(viewport, bodyBounds(), filter);
    }

    ScreenRectangle bodyBounds() {
        return new ScreenRectangle(getX(), getY() + TAB_HEIGHT, width, height - TAB_HEIGHT);
    }

    ScreenRectangle gripBounds(int corner) {
        return new ScreenRectangle((corner & 1) == 0 ? getX() : getRight() - GRIP,
                corner < 2 ? getY() + TAB_HEIGHT : getBottom() - GRIP, GRIP, GRIP);
    }

    // 分别在横纵方向留出完整的角。两者的交集始终是主体，不能把透明的标签行算作可抓区域。
    // The two visible edge strips meet at a complete body corner. Never rely on empty space between tabs.
    private void clampToGrip(int x, int y) {
        int keep = GRIP + 4;
        setPosition(Mth.clamp(x, keep - width, screenWidth - keep),
                Mth.clamp(y, keep - height, screenHeight - TAB_HEIGHT - keep));
    }

    ScreenRectangle automaticBounds() { return reset; }
    ScreenRectangle titleBounds() {
        int end = pageCount() == 1 ? reset.left() : previousBounds().left();
        return new ScreenRectangle(getX() + 4, reset.top(), end - getX() - 6, reset.height());
    }

    boolean over(double x, double y) {
        return inside(bodyBounds(), x, y) || (picker == null ? inside(tabs.row(), x, y) : picker.overTab(x, y));
    }

    List<RecipeChoiceCard> cards() { return cards; }
    // 链图可以直达被「仅当前环境」隐藏的做法。失效与权限由详情会话另行检查。
    // Graph shortcuts can reach a candidate hidden by the environment filter. The session checks freshness and access.
    boolean hasCandidate(ResourceLocation recipe) {
        return candidates.stream().anyMatch(card -> card.candidate().recipe().equals(recipe));
    }
    boolean currentOnly() { return currentOnly; }
    boolean selected(ResourceLocation id) { return selected.contains(id); }
    @Nullable WorkstationCapability category() { return category; }
    ScreenRectangle viewport() { return viewport; }
    ScreenRectangle filterBounds() { return filter; }
    int pageCount() { return Math.max(1, Math.ceilDiv(cards.size(), capacity)); }
    int pageIndex() { return focus / capacity; }

    @Nullable ScreenRectangle tabBounds(@Nullable WorkstationCapability station) {
        return tabs.bounds(tabs.indexOf(station));
    }

    @Nullable ScreenRectangle stationPreviousBounds() { return tabs.previous(); }
    @Nullable ScreenRectangle stationNextBounds() { return tabs.next(); }
    @Nullable ScreenRectangle previousBounds() { return arrowBounds(-1); }
    @Nullable ScreenRectangle nextBounds() { return arrowBounds(1); }
    private ScreenRectangle arrowBounds(int direction) {
        if (pageCount() == 1) return null;
        int x = reset.left() - 3 - ARROW_HIT;
        if (direction < 0) x -= ARROW_HIT + counterWidth + 4;
        return new ScreenRectangle(x, reset.top(), ARROW_HIT, reset.height());
    }

    // 命中与绘制共用同一坐标。末页空位和其它页的配方没有命中区域。
    // Rendering and input share these bounds. Off-page recipes and empty cells have no hit target.
    @Nullable ScreenRectangle cardBounds(int index) {
        int first = pageIndex() * capacity;
        int count = Math.min(capacity, cards.size() - first);
        int local = index - first;
        if (local < 0 || local >= count) return null;
        return new ScreenRectangle(viewport.left(), viewport.top() + local * (rowHeight + rowGap), viewport.width(), rowHeight);
    }

    @Nullable ScreenRectangle diagramBounds(int index) {
        var box = cardBounds(index);
        return box == null ? null : RecipeChoiceCard.diagramBounds(box);
    }

    @Nullable ScreenRectangle fuelBounds(int index) {
        var box = cardBounds(index);
        return box == null || picker != null ? null : cards.get(index).fuelBounds(box);
    }

    private void locateSelection() {
        focus = 0;
        for (int i = 0; i < cards.size(); i++) if (selected(cards.get(i).candidate().recipe())) {
            focus = i;
            break;
        }
    }

    static boolean inside(@Nullable ScreenRectangle box, double x, double y) {
        return box != null && x >= box.left() && x < box.right() && y >= box.top() && y < box.bottom();
    }

    private void activateHeader(int index) {
        header = index;
        if (index == tabs.size()) {
            automatic.run();
            return;
        }
        if (index == tabs.size() + 1) currentOnly = !currentOnly;
        else category = tabs.station(index);
        layout();
        locateSelection();
    }

    private void turn(int step) {
        int next = pageIndex() + step;
        if (next < 0 || next >= pageCount()) return;
        focus = Math.min(cards.size() - 1, focus + step * capacity);
        header = -1;
    }

    @Override protected boolean clicked(double x, double y) {
        return over(x, y);
    }

    @Override protected void onDrag(double x, double y, double dx, double dy) {
        if (!moving) return;
        // 只平移命中框。拖动不重新分类、探测或改变页码。
        // Move hit boxes only. Dragging must not refilter, probe or turn a page.
        clampToGrip((int) x - offsetX, (int) y - offsetY);
        partlyOutside = getX() < 0 || getY() < 0 || getRight() > screenWidth || getBottom() > screenHeight;
        positionControls();
    }

    @Override public void onRelease(double x, double y) { moving = false; }

    @Override public void onClick(double x, double y, int button) {
        navigating = false;
        boolean control = picker != null ? inside(filter, x, y) || picker.pager(x, y) : inside(reset, x, y) || inside(filter, x, y)
                || inside(previousBounds(), x, y) || inside(nextBounds(), x, y);
        moving = !control && inside(bodyBounds(), x, y) && y < viewport.top();
        for (int i = 2; i < 4; i++) moving |= inside(gripBounds(i), x, y);
        if (moving) {
            placed = true;
            offsetX = (int) x - getX();
            offsetY = (int) y - getY();
        } else if (picker != null) {
            if (picker.click(x, y)) backFromFuel();
        } else if (inside(stationPreviousBounds(), x, y)) tabs.scroll(-1);
        else if (inside(stationNextBounds(), x, y)) tabs.scroll(1);
        else if (inside(reset, x, y)) activateHeader(tabs.size());
        else if (inside(filter, x, y)) activateHeader(tabs.size() + 1);
        else if (inside(previousBounds(), x, y)) turn(-1);
        else if (inside(nextBounds(), x, y)) turn(1);
        else if (inside(viewport, x, y)) {
            for (int i = 0; i < cards.size(); i++) if (inside(cardBounds(i), x, y)) {
                focus = i;
                header = -1;
                if (inside(fuelBounds(i), x, y)) openFuel(cards.get(i));
                else choose.accept(cards.get(i).candidate());
                return;
            }
        } else for (int i = 0; i < tabs.size(); i++) if (inside(tabs.bounds(i), x, y)) {
            activateHeader(i);
            return;
        }
    }

    @Override public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        if (!visible || !over(x, y) || vertical == 0) return false;
        navigating = false;
        // 到达标签边界仍消费滚轮，不能顺势翻配方页或平移底下的链图。
        // Consume the wheel even at a tab boundary. Never turn a recipe page or pan the graph underneath.
        int step = vertical > 0 ? -1 : 1;
        if (picker != null) picker.turn(step);
        else if (inside(tabs.row(), x, y)) tabs.scroll(step);
        else turn(step);
        return true;
    }

    @Override public void setFocused(boolean focused) {
        if (focused && !isFocused()) navigating = Minecraft.getInstance().getLastInputType().isKeyboard();
        super.setFocused(focused);
    }

    @Override public boolean keyPressed(int key, int scan, int modifiers) {
        if (picker != null) {
            navigating = true;
            if (picker.key(key)) backFromFuel();
            return true;
        }
        switch (key) {
            case GLFW_KEY_F -> {
                // 鼠标可以直接指向另一行的燃料格。键盘移动过后，F 跟随键盘焦点。
                // The pointer may rest on another row's fuel. After navigation F follows keyboard focus.
                if (!navigating) for (int i = 0; i < cards.size(); i++) if (inside(cardBounds(i), lastX, lastY)) {
                    focus = i;
                    header = -1;
                    break;
                }
                if (header < 0 && !cards.isEmpty()) openFuel(cards.get(focus));
            }
            case GLFW_KEY_HOME -> header = 0;
            case GLFW_KEY_END -> header = tabs.size() + 1;
            case GLFW_KEY_PAGE_UP -> turn(-1);
            case GLFW_KEY_PAGE_DOWN -> turn(1);
            case GLFW_KEY_ENTER, GLFW_KEY_KP_ENTER, GLFW_KEY_SPACE -> {
                // 鼠标可能刚把焦点标签滚出视野。首次确认只找回焦点，避免选中看不见的分类。
                // The mouse may have scrolled a focused tab away. Reveal it before allowing activation.
                if (header >= 0) {
                    if (header >= tabs.size() || tabs.bounds(header) != null) activateHeader(header);
                } else if (!cards.isEmpty()) choose.accept(cards.get(focus).candidate());
            }
            case GLFW_KEY_LEFT, GLFW_KEY_RIGHT -> {
                int step = key == GLFW_KEY_RIGHT ? 1 : -1;
                if (header >= 0) header = Mth.clamp(header + step, 0, tabs.size() + 1);
                else if (!cards.isEmpty()) focus = Mth.clamp(focus + step, 0, cards.size() - 1);
            }
            case GLFW_KEY_UP -> {
                if (focus == 0 || header >= 0) header = tabs.indexOf(category);
                else focus--;
            }
            case GLFW_KEY_DOWN -> {
                if (cards.isEmpty()) header = tabs.size() + 1;
                else if (header >= 0) header = -1;
                else focus = Math.min(focus + 1, cards.size() - 1);
            }
            default -> { return false; }
        }
        tabs.reveal(header);
        navigating = true;
        return true;
    }

    private List<Component> headerTooltip(int index) {
        if (index == tabs.size()) return List.of(text("automatic"));
        return index < tabs.size() ? tabs.tooltip(index) : List.of(
                CommonComponents.optionStatus(text("current_only"), currentOnly), text("current_only_hint"));
    }

    @Override protected void updateWidgetNarration(NarrationElementOutput narration) {
        narration.add(NarratedElementType.TITLE, getMessage());
        if (picker != null) {
            narration.add(NarratedElementType.USAGE, picker.narration().toArray(Component[]::new));
            return;
        }
        if (!badge().isEmpty()) narration.add(NarratedElementType.HINT, notice());
        if (header >= 0) narration.add(NarratedElementType.USAGE, headerTooltip(header).toArray(Component[]::new));
        else if (!cards.isEmpty()) {
            var card = cards.get(focus);
            if (selected(card.candidate().recipe())) narration.add(NarratedElementType.POSITION, text("selected"));
            narration.add(NarratedElementType.USAGE, card.narration(result(card)).toArray(Component[]::new));
        }
    }

    private Component notice() {
        return problem != null ? problem : truncated ? text("choices_truncated") : Component.empty();
    }

    String badge() {
        return problem != null ? "!" : truncated ? text("some_choices").getString() : "";
    }

    String title() {
        var font = Minecraft.getInstance().font;
        int room = titleBounds().width() - font.width(badge()) - 12;
        String name = getMessage().getString();
        if (font.width(name) <= room) return name;
        return font.plainSubstrByWidth(name, Math.max(0, room - font.width("…"))) + "…";
    }

    void background(GuiGraphics g) {
        updateEnvironment();
        if (picker == null) tabs.background(g, category, false);
        else picker.background(g);
        var box = bodyBounds();
        panelBand(g, box.top(), 5, 0, 5);
        panelBand(g, box.top() + 5, box.height() - 10, 5, 1);
        panelBand(g, box.bottom() - 5, 5, 131, 5);
        if (picker == null) tabs.background(g, category, true);
    }

    // 原版创造栏的主体占 195×136。四角各保留 5×5，中央沿标题空白处取样，避开原版物品格。
    // Keep the 5×5 corners of the 195×136 creative panel. Stretch a blank title strip past the native slots.
    private void panelBand(GuiGraphics g, int y, int h, int v, int sourceHeight) {
        g.blit(PANEL_TEXTURE, getX(), y, 5, h, 0, v, 5, sourceHeight, 256, 256);
        g.blit(PANEL_TEXTURE, getX() + 5, y, width - 10, h, 5, v, 185, sourceHeight, 256, 256);
        g.blit(PANEL_TEXTURE, getRight() - 5, y, 5, h, 190, v, 5, sourceHeight, 256, 256);
    }

    static void drawArrow(GuiGraphics g, ScreenRectangle box, int direction, boolean enabled, boolean station, int mx, int my) {
        String sprite = "recipe_book/page_" + (direction == 1 ? "forward" : "backward")
                + (enabled && inside(box, mx, my) ? "_highlighted" : "");
        int x = box.left() + (box.width() - 8) / 2, y = box.top() + (box.height() - 11) / 2;
        if (station) y += 4;
        g.blitSprite(ResourceLocation.withDefaultNamespace(sprite), x, y, 8, 11);
        if (!enabled) g.fill(x, y, x + 8, y + 11, station ? 0xb38b8b8b : 0x99c6c6c6);
    }

    static void drawFilter(GuiGraphics g, ScreenRectangle box, boolean enabled, boolean highlight) {
        String sprite = "recipe_book/filter_" + (enabled ? "enabled" : "disabled") + (highlight ? "_highlighted" : "");
        g.blitSprite(ResourceLocation.withDefaultNamespace(sprite), box.left(), box.top(), box.width(), box.height());
    }

    private void drawPager(GuiGraphics g, int mx, int my) {
        if (stationPreviousBounds() != null) {
            drawArrow(g, stationPreviousBounds(), -1, tabs.canScroll(-1), true, mx, my);
            drawArrow(g, stationNextBounds(), 1, tabs.canScroll(1), true, mx, my);
        }
        if (pageCount() == 1) return;
        var font = Minecraft.getInstance().font;
        String counter = (pageIndex() + 1) + "/" + pageCount();
        int center = (previousBounds().right() + nextBounds().left()) / 2;
        g.drawString(font, counter, center - font.width(counter) / 2, filter.top() + 4, 0xff404040, false);
        drawArrow(g, previousBounds(), -1, pageIndex() > 0, false, mx, my);
        drawArrow(g, nextBounds(), 1, pageIndex() + 1 < pageCount(), false, mx, my);
    }

    @Override protected void renderWidget(GuiGraphics g, int mx, int my, float tick) {
        var mc = Minecraft.getInstance();
        var font = mc.font;
        // 移动鼠标不会重置原版的键盘输入标志。无需点击配方就能重新查看槽位提示。
        // Vanilla keeps its keyboard flag on pointer motion. Hover must resume without clicking a recipe.
        if (mx != lastX || my != lastY) navigating = false;
        lastX = mx;
        lastY = my;
        boolean keyboard = isFocused() && navigating;
        // 窗口可能部分出屏，-1 也可能命中真实槽位。 / Even -1 can hit a slot when the window is off-screen.
        if (moving || keyboard || !over(mx, my)) mx = my = Integer.MIN_VALUE;
        if (picker != null) {
            picker.draw(g, mx, my, keyboard, screenWidth, screenHeight);
            return;
        }
        List<Component> tooltip = List.of();
        int tx = mx, ty = my;
        var badge = badge();
        var title = title();
        g.drawString(font, title, getX() + 10, filter.top() + 4, 0xff404040, false);
        g.drawString(font, badge, titleBounds().right() - 2 - font.width(badge), filter.top() + 4, 0xff803000, false);
        if (!keyboard && inside(titleBounds(), mx, my)) {
            if (!badge.isEmpty()) tooltip = List.of(getMessage(), notice());
            else if (!title.equals(getMessage().getString())) tooltip = List.of(getMessage());
        }

        for (int i = 0; i <= tabs.size() + 1; i++) {
            var box = i == tabs.size() ? reset : i > tabs.size() ? filter : tabs.bounds(i);
            if (box == null) continue;
            boolean highlight = keyboard ? header == i : inside(box, mx, my);
            if (i == tabs.size()) {
                CraftingPlanOverlay.drawRefresh(g, box.left(), box.top(), highlight, true, false);
            } else if (i > tabs.size()) {
                drawFilter(g, box, currentOnly, highlight);
            } else tabs.icon(g, i, box, tabs.station(i) == category, keyboard && highlight);
            if (highlight) {
                tooltip = headerTooltip(i);
                if (keyboard) tx = box.left();
                ty = box.bottom() + 18;
            }
        }

        if (cards.isEmpty()) {
            var label = text(loaded ? "no_choices" : "waiting");
            g.drawString(font, label, getX() + (width - font.width(label)) / 2,
                    viewport.top() + (viewport.height() - 9) / 2, 0xff404040, false);
        }
        var stack = ItemStack.EMPTY;
        for (int i = 0; i < cards.size(); i++) {
            var box = cardBounds(i);
            if (box == null) continue;
            var card = cards.get(i);
            boolean highlight = keyboard ? header < 0 && focus == i : inside(box, mx, my);
            if (i % capacity > 0) g.hLine(box.left() + 4, box.right() - 5, box.top() - rowGap / 2, 0xffaeaeae);
            var verdict = result(card);
            var hover = card.draw(g, box, mx, my, selected(card.candidate().recipe()), keyboard && highlight, mixed, verdict);
            if (!highlight) continue;
            if (keyboard) {
                tx = box.left();
                ty = box.bottom();
                tooltip = card.tooltip(verdict);
            } else {
                stack = hover.stack();
                tooltip = hover.lines();
            }
        }
        drawPager(g, mx, my);
        if (tooltip.isEmpty() && stack.isEmpty()) return;
        tx = Mth.clamp(tx, 0, screenWidth - 1);
        ty = Mth.clamp(ty, 0, screenHeight - 1);
        if (!stack.isEmpty()) {
            var contents = new ArrayList<>(Screen.getTooltipFromItem(mc, stack));
            contents.addAll(tooltip);
            g.renderTooltip(font, contents, stack.getTooltipImage(), stack, tx, ty);
        } else g.renderComponentTooltip(font, tooltip, tx, ty);
    }

}
