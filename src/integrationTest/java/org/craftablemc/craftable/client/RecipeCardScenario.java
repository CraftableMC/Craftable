package org.craftablemc.craftable.client;

import static org.craftablemc.craftable.client.PlanningClientFixture.require;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexSorting;
import java.util.List;
import java.util.Objects;
import java.util.stream.IntStream;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.narration.ScreenNarrationCollector;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeType;
import org.craftablemc.craftable.Craftable;
import org.craftablemc.craftable.api.CraftingResultCode;
import org.craftablemc.craftable.client.RecipeCardPattern.Fuel;
import org.craftablemc.craftable.client.recipebook.ClientBrowsePlanner.StationStatus;
import org.craftablemc.craftable.client.recipebook.RecipeButtonVisualState;
import org.craftablemc.craftable.planner.PlanView;
import org.craftablemc.craftable.recipe.CraftingRecipes;
import org.craftablemc.craftable.recipe.VanillaBrewingRecipe;
import org.craftablemc.craftable.workstation.WorkstationCapability;
import org.joml.Matrix4f;
import org.lwjgl.glfw.GLFW;

/** 卡片从同步配方取图样。用同一组原料、组件和数量检查两种语言，避免按显示名推断配方身份。
 * Check both languages against the same synchronized recipes, components and counts. Names are not recipe identities. */
final class RecipeCardScenario {
    static void verify() {
        checkIngredients();
        checkNarration();
        checkGrids();
        checkCooking();
        checkProcessing();
        checkFuelPicker();
        checkRenderedSlots();
    }

    private static void checkIngredients() {
        var pick = candidate("golden_pickaxe", 3);
        var lines = narration(pick);
        require(lines.getFirst().contains(pick.output().getHoverName().getString())
                        && lines.stream().anyMatch(s -> s.contains(Items.CRAFTING_TABLE.getDescription().getString()))
                        && lines.stream().anyMatch(s -> s.contains(amount(3, Items.GOLD_INGOT)))
                        && lines.stream().anyMatch(s -> s.contains(amount(2, Items.STICK)))
                        && lines.stream().noneMatch(s -> s.contains("minecraft:") || s.contains("golden_pickaxe")),
                "Card lost output, workstation or input counts: " + lines);
        // 键盘焦点提示与旁白分开，材料清单留给旁白。
        // Keep the full ingredient list in narration rather than the keyboard focus hint.
        var rejected = new RecipeChoiceCard.Verdict(CraftingResultCode.MISSING_WORKSTATION, null);
        var concise = new RecipeChoiceCard(pick).tooltip(rejected);
        require((concise.contains(Component.translatable("reason.craftable.missing_workstation"))
                        || concise.contains(CraftingPlanOverlay.text("station_absent")))
                        && concise.stream().noneMatch(line -> line.getString().contains(amount(3, Items.GOLD_INGOT))),
                "Method hint lost a workstation restriction or repeated the whole input list: " + concise);
        require(RecipeChoiceCard.stationTooltip(WorkstationCapability.CRAFTING_2X2)
                        .equals(List.of(WorkstationIcon.forStation(WorkstationCapability.CRAFTING_2X2).name())),
                "A ready station should only name the method");
        // 背包已有中间物时整链可以成功，卡片仍须告诉玩家这一步被锁定。
        // The chain can use existing stock, but its success must not hide a locked recipe.
        var locked = new PlanView.Candidate(pick.recipe(), pick.output(), 3, CraftingResultCode.RECIPE_LOCKED);
        var skipped = new RecipeChoiceCard(locked).tooltip(new RecipeChoiceCard.Verdict(locked.rejection(), CraftingResultCode.CREATED));
        require(skipped.contains(Component.translatable("reason.craftable.recipe_locked"))
                        && skipped.contains(Component.translatable("screen.craftable.plan.chain_skips_recipe")),
                "A successful chain hid the recipe lock or claimed to run the locked step");
        // 相同做法只在另一个分支用过，不能据此把现货满足的路径也标成已采用。
        // An identical recipe in another branch cannot prove the route took this step instead of using stock.
        var stick = candidate("stick", 2);
        var card = new RecipeChoiceCard(stick);
        var made = new PlanView.Operation(stick.recipe(), "0.4", List.of(), stick.output(), List.of(), List.of());
        var plan = new PlanView(CraftingResultCode.CREATED, true, true, 1, List.of(), List.of(made),
                List.of(), List.of(), List.of(), List.of(), List.of());
        var feasible = new RecipeChoiceCard.Verdict(null, CraftingResultCode.CREATED);
        card.observe(plan, List.of("0.7"));
        require(card.tooltip(feasible).contains(CraftingPlanOverlay.text("chain_skips_recipe"))
                        && card.outputState(feasible, StationStatus.AVAILABLE) == RecipeButtonVisualState.UNKNOWN,
                "A different path made this stock-satisfied step look executed");
        card.observe(plan, List.of("0.4", "0.7"));
        require(card.tooltip(feasible).contains(CraftingPlanOverlay.text("chain_possible")),
                "A grouped node hid an operation on one of its selected paths");
        var unknown = new RecipeChoiceCard.Verdict(null, CraftingResultCode.SEARCH_BUDGET_EXCEEDED);
        var partial = new RecipeChoiceCard.Verdict(null, CraftingResultCode.PARTIAL_CREATED);
        var failed = new RecipeChoiceCard.Verdict(null, CraftingResultCode.MISSING_INGREDIENTS);
        require(card.outputState(unknown, StationStatus.AVAILABLE) == RecipeButtonVisualState.UNKNOWN
                        && card.outputState(feasible, StationStatus.UNKNOWN) == RecipeButtonVisualState.UNKNOWN
                        && card.outputState(feasible, StationStatus.AVAILABLE) == RecipeButtonVisualState.CRAFTABLE
                        && card.outputState(partial, StationStatus.AVAILABLE) == RecipeButtonVisualState.PARTIAL
                        && card.outputState(failed, StationStatus.AVAILABLE) == RecipeButtonVisualState.BLOCKED,
                "Single recipes must use the book verdicts, never the other-variant color");
        require(narration(candidate("turtle_helmet", 3)).stream().anyMatch(s -> s.contains(amount(5, Items.TURTLE_SCUTE))),
                "Single-material tooltip lost its input count");
        var chest = narration(candidate("chest", 3));
        require(chest.stream().filter(s -> s.contains("8 ×") && s.contains("…")).count() == 1,
                "Eight independent chest slots no longer share one alternatives row: " + chest);

        // 选项顺序不改变同一集合，改名或省略号后某一个选项不同则不能合并。
        // Reordering alternatives is harmless. Different components or a difference after the ellipsis must split groups.
        var named = new ItemStack(Items.GOLD_INGOT);
        named.set(DataComponents.CUSTOM_NAME, Component.literal("Distinct ingredient"));
        var inputs = List.of(Ingredient.of(Items.GOLD_INGOT), Ingredient.of(Items.GOLD_INGOT), Ingredient.of(named),
                Ingredient.of(Items.OAK_PLANKS, Items.BIRCH_PLANKS), Ingredient.of(Items.BIRCH_PLANKS, Items.OAK_PLANKS));
        var rows = RecipeChoiceCard.inputLines(inputs).stream().map(Component::getString).toList();
        var options = new ItemStack(Items.OAK_PLANKS).getHoverName().getString() + ", "
                + new ItemStack(Items.BIRCH_PLANKS).getHoverName().getString();
        require(rows.size() == 3 && rows.stream().anyMatch(s -> s.contains(amount(2, Items.GOLD_INGOT)))
                        && rows.stream().anyMatch(s -> s.contains(named.getHoverName().getString()))
                        && rows.stream().anyMatch(s -> s.contains(text("input_options", 2, Component.literal(options)))),
                "Card merged different components or counted alternatives as fixed input: " + rows);
        var a = Ingredient.of(Items.OAK_PLANKS, Items.BIRCH_PLANKS, Items.SPRUCE_PLANKS, Items.JUNGLE_PLANKS);
        var b = Ingredient.of(Items.OAK_PLANKS, Items.BIRCH_PLANKS, Items.SPRUCE_PLANKS, Items.ACACIA_PLANKS);
        require(RecipeChoiceCard.inputLines(List.of(a, b)).size() == 2, "Truncated alternatives merged different sets");
    }

