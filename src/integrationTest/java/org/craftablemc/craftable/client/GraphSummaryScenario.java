package org.craftablemc.craftable.client;

import static org.craftablemc.craftable.client.CraftingPlanOverlay.text;
import static org.craftablemc.craftable.client.PlanningClientFixture.field;
import static org.craftablemc.craftable.client.PlanningClientFixture.require;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexSorting;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipPositioner;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.craftablemc.craftable.api.CraftingResultCode;
import org.craftablemc.craftable.client.recipebook.ClientBrowsePlanner;
import org.craftablemc.craftable.config.DirectPreparationPolicy;
import org.craftablemc.craftable.execution.CraftingService;
import org.craftablemc.craftable.execution.MainInventoryInsertion;
import org.craftablemc.craftable.network.CraftingDetailPayloads;
import org.craftablemc.craftable.planner.CraftRequest;
import org.craftablemc.craftable.planner.CraftSearch;
import org.craftablemc.craftable.planner.PlanView;
import org.craftablemc.craftable.planner.ResourceLedger;
import org.craftablemc.craftable.planner.SearchBudget;
import org.craftablemc.craftable.planner.SearchResult;
import org.craftablemc.craftable.recipe.PlanningInput;
import org.joml.Matrix4f;

/** 同一份配方换背包容量，只有丢出清单能变化，不应改变消耗或余料合计。
 * Change capacity under the same plan. Only the drop list should change, never net usage or surplus. */
final class GraphSummaryScenario {
    static void verify(Minecraft mc) throws Exception {
        var catalog = (PlanningInput.Catalog) RecipeChoiceChecks.read(ClientBrowsePlanner.class, null, "CATALOG");
        var input = catalog.bind(true, false, Set.of(), DirectPreparationPolicy.DEFAULT);
        var request = CraftRequest.one(ResourceLocation.withDefaultNamespace("diamond_helmet"));
        var block = new ItemStack(Items.DIAMOND_BLOCK);
        var result = new CraftSearch(input, request, List.of(new ResourceLedger.Source("chest", 0, block)),
                new SearchBudget(1_000_000_000L), SearchBudget.DEFAULT_MAX_STEPS, ignored -> null).run();
        var plan = result.plan().orElseThrow();
        var view = PlanView.from(input, request, result, List.of(), List.of(block));

        // 使用独立界面，避免替换真实审阅中的草稿或授权。 / Keep the live draft and its grant untouched.
        var screen = review(mc, request.recipe());
        project(screen, view);
        screen.init(mc, mc.screen.width, mc.screen.height);
        String used = count(1, Items.DIAMOND_BLOCK), left = count(4, Items.DIAMOND);
        String summary = line(screen);
        require(summary.contains(used) && summary.contains(left) && !summary.contains(text("overflow").getString()),
                "Helmet must leave four of the nine unpacked diamonds: " + summary);
        capture(mc, screen, "helmet", false);

        // 等待时保留旧图；超限时即使有解释图也没有最终清单，不能把未知显示成零消耗。
        // A pending request keeps the old graph. A bounded failure can explain a route but cannot quote zero cost.
        project(screen, null);
        require(capture(mc, screen, "pending", true).isEmpty(), "Pending preview still offered the old bill");
        project(screen, PlanView.from(input, request, SearchResult.blocked(CraftingResultCode.SEARCH_BUDGET_EXCEEDED),
                List.of(), List.of(block)));
        screen.init(mc, mc.screen.width, mc.screen.height);
        require(line(screen).isEmpty() && capture(mc, screen, "limited", true).isEmpty(),
                "Budget exhaustion was shown as an empty bill");

        var slots = new ArrayList<>(Collections.nCopies(36, new ItemStack(Items.STONE, 64)));
        slots.set(0, ItemStack.EMPTY);
        slots.set(1, new ItemStack(Items.DIAMOND, 62));
        var delivery = MainInventoryInsertion.simulate(slots, 64, plan, Set.of(), Set.of("chest"), true);
        require(delivery.failure() == null && delivery.drops().size() == 1 && delivery.drops().getFirst().getCount() == 2,
                "Overflow fixture did not fit the helmet and two spare diamonds");
        var overflow = PlanView.from(input, request, result, delivery.drops(), List.of(block));
        project(screen, overflow);
        screen.init(mc, mc.screen.width, mc.screen.height);
        var tooltip = capture(mc, screen, "overflow", true);
        require(line(screen).contains(text("overflow").getString()) && tooltip.contains(used) && tooltip.contains(left)
                        && tooltip.contains(count(2, Items.DIAMOND)) && tooltip.contains(text("drop_warning").getString()),
                "Drop subset was lost or counted twice: " + tooltip);

        // 仅放大展示清单，不改变真实计划。 / Stress only the review list, without altering any live plan.
        var longList = new ArrayList<ItemStack>();
        for (int i = 1; i <= 24; i++) longList.add(new ItemStack(Items.DIAMOND_BLOCK, i));
        project(screen, new PlanView(view.code(), view.workbench(), true, 1, view.nodes(), view.operations(),
                longList, view.primary(), view.surplus(), overflow.drops(), List.of()));
        screen.init(mc, 320, 240);
        require(mc.font.width(line(screen)) <= 320 - 52 && line(screen).contains("…")
                        && line(screen).contains(text("surplus_summary", "").getString())
                        && line(screen).contains(text("overflow").getString()),
                "Narrow summary hid surplus or overflow: " + line(screen));
        for (int i = 0; i < 40; i++) screen.mouseScrolled(20, screen.height - 44, 0, -1);
        var tail = capture(mc, screen, "narrow", true);
        require(tail.contains(count(24, Items.DIAMOND_BLOCK)) && tail.contains(left)
                        && tail.replace(" ", "").contains(text("drop_warning").getString().replace(" ", "")),
                "Last materials or drop warning unreachable in long tooltip: " + tail);

        project(screen, PlanView.from(input, request,
                new CraftSearch(input, request, List.of(new ResourceLedger.Source("chest", 0, new ItemStack(Items.DIAMOND, 5))),
                        new SearchBudget(1_000_000_000L), SearchBudget.DEFAULT_MAX_STEPS, ignored -> null).run(),
                List.of(), List.of(new ItemStack(Items.DIAMOND, 5))));
        screen.init(mc, 320, 240);
        require(line(screen).contains(count(5, Items.DIAMOND)) && !line(screen).contains(text("surplus_summary", "").getString())
                        && !line(screen).contains(text("overflow").getString()), "Old surplus survived a route change");
        WorkstationStripScenario.verify(mc, screen);
        GraphFocusScenario.verify(mc, input);
    }

