package org.craftablemc.craftable.client;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import javax.annotation.Nullable;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import org.craftablemc.craftable.api.CraftingResultCode;
import org.craftablemc.craftable.client.recipebook.ClientBrowsePlanner;
import org.craftablemc.craftable.client.recipebook.ClientBrowsePlanner.StationStatus;
import org.craftablemc.craftable.client.recipebook.RecipeButtonVisualState;
import org.craftablemc.craftable.planner.PlanView;
import org.craftablemc.craftable.workstation.WorkstationCapability;

import static org.craftablemc.craftable.client.CraftingPlanOverlay.text;

/** 卡片身份和图样来自本次候选投影。工作环境、整链结论和当前选择是三个独立信号。
 * Card identity and pattern belong to the current projection. Station, chain verdict and selection are independent. */
final class RecipeChoiceCard {
    static final int MIN_HEIGHT = RecipeCardDiagram.HEIGHT + 6, MIN_WIDTH = RecipeCardDiagram.WIDTH + 30;
    private boolean skipped;
    private final PlanView.Candidate candidate;
    @Nullable private RecipeCardPattern pattern;
    private long lastFrame = -1;
    @Nullable private final WorkstationCapability station;
    private final ItemStack output;

    RecipeChoiceCard(PlanView.Candidate candidate) {
        this.candidate = candidate;
        output = candidate.output();
        pattern = RecipeCardPattern.forCandidate(candidate);
        station = pattern == null ? null : pattern.workstation();
    }

    PlanView.Candidate candidate() { return candidate; }
    @Nullable RecipeCardPattern pattern() { return pattern; }
    @Nullable WorkstationCapability station() { return station; }

    void selectFuel(@Nullable ResourceLocation id) {
        if (pattern == null || !pattern.selectableFuel()) return;
        var item = id == null ? null : BuiltInRegistries.ITEM.getOptional(id).orElse(null);
        if (item != pattern.selectedFuel()) pattern = new RecipeCardPattern(pattern.step(), item);
    }

    @Nullable ScreenRectangle fuelBounds(ScreenRectangle box) {
        if (pattern == null || !pattern.step().requiresFuel()) return null;
        var area = diagramBounds(box);
        // 接水的两种桶会改变燃料格的位置。点击跟随上次实际绘制，不重新取一帧。
        // The two bucket layouts move the fuel slot. Click what was drawn, even across a rotation boundary.
        return RecipeCardDiagram.fuelBounds(pattern, area.left(), area.top(),
                lastFrame < 0 ? Minecraft.getInstance().level.getGameTime() / 30 : lastFrame);
    }

    // 已有成品能满足中间需求。整链可完成，不代表这张卡上的做法已解锁或能执行。
    // Stock can satisfy an intermediate demand. A successful chain need not run or unlock this specific recipe.
    record Verdict(@Nullable CraftingResultCode rejection, @Nullable CraftingResultCode chain) {
        static final Verdict UNKNOWN = new Verdict(null, null);
    }

    // 仅按静态原料把可比的做法放到一起，不按资源或异步探测结果排序，更不合并配方身份。
    // Group comparable methods by static input only. Never sort by live probes or merge recipe identities.
    String inputKey() {
        if (pattern != null) for (var ingredient : pattern.ingredients()) {
            var options = ingredient.getItems();
            if (options.length > 0) return BuiltInRegistries.ITEM.getKey(options[0].getItem()).toString();
        }
        return "";
    }

    static StationStatus environment(@Nullable WorkstationCapability station) {
        return station == null ? StationStatus.UNKNOWN : ClientBrowsePlanner.stationStatus(station);
    }

    static List<Component> stationTooltip(WorkstationCapability station) {
        var name = WorkstationIcon.forStation(station).name();
        return switch (environment(station)) {
            case AVAILABLE -> List.of(name);
            case ABSENT -> List.of(name, text("station_absent"));
            case UNAVAILABLE -> List.of(name, text("station_busy"));
            case UNKNOWN -> List.of(name, text("station_unknown"));
        };
    }

    private Component method() {
        if (pattern == null || station == null) return text("candidate_layout_unavailable");
        var name = WorkstationIcon.forStation(station).name();
        if (pattern.collectsWater()) return name.copy().append(" · ").append(text("candidate_collect_water"));
        var grid = switch (pattern.gridSize()) {
            case 2 -> text("candidate_inventory_grid");
            case 3 -> text("candidate_workbench", name);
            default -> name;
        };
        return pattern.shapeless() ? text("candidate_shapeless", grid) : grid;
    }

