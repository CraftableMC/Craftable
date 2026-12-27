package org.craftablemc.craftable.client;

import static org.craftablemc.craftable.client.PlanningClientFixture.click;
import static org.craftablemc.craftable.client.PlanningClientFixture.key;
import static org.craftablemc.craftable.client.PlanningClientFixture.require;
import static org.craftablemc.craftable.client.RecipeCardScenario.candidate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Items;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.craftablemc.craftable.api.CraftingResultCode;
import org.craftablemc.craftable.client.recipebook.ClientBrowsePlanner.StationStatus;
import org.craftablemc.craftable.planner.PlanView;
import org.craftablemc.craftable.planner.SearchBudget;
import org.craftablemc.craftable.recipe.CraftingRecipes;
import org.craftablemc.craftable.recipe.VanillaBrewingRecipe;
import org.craftablemc.craftable.workstation.WorkstationCapability;
import org.lwjgl.glfw.GLFW;

/** 读实际绘制区域，再把事件发到父菜单。直接调用选择回调会漏掉翻页后的错位和输入穿透。
 * Read live geometry and post events on the parent menu. Direct callbacks miss stale page bounds and click-through. */
final class RecipeChoiceChecks {
    static List<ResourceLocation> ids(RecipeChoicePage page) {
        return page.cards().stream().map(card -> card.candidate().recipe()).toList();
    }

    /** 铁锭另有可见做法，无法自然筛空。独立页面复用同一快照，避免改写真实节点及其探测结果。
     * Other iron routes survive the filter. An isolated page reads the same snapshot without altering live intent or probes. */
    static void emptyAndTruncated(PlanView.Candidate blast) {
        var page = isolatedPage(Map.of(blast.recipe(), CraftingResultCode.CREATED));
        page.resize(320, 240);
        page.open();
        page.target(blast.output().getHoverName(), Set.of(blast.recipe()));
        page.show(new PlanView.Choices(List.of(blast), false));
        var toggle = page.filterBounds();
        page.onClick(toggle.left() + 2, toggle.top() + 2, 0);
        require(page.currentOnly() && page.cards().isEmpty() && page.tabBounds(null) != null
                        && page.tabBounds(WorkstationCapability.BLAST_FURNACE) == null && page.cardBounds(0) == null
                        && page.selected(blast.recipe()),
                "An empty filter must retain All and hide confirmed absent methods");
        // 筛选只影响浏览。旧链仍可指向这个做法，燃料快捷入口不能偷偷换到可见的另一行。
        // The filter changes browsing only. A shortcut from the old graph must not retarget a visible row.
        page.requestFuel(blast.recipe());
        require(page.fuelPicker() != null && page.fuelPicker().recipe().equals(blast.recipe())
                        && page.hasCandidate(blast.recipe()) && page.backFromFuel()
                        && page.currentOnly() && page.cards().isEmpty() && page.selected(blast.recipe()),
                "A graph fuel shortcut lost the hidden station or changed the environment filter");
        page.onClick(toggle.left() + 2, toggle.top() + 2, 0);
        require(ids(page).equals(List.of(blast.recipe())) && page.badge().isEmpty() && page.selected(blast.recipe()),
                "Filtering discarded the hidden selection");
        var card = page.cards().getFirst();
        require(page.result(card).rejection() == CraftingResultCode.MISSING_WORKSTATION
                        && page.result(card).chain() == CraftingResultCode.CREATED,
                "The full chain can use stock without making the missing blast furnace available");
        page.invalidate();
        require(page.result(card).equals(RecipeChoiceCard.Verdict.UNKNOWN),
                "A stale positive or negative verdict survived invalidation");

        var mc = Minecraft.getInstance();
        var variants = VanillaBrewingRecipe.recipes().stream().limit(SearchBudget.MAX_CANDIDATES)
                .map(r -> new PlanView.Candidate(r.id(), r.value().getResultItem(mc.level.registryAccess()), 1, null)).toList();
        // 矮窗口强制每页一行，检查从第 9 页到第 10 页时控件是否移位。
        // One row per page forces the counter across the 9-to-10 digit boundary.
        int singleWidth = page.titleBounds().width();
        page = isolatedPage(Map.of());
        page.resize(320, 190);
        page.open();
        page.target(Component.literal("Long potion name 超长药水名称 ".repeat(2)), Set.of());
        page.show(new PlanView.Choices(variants, true));
        require(ids(page).stream().distinct().count() == SearchBudget.MAX_CANDIDATES && page.pageCount() >= 10,
                "A full bounded projection lost recipe identities or cannot turn pages");
        var title = page.titleBounds();
        var previous = page.previousBounds();
        var next = page.nextBounds();
        require(!page.badge().isBlank() && page.title().endsWith("…") && singleWidth > title.width()
                        && mc.font.width(page.title()) + mc.font.width(page.badge()) <= title.width()
                        && next.left() - previous.right() >= mc.font.width(page.pageCount() + "/" + page.pageCount()),
                "A long target name hides the candidate truncation notice");
        for (int i = 1; i < page.pageCount(); i++) {
            page.onClick(next.left() + next.width() / 2.0, next.top() + next.height() / 2.0, 0);
            require(page.pageIndex() == i && !page.badge().isBlank() && title.equals(page.titleBounds())
                            && previous.equals(page.previousBounds()) && next.equals(page.nextBounds()),
                    "Paging hid a truncated projection or shifted header controls");
        }
        // 270 像素高恰好能放下三行，以前底部分页占位会挤掉一行。
        // At 270 pixels three full rows fit only when the footer no longer reserves space.
        page.resize(320, 270);
        page.keyPressed(GLFW.GLFW_KEY_PAGE_UP, 0, 0);
        require(visible(page).size() == 3 && page.getHeight() <= 270, "A phantom footer displaced a recipe");
        page.resize(640, 480);
        require(page.pageIndex() < page.pageCount() && !visible(page).isEmpty() && !page.badge().isBlank(),
                "Enlarging the last page lost all recipes or disguised a truncated result");
        page.resize(320, 190);
        capture(mc, "processing-pager", page, 1, page.titleBounds().left() + 10, page.titleBounds().top() + 10);
    }