    // 原版按类型和深度收集旁白。逐条提交同类型信息时，可能只剩最后一项材料。
    // Vanilla keys narration by type and depth. Separate updates could leave only the final ingredient.
    private static void checkNarration() {
        var pick = candidate("golden_pickaxe", 3);
        var page = new RecipeChoicePage(c -> { throw new AssertionError("Unexpected selection"); },
                java.util.Map.of(), () -> { throw new AssertionError("Unexpected reset"); });
        page.resize(320, 240);
        page.open();
        page.target(pick.output().getHoverName(), java.util.Set.of(pick.recipe()));
        page.show(new PlanView.Choices(List.of(pick), false));
        var collector = new ScreenNarrationCollector();
        collector.update(page::updateNarration);
        String row = collector.collectNarrationText(true);
        require(row.contains(text("selected")) && row.contains(amount(3, Items.GOLD_INGOT))
                        && row.contains(amount(2, Items.STICK)), "Incomplete recipe narration: " + row);
        page.keyPressed(GLFW.GLFW_KEY_END, 0, 0);
        page.keyPressed(GLFW.GLFW_KEY_LEFT, 0, 0);
        collector.update(page::updateNarration);
        String reset = collector.collectNarrationText(true);
        require(reset.contains(text("automatic")) && !reset.contains(amount(2, Items.STICK)),
                "Narration did not follow keyboard focus: " + reset);
    }

    // 同一帧并排画出配方书、普通成品和悬停成品，避免把物品动画、替代原料轮播误判为叠色。
    // Draw book, output and hovered output side by side in one frame so item animation and cycling inputs cannot skew comparisons.
    private static final int SCALE = 3, HEADER = 16, STEP = RecipeChoiceCard.MIN_HEIGHT + 2;
    private static final int BOOK = 160, HOVER = 220;