    // 中间物可能直接来自库存。只有完整探测的真实操作能证明该步骤是否被用到。
    // Stock can satisfy an intermediate. Check the actual operations of a complete probe, never the explanation graph.
    void observe(PlanView view, List<String> paths) {
        skipped = view.complete() && view.code() == CraftingResultCode.CREATED
                && view.operations().stream().noneMatch(o -> candidate.recipe().equals(o.recipe()) && paths.contains(o.path()));
    }

    private boolean skipped(Verdict verdict) {
        return verdict.chain() == CraftingResultCode.CREATED && (skipped || verdict.rejection() != null);
    }

    private boolean hasPendingOrder() {
        return pattern != null && pattern.cooking() != null && Boolean.FALSE.equals(ClientBrowsePlanner.timeCompression())
                && FurnaceProgressOverlay.current() != null;
    }

    // 旁白读出图样，键盘聚焦时说明做法和结论。鼠标只读所指的部位。
    // Narrate the pattern, summarize the focused recipe for keyboard users and show only the pointed part on hover.
    List<Component> narration(Verdict verdict) {
        var lines = new ArrayList<Component>();
        lines.add(text("item_count", output.getCount(), output.getHoverName()));
        lines.addAll(tooltip(verdict));
        if (pattern == null) return lines;
        // 指定熔岩桶后只有一个投入同时供热和接水。旁白也不能再把两种桶念作任选的原料。
        // A pinned lava bucket does both jobs. Narration must not offer a second choice of container.
        lines.addAll(inputLines(pattern.collectsWater() && pattern.selectedFuel() != null
                ? List.of(pattern.ingredients().getFirst()) : pattern.ingredients()));
        if (!pattern.byproduct().isEmpty())
            lines.add(text(pattern.collectsWater() ? "byproduct" : "remainder").copy().append(" ").append(pattern.byproduct().getHoverName()));
        var cost = pattern.cost();
        if (cost != null) {
            lines.addAll(cost.timeTooltip());
            if (pattern.selectedFuel() != null) lines.addAll(cost.fuelTooltip(0));
            else if (pattern.collectsWater()) lines.add(text("bucket_fuel"));
            else lines.add(text(pattern.cooking().requiresFuel() ? "needs_fuel" : "no_fuel"));
        }
        return lines;
    }

    List<Component> tooltip(Verdict verdict) {
        var lines = new ArrayList<Component>();
        lines.add(method());
        lines.addAll(summary(verdict, environment(station)));
        if (pattern != null && pattern.selectableFuel()) {
            if (pattern.selectedFuel() != null)
                lines.add(text("fuel_name", new ItemStack(pattern.selectedFuel()).getHoverName()));
            lines.add(text("fuel_shortcut"));
        }
        return lines;
    }

    private List<Component> summary(Verdict verdict, StationStatus status) {
        var lines = new ArrayList<Component>();
        var result = verdict.chain();
        var rejection = verdict.rejection();
        if (rejection != null) lines.add(reason(rejection, status));
        else if (status == StationStatus.UNAVAILABLE) lines.add(text("station_busy"));
        else if (status == StationStatus.ABSENT) lines.add(text("station_absent"));
        else if (hasPendingOrder() && !skipped(verdict)) lines.add(text("order_pending"));

        if (skipped(verdict)) lines.add(text("chain_skips_recipe"));
        else if (result == CraftingResultCode.PARTIAL_CREATED) lines.add(text("chain_partial"));
        else if (lines.isEmpty()) {
            if (result == null) lines.add(text("chain_unknown"));
            else if (result == CraftingResultCode.CREATED) lines.add(text("chain_possible"));
            else if (result == CraftingResultCode.MISSING_WORKSTATION && status == StationStatus.AVAILABLE)
                lines.add(text("chain_station"));
            else lines.add(reason(result, status));
        }
        return lines;
    }

    private static Component reason(CraftingResultCode reason, StationStatus status) {
        if (reason == CraftingResultCode.MISSING_WORKSTATION) {
            if (status == StationStatus.ABSENT) return text("station_absent");
            if (status == StationStatus.UNAVAILABLE) return text("station_busy");
        }
        return Component.translatable("reason.craftable." + reason.name().toLowerCase(Locale.ROOT));
    }