    private static RecipeChoicePage isolatedPage(Map<ResourceLocation, CraftingResultCode> states) {
        return new RecipeChoicePage(c -> { throw new AssertionError("Browsing selected a recipe"); }, states,
                () -> { throw new AssertionError("Browsing restored automatic selection"); });
    }

    static void choose(RecipeChoicePage page, ResourceLocation recipe) {
        int index = ids(page).indexOf(recipe);
        require(index >= 0, "No card for " + recipe + ": " + ids(page));
        reveal(page, index);
        press(page.cardBounds(index));
    }

    /** 把不同产物的原版图样放进独立页面测量布局，不向真实节点写选择或发起探测。
     * Mix vanilla diagrams on an isolated page for layout only. Never select or probe a live route. */
    static void captureDiagrams(Minecraft mc, String name) {
        var dry = candidate(CraftingRecipes.DRY_SPONGE.getPath(), 1);
        var brew = VanillaBrewingRecipe.recipes().getFirst();
        var samples = List.of(dry, new PlanView.Candidate(CraftingRecipes.DRY_SPONGE_WITH_WATER, dry.output(), 1, null),
                candidate("cooked_beef_from_campfire_cooking", 1), candidate("netherite_sword_smithing", 1),
                candidate("cobblestone_slab_from_cobblestone_stonecutting", 1),
                new PlanView.Candidate(brew.id(), brew.value().getResultItem(mc.level.registryAccess()), 1, null),
                candidate("stick", 2), candidate("chest", 3),
                candidate("iron_ingot_from_blasting_raw_iron", 1), candidate("cooked_beef_from_smoking", 1));
        checkTabFit(samples.subList(0, 7));
        checkTabNavigation(samples, brew.id());

        // 两张截图的前后四页都保留全部候选，分别展示标签栏的首端和尾端。
        // Capture all four pages with the full candidate set, showing both ends of the station strip.
        for (int pair = 0; pair < 2; pair++) {
            var page = diagramPage(samples, mc.screen.width, mc.screen.height);
            require(page.pageCount() == 4 && visible(page).size() == 3, "Expected three full rows per diagram page");
            if (pair == 1) {
                page.keyPressed(GLFW.GLFW_KEY_PAGE_DOWN, 0, 0);
                page.keyPressed(GLFW.GLFW_KEY_PAGE_DOWN, 0, 0);
                for (int i = 0; i < samples.size(); i++) wheelAt(page, page.tabBounds(null), -1);
                require(page.pageIndex() == 2 && page.tabBounds(WorkstationCapability.BREWING_STAND) != null,
                        "Scrolling to the last station displaced the third recipe page");
            }
            capture(mc, pair == 0 ? name : name + "-tail", page, 2, -1, -1);
        }
    }

    private static RecipeChoicePage diagramPage(List<PlanView.Candidate> samples, int width, int height) {
        var page = isolatedPage(Map.of());
        page.resize(width, height);
        page.open();
        page.target(Component.literal("Craftable · M5"), Set.of());
        page.show(new PlanView.Choices(samples, false));
        return page;
    }