    private static void checkRenderedSlots() {
        var mc = Minecraft.getInstance();
        var projection = new Matrix4f(RenderSystem.getProjectionMatrix());
        var sorting = RenderSystem.getVertexSorting();
        var states = List.of(RecipeButtonVisualState.UNKNOWN, RecipeButtonVisualState.CRAFTABLE,
                RecipeButtonVisualState.PARTIAL, RecipeButtonVisualState.BLOCKED, RecipeButtonVisualState.UNKNOWN);
        var codes = new CraftingResultCode[] { null, CraftingResultCode.CREATED, CraftingResultCode.PARTIAL_CREATED,
                CraftingResultCode.MISSING_INGREDIENTS, null };
        int width = HOVER + RecipeChoiceCard.MIN_WIDTH, height = HEADER + STEP * states.size();
        var target = new TextureTarget(width * SCALE, height * SCALE, true, Minecraft.ON_OSX);
        try {
            target.bindWrite(true);
            RenderSystem.setProjectionMatrix(new Matrix4f().setOrtho(0, width, height, 0, 1000, 21000),
                    VertexSorting.ORTHOGRAPHIC_Z);
            var g = new GuiGraphics(mc, mc.renderBuffers().bufferSource());
            g.pose().translate(0, 0, -11000);
            g.fill(0, 0, width, height, 0xffc6c6c6);
            g.drawString(mc.font, "Output", 56, 6, 0xff404040, false);
            g.drawString(mc.font, "Recipe book", BOOK, 6, 0xff404040, false);
            g.drawString(mc.font, "Hovered output", HOVER + 40, 6, 0xff404040, false);
            // 在同一张卡上依次给出结论再清空，复现首次显示与重新计算。
            // Update and clear the verdict on one card to cover both initial display and recalculation.
            var oak = new RecipeChoiceCard(candidate("oak_planks", 2));
            for (int i = 0; i < states.size(); i++) {
                int top = HEADER + i * STEP;
                int mouseX = switch (i) {
                    case 1 -> 36; // 空格 / Empty slot
                    case 2 -> 18; // 原料 / Input
                    case 3 -> 56; // 间隙 / Gap
                    default -> -4;
                };
                var hover = row(g, top, oak, codes[i], mouseX, 19);
                if (i == 2) require(!hover.stack().isEmpty() && hover.lines().isEmpty(), "Ordinary input lost its native tooltip");
                else require(hover.equals(RecipeCardDiagram.Hover.EMPTY), "An empty cell or whitespace acquired a tooltip");
                states.get(i).drawButton(g, false, BOOK, top + 18, 25, 25);
                states.get(i).drawButton(g, true, BOOK + 32, top + 18, 25, 25);
                g.pose().pushPose();
                g.pose().translate(HOVER, 0, 0);
                // 指向图标以外、成品槽内最靠边的一点。/ Point outside the item, just inside the result slot's rim.
                var output = row(g, top, oak, codes[i], 91, 16);
                g.pose().popPose();
                require(ItemStack.matches(output.stack(), oak.candidate().output()) && (codes[i] != CraftingResultCode.PARTIAL_CREATED
                                || output.lines().contains(CraftingPlanOverlay.text("chain_partial"))),
                        "Output hover lost its actual stack or chain result");
            }
            g.flush();
            try (var pixels = Screenshot.takeScreenshot(target)) {
                var directory = mc.gameDirectory.toPath().resolve("screenshots");
                java.nio.file.Files.createDirectories(directory);
                pixels.writeToFile(directory.resolve("planning-smoke-recipe-slot-comparison.png"));
                compareSlots(pixels, states);
            } catch (java.io.IOException failure) {
                throw new AssertionError("Could not save recipe slot comparison", failure);
            }
            checkSpecialHovers(g, mc);
            g.flush();
        } finally {
            RenderSystem.setProjectionMatrix(projection, sorting);
            target.destroyBuffers();
            mc.getMainRenderTarget().bindWrite(true);
        }
    }

    private static void checkSpecialHovers(GuiGraphics g, Minecraft mc) {
        var nuggets = row(g, 0, new RecipeChoiceCard(candidate("iron_ingot_from_nuggets", 3)), null, 27, 28);
        require(nuggets.stack().is(Items.IRON_NUGGET) && nuggets.lines().isEmpty(), "3×3 center missed an iron nugget");
        var iron = candidate("iron_ingot_from_smelting_raw_iron", 1);
        var fuel = row(g, STEP, new RecipeChoiceCard(iron), null, 27, 46);
        var cost = pattern(iron, WorkstationCapability.FURNACE).cost();
        long frame = mc.level.getGameTime() / 30;
        require(ItemStack.matches(fuel.stack(), cost.fuel(frame)) && fuel.lines().containsAll(cost.fuelTooltip(frame))
                        && fuel.lines().contains(CraftingPlanOverlay.text("fuel_shortcut")),
                "Fuel hover uses a different sample from the slot");
        var sponge = new PlanView.Candidate(CraftingRecipes.DRY_SPONGE_WITH_WATER, new ItemStack(Items.SPONGE), 1, null);
        var water = row(g, 2 * STEP, new RecipeChoiceCard(sponge), null, 135, 28);
        require(water.stack().is(Items.WATER_BUCKET) && water.lines().equals(List.of(CraftingPlanOverlay.text("byproduct"))),
                "Water collection lost the bucket's native tooltip or its byproduct role");
    }

