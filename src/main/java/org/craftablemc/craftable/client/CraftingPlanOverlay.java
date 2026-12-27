package org.craftablemc.craftable.client;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentUtils;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.craftablemc.craftable.Craftable;
import org.craftablemc.craftable.api.CraftingResultCode;
import org.craftablemc.craftable.client.recipebook.RecipeBookProjection;
import org.craftablemc.craftable.client.recipebook.ClientBrowsePlanner;
import org.craftablemc.craftable.config.CraftableClientConfig;
import org.craftablemc.craftable.execution.CraftingService;
import org.craftablemc.craftable.execution.CraftingSessions;
import org.craftablemc.craftable.network.CraftingDetailPayloads;
import org.craftablemc.craftable.network.CreateRecipeResultPayload;
import org.craftablemc.craftable.planner.CraftPlan;
import org.craftablemc.craftable.planner.CraftRequest;
import org.craftablemc.craftable.planner.PlanView;
import org.lwjgl.glfw.GLFW;

/**
 * 中文：嵌入父菜单的输入/渲染层，不替换 Minecraft 的当前 Screen，也不接管槽位生命周期。
 * 客户端线程独占其状态；同一时刻只跟踪一个详情/MAX/候选请求，代次屏障丢弃过时回复。
 * 预览不是执行授权；改变资源的确认超时后只显示未知结果，绝不自动重发。
 * English: An embedded input/render surface, not a replacement Minecraft Screen or slot owner.
 * Its state is client-thread confined. Only one detail/MAX/candidate request is tracked at a time;
 * generations discard stale replies. A preview grants no execution authority, and a timed-out
 * resource-changing confirmation reports an unknown outcome without automatic resubmission.
 */
@EventBusSubscriber(modid = Craftable.MOD_ID, value = Dist.CLIENT)
public final class CraftingPlanOverlay extends Screen {
    private static CraftingPlanOverlay current;
    private enum Pane { GRAPH, COSTS, CHOICES }
    private enum Work { PREVIEW, MAXIMUM, CANDIDATE, FALLBACK, AUTHORIZE, CONFIRM }
    private final Screen parent;
    private final Object menu, level, recipeGeneration;
    private final List<ResourceLocation> outputVariants;
    private CraftRequest intent;
    private CraftRequest.PartialPolicy personalPolicy;
    private CraftingService.Draft draft;
    private CraftingService.Maximum maximum;
    private Pane pane = Pane.GRAPH;
    private Work pending;
    private long inFlight = -1, sentAt, changedAt;
    private int generation, sentGeneration, scroll;
    private boolean dirty = true;
    private boolean localDraft;
    private Object reviewedIdentity;
    private org.craftablemc.craftable.planner.CraftPlan.Witness submittedWitness;
    // 中文：显示审阅拥有一份有界重放描述；被动 MAX 可替换唯一可复用计划，但不能清掉此描述。
    // One bounded replay description belongs to the displayed review. Passive
    // MAX can replace its sole reusable plan without erasing this description.
    private org.craftablemc.craftable.planner.CraftPlan.Witness displayedWitness;
    private CraftRequest displayedWitnessRequest;
    private long displayedWitnessScope = -1;
    private long resourceScope = -1;
    private long unavailableSince;
    private boolean fallbackUsed, fallbackNormalized;
    private long sentTick;
    private FallbackReview fallbackReview;

    // 从发请求起保守计时，延迟不能延长审阅。服务端仍按自己的游戏时间验令牌。
    // Start at dispatch so latency never extends the review. The server still checks its own game clock.
    private record FallbackReview(long tick, long nanos) {
        boolean expired(long now) {
            return now < tick || now - tick >= CraftingSessions.CONFIRMATION_TICKS
                    || System.nanoTime() - nanos >= CraftingSessions.CONFIRMATION_TICKS * 50_000_000L;
        }
    }

    private List<String> selectedPaths = List.of();
    private String choicePath = "";
    private final Map<ResourceLocation, CraftingResultCode> candidateStates = new java.util.HashMap<>();
    private final RecipeChoicePage choicePage = new RecipeChoicePage(this::applyCandidate, candidateStates, this::automatic);
    private final WorkstationStrip stations = new WorkstationStrip();
    private int stationMask = -1;
    private enum Press { NONE, WINDOW, STATIONS, NODE, CANVAS }
    private Press press = Press.NONE;
    private boolean dragged;
    private double pressX, pressY;
    private boolean choiceReady;
    private boolean queuedAction;
    private ResourceLocation testingCandidate;
    private List<Object> singleRoute = List.of();
    private boolean routeChanged;
    private PlanGraphWidget graph;
    private BooleanSupplier control = Screen::hasControlDown;
    private BooleanSupplier alt = () -> Minecraft.getInstance().isWindowActive() && Screen.hasAltDown();

    void graphModifiers(BooleanSupplier control, BooleanSupplier alt) {
        this.control = control;
        this.alt = alt;
    }
    private CountSlider slider;
    private Button create;
    private RefreshButton refresh;
    private PlanView displayedView;
    private Map<String, Object> displayedAlternativeGroups = Map.of();
    private final List<Component> rows = new ArrayList<>();
    private List<Component> shortfalls = List.of();
    private String costSummary = "";
    private Language costLanguage;
    private int firstCostLine;
    private final List<net.minecraft.util.FormattedCharSequence> wrappedRows = new ArrayList<>();
    private Component notice = Component.empty();
    private Component narratedReview;

    private CraftingPlanOverlay(Screen parent, ResourceLocation recipe, boolean partial, List<ResourceLocation> variants) {
        super(text("title"));
        var mc = Minecraft.getInstance();
        this.parent = parent;
        menu = mc.player.containerMenu;
        level = mc.level;
        recipeGeneration = mc.level.getRecipeManager().getRecipes();
        outputVariants = variants.stream().distinct().limit(17).toList();
        personalPolicy = CraftableClientConfig.partialPolicy();
        intent = new CraftRequest(recipe, 1, partial, CraftableClientConfig.allowSurplusDrops(), personalPolicy, Map.of());
    }

    public static boolean active() { return current != null && current.valid(); }

    public static void open(Screen parent, ResourceLocation recipe, boolean partial) {
        open(parent, recipe, partial, List.of());
    }