    // 用真实图标准确量出一行的边界，少一个像素就不能留下半个工作站。
    // Measure the exact fit from live tab bounds. One pixel less must never expose a partial tab.
    private static void checkTabFit(List<PlanView.Candidate> samples) {
        var page = diagramPage(samples, 320, 240);
        var tabs = stationStrip(page);
        require(tabs.size() == 6 && page.stationNextBounds() == null, "Fitting station strip gained arrows");
        int fit = page.tabBounds(tabs.getLast()).right() - page.getX();
        int top = page.titleBounds().top();
        page.resize(fit, 240);
        wheelAt(page, page.tabBounds(null), -1);
        require(stationStrip(page).equals(tabs) && page.stationNextBounds() == null && page.pageIndex() == 0,
                "An exactly fitting strip scrolled or turned the recipe page");
        page.resize(fit - 1, 240);
        require(page.stationNextBounds() != null && stationStrip(page).size() < tabs.size()
                        && page.titleBounds().top() == top, "Overflow wrapped stations or moved the title");
        wheelAt(page, page.tabBounds(null), -1);
        page.resize(fit, 240);
        require(page.stationNextBounds() == null && stationStrip(page).equals(tabs), "Resize kept a stale tab offset");
    }

    private static void checkTabNavigation(List<PlanView.Candidate> samples, ResourceLocation selected) {
        var page = diagramPage(samples, 320, 240);
        page.target(page.getMessage(), Set.of(selected));
        var stations = List.of(WorkstationCapability.values());
        var all = page.tabBounds(null);
        var initial = stationStrip(page);
        var routes = ids(page);
        var header = List.of(page.titleBounds(), page.previousBounds(), page.nextBounds(), page.automaticBounds(), page.filterBounds());
        require(!initial.isEmpty() && initial.size() < stations.size() && page.stationPreviousBounds() != null,
                "Nine stations must overflow a single row");
        pressAt(page, page.stationPreviousBounds());
        require(stationStrip(page).equals(initial), "Disabled left arrow wrapped the strip");
        wheelAt(page, page.viewport(), -1);
        require(page.pageIndex() == 1 && stationStrip(page).equals(initial), "Recipe wheel moved the station strip");
        wheelAt(page, all, 1);
        require(page.pageIndex() == 1 && stationStrip(page).equals(initial), "Left boundary leaked to recipe paging");

        // 从第二页开始，首尾滚轮漏到配方区域时，页码才真的会变化。
        // Start on page two so leaked wheel events at either end would actually change the recipe page.
        int last = stations.size() - initial.size();
        for (int offset = 0; offset <= last; offset++) {
            if (offset == 1) wheelAt(page, all, -1);
            else if (offset > 1) pressAt(page, page.stationNextBounds());
            require(stationStrip(page).equals(stations.subList(offset, offset + initial.size()))
                            && page.tabBounds(null).equals(all) && page.pageIndex() == 1 && page.category() == null
                            && ids(page).equals(routes) && page.selected(selected)
                            && header.equals(List.of(page.titleBounds(), page.previousBounds(), page.nextBounds(),
                                    page.automaticBounds(), page.filterBounds())),
                    "Station scroll skipped a method, moved a control or changed the recipe at offset " + offset);
        }
        var tail = stationStrip(page);
        pressAt(page, page.stationNextBounds());
        wheelAt(page, page.tabBounds(tail.getFirst()), -1);
        require(stationStrip(page).equals(tail) && page.pageIndex() == 1, "Right boundary leaked to recipe paging");
        pressAt(page, page.stationPreviousBounds());
        require(stationStrip(page).equals(stations.subList(last - 1, stations.size() - 1)), "Left arrow skipped a station");
        wheelAt(page, page.viewport(), 1);
        require(page.pageIndex() == 0 && stationStrip(page).equals(stations.subList(last - 1, stations.size() - 1)),
                "Reverse recipe wheel changed the station strip");

        page.keyPressed(GLFW.GLFW_KEY_HOME, 0, 0);
        for (var station : stations) {
            var category = page.category();
            page.keyPressed(GLFW.GLFW_KEY_RIGHT, 0, 0);
            require(stationStrip(page).contains(station) && page.category() == category,
                    "Keyboard focus stayed off-screen or changed category: " + station);
            pressAt(page, page.tabBounds(station));
            require(page.category() == station && !page.cards().isEmpty()
                            && page.cards().stream().allMatch(card -> card.station() == station),
                    "Wrong category after revealing " + station);
        }
        var chosen = ids(page);
        wheelAt(page, all, 1);
        require(page.tabBounds(stations.getLast()) == null && page.category() == stations.getLast()
                        && ids(page).equals(chosen) && page.selected(selected), "Scrolling away deselected a hidden station");
        page.keyPressed(GLFW.GLFW_KEY_UP, 0, 0);
        require(page.tabBounds(stations.getLast()) != null, "Keyboard did not reveal the filtered station");
        pressAt(page, page.filterBounds());
        require(page.currentOnly() && !visible(page).isEmpty() && page.selected(selected),
                "Filtering left a blank page or cleared the selected recipe");
        if (RecipeChoiceCard.environment(WorkstationCapability.BREWING_STAND) == StationStatus.ABSENT) {
            require(page.category() == null && page.stationPreviousBounds() == null
                            && stationStrip(page).equals(List.of(WorkstationCapability.CRAFTING_2X2, WorkstationCapability.FURNACE)),
                    "Filtering confirmed absences left a stale station offset");
        } else {
            // 第二次轮播可能恰逢续租，这时不能借用上次的环境结论隐藏标签。
            // The second rotation can fall during lease renewal. Never hide tabs using the previous snapshot.
            require(page.category() == WorkstationCapability.BREWING_STAND && stationStrip(page).equals(tail),
                    "A pending snapshot removed the selected station");
        }
        pressAt(page, page.filterBounds());
        pressAt(page, page.tabBounds(null));
        require(!page.currentOnly() && page.stationNextBounds() != null && ids(page).equals(routes)
                        && !stationStrip(page).isEmpty() && page.selected(selected), "Unfiltering lost candidates or selection");
    }