    private static void compareSlots(NativeImage pixels, List<RecipeButtonVisualState> states) {
        var box = RecipeChoiceCard.diagramBounds(rowBounds(HEADER));
        int x = box.left(), y = box.top(), left = x + 90, first = y + 15;
        var colors = new java.util.LinkedHashSet<Integer>();
        for (int i = 0; i < states.size(); i++) {
            int top = first + i * STEP;
            int sample = pixel(pixels, left + 2, top + 2);
            require(sample == pixel(pixels, BOOK + 12, top + 12) && sample == pixel(pixels, BOOK + 44, top + 12),
                    "Output and book backgrounds disagree for " + states.get(i));
            colors.add(sample);
            // 25 像素的按钮放入 26 像素的槽时只重复中央一列一行。连同透明角检查，防止按钮下仍有一层灰边。
            // Expanding 25 to 26 repeats only the center column and row. Check transparent corners for a second bevel.
            for (int dy = 0; dy < 26; dy++) for (int dx = 0; dx < 26; dx++) {
                int actual = pixel(pixels, left + dx, top + dy);
                if (i == states.size() - 1) require(actual == pixel(pixels, left + dx, first + dy),
                        "Recalculation changed the neutral output at " + dx + "," + dy);
                if (dx >= 5 && dx < 24 && dy >= 5 && dy < 23) continue; // 物品与数量 / Item and count
                int reference = pixel(pixels, BOOK + (dx < 13 ? dx : dx - 1), top + (dy < 13 ? dy : dy - 1));
                require(actual == reference, "Output lost its book bevel at " + dx + "," + dy + " for " + states.get(i));
            }
            require(pixel(pixels, left + 13, top + 13) == pixel(pixels, left + 13, first + 13),
                    "Book tint leaked onto the output item");
            // 字体渲染出的白色不一定是纯白。以同帧中性槽的数字笔画为准，逐点检查是否偏色或丢失。
            // Font rendering can yield off-white glyphs. Compare the actual count strokes against the neutral row.
            int strokes = 0;
            for (int v = 14; v < 22; v++) for (int u = 14; u < 22; u++) {
                int reference = pixel(pixels, left + u, first + v);
                if ((reference & 255) < 240 || (reference >>> 8 & 255) < 240 || (reference >>> 16 & 255) < 240) continue;
                strokes++;
                require(pixel(pixels, left + u, top + v) == reference,
                        "Book tint changed the count for " + states.get(i) + " at " + u + "," + v);
            }
            require(strokes > 0, "Neutral reference is missing its output count");
            checkHighlight(pixels, left, top, HOVER, 0, 26);
        }
        require(colors.size() == states.stream().distinct().count(), "Missing or indistinguishable book and slot colors");
        require(pixel(pixels, left, first + 13) != pixel(pixels, x + 27, y + 19)
                        && pixel(pixels, left + 25, first + 13) != pixel(pixels, x + 44, y + 19),
                "Input slot acquired the book button bevel");
        checkHighlight(pixels, x + 27, y + 10, 0, STEP, 18);
        checkHighlight(pixels, x + 9, y + 10, 0, 2 * STEP, 18);
        int unlit = pixel(pixels, x + 36, y + 19);
        require(pixel(pixels, x + 36, y + 37 + STEP) == unlit && pixel(pixels, x + 36, y + 19 + 2 * STEP) == unlit
                        && pixel(pixels, x + 18, y + 19 + STEP) == pixel(pixels, x + 18, y + 19),
                "Hover leaked onto a neighboring slot");
        Craftable.LOGGER.warn("RECIPE_SLOT_COLORS PASS states={} abgr={}", states, colors.stream().map(Integer::toHexString).toList());
    }

    // 每个 GUI 像素取中心点。白色半透明叠层只改变内区，边框和透明角不受影响。
    // Sample the center of every GUI pixel. Half-white covers only the interior and leaves the outline and corners intact.
    private static int pixel(NativeImage pixels, int x, int y) {
        return pixels.getPixelRGBA(x * SCALE + SCALE / 2, y * SCALE + SCALE / 2);
    }

    private static void checkHighlight(NativeImage pixels, int x, int y, int shiftX, int shiftY, int size) {
        for (int dy = 0; dy < size; dy++) for (int dx = 0; dx < size; dx++) {
            int base = pixel(pixels, x + dx, y + dy);
            int lit = pixel(pixels, x + dx + shiftX, y + dy + shiftY);
            if (dx == 0 || dy == 0 || dx == size - 1 || dy == size - 1) {
                require(base == lit, "Slot hover changed the rim at " + dx + "," + dy);
            } else for (int shift = 0; shift < 24; shift += 8) {
                int expected = ((base >>> shift & 255) + 255) / 2;
                if (Math.abs((lit >>> shift & 255) - expected) > 1)
                    throw new AssertionError("Wrong " + size + " slot hover at " + dx + "," + dy + " base="
                            + Integer.toHexString(base) + " lit=" + Integer.toHexString(lit));
            }
        }
    }