    public static void open(Screen parent, ResourceLocation recipe, boolean partial, List<ResourceLocation> variants) {
        var mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || parent != mc.screen || !RecipeBookProjection.active()
                || RecipeBookProjection.component(parent) == null) return;
        current = new CraftingPlanOverlay(parent, recipe, partial, variants);
        current.init(mc, parent.width, parent.height);
    }

    /** 中文：绑定对象身份而非仅菜单编号，隔离菜单切换、配方重载和世界退出。
     * English: Bind object identities, not just a menu number, across menu changes, recipe reloads and world exit. */
    private boolean valid() {
        var mc = Minecraft.getInstance();
        return mc.player != null && mc.level == level && mc.screen == parent && mc.player.containerMenu == menu
                && RecipeBookProjection.active() && mc.level.getRecipeManager().getRecipes() == recipeGeneration;
    }

    private static CraftingPlanOverlay live(Screen screen) {
        if (current != null && !current.valid()) current = null;
        return current != null && current.parent == screen ? current : null;
    }

    @Override protected void repositionElements() {
        boolean restore = getFocused() == graph && graph != null;
        super.repositionElements();
        if (restore && pane == Pane.GRAPH) setFocused(graph);
    }

    @Override protected void init() {
        clearWidgets();
        int available = Math.max(180, width - 28);
        int sliderWidth = available * 65 / 100;
        int canvasHeight = Math.max(30, height - 76);
        if (graph == null) graph = new PlanGraphWidget(14, 14, available, canvasHeight, this::choose);
        else graph.resize(available, canvasHeight);
        graph.fuelSelector((paths, recipe) -> {
            if (dirty || draft == null || pending == Work.CONFIRM) return;
            choose(paths);
            choicePage.requestFuel(recipe);
        });
        choicePage.fuelActions(this::selectedFuel, this::applyFuel);
        addRenderableWidget(graph);
        stations.resize(graph.getX(), graph.getRight());
        graph.editing(choicePath);
        if (displayedView != null) graph.show(displayedView, displayedAlternativeGroups);
        press = Press.NONE;
        slider = addRenderableWidget(new CountSlider(14, height - 34, sliderWidth));
        create = button(18 + sliderWidth, height - 34, available - sliderWidth - 4, text("create"), this::act);
        refresh = addRenderableWidget(new RefreshButton(width - 38, height - 86));
        choicePage.resize(width, height);
        addWidget(choicePage); // 最后单独绘制，画布和浮窗使用各自的鼠标坐标。 / Draw last, with a separate pointer from the canvas.
        rebuildRows();
        controls();
    }

    @Override protected void setInitialFocus() {
        if (pane == Pane.CHOICES) focusPane();
        else super.setInitialFocus();
    }

    RecipeChoicePage choicePage() { return choicePage; }

    private Button button(int x, int y, int w, Component label, Runnable action) {
        return addRenderableWidget(Button.builder(label, b -> action.run()).bounds(x, y, w, 20).build());
    }


    private void choose(List<String> paths) {
        if (paths.isEmpty() || dirty || draft == null || pending == Work.CONFIRM) return;
        selectedPaths = List.copyOf(paths);
        choicePath = paths.getFirst();
        graph.editing(choicePath);
        pane = Pane.CHOICES;
        candidateStates.clear();
        choicePage.open();
        updateChoiceTarget(displayedView);
        change(intent, false);
    }

    private void updateChoiceTarget(PlanView view) {
        // 已指定的路径优先。自动选路时标出当前展示的配方，不把它写成新偏好。
        // Highlight pinned paths first, then the displayed route without turning an automatic choice into a pin.
        var selected = new LinkedHashSet<ResourceLocation>();
        if (selectedPaths.contains("0")) selected.add(intent.recipe());
        else for (var path : selectedPaths) {
            var pinned = intent.selections().get(path);
            if (pinned != null) selected.add(pinned);
        }
        Component target = text("graph");
        if (view != null) for (var node : view.nodes()) if (node.path().equals(choicePath)) {
            if (selected.isEmpty()) selected.addAll(node.recipes());
            var stacks = node.made().isEmpty() ? node.needs() : node.made();
            if (!stacks.isEmpty()) target = stacks.getFirst().getHoverName();
            break;
        }
        int batches = 0;
        if (selectedPaths.contains("0")) batches = intent.batches();
        else if (view != null) for (var op : view.operations())
            if (selectedPaths.contains(op.path())) batches++;
        choicePage.fuelBatches(batches, selectedPaths.contains("0"));
        choicePage.target(target, selected);
    }

    private boolean affected(String path) {
        return selectedPaths.stream().anyMatch(p -> path.equals(p) || path.startsWith(p + "."));
    }

    private CraftRequest candidateIntent(ResourceLocation recipe) {
        if (selectedPaths.contains("0"))
            return recipe.equals(intent.recipe()) ? intent
                    : new CraftRequest(recipe, intent.batches(), intent.partial(), intent.allowDrops(), intent.policy(), Map.of());
        var pins = new TreeMap<>(intent.selections());
        var inputs = new java.util.HashMap<>(intent.inputs());
        for (var path : selectedPaths) {
            if (recipe.equals(pins.get(path))) continue;
            pins.keySet().removeIf(p -> p.startsWith(path + "."));
            inputs.keySet().removeIf(k -> k.path().equals(path) || k.path().startsWith(path + "."));
            pins.put(path, recipe);
        }
        return new CraftRequest(intent.recipe(), intent.batches(), intent.partial(), intent.allowDrops(), intent.policy(), pins, inputs);
    }

    @javax.annotation.Nullable
    private ResourceLocation selectedFuel(ResourceLocation recipe) {
        return choicePath.isEmpty() ? null : intent.fuel(choicePath, recipe);
    }

    // 燃料跟随实际生产路径。固定祖先做法后才能解释下一级槽号，恢复燃料自动时不改做法。
    // Bind ancestors before interpreting a child slot. Resetting fuel alone leaves the chosen recipes intact.
    private boolean applyFuel(PlanView.Candidate candidate, @javax.annotation.Nullable ResourceLocation item) {
        if (!editable() || displayedView == null || candidate.rejection() == CraftingResultCode.UNSUPPORTED_RECIPE
                || !choicePage.hasCandidate(candidate.recipe()))
            return false;
        try {
            var recipe = candidate.recipe();
            var next = item == null ? intent : candidateIntent(recipe);
            var pins = new TreeMap<>(next.selections());
            var inputs = new java.util.HashMap<>(next.inputs());
            for (var path : selectedPaths) {
                var key = CraftRequest.InputKey.fuel(path, recipe);
                if (item == null) {
                    inputs.remove(key);
                    continue;
                }
                for (int dot = path.indexOf('.', 2); dot >= 0; dot = path.indexOf('.', dot + 1)) {
                    String parent = path.substring(0, dot);
                    var node = displayedView.nodes().stream().filter(n -> n.path().equals(parent)).findFirst();
                    if (node.isEmpty() || node.get().recipes().size() != 1) return false;
                    var owner = node.get().recipes().getFirst();
                    var previous = pins.put(parent, owner);
                    if (previous != null && !previous.equals(owner)) return false;
                }
                inputs.put(key, item);
            }
            var updated = new CraftRequest(next.recipe(), next.batches(), next.partial(), next.allowDrops(),
                    next.policy(), pins, inputs);
            if (!updated.equals(intent)) edit(updated);
            return true;
        } catch (IllegalArgumentException limit) {
            choicePage.report(text("selection_limit"));
            return false;
        }
    }

    // 同一槽位可连续改选，换代只撤销旧计划。换节点或资源失效后，必须等新的候选投影。
    // Rapid edits replace only the plan for this slot. A new node or scope requires a fresh candidate projection.
    private boolean editable() {
        return pane == Pane.CHOICES && choiceReady && valid() && resourceScope == ClientBrowsePlanner.scopeVersion()
                && (!localDraft || ClientBrowsePlanner.ready()) && !refreshPersonalPolicy();
    }

    private void applyCandidate(PlanView.Candidate candidate) {
        if (!editable() || choicePage.cards().stream().noneMatch(card -> card.candidate() == candidate)) return;
        try {
            edit(candidateIntent(candidate.recipe()));
        } catch (IllegalArgumentException limit) {
            choicePage.report(text("selection_limit"));
        }
    }

    private void automatic() {
        if (editable()) edit(unpinned());
    }

    private CraftRequest unpinned() {
        var pins = new TreeMap<>(intent.selections());
        pins.keySet().removeIf(this::affected);
        var inputs = new java.util.HashMap<>(intent.inputs());
        inputs.keySet().removeIf(key -> affected(key.path()));
        return new CraftRequest(intent.recipe(), intent.batches(), intent.partial(), intent.allowDrops(), intent.policy(), pins, inputs);
    }

    private void edit(CraftRequest next) {
        notice = Component.empty();
        singleRoute = List.of();
        candidateStates.clear();
        change(next, true);
        choiceReady = true;
        updateChoiceTarget(displayedView);
    }

    // 路径号可被另一张上游配方复用。只允许原父配方的同一组输入槽继续编辑。
    // A path can be reused by a different parent recipe. Keep editing only the same parent slots.
    private boolean sameDemand(PlanView view) {
        if (choicePath.equals("0")) return true;
        for (var path : selectedPaths) {
            if (view.nodes().stream().noneMatch(n -> n.path().equals(path))) return false;
            var parent = path.substring(0, path.lastIndexOf('.'));
            var before = displayedView.nodes().stream().filter(n -> n.path().equals(parent)).findFirst();
            var after = view.nodes().stream().filter(n -> n.path().equals(parent)).findFirst();
            if (before.isEmpty() || after.isEmpty() || !before.get().recipes().equals(after.get().recipes())) return false;
        }
        return true;
    }

    private void switchPane(Pane next) {
        if (pane == Pane.CHOICES) {
            choicePath = "";
            graph.editing("");
            selectedPaths = List.of();
            press = Press.NONE;
            choicePage.onRelease(0, 0);
            // 中文：候选探测会替换保留的本地计划；启用权威审阅前须恢复真正意图。
            // Candidate probes replace the retained local plan. Restore the
            // actual intent before enabling its authoritative review.
            change(intent, false);
        }
        pane = next;
        scroll = 0;
        controls();
    }

    /** 中文：替换显示意图并撤销其审阅证据；不重置调度器中已经消耗的搜索预算。
     * 已发出的授权/确认仍可结束，但旧代次结果不能继续自动执行。
     * English: Replace display intent and retire its review evidence without replenishing scheduler search budgets.
     * Sent authorization/confirmation may finish, but an old generation cannot continue automatic execution. */
    private void change(CraftRequest next, boolean resetMaximum) {
        if (resetMaximum || !intent.equals(next)) graph.pending(true);
        intent = next;
        generation++;
        dirty = true;
        changedAt = System.nanoTime();
        if (resetMaximum) maximum = null;
        draft = null;
        fallbackReview = null;
        choiceReady = false;
        if (pane == Pane.CHOICES) choicePage.invalidate();
        clearDisplayedWitness();
        queuedAction = false;
        if (pending != Work.CONFIRM && pending != Work.AUTHORIZE) {
            pending = null; inFlight = -1;
            // 中文：让在途有界搜索完成并写入共享结果；改变 UI 意图不能重置累计搜索预算。
            // Finish the bounded running search into the shared result store.
            // Changing UI intent must not reset its cumulative search budget.
        }
        controls();
    }

    /** 中文：唯一主操作入口；本地计划先获服务端审阅，只有相同审阅结果才衔接一次确认。
     * English: The sole primary action; a local plan needs server review before an identical review can lead to one confirmation. */
    private void act() {
        if (refreshPersonalPolicy()) return;
        if (dirty || draft == null || pane == Pane.CHOICES || !admissionReady()) return;
        // 中文：只读 MAX 保留当前令牌；分片收尾时可排一记显式点击。唯一主按钮只提交显示意图，意图变更取消排队且确认绝不重试。
        // MAX is read-only and keeps the current token. Accept one explicit
        // click while its bounded slice finishes instead of blinking buttons.
        // The single button always submits the displayed intent. A changed
        // intent cancels this slot; confirmation is never retried.
        if (pending == Work.MAXIMUM) { queuedAction = true; controls(); return; }
        if (pending != null) return;
        if (!localDraft && draft.token().equals(CraftingDetailPayloads.NO_TOKEN)) return;
        if (routeChanged && pane != Pane.COSTS) {
            switchPane(Pane.COSTS);
            notice = text("mixed_review");
            return;
        }
        if (localDraft) {
            reviewedIdentity = draft.view().reviewIdentity();
            submittedWitness = ClientBrowsePlanner.witness(intent);
            // 中文：完整定量路线只验证、不重新搜索；部分或本地不支持的计划仍显式交由服务端规划。
            // Complete fixed-quantity routes are validated, not re-searched.
            // Partial/unsupported local plans retain explicit server planning.
            PacketDistributor.sendToServer(new CraftingDetailPayloads.PreviewRequest(
                    minecraft.player.containerMenu.containerId, begin(Work.AUTHORIZE), intent, "", submittedWitness));
            controls();
            return;
        }
        confirm();
    }

    /** 中文：提交服务端的一次性令牌；按钮可用性不是权限或资源新鲜度校验的替代品。
     * English: Submit the server's one-use token; an enabled button cannot replace permission or resource-freshness checks. */
    private void confirm() {
        if (pane == Pane.CHOICES || refreshPersonalPolicy() || !admissionReady()) return;
        long sequence = begin(Work.CONFIRM);
        PacketDistributor.sendToServer(new CraftingDetailPayloads.ConfirmRequest(
                minecraft.player.containerMenu.containerId, sequence, intent.recipe(), draft.token(), submittedWitness));
        controls();
    }

    private long begin(Work work) {
        pending = work;
        sentGeneration = generation;
        sentTick = minecraft.level.getGameTime();
        sentAt = System.nanoTime();
        return inFlight = ClientRequestSequence.next();
    }

    @Override public void tick() {
        if (!valid()) { current = null; return; }
        refreshPersonalPolicy();
        if (resourceScope != ClientBrowsePlanner.scopeVersion()) {
            resourceScope = ClientBrowsePlanner.scopeVersion();
            clearDisplayedWitness();
            maximum = null; candidateStates.clear();
            if (pending != Work.CONFIRM) {
                reviewedIdentity = null;
                pending = null; inFlight = -1;
                change(intent.withPartial(false), true);
            }
        }
        // 本地恢复可能只续约而不改变资源版本。撤掉备用请求与令牌，不能让它们接管新预览。
        // Renewal may keep the resource version. Retire both pending and displayed fallback reviews on recovery.
        if (pending != Work.CONFIRM && (pending == Work.FALLBACK || fallbackReview != null)
                && ClientBrowsePlanner.ready()) {
            change(intent, true);
        }
        if (draft != null && draft.timedOrder() && !admissionReady()) {
            queuedAction = false;
            if (pending == Work.AUTHORIZE) {
                pending = null; inFlight = -1;
                reviewedIdentity = null;
            }
        }
        if (pending != null) {
            if (pending != Work.CONFIRM && pending != Work.AUTHORIZE && pending != Work.FALLBACK) {
                // 中文：只读工作可能跨越租约过期/续期；只保持显示动作同步，不额外派发工作。
                // Read-only work may wait across lease expiry/renewal. Keep
                // the displayed action current without dispatching more work.
                controls();
                return;
            }
            if (System.nanoTime() - sentAt < 5_000_000_000L) return;
            // 中文：其他只读 Work 已在上方返回，剩下三种操作超时均不能自动重发。
            // English: Other read-only Work returned above; none of these three timed-out operations may auto-resend.
            pending = null; inFlight = -1;
            queuedAction = false;
            notice = text("unknown_result");
            // 选择页只恢复本地预览。保留 fallbackUsed，不能重发超时的请求或确认。
            // Resume only local browsing. Keep fallbackUsed so a timeout cannot replay a request or confirmation.
            dirty = pane == Pane.CHOICES;
            if (dirty) {
                fallbackUsed = true;
                choicePage.report(text("waiting"));
            }
            draft = null;
            fallbackReview = null;
            clearDisplayedWitness();
            controls();
            return;
        }
        if (!ClientBrowsePlanner.ready()) {
            if (unavailableSince == 0) unavailableSince = System.nanoTime();
            // 中文：本地知识不可用时，一次显式 Shift+C/刷新可走旧单目标权威路径，但不得变成候选/MAX 或全目录回退轮询。
            // One explicit Shift+C/Refresh may use the old authoritative
            // single-target path when local knowledge is unavailable. Never
            // turn this into candidate/MAX or whole-catalog fallback polling.
            if (pane != Pane.CHOICES && dirty && !fallbackUsed && System.nanoTime() - unavailableSince >= 5_000_000_000L) {
                fallbackUsed = true; dirty = false;
                PacketDistributor.sendToServer(new CraftingDetailPayloads.PreviewRequest(
                        minecraft.player.containerMenu.containerId, begin(Work.FALLBACK), intent, choicePath, null));
            }
            controls(); return;
        }
        unavailableSince = 0;
        if (draft != null && draft.view().code().orderLimit() && ClientBrowsePlanner.orderLimit() == null)
            change(intent, false);
        // 中文：最新显式意图是本地只读工作；松开滑块后不能仍受旧 MAX/卡片节奏阻挡。
        // The latest explicit intent is local read-only work. Do not leave it
        // behind an earlier MAX/card cadence after releasing the slider.
        if (!dirty && System.nanoTime() - sentAt < 200_000_000L) {
            // 中文：工作节奏不应延迟已续租的 UI 状态，已有 ready/result/authority 门禁仍保持有效。
            // Work cadence must not delay a renewed lease's UI state. The
            // existing ready/result/authority gates remain in force.
            controls();
            return;
        }
        if (dirty && System.nanoTime() - changedAt >= 150_000_000L) {
            dirty = false;
            ClientBrowsePlanner.preview(begin(Work.PREVIEW), intent, choicePath);
        } else if (!dirty && pane == Pane.CHOICES && draft != null) {
            var candidate = draft.choices().candidates().stream().filter(c -> !candidateStates.containsKey(c.recipe())).findFirst().orElse(null);
            if (candidate != null) {
                try {
                    var probe = candidateIntent(candidate.recipe());
                    testingCandidate = candidate.recipe();
                    ClientBrowsePlanner.preview(begin(Work.CANDIDATE), probe, "");
                } catch (IllegalArgumentException limit) {
                    candidateStates.put(candidate.recipe(), CraftingResultCode.SEARCH_BUDGET_EXCEEDED);
                }
            }
        } else if (!dirty && draft != null && (maximum == null || maximum.pending())) {
            ClientBrowsePlanner.maximum(begin(Work.MAXIMUM), intent.withPartial(false));
        }
        controls();
    }

    public static void receive(CraftingDetailPayloads.PreviewResponse payload) {
        receive(payload, false, null, null, -1);
    }

    public static void receiveLocal(CraftingDetailPayloads.PreviewResponse payload, CraftRequest request,
            org.craftablemc.craftable.planner.CraftPlan.Witness witness, long scope) {
        receive(payload, true, request, witness, scope);
    }

    /** 中文：只导出当前显示的路线证据；不授予执行权，服务端仍须逐步复验来源、配方与资源版本。
     * English: Export only the displayed route witness; it grants no execution authority.
     * Server review and confirmation still validate every step, source, recipe and current resource version. */
    public static org.craftablemc.craftable.planner.CraftPlan.Witness reviewWitness(CraftRequest request, long scope) {
        var self = current;
        if (self != null) self.refreshPersonalPolicy();
        return self != null && self.valid() && self.pane != Pane.CHOICES && !self.dirty && self.localDraft && self.draft != null
                && self.draft.view().complete() && self.draft.view().code() == CraftingResultCode.CREATED && !request.partial()
                && self.resourceScope == scope && self.displayedWitnessScope == scope
                && request.equals(self.displayedWitnessRequest) ? self.displayedWitness : null;
    }

    private void clearDisplayedWitness() {
        displayedWitness = null; displayedWitnessRequest = null; displayedWitnessScope = -1;
    }

    /** 中文：回复必须同时匹配菜单、请求序号和意图代次；服务端审阅变化要求另一次显式点击。
     * English: Replies must match menu, request sequence and intent generation; changed server reviews need another explicit click. */
    private static void receive(CraftingDetailPayloads.PreviewResponse payload, boolean local,
            CraftRequest request, org.craftablemc.craftable.planner.CraftPlan.Witness witness, long scope) {
        var self = current;
        if (self != null) self.refreshPersonalPolicy();
        if (self == null || !self.accepts(payload.menuId(), payload.revision())) return;
        Work work = self.pending;
        if (local ? work != Work.PREVIEW && work != Work.CANDIDATE
                : work != Work.AUTHORIZE && work != Work.FALLBACK) return;
        self.pending = null;
        if (self.sentGeneration != self.generation) return;
        if (work == Work.FALLBACK && (self.resourceScope != ClientBrowsePlanner.scopeVersion()
                || ClientBrowsePlanner.ready() || System.nanoTime() - self.sentAt >= 5_000_000_000L)) {
            self.change(self.intent, true);
            return;
        }
        if (local && (scope != self.resourceScope || scope != ClientBrowsePlanner.scopeVersion())) {
            self.change(self.intent, true);
            return;
        }
        var code = payload.draft().view().code();
        if (work == Work.AUTHORIZE && (self.resourceScope != ClientBrowsePlanner.scopeVersion()
                || !self.admissionReady() || code.orderLimit())) {
            // 审阅后名额变化时保留原图，等待续租。拒绝和迟到回复都不能排队自动开工。
            // Preserve the local graph across admission races. A denial or stale review never queues a retry.
            self.reviewedIdentity = null;
            self.queuedAction = false;
            if (code.orderLimit() && ClientBrowsePlanner.orderLimit() == null) ClientBrowsePlanner.requestRefresh();
            self.controls();
            return;
        }
        if (work == Work.CANDIDATE) {
            if (code != CraftingResultCode.REQUEST_THROTTLED) {
                self.candidateStates.put(self.testingCandidate, code);
                self.choicePage.observe(self.testingCandidate, payload.draft().view(), self.selectedPaths);
            }
            // 中文：状态回复不能每 200ms 重建当前焦点配方卡。
            // A status reply must not rebuild the focused recipe card every 200 ms.
            self.controls();
            return;
        }
        if (code == CraftingResultCode.REQUEST_THROTTLED) { self.clearDisplayedWitness(); self.dirty = true; return; }
        // 中文：直接显示可执行的部分前沿仍属只读，只有显式点击才申请服务端授权；完整结果恢复完整意图以保留路线证据验证，层外普通 C 不回退。
        // Show the executable partial frontier directly. This is read-only:
        // only an explicit click authorizes the displayed intent server-side.
        // A complete result switches back to full intent to retain witness
        // validation; ordinary C outside this overlay never falls back.
        if (work != Work.AUTHORIZE && self.pane != Pane.CHOICES
                && (code == CraftingResultCode.CREATED || code == CraftingResultCode.PARTIAL_CREATED)) {
            boolean partial = code == CraftingResultCode.PARTIAL_CREATED
                    && self.intent.policy() != CraftRequest.PartialPolicy.NEVER;
            if (self.intent.partial() != partial) {
                // 中文：单目标回退可能需一次完整/部分意图归一化；保留显式回退可用性而不轮询全目录。
                // The single-target fallback may need one read-only intent
                // normalization (full -> partial or partial -> full). Keep
                // the explicit fallback usable without catalog-wide polling.
                if (work == Work.FALLBACK && !self.fallbackNormalized) {
                    self.fallbackUsed = false;
                    self.fallbackNormalized = true;
                }
                self.change(self.intent.withPartial(partial), false);
                return;
            }
        }
        boolean sameReview = work == Work.AUTHORIZE && self.reviewedIdentity != null
                && self.reviewedIdentity.equals(payload.draft().view().reviewIdentity());
        self.clearDisplayedWitness();
        if (local && payload.draft().view().complete() && code == CraftingResultCode.CREATED && witness != null
                && scope == ClientBrowsePlanner.scopeVersion() && scope == self.resourceScope) {
            self.displayedWitness = witness; self.displayedWitnessRequest = request; self.displayedWitnessScope = scope;
        }
        self.draft = payload.draft();
        self.fallbackReview = work == Work.FALLBACK ? new FallbackReview(self.sentTick, self.sentAt) : null;
        if (local && self.choicePath.equals("0") && !self.outputVariants.isEmpty()) {
            // 中文：根变体仅是原版分组的显示上下文；复用授权目录和候选探测/确认链，不将递归需求扩展到无关输出。
            // Root variants are presentation context from the vanilla group.
            // Reuse the authorized catalog and candidate probe/confirmation
            // pipeline; do not extend recursive demands to unrelated outputs.
            self.draft = new CraftingService.Draft(self.draft.token(), self.draft.view(),
                    ClientBrowsePlanner.outputChoices(self.draft.view(), self.intent, self.outputVariants), self.draft.timedOrder());
        }
        if (self.pane == Pane.CHOICES) {
            // 刷新后自动路线和材质可能改变。保留分类和焦点，只更新本次草稿的目标与候选。
            // Refreshing can change an automatic route or material. Keep the tab and focus while updating the draft.
            if (self.sameDemand(self.draft.view())) {
                self.updateChoiceTarget(self.draft.view());
                self.choicePage.show(self.draft.choices());
                self.choiceReady = true;
            } else {
                // 现货暂时跳过祖先步骤时保留绑定。旧浮窗不能写入复用同一槽号的新步骤。
                // Keep a bound path across inventory skips. Never retarget the old popup to a reused slot.
                if (self.intent.inputs().keySet().stream().noneMatch(key -> self.affected(key.path())))
                    self.intent = self.unpinned();
                self.maximum = null;
                self.singleRoute = List.of();
                self.onClose();
                return;
            }
        }
        self.displayedView = self.draft.view();
        self.displayedAlternativeGroups = local ? ClientBrowsePlanner.alternativeGroups(self.displayedView) : Map.of();
        if (work != Work.AUTHORIZE) self.submittedWitness = null;
        self.localDraft = local;
        var route = payload.draft().view().operations().stream().map(o -> (Object) List.of(o.path(), o.recipe())).distinct().toList();
        if (self.intent.batches() == 1 && self.singleRoute.isEmpty()) self.singleRoute = route;
        self.routeChanged = !self.singleRoute.isEmpty() && !self.singleRoute.equals(route)
                || payload.draft().view().nodes().stream().anyMatch(n -> n.recipes().size() > 1);
        var pins = new TreeMap<String, ResourceLocation>();
        self.intent.inputs().forEach((key, item) -> {
            if (key.role() == CraftRequest.Role.FUEL) pins.put(key.path(), item);
        });
        self.graph.show(self.draft.view(), self.displayedAlternativeGroups, pins);
        self.graph.pending(false);
        if (self.pane == Pane.CHOICES && self.press == Press.NONE) self.graph.reveal(self.choicePath);
        self.slider.syncValue();
        self.rebuildRows();
        self.controls();
        self.triggerImmediateNarration(true);
        if (work == Work.AUTHORIZE) {
            self.reviewedIdentity = null;
            if (sameReview && !self.draft.token().equals(CraftingDetailPayloads.NO_TOKEN)) self.confirm();
            else {
                self.notice = Component.translatable("message.craftable.create.environment_changed");
                self.controls(); // 中文：权威值改变后需要再次显式点击。 English: Changed authoritative values require another explicit click.
            }
        }
    }

    /** 中文：本地 MAX 也遵循菜单/请求屏障，不因为没有网络消息就跳过失效判断。
     * English: Local MAX completion retains the same menu/request barrier despite having no wire payload. */
    public static void receiveMaximum(int menuId, long revision, CraftingService.Maximum maximum) {
        var self = current;
        if (self != null) self.refreshPersonalPolicy();
        if (self == null || self.pending != Work.MAXIMUM || !self.accepts(menuId, revision)) return;
        if (!maximum.pending()) self.pending = null;
        if (self.sentGeneration != self.generation) return;
        self.maximum = maximum;
        self.slider.syncValue();
        if (self.queuedAction) {
            self.queuedAction = false;
            ClientBrowsePlanner.cancelDetails(); self.pending = null;
            self.act();
        }
        self.controls();
    }

    public static void created(CreateRecipeResultPayload payload) {
        boolean ownsPresentation = org.craftablemc.craftable.client.recipebook.RecipeBookInputHandler.consumePresentation(payload);
        var self = current;
        if (self == null) {
            // 中文：旧普通请求只能在原页面提出只读详情，不能打扰新菜单；确认执行仍走下方独立请求/令牌链。
            // An ordinary reply may offer read-only details only on its original page, never a new menu; execution retains its separate request/token chain below.
            if (ownsPresentation && payload.resultCode() == CraftingResultCode.CONFIRMATION_REQUIRED)
                open(Minecraft.getInstance().screen, payload.recipeId(), true);
            return;
        }
        if (!self.valid() || self.pending != Work.CONFIRM || self.inFlight != payload.requestId()) return;
        self.pending = null;
        if (payload.resultCode() == CraftingResultCode.FURNACE_QUEUED) {
            // 服务端已接收加工，尚未交付成品；退出详情让原菜单箭头展示服务端进度，不再自动请求/确认。
            // Processing was accepted, not delivered; close details for the menu's server progress without another automatic request/confirm.
            self.notice = Component.translatable("message.craftable.create.furnace_queued");
            self.clearDisplayedWitness();
            current = null;
            ClientBrowsePlanner.cancelDetails();
            return;
        }
        if (payload.resultCode().orderLimit() && self.fallbackReview != null && self.sentGeneration == self.generation
                && self.draft.timedOrder() && !ClientBrowsePlanner.ready()) {
            // 确认已消费令牌，afterCreate 也已撤销旧租约。只保留这次拒绝和对应清单，刷新后才能重新审阅。
            // Confirmation spent the token and afterCreate revoked the old lease. Keep only the denial and its bill.
            self.resourceScope = ClientBrowsePlanner.scopeVersion();
            self.displayedView = self.draft.view().withOrderLimit(payload.resultCode());
            self.draft = new CraftingService.Draft(CraftingDetailPayloads.NO_TOKEN, self.displayedView, self.draft.choices(), true);
            self.fallbackReview = new FallbackReview(self.sentTick, self.sentAt);
            self.controls();
            return;
        }
        self.notice = payload.resultCode().orderLimit() ? Component.empty()
                : payload.resultCode() == CraftingResultCode.CREATED || payload.resultCode() == CraftingResultCode.PARTIAL_CREATED
                ? text("completed") : Component.translatable("message.craftable.create." + payload.resultCode().name().toLowerCase(java.util.Locale.ROOT));
        self.change(self.intent, true);
    }

    private boolean accepts(int menuId, long sequence) {
        return valid() && minecraft.player.containerMenu.containerId == menuId && pending != null && inFlight == sequence;
    }

    /**
     * 个人部分策略或余料偏好变化均创建新意图；已发服务端工作可结束，但旧回复不能恢复草稿或自动确认。
     * Both personal partial-policy and surplus-preference changes create a new intent; existing server work may finish,
     * but old replies must neither restore the draft nor automatically confirm it.
     */
    private boolean refreshPersonalPolicy() {
        var next = CraftableClientConfig.partialPolicy();
        boolean allowDrops = CraftableClientConfig.allowSurplusDrops();
        if (personalPolicy == next && intent.allowDrops() == allowDrops) return false;
        personalPolicy = next;
        candidateStates.clear();
        change(new CraftRequest(intent.recipe(), intent.batches(), false, allowDrops, next, intent.selections(), intent.inputs()), true);
        return true;
    }

    // 只检查将提交的实际步骤。说明图中的炉子和未采用的候选都不占名额。
    // Only submitted steps need a slot. Explanations and unused candidates may also contain furnaces.
    private boolean currentTimedOrder() {
        return draft != null && !dirty && draft.timedOrder() && resourceScope == ClientBrowsePlanner.scopeVersion();
    }

    private boolean canRetryFallback() {
        return fallbackUsed && pending == null && !ClientBrowsePlanner.ready();
    }

    // 仅本次单目标回复能独立于浏览租约使用。切换菜单、意图、资源或恢复本地浏览均撤销它。
    // Only this explicit single-target reply can stand alone. Menu, intent, scope or browse recovery retire it.
    private boolean currentFallback() {
        return fallbackReview != null && valid() && !dirty && sentGeneration == generation
                && resourceScope == ClientBrowsePlanner.scopeVersion() && !ClientBrowsePlanner.ready()
                && !fallbackReview.expired(minecraft.level.getGameTime());
    }

    private boolean admissionReady() {
        if (draft == null) return false;
        if (fallbackReview != null) return currentFallback() && !draft.token().equals(CraftingDetailPayloads.NO_TOKEN)
                && !draft.view().code().orderLimit();
        return !draft.timedOrder() || currentTimedOrder() && ClientBrowsePlanner.ready() && ClientBrowsePlanner.orderLimit() == null;
    }

    @javax.annotation.Nullable
    private CraftingResultCode orderLimit() {
        if (!currentTimedOrder()) return null;
        if (fallbackReview == null) return ClientBrowsePlanner.orderLimit();
        var code = draft.view().code();
        return currentFallback() && code.orderLimit() ? code : null;
    }

    @javax.annotation.Nullable
    Component orderLimitNotice() {
        var limit = orderLimit();
        return limit == null ? null : CraftableFeedback.orderLimitReason(limit);
    }

    @javax.annotation.Nullable
    private Component reviewNotice() {
        if (canRetryFallback() && (dirty && notice.getString().isEmpty()
                || fallbackReview != null && !currentFallback()
                    && (draft.view().code().orderLimit() || !draft.token().equals(CraftingDetailPayloads.NO_TOKEN))))
            return text("refresh_review");
        return orderLimitNotice();
    }

    @Override public Component getNarrationMessage() {
        var message = reviewNotice();
        return message == null ? super.getNarrationMessage() : super.getNarrationMessage().copy().append(" ").append(message);
    }

    private void controls() {
        if (create == null) return;
        boolean ready = draft != null && !dirty && !queuedAction
                && (pending == null || pending == Work.MAXIMUM) && pane != Pane.CHOICES;
        boolean token = ready && (localDraft && ClientBrowsePlanner.ready()
                || !draft.token().equals(CraftingDetailPayloads.NO_TOKEN));
        create.active = token && admissionReady() && (draft.view().code() == CraftingResultCode.CREATED
                || intent.partial() && intent.policy() != CraftRequest.PartialPolicy.NEVER
                    && draft.view().code() == CraftingResultCode.PARTIAL_CREATED);
        var message = reviewNotice();
        if (!java.util.Objects.equals(narratedReview, message)) {
            narratedReview = message;
            triggerImmediateNarration(true);
        }
        create.setTooltip(message == null && draft != null && draft.view().code() == CraftingResultCode.PARTIAL_CREATED
                ? net.minecraft.client.gui.components.Tooltip.create(text("partial_delivery", items(draft.view().primary()))) : null);
        choicePage.visible = pane == Pane.CHOICES;
        // 浮窗只接管编辑操作，底层控件留在原位。候选探测也不触发刷新动画。
        // Keep the graph controls in place during edits. Candidate probes never animate the refresh button.
        refresh.visible = graph.visible = pane != Pane.COSTS;
        // 用掉一次回退后只允许手动刷新，不能因租约仍不可用而把刷新也锁死。
        // Once the single fallback is spent, allow an explicit refresh even during an ongoing outage.
        refresh.busy = !choicePage.visible && !canRetryFallback() && (dirty || pending != null && pending != Work.MAXIMUM
                || !ClientBrowsePlanner.ready());
        refresh.active = pane == Pane.GRAPH && !refresh.busy && pending != Work.MAXIMUM;
        slider.active = !choicePage.visible && maximum != null && maximum.lowerBound() > 1 && pending != Work.CONFIRM;
        if (choicePage.visible) choicePage.updateEnvironment();
        slider.setTooltip(net.minecraft.client.gui.components.Tooltip.create(maximum == null || maximum.pending() ? text("max_waiting")
                : maximum.proven() ? text("max", maximum.lowerBound()) : text("max_lower", maximum.lowerBound())));
    }

    private void rebuildRows() {
        costLanguage = Language.getInstance();
        rows.clear();
        wrappedRows.clear();
        firstCostLine = 0;
        shortfalls = List.of();
        costSummary = "";
        // 超限仍可能带有推测链或未完成的缺口。它们不能证明消耗为零，也不是最终清单。
        // An exhausted search can still explain a route or carry partial deficits. Neither proves zero cost or a final bill.
        var view = displayedView;
        if (view == null || view.code() == CraftingResultCode.SEARCH_BUDGET_EXCEEDED) return;
        // 只取整单结算。部分准备的交付物属于主产物，丢出的物品已含在余料里。
        // Use the net delivery. Prepared items are primary, and drops are a subset of surplus.
        var consumed = view.consumed();
        var surplus = view.surplus();
        var drops = view.drops();
        costSummary = summaryLine(consumed, surplus, !drops.isEmpty());
        addRows("inputs", consumed);
        addRows("outputs", view.primary());
        addRows("surplus", surplus);
        if (!drops.isEmpty()) {
            addRows("drops", drops);
            rows.add(text("drop_warning"));
        }
        var deficits = new ArrayList<Component>();
        view.missing().forEach(missing -> deficits.add(shortfall(missing)));
        for (var node : view.nodes()) if (node.fuel() != null) {
            var missing = node.fuel().shortage();
            if (!missing.isEmpty()) deficits.add(text("missing", missing.getCount(), missing.getHoverName()));
        }
        shortfalls = List.copyOf(deficits);
        rows.addAll(shortfalls);
        // 中文：仅视图/尺寸变化时换行，不逐帧处理屏外行，让大有序计划滚动保持低成本。
        // Wrap only when the view/size changes, not for every offscreen row on
        // every frame. Large ordered plans stay cheap to scroll.
        rows.forEach(row -> wrappedRows.addAll(font.split(row, width - 36)));
    }

    private String summaryLine(List<ItemStack> consumed, List<ItemStack> surplus, boolean drops) {
        String used = text("cost_summary", consumed.isEmpty() ? text("none") : items(consumed)).getString();
        int room = width - 52;
        if (surplus.isEmpty()) return fitSummary(used, room);
        String left = text("surplus_summary", items(surplus)).getString();
        String gap = "   ";
        String warning = drops ? gap + text("overflow").getString() : "";
        // 先给两份清单各留一半，再把短的一侧用不完的宽度让给另一侧。
        // Share space evenly, returning any room a shorter list doesn't need to the other side.
        room -= font.width(gap) + font.width(warning);
        int usedWidth = Math.min(font.width(used), Math.max(room / 2, room - font.width(left)));
        return fitSummary(used, usedWidth) + gap + fitSummary(left, room - usedWidth) + warning;
    }

    private String fitSummary(String value, int room) {
        if (font.width(value) <= room) return value;
        int available = room - font.width("…");
        return available < 0 ? "" : font.plainSubstrByWidth(value, available).stripTrailing() + "…";
    }

    // 重算期间可保留链图位置，但不要把旧清单当成新选择的结果。候选探测不撤销当前草稿。
    // Keep the graph in place while recalculating, without quoting the old bill for a new choice. Probes keep the draft.
    private boolean hasCurrentCosts() {
        return draft != null && draft.view() == displayedView && !rows.isEmpty();
    }

    private boolean overSummary(double x, double y) {
        return hasCurrentCosts() && x >= 14 && x < width - 34 && y >= height - 49 && y < height - 36;
    }

    private int costLineLimit() {
        return Math.max(1, (height - 76) / 10);
    }

    private void renderCostsTooltip(GuiGraphics g, int mx, int my) {
        int end = Math.min(firstCostLine + costLineLimit(), wrappedRows.size());
        var lines = wrappedRows.subList(firstCostLine, end);
        if (lines.size() < wrappedRows.size()) {
            lines = new ArrayList<>(lines);
            lines.add(text("scroll_costs", firstCostLine + 1, end, wrappedRows.size()).getVisualOrderText());
        }
        g.renderTooltip(font, lines, (w, h, x, y, tw, th) ->
                new org.joml.Vector2i(Math.max(6, Math.min(x + 12, width - tw - 6)), height - 56 - th), mx, my);
    }

    private static Component shortfall(CraftPlan.Missing missing) {
        // 数量属于整个缺口，不能再给每个备选物品标上样例堆叠数。
        // The count belongs to the demand, not to each example stack in its alternatives.
        var options = missing.alternatives();
        var line = text("missing", missing.count(), ComponentUtils.formatList(options, ItemStack::getHoverName));
        if (options.size() > 1) line.append(" · ").append(text("or"));
        return line;
    }

    private void addRows(String title, List<ItemStack> stacks) {
        rows.add(text(title));
        if (stacks.isEmpty()) rows.add(text("none"));
        else for (var stack : stacks) rows.add(text("item_count", stack.getCount(), stack.getHoverName()));
    }

    @Override public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        // 父菜单已绘制，透明遮罩会透出人物和槽位。 / The parent has already drawn its avatar, slots and tooltips.
        g.fill(0, 0, width, height, 0xFF202020);
        g.fill(10, 8, width - 10, height - 8, 0xFFC6C6C6);
        g.hLine(10, width - 11, 8, 0xFFFFFFFF);
        g.vLine(10, 8, height - 9, 0xFFFFFFFF);
        g.hLine(10, width - 11, height - 9, 0xFF373737);
        g.vLine(width - 11, 8, height - 9, 0xFF373737);
    }

    Component statusMessage() {
        // 中文：正常成功/审阅说明不占画布，真实失败仍可见；没有令牌时不能表现为可操作。
        // Normal success/review instructions do not occupy the canvas. Keep
        // actual failures visible; absence of a token never looks actionable.
        var message = reviewNotice();
        if (message != null) return message;
        if (draft != null && (draft.view().code().orderLimit() || draft.timedOrder() && !admissionReady()))
            return text("waiting");
        if (draft == null) {
            if (pending == Work.CONFIRM || notice.getString().isEmpty() && (pane == Pane.CHOICES || dirty
                    || pending == Work.PREVIEW || pending == Work.FALLBACK)) return text("waiting");
            return notice;
        }
        if (draft.view().code() == CraftingResultCode.FURNACE_QUEUED)
            return Component.translatable("message.craftable.create.furnace_queued");
        if (draft.view().code() == CraftingResultCode.PARTIAL_CREATED)
            return text("partial_delivery", items(draft.view().primary()));
        if ((draft.view().code() == CraftingResultCode.MISSING_INGREDIENTS
                || draft.view().code() == CraftingResultCode.MISSING_FUEL) && !shortfalls.isEmpty())
            return shortfalls.size() == 1 ? shortfalls.getFirst() : shortfalls.getFirst().copy().append("…");
        if (draft.view().code() != CraftingResultCode.CREATED && draft.view().code() != CraftingResultCode.PARTIAL_CREATED)
            return Component.translatable("reason.craftable." + draft.view().code().name().toLowerCase(java.util.Locale.ROOT));
        return notice;
    }

    @Override public void render(GuiGraphics g, int mx, int my, float partialTick) {
        // 切换语言不会重开背包。已截短和换行的清单要用新语言重新量宽。
        // A language reload can leave the menu open. Measure the clipped summary and wrapped rows again.
        if (costLanguage != Language.getInstance()) rebuildRows();
        boolean choosing = pane == Pane.CHOICES;
        int pointer = mx;
        if (press == Press.STATIONS || choosing && (choicePage.over(mx, my) || press != Press.NONE)) mx = -1;
        boolean overStations = graph.visible && stationBar().over(mx, my);
        // 提示和链图共用同一次命中。浮窗或箭头遮挡时，立即恢复原有的链图焦点。
        // One hit drives both the tooltip and the graph. A popup or arrow restores the previous graph focus.
        var station = overStations ? stations.iconAt(mx, my) : null;
        graph.stationHover(station == null ? null : station.capability());
        // 每帧读取按键，切屏或失焦时即使没收到释放事件也能恢复局部标数。
        // Sample the physical key so a lost release on screen or focus changes cannot latch all amounts.
        graph.showAmounts(graph.visible && alt.getAsBoolean());
        graph.covered(overRefresh(mx, my) || overStations);
        // 原版控件即使禁用仍会更新悬停和提示。浮窗打开后只允许查看露出的画布与清单。
        // Vanilla widgets still track hover when disabled. Only the exposed graph and material list stay interactive.
        boolean overControls = choosing && (overRefresh(mx, my) || my >= slider.getY());
        super.render(g, overStations || overControls ? -1 : mx, my, partialTick);
        if (graph.visible) stations.render(g, mx, my);
        if (station != null) g.renderTooltip(font, text("workstation_available", station.name()), mx, my);
        if (pane == Pane.COSTS) {
            g.fill(14, 14, width - 14, height - 62, 0xFF353535);
            g.enableScissor(18, 18, width - 18, height - 64);
            int first = Math.max(0, scroll / 12);
            int count = Math.max(1, (height - 82) / 12 + 2);
            int end = hasCurrentCosts() ? Math.min(wrappedRows.size(), first + count) : 0;
            for (int i = first; i < end; i++)
                g.drawString(font, wrappedRows.get(i), 22, 20 + i * 12 - scroll, 0xFFFFFFFF, false);
            g.disableScissor();
        }
        if (hasCurrentCosts()) {
            g.drawString(font, costSummary, 16, height - 47, 0xFF404040, false);
            if (overSummary(mx, my)) renderCostsTooltip(g, mx, my);
        }
        if (routeChanged && hasCurrentCosts()) {
            g.drawString(font, "!", width - 26, height - 47, 0xFFFFAA00, false);
            if (mx >= width - 32 && mx < width - 12 && my >= height - 49 && my < height - 36)
                g.renderComponentTooltip(font, List.of(text("mixed_warning")), mx, my);
        }
        var status = statusMessage();
        if (!status.getString().isEmpty()) {
            g.fill(14, height - 62, width - 14, height - 51, 0xDD202020);
            g.drawString(font, font.substrByWidth(status, width - 36).getString(), 18, height - 61, 0xFFFFFFFF, false);
            if (draft != null && !shortfalls.isEmpty() && mx >= 14 && mx < width - 14
                    && my >= height - 62 && my < height - 51)
                g.renderComponentTooltip(font, shortfalls, mx, my);
        }
        if (choosing) {
            // 浮窗在链图物品与提示之上。遮住节点时也屏蔽它的悬停。
            // Paint above graph items and tooltips. Covered nodes also lose hover.
            g.pose().pushPose();
            g.pose().translate(0, 0, 600);
            choicePage.background(g);
            choicePage.render(g, press == Press.NONE || press == Press.WINDOW ? pointer : Integer.MIN_VALUE, my, partialTick);
            g.pose().popPose();
        } else queueEmbeddedTooltip();
    }

    // 每次绘制和命中都核对授权快照，只在可见环境变化时更新列表。
    // Check the authorized snapshot for every render and hit test. Rebuild only when the visible environment changes.
    WorkstationStrip stationBar() {
        int available = ClientBrowsePlanner.availableWorkstations();
        if (available != stationMask) {
            stationMask = available;
            stations.show(WorkstationIcon.ICONS.stream().filter(icon -> (available & icon.capability().bit()) != 0).toList());
        }
        return stations;
    }

    private void queueEmbeddedTooltip() {
        // 中文：提示会排到父菜单 Minecraft.screen，但 Render.Post 时父提示遍历已结束，因此嵌入层必须自行完成最终提示绘制。
        // WidgetTooltipHolder queues on Minecraft.screen, which is the parent
        // menu. Its renderWithTooltip pass has already ended by Render.Post;
        // this embedded Screen must own the tooltip's final rendering pass.
        for (var child : children()) if (child instanceof net.minecraft.client.gui.components.AbstractWidget widget
                && widget.visible && widget.getTooltip() != null
                && (widget.isHovered() || widget.isFocused() && minecraft.getLastInputType().isKeyboard())) {
            var positioner = widget.isHovered()
                    ? new net.minecraft.client.gui.screens.inventory.tooltip.MenuTooltipPositioner(widget.getRectangle())
                    : new net.minecraft.client.gui.screens.inventory.tooltip.BelowOrAboveWidgetTooltipPositioner(widget.getRectangle());
            setTooltipForNextRenderPass(widget.getTooltip(), positioner, true);
            return;
        }
    }


    /** 中文：画布上的小型刷新入口，不与主操作竞争；用线条绘制符号，因原版字体不保证含 ↻。
     * English: Small refresh affordance on the canvas, not a competing primary action.
     * The glyph is line geometry because vanilla fonts need not contain ↻. */
    private final class RefreshButton extends Button {
        boolean busy;
        RefreshButton(int x, int y) {
            super(x, y, 20, 20, text("refresh"), b -> {
                fallbackUsed = fallbackNormalized = false;
                notice = Component.empty();
                ClientBrowsePlanner.requestRefresh();
                change(intent.withPartial(false), true);
            }, DEFAULT_NARRATION);
            setTooltip(net.minecraft.client.gui.components.Tooltip.create(text("refresh")));
        }
        @Override protected void renderWidget(GuiGraphics g, int mx, int my, float partialTick) {
            drawRefresh(g, getX(), getY(), isHoveredOrFocused(), active, busy);
        }
    }

    static void drawRefresh(GuiGraphics g, int x, int y, boolean highlighted, boolean active, boolean busy) {
        // 中文：沿用原版按钮皮肤，仅画一个无阴影前景符号。
        // Vanilla button skin with a single unshadowed foreground glyph.
        var sprite = ResourceLocation.withDefaultNamespace(!active ? "widget/button_disabled"
                : highlighted ? "widget/button_highlighted" : "widget/button");
        g.blitSprite(sprite, x, y, 20, 20);
        g.pose().pushPose();
        g.pose().translate(x + 10, y + 10, 250);
        if (busy) g.pose().mulPose(com.mojang.math.Axis.ZP.rotationDegrees((System.nanoTime() / 4_000_000L) % 360));
        int color = active ? 0xFFFFFFFF : 0xFFA0A0A0;
        // 中文：使用开放的顺时针圆弧而非方框，宽向下箭头在 GUI 缩放 1 下仍可辨向。
        // Rounded, open clockwise arc, not a square. A broad downward
        // arrowhead makes the direction legible even at GUI scale 1.
        g.hLine(-2, 2, -6, color); g.hLine(-4, -3, -5, color);
        g.hLine(3, 4, -5, color); g.hLine(-5, -4, -4, color);
        g.hLine(4, 5, -4, color); g.hLine(-6, -5, -3, color);
        g.vLine(-6, -3, 3, color); g.hLine(-6, -5, 3, color);
        g.hLine(-5, -4, 4, color); g.hLine(-4, -3, 5, color);
        g.hLine(-2, 2, 6, color); g.hLine(3, 4, 5, color);
        g.hLine(4, 5, 4, color);
        g.fill(5, -4, 7, -1, color);
        g.hLine(3, 8, -2, color); g.hLine(4, 7, -1, color);
        g.hLine(5, 6, 0, color);
        g.pose().popPose();
    }

    // isMouseOver 会忽略禁用的按钮。刷新按钮仍要挡住下方节点和空白画布的操作。
    // isMouseOver ignores disabled buttons. The refresh button still covers the canvas, even when inactive.
    private boolean overRefresh(double x, double y) {
        return refresh.visible && x >= refresh.getX() && x < refresh.getRight()
                && y >= refresh.getY() && y < refresh.getBottom();
    }

    private boolean overCanvas(double x, double y) {
        return graph.isMouseOver(x, y) && !overRefresh(x, y) && !stationBar().over(x, y);
    }

    @Override public boolean mouseScrolled(double x, double y, double dx, double dy) {
        if (press != Press.NONE) return true;
        if (pane == Pane.CHOICES && choicePage.over(x, y)) {
            choicePage.mouseScrolled(x, y, dx, dy);
            return true;
        }
        if (graph.visible && stationBar().over(x, y)) {
            stations.scroll(dx, dy);
            return true;
        }
        if (overSummary(x, y)) {
            firstCostLine = Math.clamp(firstCostLine - (int) Math.signum(dy), 0, Math.max(0, wrappedRows.size() - costLineLimit()));
            return true;
        }
        if (pane == Pane.COSTS) {
            scroll = Math.max(0, Math.min(Math.max(0, wrappedRows.size() * 12 - (height - 82)), scroll - (int) (dy * 24))); return true;
        }
        if (overRefresh(x, y)) return true;
        if (graph.isMouseOver(x, y)) {
            if (control.getAsBoolean()) graph.zoomAt(x, y, (int) Math.signum(dy));
            else graph.mouseScrolled(x, y, dx, dy);
            return true;
        }
        return pane == Pane.CHOICES || super.mouseScrolled(x, y, dx, dy);
    }

    @Override public boolean mouseClicked(double x, double y, int button) {
        if (press == Press.STATIONS) return true;
        if (press == Press.NONE && graph.visible && (pane != Pane.CHOICES || !choicePage.over(x, y))
                && stationBar().over(x, y)) {
            if (button == 0) {
                press = Press.STATIONS;
                stations.click(x, y);
            }
            return true;
        }
        if (button == 1 && pane != Pane.COSTS) {
            if (press == Press.NONE && (pane != Pane.CHOICES || !choicePage.over(x, y)) && overCanvas(x, y)) {
                if (graph.foldAt(x, y) && pane == Pane.GRAPH) setFocused(graph);
            }
            return true;
        }
        if (pane == Pane.CHOICES) {
            if (button != 0) return true;
            pressX = x;
            pressY = y;
            dragged = false;
            press = Press.NONE;
            if (choicePage.over(x, y)) {
                press = Press.WINDOW;
                choicePage.mouseClicked(x, y, button);
            } else if (overCanvas(x, y)) {
                press = graph.selectAt(x, y) ? Press.NODE : Press.CANVAS;
            }
            return true;
        }
        // 中文：浮动控件优先命中，即使禁用也消费保留区域，不能选择下层节点或让输入穿透到背包。
        // Floating controls must win hit-testing over the canvas beneath.
        // Consume the reserved area even while disabled, never select a node
        // or leak an input through to the underlying inventory.
        if (overRefresh(x, y)) {
            if (refresh.mouseClicked(x, y, button)) setFocused(refresh);
            return true;
        }
        var before = pane;
        boolean used = super.mouseClicked(x, y, button);
        if (before != pane) focusPane();
        return used;
    }

    // 从按下到释放只交给最初的接收方。跨过窗口边缘不转交拖动，也不在松开处重新命中节点。
    // One owner from press to release. Never hand a drag across the window edge or hit-test a new node on release.
    @Override public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        if (press == Press.STATIONS) return true;
        if (pane != Pane.CHOICES) return super.mouseDragged(x, y, button, dx, dy);
        if (button == 0) {
            if (press == Press.WINDOW) choicePage.mouseDragged(x, y, button, dx, dy);
            else if (press == Press.CANVAS || press == Press.NODE) {
                dragged |= dx != 0 || dy != 0;
                graph.mouseDragged(x, y, button, dx, dy);
            }
        }
        return true;
    }

    @Override public boolean mouseReleased(double x, double y, int button) {
        if (press == Press.STATIONS) {
            if (button == 0) press = Press.NONE;
            return true;
        }
        // 按住浮窗时 Esc 或重算可能先关窗。此时不能让松手位置的滑块收到一记孤立的释放。
        // Esc or replanning may close a held popup. Never send an orphan release to the slider under the cursor.
        if (pane != Pane.CHOICES) return !isDragging() || super.mouseReleased(x, y, button);
        if (button != 0) return true;
        var owner = press;
        press = Press.NONE;
        if (owner == Press.WINDOW) choicePage.mouseReleased(x, y, button);
        else if (owner == Press.CANVAS && !dragged && Math.abs(x - pressX) < 2 && Math.abs(y - pressY) < 2
                && !choicePage.over(x, y) && overCanvas(x, y)) onClose();
        return true;
    }

    @Override public boolean keyPressed(int key, int scan, int modifiers) {
        if (key == 256) {
            if (pane != Pane.CHOICES || !choicePage.backFromFuel()) onClose();
            return true;
        }
        if (pane == Pane.GRAPH && key == GLFW.GLFW_KEY_F && graph.openHoveredFuel()) {
            focusPane();
            return true;
        }
        if (graph.visible && (key == GLFW.GLFW_KEY_0 || key == GLFW.GLFW_KEY_KP_0)
                && ((modifiers & GLFW.GLFW_MOD_CONTROL) != 0 || control.getAsBoolean())) {
            graph.resetView();
            return true;
        }
        var before = pane;
        boolean used = pane == Pane.CHOICES ? choicePage.keyPressed(key, scan, modifiers) : super.keyPressed(key, scan, modifiers);
        if (before != pane) focusPane();
        triggerImmediateNarration(true);
        return used;
    }

    private void focusPane() {
        setDragging(false);
        setFocused(pane == Pane.CHOICES ? choicePage : graph);
    }

    @Override public void onClose() {
        // 中文：Esc 先返回图页，再关闭嵌入层；只取消本地详情，不声称撤销已发出的服务端提交。
        // English: Esc first returns to the graph, then closes the overlay; local cancellation cannot revoke a sent server commit.
        if (pane != Pane.GRAPH) { switchPane(Pane.GRAPH); focusPane(); return; }
        current = null;
        ClientBrowsePlanner.cancelDetails();
    }

    private final class CountSlider extends AbstractSliderButton {
        CountSlider(int x, int y, int width) {
            super(x, y, width, 20, Component.empty(), 0);
            int max = maximum == null ? 1 : Math.max(1, maximum.lowerBound());
            value = max <= 1 ? 0 : (double) (intent.batches() - 1) / (max - 1);
            updateMessage();
        }
        @Override protected void updateMessage() {
            int output = minecraft.level.getRecipeManager().byKey(intent.recipe())
                    .map(r -> r.value().getResultItem(minecraft.level.registryAccess()).getCount()).orElse(1);
            setMessage(text("quantity_compact", intent.batches(), intent.batches() * output));
        }
        void syncValue() {
            int max = maximum == null ? 1 : Math.max(1, maximum.lowerBound());
            value = max <= 1 ? 0 : Math.max(0, Math.min(1, (double) (intent.batches() - 1) / (max - 1)));
            updateMessage();
        }
        @Override protected void applyValue() {
            int max = maximum == null ? 1 : Math.max(1, maximum.lowerBound());
            int count = 1 + (int) Math.round(value * (max - 1));
            if (count == intent.batches()) return;
            // 中文：重建拖动控件会丢失原版指针捕获；只替换意图并对服务端请求去抖。
            // Do not rebuild the dragged widget: that loses vanilla pointer
            // capture. Only replace the intent; debounce the server request.
            change(intent.withBatches(count), false);
        }
        @Override public void onRelease(double x, double y) {
            super.onRelease(x, y);
            changedAt = 0;
        }
    }

    static net.minecraft.network.chat.MutableComponent text(String key, Object... args) {
        return Component.translatable("screen.craftable.plan." + key, args);
    }
    private static Component items(List<ItemStack> stacks) {
        var result = Component.empty();
        for (var stack : stacks) if (!stack.isEmpty()) {
            if (!result.getSiblings().isEmpty()) result.append(", ");
            result.append(text("item_count", stack.getCount(), stack.getHoverName()));
        }
        return result;
    }

    @SubscribeEvent public static void tick(ClientTickEvent.Post event) {
        if (current == null) return;
        if (!current.valid()) { current = null; return; }
        current.tick();
    }
    @SubscribeEvent public static void closing(ScreenEvent.Closing event) {
        if (current != null && current.parent == event.getScreen()) current = null;
    }
    @SubscribeEvent public static void render(ScreenEvent.Render.Post event) {
        var self = live(event.getScreen());
        if (self == null) return;
        if (self.width != event.getScreen().width || self.height != event.getScreen().height)
            self.resize(Minecraft.getInstance(), event.getScreen().width, event.getScreen().height);
        var g = event.getGuiGraphics();
        g.pose().pushPose();
        g.pose().translate(0, 0, 800);
        self.renderWithTooltip(g, event.getMouseX(), event.getMouseY(), event.getPartialTick());
        g.pose().popPose();
        self.handleDelayedNarration();
    }
    @SubscribeEvent(priority = EventPriority.HIGHEST) public static void key(ScreenEvent.KeyPressed.Pre e) {
        var self = live(e.getScreen()); if (self == null) return;
        self.keyPressed(e.getKeyCode(), e.getScanCode(), e.getModifiers()); e.setCanceled(true);
    }
    @SubscribeEvent(priority = EventPriority.HIGHEST) public static void keyUp(ScreenEvent.KeyReleased.Pre e) {
        var self = live(e.getScreen()); if (self == null) return;
        self.keyReleased(e.getKeyCode(), e.getScanCode(), e.getModifiers()); e.setCanceled(true);
    }
    @SubscribeEvent(priority = EventPriority.HIGHEST) public static void character(ScreenEvent.CharacterTyped.Pre e) {
        var self = live(e.getScreen()); if (self == null) return;
        self.charTyped(e.getCodePoint(), e.getModifiers()); e.setCanceled(true);
    }
    @SubscribeEvent(priority = EventPriority.HIGHEST) public static void mouse(ScreenEvent.MouseButtonPressed.Pre e) {
        var self = live(e.getScreen()); if (self == null) return;
        self.mouseClicked(e.getMouseX(), e.getMouseY(), e.getButton()); e.setCanceled(true);
    }
    @SubscribeEvent(priority = EventPriority.HIGHEST) public static void mouseUp(ScreenEvent.MouseButtonReleased.Pre e) {
        var self = live(e.getScreen()); if (self == null) return;
        self.mouseReleased(e.getMouseX(), e.getMouseY(), e.getButton()); e.setCanceled(true);
    }
    @SubscribeEvent(priority = EventPriority.HIGHEST) public static void drag(ScreenEvent.MouseDragged.Pre e) {
        var self = live(e.getScreen()); if (self == null) return;
        self.mouseDragged(e.getMouseX(), e.getMouseY(), e.getMouseButton(), e.getDragX(), e.getDragY()); e.setCanceled(true);
    }
    @SubscribeEvent(priority = EventPriority.HIGHEST) public static void wheel(ScreenEvent.MouseScrolled.Pre e) {
        var self = live(e.getScreen()); if (self == null) return;
        self.mouseScrolled(e.getMouseX(), e.getMouseY(), e.getScrollDeltaX(), e.getScrollDeltaY()); e.setCanceled(true);
    }
}