    private static List<WorkstationCapability> stationStrip(RecipeChoicePage page) {
        var all = page.tabBounds(null);
        var left = page.stationPreviousBounds();
        var right = page.stationNextBounds();
        require(all != null && all.left() == page.getX() && all.top() == page.getY()
                        && all.bottom() == page.bodyBounds().top() && (left == null) == (right == null),
                "All moved, stations wrapped or only one arrow is visible");
        if (left != null) {
            for (var arrow : List.of(left, right))
                require(inside(arrow, page.getRectangle()) && arrow.bottom() <= all.bottom()
                                && page.over(arrow.left() + 1, arrow.top() + 1), "Unreachable station arrow: " + arrow);
            require(all.right() <= left.left(), "Left arrow overlaps All");
        }
        int x = left == null ? all.right() : left.right();
        var visible = new ArrayList<WorkstationCapability>();
        for (var station : WorkstationCapability.values()) {
            var tab = page.tabBounds(station);
            if (tab == null) continue;
            require(tab.top() == all.top() && tab.width() == all.width() && tab.height() == all.height()
                            && tab.left() >= x && tab.right() <= (right == null ? page.getRight() : right.left()),
                    "Clipped, overlapping or wrapped station: " + station + " at " + tab);
            visible.add(station);
            x = tab.right();
        }
        return visible;
    }

    private static void wheelAt(RecipeChoicePage page, ScreenRectangle box, double delta) {
        require(page.mouseScrolled(box.left() + box.width() / 2.0, box.top() + box.height() / 2.0, 0, delta),
                "Unconsumed wheel on " + box);
    }

    private static void pressAt(RecipeChoicePage page, ScreenRectangle box) {
        var before = page.getRectangle();
        int x = box.left() + box.width() / 2, y = box.top() + box.height() / 2;
        require(page.over(x, y), "Control click fell through the popup: " + box);
        page.onClick(x, y, 0);
        page.mouseDragged(x + 8, y + 6, 0, 8, 6);
        page.onRelease(x + 8, y + 6);
        require(before.equals(page.getRectangle()), "A tab or arrow dragged the window");
    }

    // 单看接水槽，避免提示遮住两页图样的对照截图。
    // Hover the byproduct in a separate capture so its tooltip cannot cover the comparison.
    static void captureByproduct(Minecraft mc) {
        var dry = candidate(CraftingRecipes.DRY_SPONGE.getPath(), 1);
        var water = new PlanView.Candidate(CraftingRecipes.DRY_SPONGE_WITH_WATER, dry.output(), 1, null);
        var page = isolatedPage(Map.of());
        page.resize(mc.screen.width, mc.screen.height);
        page.open();
        page.target(water.output().getHoverName(), Set.of());
        page.show(new PlanView.Choices(List.of(water), false));
        var diagram = page.diagramBounds(0);
        capture(mc, "processing-byproduct", page, 1, diagram.left() + 135, diagram.top() + 28);
    }