    private static ScreenRectangle rowBounds(int top) {
        return new ScreenRectangle(0, top, RecipeChoiceCard.MIN_WIDTH, RecipeChoiceCard.MIN_HEIGHT);
    }

    private static RecipeCardDiagram.Hover row(GuiGraphics g, int top, RecipeChoiceCard card, CraftingResultCode chain,
            int mouseX, int mouseY) {
        var box = rowBounds(top);
        var area = RecipeChoiceCard.diagramBounds(box);
        return card.draw(g, box, area.left() + mouseX, area.top() + mouseY, false, false, false,
                new RecipeChoiceCard.Verdict(null, chain));
    }

    private static void checkGrids() {
        var stick = pattern(candidate("stick", 2), WorkstationCapability.CRAFTING_2X2);
        require(!stick.shapeless() && stick.gridSize() == 2
                        && stick.ingredient(0, 0).test(new ItemStack(Items.OAK_PLANKS))
                        && stick.ingredient(0, 1).test(new ItemStack(Items.OAK_PLANKS))
                        && stick.ingredient(1, 0).isEmpty() && stick.ingredient(1, 1).isEmpty(),
                "Stick recipe lost its vertical 2x2 pattern");
        var chest = pattern(candidate("chest", 3), WorkstationCapability.CRAFTING_3X3);
        require(chest.ingredient(1, 1).isEmpty() && chest.ingredient(2, 2).test(new ItemStack(Items.BIRCH_PLANKS)),
                "Chest pattern filled its central gap");
        var alternatives = chest.ingredient(0, 0).getItems();
        for (var stack : alternatives)
            require(IntStream.range(0, alternatives.length).anyMatch(frame -> ItemStack.matches(stack, chest.input(0, 0, frame))),
                    "Rotation omitted a real plank option " + stack);
        var block = candidate("iron_ingot_from_iron_block", 2);
        require(pattern(block, WorkstationCapability.CRAFTING_2X2).shapeless() && block.output().getCount() == 9,
                "Unpacking an iron block lost its shapeless flag or output count");
        var unknown = new PlanView.Candidate(ResourceLocation.withDefaultNamespace("missing_card_fixture"), block.output(), 2, null);
        require(RecipeCardPattern.forCandidate(unknown) == null && narration(unknown).contains(text("candidate_layout_unavailable")),
                "Unknown recipe acquired a fabricated crafting grid");
        require(RecipeCardPattern.of(Minecraft.getInstance().level.getRecipeManager().byKey(block.recipe()).orElseThrow().value(), 4) == null,
                "Unsupported grid size was silently reduced to a crafting table");
    }

    private static void checkCooking() {
        var smelt = pattern(candidate("iron_ingot_from_smelting_raw_iron", 1), WorkstationCapability.FURNACE);
        var blast = pattern(candidate("iron_ingot_from_blasting_raw_iron", 1), WorkstationCapability.BLAST_FURNACE);
        var smoke = pattern(candidate("cooked_beef_from_smoking", 1), WorkstationCapability.SMOKER);
        var campfire = pattern(candidate("cooked_beef_from_campfire_cooking", 1), WorkstationCapability.CAMPFIRE);
        require(smelt.input(0, 0, 0).is(Items.RAW_IRON) && blast.input(0, 0, 0).is(Items.RAW_IRON)
                        && smelt.cooking().ticks() == 200 && blast.cooking().ticks() == 100,
                "Two raw iron routes lost their distinct processing times");
        require(smoke.input(0, 0, 0).is(Items.BEEF) && campfire.input(0, 0, 0).is(Items.BEEF)
                        && campfire.fuel(0) == Fuel.NONE && List.of(smelt, blast, smoke).stream().allMatch(p -> p.fuel(0) == Fuel.HEAT),
                "Campfire and furnace routes disagree with actual fuel requirements");
        require(campfire.cost().fuel(0).isEmpty() && campfire.cost().fuelTooltip(0).isEmpty()
                        && campfire.cost().duration().equals("30s"), "A campfire needs time but no extra fuel");
        checkBurn(smelt.cost(), RecipeType.SMELTING, 1);
        checkBurn(blast.cost(), RecipeType.BLASTING, 2);
        checkBurn(smoke.cost(), RecipeType.SMOKING, 2);

        // 熔岩桶同时供热和接水。若还画一个燃料要求，玩家会多准备一份燃料。
        // A lava bucket supplies both heat and the container. A second fuel requirement would overstate the cost.
        var dry = candidate(CraftingRecipes.DRY_SPONGE.getPath(), 1);
        var plain = pattern(dry, WorkstationCapability.FURNACE);
        var water = pattern(new PlanView.Candidate(CraftingRecipes.DRY_SPONGE_WITH_WATER, dry.output(), 1, null),
                WorkstationCapability.FURNACE);
        require(!plain.collectsWater() && plain.byproduct().isEmpty() && water.collectsWater()
                        && water.byproduct().is(Items.WATER_BUCKET) && water.input(0, 0, 0).is(Items.WET_SPONGE),
                "Drying with and without collection lost distinct products");
        require(IntStream.range(0, 2).anyMatch(i -> water.input(1, 0, i).is(Items.LAVA_BUCKET) && water.fuel(i) == Fuel.LAVA_BUCKET)
                        && IntStream.range(0, 2).anyMatch(i -> water.input(1, 0, i).is(Items.BUCKET) && water.fuel(i) == Fuel.HEAT),
                "Sponge water collection lost one of its two payment methods");
        var empty = CraftingPlanOverlay.text("cost_return", new ItemStack(Items.BUCKET).getHoverName());
        int lava = frameFor(plain.cost(), Items.LAVA_BUCKET);
        require(plain.cost().fuelTooltip(lava).contains(empty), "Ordinary lava fuel lost its empty bucket");
        for (int frame = 0; frame < 32; frame++) {
            boolean dual = water.fuel(frame) == Fuel.LAVA_BUCKET;
            var fuel = water.cost().fuel(frame);
            var lines = water.cost().fuelTooltip(frame);
            require(!fuel.isEmpty() && fuel.is(Items.LAVA_BUCKET) == dual && (!dual || fuel.getCount() == 1)
                            && !lines.contains(empty) && lines.contains(CraftingPlanOverlay.text(
                                    dual ? "cost_collect_lava" : "cost_collect_bucket")),
                    "Water collection duplicated a bucket or mismatched the fuel tooltip at frame " + frame);
        }
    }