    // 槽底只提示当前探测结果。尚未探明、物品链跳过该步骤时保留原版槽底。
    // Tint only the probed result. Unresolved and skipped recipes keep the native slot.
    RecipeButtonVisualState outputState(Verdict verdict, StationStatus status) {
        var result = verdict.chain() != null ? verdict.chain() : verdict.rejection();
        if (result == null || result == CraftingResultCode.SEARCH_BUDGET_EXCEEDED || skipped(verdict)
                || status == StationStatus.UNKNOWN) return RecipeButtonVisualState.UNKNOWN;
        if (result == CraftingResultCode.PARTIAL_CREATED) return RecipeButtonVisualState.PARTIAL;
        return result == CraftingResultCode.CREATED && status == StationStatus.AVAILABLE && !hasPendingOrder()
                ? RecipeButtonVisualState.CRAFTABLE : RecipeButtonVisualState.BLOCKED;
    }

    static ScreenRectangle diagramBounds(ScreenRectangle box) {
        return new ScreenRectangle(box.left() + 24, box.top() + (box.height() - RecipeCardDiagram.HEIGHT) / 2,
                RecipeCardDiagram.WIDTH, RecipeCardDiagram.HEIGHT);
    }

    /** 图样不因探测状态或工作站筛选而移位。槽位提示在所有配方绘完后再画。
     * Filters and verdicts never shift the diagram. The page draws slot tooltips after all recipes. */
    RecipeCardDiagram.Hover draw(GuiGraphics g, ScreenRectangle box, int mx, int my, boolean selected,
            boolean keyboardFocused, boolean showStation, Verdict verdict) {
        int x = box.left(), y = box.top();
        if (keyboardFocused) g.renderOutline(x, y, box.width(), box.height(), 0xffffffff);
        if (selected) g.fill(x, y + 4, x + 2, box.bottom() - 4, 0xff595959);
        var status = environment(station);
        var area = diagramBounds(box);
        boolean stationHover = false;
        if (showStation && station != null) {
            WorkstationIcon.forStation(station).draw(g, x + 4, y + 3, status == StationStatus.ABSENT, 0x9ec6c6c6);
            stationHover = mx >= x + 3 && mx < x + 21 && my >= y + 2 && my < y + 20;
        }
        lastFrame = Minecraft.getInstance().level.getGameTime() / 30;
        var hover = RecipeCardDiagram.draw(g, area.left(), area.top(), output, pattern, lastFrame, mx, my,
                outputState(verdict, status), this::method, () -> summary(verdict, status));
        if (pattern == null) {
            var font = Minecraft.getInstance().font;
            g.drawString(font, font.substrByWidth(text("pattern_unknown"), 96).getString(),
                    x + 8, y + (box.height() - font.lineHeight) / 2, 0xff444444, false);
        }
        return stationHover ? new RecipeCardDiagram.Hover(ItemStack.EMPTY, stationTooltip(station)) : hover;
    }

    static List<Component> inputLines(List<Ingredient> ingredients) {
        // 完整集合按物品和组件分组，保留首个槽的展示顺序。只在分组之后截断名称。
        // Group by complete item/component sets. Keep the first slot's order and shorten names only after grouping.
        var groups = new LinkedHashMap<Set<List<?>>, CandidateInputGroup>();
        for (var ingredient : ingredients) if (!ingredient.isEmpty()) {
            var options = new LinkedHashMap<List<?>, ItemStack>();
            for (var option : ingredient.getItems())
                options.putIfAbsent(List.of(option.getItem(), option.getComponentsPatch()), option);
            if (options.isEmpty()) continue;
            groups.compute(options.keySet(), (key, previous) -> previous == null
                    ? new CandidateInputGroup(List.copyOf(options.values()), 1)
                    : new CandidateInputGroup(previous.options(), previous.count() + 1));
        }
        var lines = new ArrayList<Component>();
        for (var group : groups.values()) {
            var line = text("recipe_inputs").copy().append(" ");
            if (group.options().size() == 1) line.append(text("item_count", group.count(), group.options().getFirst().getHoverName()));
            else {
                var names = Component.empty();
                for (var option : group.options().stream().limit(3).toList()) {
                    if (!names.getString().isEmpty()) names.append(", ");
                    names.append(option.getHoverName());
                }
                if (group.options().size() > 3) names.append(", …");
                line.append(text("input_options", group.count(), names));
            }
            lines.add(line);
        }
        return lines;
    }

    private record CandidateInputGroup(List<ItemStack> options, int count) {}

}