    private static void capture(Minecraft mc, String name, RecipeChoicePage page, int columns, int mouseX, int mouseY) {
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, new Consumer<ScreenEvent.Render.Post>() {
            @Override public void accept(ScreenEvent.Render.Post event) {
                NeoForge.EVENT_BUS.unregister(this);
                var g = event.getGuiGraphics();
                // 测试页单独占一层，避免下方铁锭页的物品深度遮住图样。
                // Clear the underlying iron page from this capture, including item and count depth.
                g.flush();
                com.mojang.blaze3d.systems.RenderSystem.clear(org.lwjgl.opengl.GL11.GL_DEPTH_BUFFER_BIT, Minecraft.ON_OSX);
                g.pose().pushPose();
                g.pose().translate(0, 0, 800);
                g.fill(0, 0, mc.screen.width, mc.screen.height, 0xff202020);
                // 两页按真实尺寸并排留证，不缩放图样。 / Capture both pages at native size without rescaling diagrams.
                for (int i = 0; i < columns; i++) {
                    g.pose().pushPose();
                    int left = columns == 1 ? page.getX() : mc.screen.width / 2 + (i == 0 ? -page.getWidth() - 3 : 3);
                    g.pose().translate(left - page.getX(), 0, 0);
                    page.background(g);
                    page.render(g, mouseX, mouseY, event.getPartialTick());
                    g.pose().popPose();
                    if (i + 1 < columns) page.keyPressed(GLFW.GLFW_KEY_PAGE_DOWN, 0, 0);
                }
                g.pose().popPose();
                g.flush();
                net.minecraft.client.Screenshot.grab(mc.gameDirectory, "inventory-smoke-" + name + ".png",
                        mc.getMainRenderTarget(), ignored -> {});
            }
        });
    }

    static void reveal(RecipeChoicePage page, int index) {
        for (int i = 0; i < page.pageCount() && page.cardBounds(index) == null; i++)
            press(index < visible(page).getFirst() ? page.previousBounds() : page.nextBounds());
        require(page.cardBounds(index) != null, "Cannot page to recipe " + index);
    }

    static List<Integer> visible(RecipeChoicePage page) {
        return IntStream.range(0, page.cards().size()).filter(i -> page.cardBounds(i) != null).boxed().toList();
    }

    /** 将移动事件注入测试窗口，后台运行也能悬停，且不会移动玩家的系统指针。
     * Deliver movement to the test window, even in the background, without moving the user's system pointer. */
    static void point(double x, double y) throws ReflectiveOperationException {
        var mc = Minecraft.getInstance();
        var window = mc.getWindow();
        var move = MouseHandler.class.getDeclaredMethod("onMove", long.class, double.class, double.class);
        move.setAccessible(true);
        move.invoke(mc.mouseHandler, window.getWindow(),
                x * window.getScreenWidth() / mc.screen.width, y * window.getScreenHeight() / mc.screen.height);
    }

    static void press(ScreenRectangle rect) {
        require(rect != null, "Expected visible recipe chooser control");
        click(rect.left() + rect.width() / 2.0, rect.top() + rect.height() / 2.0);
    }

    private static void drag(int x, int y, int toX, int toY) {
        var screen = Minecraft.getInstance().screen;
        var down = new ScreenEvent.MouseButtonPressed.Pre(screen, x, y, 0);
        var motion = new ScreenEvent.MouseDragged.Pre(screen, toX, toY, 0, toX - x, toY - y);
        var up = new ScreenEvent.MouseButtonReleased.Pre(screen, toX, toY, 0);
        NeoForge.EVENT_BUS.post(down);
        NeoForge.EVENT_BUS.post(motion);
        // 拖到另一层后没松手，滚轮也不能操作下面的画布或翻页。
        // While the original surface owns the drag, the layer under the pointer must not pan or turn pages.
        scroll(toX, toY, 1);
        NeoForge.EVENT_BUS.post(up);
        require(down.isCanceled() && motion.isCanceled() && up.isCanceled(), "Drag or release escaped to the inventory");
    }

    static void moveWindow(RecipeChoicePage page, int dx) {
        var title = page.titleBounds();
        int x = title.left() + title.width() / 2, y = title.top() + title.height() / 2;
        drag(x, y, x + dx, y);
    }

    // 从屏内完整可见的热区重新按下。直接改坐标会漏掉“能拖出去却拖不回来”的问题。
    // Start a fresh gesture on a fully visible grip. Setting coordinates directly would hide an unreachable window.
    static void recoverWindow(CraftingPlanOverlay overlay, int left, int top) {
        var page = overlay.choicePage();
        var screen = new ScreenRectangle(0, 0, overlay.width, overlay.height);
        var grip = IntStream.range(0, 4).mapToObj(page::gripBounds).filter(g -> inside(g, screen)).findFirst()
                .orElseThrow(() -> new AssertionError("No complete corner left on screen: " + page.getRectangle()));
        int x = grip.left() + grip.width() / 2, y = grip.top() + grip.height() / 2;
        require(page.over(x, y), "Visible drag grip is transparent");
        drag(x, y, x + left - page.getX(), y + top - page.getY());
        require(page.getX() == left && page.getY() == top && page.visible,
                "A fresh press on the visible grip failed to recover the window: " + grip);
    }

    static void dragOutside(CraftingPlanOverlay overlay, int dx, int dy) {
        var page = overlay.choicePage();
        var grip = page.gripBounds((dx < 0 ? 1 : 0) + (dy < 0 ? 2 : 0));
        int x = grip.left() + grip.width() / 2, y = grip.top() + grip.height() / 2;
        drag(x, y, x + dx * overlay.width * 2, y + dy * overlay.height * 2);
        var body = page.bodyBounds();
        require((dx == 0 || (dx < 0 ? body.left() < 0 : body.right() > overlay.width))
                        && (dy == 0 || (dy < 0 ? body.top() < 0 : body.bottom() > overlay.height)),
                "Could not drag the panel off screen from " + grip + ": " + body);
    }

    static void checkEdges(CraftingPlanOverlay overlay) throws ReflectiveOperationException {
        var page = overlay.choicePage();
        var before = page.getRectangle();
        var target = root(overlay);
        var draft = read(CraftingPlanOverlay.class, overlay, "draft");
        int index = page.pageIndex();
        for (int dy = -1; dy <= 1; dy++) for (int dx = -1; dx <= 1; dx++) {
            if (dx == 0 && dy == 0) continue;
            dragOutside(overlay, dx, dy);
            recoverWindow(overlay, before.left(), before.top());
            require(before.equals(page.getRectangle()) && target.equals(root(overlay)) && page.pageIndex() == index
                            && read(CraftingPlanOverlay.class, overlay, "draft") == draft,
                    "Dragging a corner changed the graph, page or preview");
        }
        dragOutside(overlay, 1, 1);
        // 让开整个操作区后，实际点击可见的控件，防止命中底下的画布或触发旧动作。
        // Expose the disabled controls and click each one. None may reach the canvas or dispatch an old action.
        for (String name : List.of("refresh", "slider", "create")) {
            var control = widget(overlay, name);
            require(control.visible && !control.active && !overlap(page.bodyBounds(), control.getRectangle()),
                    "Disabled control not exposed: " + name);
            press(control.getRectangle());
        }
        click(28, 24); // 熔炉图标 / Furnace icon
        key(GLFW.GLFW_KEY_TAB, 0);
        require(page.visible && overlay.getFocused() == page && target.equals(root(overlay))
                        && read(CraftingPlanOverlay.class, overlay, "draft") == draft
                        && Boolean.FALSE.equals(read(CraftingPlanOverlay.class, overlay, "queuedAction"))
                        && read(CraftingPlanOverlay.class, overlay, "pending") == null,
                "An underlying control accepted input during recipe selection");
    }

    // 用真实节点在屏幕上的位置同时检查手势归属和遮挡，避免只验证弹窗坐标。
    // Compare against a live node so a drag also moving the graph cannot pass a position-only check.
    static void coverRoot(CraftingPlanOverlay overlay) throws ReflectiveOperationException {
        var page = overlay.choicePage();
        var root = root(overlay);
        var before = page.getRectangle();
        int x = page.getRight() + 12, y = page.viewport().top() + 5;
        int index = page.pageIndex();
        scroll(x, y, 1);
        require(page.pageIndex() == index && !root.equals(root(overlay)), "Outside wheel paged the popup or missed the graph");
        scroll(x, y, -1);
        scroll(page, 1);
        require(page.pageIndex() == index - 1 && root.equals(root(overlay)), "Popup wheel also panned the graph");
        scroll(page, -1);
        // 同一轮滚动先落在浮窗内，再移到露出的画布。按下 Ctrl 不能抢走浮窗的翻页。
        // Hold Ctrl across both layers. The chooser keeps its wheel before the exposed canvas can zoom.
        var graph = (PlanGraphWidget) widget(overlay, "graph");
        overlay.graphModifiers(() -> true, () -> false);
        try {
            scroll(page, 1);
            require(page.pageIndex() == index - 1 && graph.scale() == 1 && root.equals(root(overlay)),
                    "Ctrl-wheel reached the canvas through the popup");
            scroll(page, -1);
            scroll(x, y, 1);
            require(page.pageIndex() == index && graph.scale() == 1.25 && before.equals(page.getRectangle()),
                    "Zooming the exposed graph moved or resized the chooser");
            scroll(x, y, -1);
            require(graph.scale() == 1 && root.equals(root(overlay)), "Reversing zoom displaced the edited node");
        } finally {
            overlay.graphModifiers(Screen::hasControlDown, () -> Minecraft.getInstance().isWindowActive() && Screen.hasAltDown());
        }
        drag(x, y, x - 30, y);
        require(page.visible && before.equals(page.getRectangle()) && root(overlay).left() == root.left() - 30
                        && root(overlay).top() == root.top() && page.pageIndex() == index,
                "Releasing graph drag over a recipe selected it or moved the window");
        drag(x, y, x + 30, y);
        var tab = page.tabBounds(null);
        drag(tab.left() + 6, tab.top() + 10, x, y);
        require(page.visible && before.equals(page.getRectangle()) && root.equals(root(overlay)),
                "Dragging a tab moved either surface or dismissed the popup");
        moveWindow(page, overlay.width - page.getRight());
        require(page.getRight() <= overlay.width && page.over(root.left() + 8, root.top() + 8)
                        && root.equals(root(overlay)), "Dragging the popup past the screen edge moved the graph or lost the title");
        layout(overlay);
        point(root.left() + 8, root.top() + 8);
    }

    static void pointAtIron(Minecraft mc) throws ReflectiveOperationException {
        var inventory = (InventoryScreen) mc.screen;
        var raw = inventory.getMenu().slots.stream().filter(s -> s.getItem().is(Items.RAW_IRON)).findFirst().orElseThrow();
        point(inventory.getGuiLeft() + raw.x + 8, inventory.getGuiTop() + raw.y + 8);
    }

    /** 输入从原版处理器进入，在真有物品的槽位尝试拿取和交换快捷栏。只发送已截获的 Pre 事件不能覆盖整条路径。
     * Start at vanilla input handlers over a populated slot. Posting only Pre events would skip the parent dispatch path. */
    static void checkInventoryIsolation(Minecraft mc, int button) throws ReflectiveOperationException {
        var inventory = (InventoryScreen) mc.screen;
        var hovered = inventory.getSlotUnderMouse();
        require(hovered != null && hovered.getItem().is(Items.RAW_IRON), "Isolation fixture missed the populated slot");
        var press = MouseHandler.class.getDeclaredMethod("onPress", long.class, int.class, int.class, int.class);
        press.setAccessible(true);
        long window = mc.getWindow().getWindow();
        for (int action : new int[]{GLFW.GLFW_PRESS, GLFW.GLFW_RELEASE})
            press.invoke(mc.mouseHandler, window, button, action, 0);
        for (var binding : List.of(mc.options.keyHotbarSlots[2], mc.options.keyInventory, CraftableKeyMappings.CREATE_ONE)) {
            int key = binding.getKey().getValue();
            mc.keyboardHandler.keyPress(window, key, 0, GLFW.GLFW_PRESS, 0);
            mc.keyboardHandler.keyPress(window, key, 0, GLFW.GLFW_RELEASE, 0);
        }
        require(mc.screen == inventory && CraftingPlanOverlay.active() && inventory.getMenu().getCarried().isEmpty()
                        && hovered.getItem().is(Items.RAW_IRON) && mc.player.getInventory().getItem(2).isEmpty(),
                "The covered inventory accepted an item pickup, hotbar swap or close shortcut");
    }

    static ScreenRectangle root(CraftingPlanOverlay overlay) throws ReflectiveOperationException {
        var graph = (PlanGraphWidget) widget(overlay, "graph");
        for (var cell : graph.items()) {
            if (!cell.root()) continue;
            int size = (int) Math.round(PlanGraphRouting.Node.ITEM * graph.scale());
            return new ScreenRectangle(graph.x(cell), graph.y(cell), size, size);
        }
        throw new AssertionError("Recipe details did not render a root node");
    }

    private static void scroll(RecipeChoicePage page, double delta) {
        var view = page.viewport();
        scroll(view.left() + view.width() / 2.0, view.top() + view.height() / 2.0, delta);
    }

    static void scroll(double x, double y, double delta) {
        var event = new ScreenEvent.MouseScrolled.Pre(Minecraft.getInstance().screen, x, y, 0, delta);
        NeoForge.EVENT_BUS.post(event);
        require(event.isCanceled(), "Recipe scrolling reached the parent menu");
    }

    static void verifyPaging(CraftingPlanOverlay overlay) throws ReflectiveOperationException {
        var page = overlay.choicePage();
        require(page.pageCount() > 1 && page.badge().isBlank(), "Ordinary paging misreported a truncated set");
        for (int i = page.pageIndex(); i > 0; i--) press(page.previousBounds());
        scroll(page, 1);
        require(page.pageIndex() == 0, "Previous page wrapped at the start");
        // 逐页读取可点击区域，漏掉或重复一张都要失败。末页原有位置不能留下上一页的命中区。
        // Read hit boxes on every page. Missing, duplicate or stale slots on a short final page all fail here.
        var seen = new ArrayList<Integer>();
        for (int i = 0; i < page.pageCount(); i++) {
            if (i > 0) press(page.nextBounds());
            require(page.pageIndex() == i, "Next arrow failed to reach page " + i);
            layout(overlay);
            seen.addAll(visible(page));
        }
        require(seen.equals(IntStream.range(0, page.cards().size()).boxed().toList()), "Skipped or repeated cards: " + seen);
        scroll(page, -1);
        require(page.pageIndex() == page.pageCount() - 1, "Next page wrapped at the end");
        scroll(page, 1);
        require(page.pageIndex() == page.pageCount() - 2, "Wheel did not page back");
        key(GLFW.GLFW_KEY_PAGE_DOWN, 0);
        require(page.pageIndex() == page.pageCount() - 1, "Page Down missed the last page");
        key(GLFW.GLFW_KEY_PAGE_UP, 0);
        require(page.pageIndex() == page.pageCount() - 2, "Page Up failed");
        scroll(page, -1);
        require(page.pageIndex() == page.pageCount() - 1, "Wheel did not page forward");
    }

    static void keyboardTabs(RecipeChoicePage page) {
        key(GLFW.GLFW_KEY_HOME, 0);
        key(GLFW.GLFW_KEY_RIGHT, 0);
        key(GLFW.GLFW_KEY_ENTER, 0);
        require(page.category() != null, "Keyboard could not activate the first station");
        key(GLFW.GLFW_KEY_HOME, 0);
        key(GLFW.GLFW_KEY_SPACE, 0);
        require(page.category() == null, "Keyboard could not return to All");
    }

    static void layout(CraftingPlanOverlay overlay) throws ReflectiveOperationException {
        var page = overlay.choicePage();
        var view = page.viewport();
        var fixed = new ArrayList<ScreenRectangle>();
        require(page.pageIndex() >= 0 && page.pageIndex() < page.pageCount(), "Invalid current page");
        if (page.pageCount() == 1) {
            require(page.previousBounds() == null && page.nextBounds() == null, "Single-page controls are still active");
        } else {
            require(page.titleBounds().right() <= page.previousBounds().left()
                            && page.previousBounds().right() < page.nextBounds().left()
                            && page.nextBounds().right() <= page.automaticBounds().left()
                            && page.previousBounds().bottom() <= view.top() && page.nextBounds().bottom() <= view.top(),
                    "Expected both arrows between the title and reset button");
            fixed.add(page.previousBounds());
            fixed.add(page.nextBounds());
        }
        fixed.add(page.tabBounds(null));
        if (page.stationPreviousBounds() != null) {
            fixed.add(page.stationPreviousBounds());
            fixed.add(page.stationNextBounds());
        }
        fixed.add(page.filterBounds());
        fixed.add(page.automaticBounds());
        fixed.add(page.titleBounds());
        require(page.automaticBounds().right() <= page.filterBounds().left()
                        && page.automaticBounds().bottom() <= view.top(),
                "Return to automatic selection must precede the filter in the header");
        for (var station : WorkstationCapability.values()) {
            var tab = page.tabBounds(station);
            if (tab != null) fixed.add(tab);
        }
        require(widget(overlay, "graph").visible, "Chooser hid the live graph");
        for (String name : List.of("slider", "create", "refresh")) {
            var control = widget(overlay, name);
            require(control.visible && !control.active, "Graph action hidden or enabled under the chooser: " + name);
        }
        for (int i = 0; i < 4; i++) {
            var grip = page.gripBounds(i);
            require(inside(grip, page.bodyBounds()) && !overlap(grip, view)
                            && fixed.stream().noneMatch(c -> !c.equals(page.titleBounds()) && overlap(c, grip)),
                    "Corner steals a control or recipe: " + grip);
        }
        for (var control : fixed) {
            require(control != null && control.width() > 0 && control.height() > 0 && control.left() >= 0 && control.top() >= 0
                            && page.over(control.left() + 1, control.top() + 1)
                            && control.right() <= overlay.width && control.bottom() <= overlay.height && !overlap(control, view),
                    "Control exceeds screen or overlaps recipe viewport: " + control + ", viewport=" + view);
            for (var other : fixed)
                require(control == other || !overlap(control, other), "Overlapping fixed controls: " + control + " / " + other);
        }
        var indices = visible(page);
        var cards = indices.stream().map(page::cardBounds).toList();
        require(!cards.isEmpty() && page.cards().size() <= SearchBudget.MAX_CANDIDATES, "Unbounded or empty recipe list");
        var first = cards.getFirst();
        require(cards.stream().allMatch(r -> r.left() == first.left() && r.right() == first.right()),
                "Expected a single aligned column: " + cards);
        for (int i = 0; i < indices.size(); i++) {
            var card = cards.get(i);
            var diagram = page.diagramBounds(indices.get(i));
            require(inside(card, view) && diagram != null && inside(diagram, card)
                            && diagram.width() >= 144 && diagram.height() >= 56,
                    "Clipped recipe: " + diagram + " in " + card + " / " + view);
            for (int j = 0; j < i; j++) require(!overlap(card, cards.get(j)), "Overlapping cards: " + card + " / " + cards.get(j));
        }
        if (cards.size() == 1) {
            var card = cards.getFirst();
            require(Math.abs(card.left() + card.right() - view.left() - view.right()) <= 1, "Single card not centered");
        }
    }

    private static boolean inside(ScreenRectangle inner, ScreenRectangle outer) {
        return outer.left() <= inner.left() && inner.right() <= outer.right()
                && outer.top() <= inner.top() && inner.bottom() <= outer.bottom();
    }

    private static AbstractWidget widget(CraftingPlanOverlay overlay, String name) throws ReflectiveOperationException {
        return (AbstractWidget) read(CraftingPlanOverlay.class, overlay, name);
    }

    static Object read(Class<?> type, Object owner, String name) throws ReflectiveOperationException {
        var field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }

    private static boolean overlap(ScreenRectangle a, ScreenRectangle b) {
        return a.left() < b.right() && b.left() < a.right() && a.top() < b.bottom() && b.top() < a.bottom();
    }
}