    // 续租时只能撤回关于等待时间的承诺，原料、炉型和单次计量不变。
    // Lease renewal can withdraw the wait estimate but not the recipe's base time or station-specific burn values.
    static void checkIronCost(Boolean compression) {
        var cost = pattern(candidate("iron_ingot_from_smelting_raw_iron", 1), WorkstationCapability.FURNACE).cost();
        String key = compression == null ? "cost_time_unknown" : compression ? "cost_instant" : "cost_timed";
        require(cost.duration().equals("10s") && Objects.equals(cost.compression(), compression)
                        && cost.label().equals(Boolean.TRUE.equals(compression) ? text("cost_now") : "10s")
                        && cost.timeTooltip().equals(List.of(CraftingPlanOverlay.text(key, "10")))
                        && cost.fuel(frameFor(cost, Items.STICK)).getCount() == 2,
                "Base time or sample fuel depended on the lease, or wait state was wrong: " + cost.timeTooltip());
    }

    // 用原版实时值交叉验证冻结的炉型计量，尤其防止高炉和烟熏炉二次减半。
    // Compare against native burn times so a second halving for blasting or smoking is observable.
    private static void checkBurn(RecipeProcessingCost cost, RecipeType<?> type, int divisor) {
        int ticks = 200 / divisor;
        require(cost.duration().equals((ticks / 20) + "s"), "Wrong single-step time for " + type);
        require(IntStream.range(0, 32).mapToObj(cost::fuel).anyMatch(stack ->
                        !stack.is(Items.COAL) && !stack.is(Items.STICK) && !stack.is(Items.LAVA_BUCKET)
                                && stack.getBurnTime(type) > 0),
                "Rotation never reached a catalog fuel beyond the common examples for " + type);
        for (var item : List.of(Items.COAL, Items.STICK)) {
            int frame = frameFor(cost, item);
            int burn = new ItemStack(item).getBurnTime(type) / divisor;
            var lines = cost.fuelTooltip(frame);
            require(cost.fuel(frame).getCount() == Math.ceilDiv(ticks, burn)
                            && lines.equals(List.of(item == Items.COAL ? CraftingPlanOverlay.text("cost_yield", 8)
                                    : CraftingPlanOverlay.text("cost_units", 2)))
                            && lines.stream().noneMatch(line -> line.getString().contains("screen.craftable.")),
                    "Fuel, amount and tooltip disagree for " + type + " / " + item + ": " + lines);
        }
    }

    private static int frameFor(RecipeProcessingCost cost, Item item) {
        return IntStream.range(0, 32).filter(i -> cost.fuel(i).is(item)).findFirst()
                .orElseThrow(() -> new AssertionError("Missing example " + item + " for " + cost.pattern().station()));
    }