    /** 隔离画面中的清单和链图使用同一份只读投影，空草稿模拟换代等待。
     * Keep the isolated graph and bill on one read-only projection. A null draft simulates a pending change. */
    static void project(CraftingPlanOverlay screen, PlanView view) throws ReflectiveOperationException {
        var draft = CraftingPlanOverlay.class.getDeclaredField("draft");
        draft.setAccessible(true);
        draft.set(screen, view == null ? null : new CraftingService.Draft(CraftingDetailPayloads.NO_TOKEN, view,
                new PlanView.Choices(List.of(), false), false));
        if (view == null) return;
        var projection = CraftingPlanOverlay.class.getDeclaredField("displayedView");
        projection.setAccessible(true);
        projection.set(screen, view);
    }

    static CraftingPlanOverlay review(Minecraft mc, ResourceLocation recipe) throws Exception {
        var constructor = CraftingPlanOverlay.class.getDeclaredConstructor(Screen.class, ResourceLocation.class,
                boolean.class, List.class);
        constructor.setAccessible(true);
        return constructor.newInstance(mc.screen, recipe, false, List.of());
    }

    static void verifyPartial(CraftingPlanOverlay screen) throws Exception {
        String summary = line(screen);
        require(summary.contains(count(1, Items.OAK_LOG)) && summary.contains(count(2, Items.OAK_PLANKS))
                        && !summary.contains(Items.STICK.getDescription().getString())
                        && !summary.contains(Items.DIAMOND.getDescription().getString()),
                "Partial summary charged missing ingredients or classified prepared sticks as spare: " + summary);
    }

    static String line(CraftingPlanOverlay screen) throws Exception {
        return (String) field(screen, "costSummary");
    }

    private static String count(int count, Item item) {
        return text("item_count", count, item.getDescription()).getString();
    }

    private static String capture(Minecraft mc, CraftingPlanOverlay screen, String name, boolean hover) throws Exception {
        return capture(mc, screen, "graph-summary-" + name, hover ? 20 : -1, screen.height - 44);
    }

    static String capture(Minecraft mc, CraftingPlanOverlay screen, String name, int mouseX, int mouseY) throws Exception {
        var window = mc.getWindow();
        var projection = new Matrix4f(RenderSystem.getProjectionMatrix());
        var sorting = RenderSystem.getVertexSorting();
        var target = new TextureTarget(window.getWidth(), window.getHeight(), true, Minecraft.ON_OSX);
        var tooltip = new StringBuilder();
        try {
            target.bindWrite(true);
            RenderSystem.setProjectionMatrix(new Matrix4f().setOrtho(0, window.getGuiScaledWidth(),
                    window.getGuiScaledHeight(), 0, 1000, 21000), VertexSorting.ORTHOGRAPHIC_Z);
            var graphics = new GuiGraphics(mc, mc.renderBuffers().bufferSource()) {
                @Override public void renderTooltip(Font font, Component line, int x, int y) {
                    tooltip.append(line.getString());
                    super.renderTooltip(font, line, x, y);
                }

                @Override public void renderTooltip(Font font, List<FormattedCharSequence> lines,
                        ClientTooltipPositioner positioner, int x, int y) {
                    for (var line : lines) line.accept((index, style, codePoint) -> {
                        tooltip.appendCodePoint(codePoint);
                        return true;
                    });
                    super.renderTooltip(font, lines, positioner, x, y);
                }
            };
            graphics.pose().translate(0, 0, -11000);
            graphics.fill(0, 0, window.getGuiScaledWidth(), window.getGuiScaledHeight(), 0xff202020);
            screen.render(graphics, mouseX, mouseY, 0);
            graphics.flush();
            var directory = mc.gameDirectory.toPath().resolve("screenshots");
            java.nio.file.Files.createDirectories(directory);
            try (var pixels = Screenshot.takeScreenshot(target)) {
                pixels.writeToFile(directory.resolve(name + ".png"));
            }
            return tooltip.toString();
        } finally {
            RenderSystem.setProjectionMatrix(projection, sorting);
            target.destroyBuffers();
            mc.getMainRenderTarget().bindWrite(true);
        }
    }
}