    private static void checkProcessing() {
        var slab = candidate("cobblestone_slab_from_cobblestone_stonecutting", 1);
        require(pattern(slab, WorkstationCapability.STONECUTTER).input(0, 0, 0).is(Items.COBBLESTONE)
                        && slab.output().is(Items.COBBLESTONE_SLAB) && slab.output().getCount() == 2,
                "Stonecutting card lost its actual yield");
        var smith = pattern(candidate("netherite_sword_smithing", 1), WorkstationCapability.SMITHING_TABLE);
        require(smith.input(0, 0, 0).is(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE)
                        && smith.input(1, 0, 0).is(Items.DIAMOND_SWORD) && smith.input(2, 0, 0).is(Items.NETHERITE_INGOT)
                        && smith.cost() == null,
                "Smithing pattern lost the template, base or upgrade order");
        var recipe = VanillaBrewingRecipe.byId(ResourceLocation.fromNamespaceAndPath(Craftable.MOD_ID, "brewing/potion/water/nether_wart"));
        var potion = new PlanView.Candidate(recipe.id(), recipe.value().getResultItem(Minecraft.getInstance().level.registryAccess()), 1, null);
        var brew = pattern(potion, WorkstationCapability.BREWING_STAND);
        require(ItemStack.matches(brew.input(0, 0, 0), PotionContents.createItemStack(Items.POTION, Potions.WATER))
                        && brew.input(1, 0, 0).is(Items.NETHER_WART) && brew.fuel(0) == Fuel.BLAZE_POWDER
                        && ItemStack.matches(potion.output(), PotionContents.createItemStack(Items.POTION, Potions.AWKWARD)),
                "Brewing card lost bottle components, reagent, fuel or result");
        require(brew.cost().fuel(0).is(Items.BLAZE_POWDER) && brew.cost().duration().equals("20s")
                        && brew.cost().fuelTooltip(0).contains(CraftingPlanOverlay.text("cost_brew", 20)),
                "Brewing charged a whole blaze powder per batch or showed the wrong time");
        var lingering = VanillaBrewingRecipe.byId(ResourceLocation.fromNamespaceAndPath(Craftable.MOD_ID,
                "brewing/splash_potion/healing/dragon_breath"));
        var potionOutput = lingering.value().getResultItem(Minecraft.getInstance().level.registryAccess());
        var dragon = pattern(new PlanView.Candidate(lingering.id(), potionOutput, 1, null), WorkstationCapability.BREWING_STAND);
        require(dragon.byproduct().is(Items.GLASS_BOTTLE) && !dragon.collectsWater(), "Missing dragon's breath bottle return");
    }

    // 此处只核对燃料选择和配方选择的边界。真实扣料另由游戏中的请求和确认覆盖。
    // Exercise the boundary between selecting a fuel and a recipe. Live requests cover actual debits.
    private static void checkFuelPicker() {
        var smelt = candidate("iron_ingot_from_smelting_raw_iron", 1);
        var blast = candidate("iron_ingot_from_blasting_raw_iron", 1);
        var choices = new PlanView.Choices(List.of(smelt, blast), false);
        var fuels = new java.util.HashMap<ResourceLocation, ResourceLocation>();
        var page = new RecipeChoicePage(c -> { throw new AssertionError("Fuel slot also selected its row"); },
                java.util.Map.of(), () -> { throw new AssertionError("Fuel reset touched recipe choices"); });
        page.fuelActions(fuels::get, (candidate, item) -> {
            if (item == null) fuels.remove(candidate.recipe());
            else fuels.put(candidate.recipe(), item);
            return true;
        });
        page.resize(320, 240);
        page.open();
        page.fuelBatches(3, true);
        page.target(smelt.output().getHoverName(), java.util.Set.of(smelt.recipe()));
        page.show(choices);
        var slot = page.fuelBounds(RecipeChoiceChecks.ids(page).indexOf(blast.recipe()));
        page.onClick(slot.left() + 1, slot.top() + 1, 0);
        var picker = page.fuelPicker();
        require(picker != null && picker.recipe().equals(blast.recipe()) && picker.nextBounds() != null,
                "Unselected fuel slot lost its own station, or fuel paging is unavailable");
        page.keyPressed(GLFW.GLFW_KEY_END, 0, 0);
        var focused = picker.narration();
        // 同一目标的续租不替换键盘下的选项，取消后下一轮候选也不能重新打开燃料层。
        // Keep focus through renewal. After cancel, a late candidate refresh must not reopen the picker.
        page.invalidate();
        page.target(smelt.output().getHoverName(), java.util.Set.of(smelt.recipe()));
        page.show(choices);
        require(page.fuelPicker() == picker && picker.narration().equals(focused),
                "Renewal replaced the focused option for the same candidate");
        page.resize(320, 190);
        require(picker.nextBounds() == null && picker.narration().equals(focused)
                        && picker.bounds(null) != null && focused.stream().noneMatch(c -> c.getString().contains("screen.craftable.")),
                "Narrow fuel page lost the item under keyboard focus, Auto or the method hint");
        require(page.backFromFuel() && page.fuelPicker() == null && page.selected(smelt.recipe()) && fuels.isEmpty(),
                "Browsing another station changed the selected method or fuel");
        page.show(choices);
        require(page.fuelPicker() == null && page.hasCandidate(smelt.recipe()) && page.hasCandidate(blast.recipe()),
                "Returning from fuel lost the choices or a late refresh reopened it");

        page.open();
        page.target(smelt.output().getHoverName(), java.util.Set.of(smelt.recipe()));
        page.requestFuel(blast.recipe());
        require(page.backFromFuel(), "Could not cancel a pending shortcut");
        page.show(choices);
        require(page.fuelPicker() == null && fuels.isEmpty(), "Late candidates reopened a cancelled shortcut");
        page.open();
        page.target(smelt.output().getHoverName(), java.util.Set.of(smelt.recipe()));
        page.requestFuel(smelt.recipe());
        require(page.fuelPicker() == null, "Graph shortcut reused an earlier projection");
        page.fuelBatches(3, true);
        page.show(choices);
        picker = page.fuelPicker();
        require(picker != null && picker.recipe().equals(smelt.recipe()), "The graph shortcut did not reach smelting");
        while (picker.bounds(Items.STICK) == null && picker.nextBounds() != null) page.keyPressed(GLFW.GLFW_KEY_PAGE_DOWN, 0, 0);
        slot = picker.bounds(Items.STICK);
        require(slot != null, "A valid but missing fuel was hidden");
        page.onClick(slot.left() + 1, slot.top() + 1, 0);
        var stick = ResourceLocation.withDefaultNamespace("stick");
        require(page.fuelPicker() == null && fuels.equals(java.util.Map.of(smelt.recipe(), stick)), "Fuel applied to the wrong recipe");
        page.target(smelt.output().getHoverName(), java.util.Set.of(smelt.recipe()));
        var cost = page.cards().getFirst().pattern().cost();
        require(IntStream.range(0, 32).allMatch(i -> cost.fuel(i).is(Items.STICK) && cost.fuel(i).getCount() == 2),
                "The pinned fuel still rotated or lost the single-run quantity");
        page.keyPressed(GLFW.GLFW_KEY_F, 0, 0);
        require(page.fuelPicker() != null && page.fuelPicker().narration().contains(CraftingPlanOverlay.text("fuel_estimate", 3, 6L)),
                "F did not focus the pinned fuel or its batch estimate");
        page.keyPressed(GLFW.GLFW_KEY_HOME, 0, 0);
        page.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0);
        require(fuels.isEmpty() && page.fuelPicker() == null, "Auto did not release only the fuel pin");
        page.requestFuel(smelt.recipe());
        page.invalidate();
        page.show(new PlanView.Choices(List.of(blast), false));
        require(page.fuelPicker() == null && !page.hasCandidate(smelt.recipe()) && fuels.isEmpty(),
                "A removed candidate remained editable after refresh");

        var sponge = new RecipeChoiceCard(new PlanView.Candidate(CraftingRecipes.DRY_SPONGE_WITH_WATER,
                new ItemStack(Items.SPONGE), 1, null));
        sponge.selectFuel(ResourceLocation.withDefaultNamespace("lava_bucket"));
        require(IntStream.range(0, 2).allMatch(i -> sponge.pattern().fuel(i) == Fuel.LAVA_BUCKET
                        && sponge.pattern().cost().fuel(i).is(Items.LAVA_BUCKET)),
                "Pinned lava showed an extra bucket or another fuel");
        sponge.selectFuel(stick);
        require(IntStream.range(0, 2).allMatch(i -> sponge.pattern().input(1, 0, i).is(Items.BUCKET)
                        && sponge.pattern().cost().fuel(i).is(Items.STICK)),
                "Water collection stopped showing the empty bucket");
        var brew = VanillaBrewingRecipe.recipes().getFirst();
        var potion = new PlanView.Candidate(brew.id(), brew.value().getResultItem(Minecraft.getInstance().level.registryAccess()), 1, null);
        page.open();
        page.show(new PlanView.Choices(List.of(potion), false));
        slot = page.fuelBounds(0);
        page.onClick(slot.left() + 1, slot.top() + 1, 0);
        page.keyPressed(GLFW.GLFW_KEY_F, 0, 0);
        require(page.fuelPicker() == null, "A brewing stand offered alternative fuel");
    }

    private static RecipeCardPattern pattern(PlanView.Candidate candidate, WorkstationCapability station) {
        var card = new RecipeChoiceCard(candidate);
        require(card.station() == station && card.pattern() != null, "Missing or misclassified recipe " + candidate.recipe());
        return card.pattern();
    }

    static PlanView.Candidate candidate(String path, int grid) {
        var level = Minecraft.getInstance().level;
        var holder = level.getRecipeManager().byKey(ResourceLocation.withDefaultNamespace(path)).orElseThrow();
        return new PlanView.Candidate(holder.id(), holder.value().getResultItem(level.registryAccess()), grid, null);
    }

    private static List<String> narration(PlanView.Candidate candidate) {
        var rows = new RecipeChoiceCard(candidate).narration(new RecipeChoiceCard.Verdict(candidate.rejection(), null))
                .stream().map(Component::getString).toList();
        require(rows.stream().noneMatch(s -> s.contains("\n") || s.contains("screen.craftable.")),
                "Card rendered an embedded newline or an untranslated key: " + rows);
        return rows;
    }

    private static String amount(int count, Item item) { return text("item_count", count, new ItemStack(item).getHoverName()); }
    private static String text(String key, Object... args) { return Component.translatable("screen.craftable.plan." + key, args).getString(); }
}
