package org.craftablemc.craftable.client.recipebook;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntFunction;
import javax.annotation.Nullable;
import net.minecraft.client.gui.screens.recipebook.RecipeButton;
import net.minecraft.client.gui.screens.recipebook.RecipeCollection;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.craftablemc.craftable.api.CraftingResultCode;
import org.craftablemc.craftable.api.CraftingStatus;
import org.craftablemc.craftable.client.recipebook.ClientRecipeStatusStore.Lifecycle;
import org.craftablemc.craftable.client.recipebook.RecipeButtonPresentation.Badge;

/**
 * 中文：只在物品与组件完全相同的输出组内选择较优路线；不同输出保持原版当前展示选择。
 * 产量不同可视为路线差异，但按钮动画不能暗中切换船等物品的材质，显示结论不构成执行授权。
 * English: Choose a better route only among outputs with the same item and components; different outputs keep vanilla's displayed choice.
 * Yield differences may be route alternatives, but animation cannot switch materials such as boats, and display verdicts grant no authority.
 */
public final class RecipeButtonTargetResolver {
    private RecipeButtonTargetResolver() {}

    static List<RecipeHolder<?>> candidates(RecipeButton button) {
        return candidates(button.getCollection());
    }

    private static List<RecipeHolder<?>> candidates(RecipeCollection collection) {
        if (collection instanceof RecipeBookEntry) return collection.getRecipes();
        List<RecipeHolder<?>> candidates = new ArrayList<>();
        candidates.addAll(collection.getDisplayRecipes(true));
        candidates.addAll(collection.getDisplayRecipes(false));
        if (candidates.isEmpty()) {
            candidates.addAll(RecipeBookProjection.candidates(collection));
        }
        return List.copyOf(candidates);
    }

    // 一次只看一种精确成品的路线。完整成功可以提前定论，否定必须等齐。
    // One pass over one exact product. Success is decisive, failure needs every alternative.
    record Choice(int index, RecipeButtonVisualState visual, Badge badge, @Nullable CraftingResultCode reason,
                  @Nullable ResourceLocation unchecked) {}

    static Choice choose(int size, IntFunction<ResourceLocation> routes) {
        if (size == 0) throw new IllegalArgumentException("Empty product");
        int best = 0, bestRank = -1;
        var tint = RecipeButtonVisualState.UNKNOWN;
        CraftingResultCode reason = null;
        ResourceLocation unchecked = null;
        boolean refreshing = false, limited = false;
        for (int i = 0; i < size; i++) {
            var id = routes.apply(i);
            var state = ClientRecipeStatusStore.buttonState(id);
            var display = state.display();
            if (state.lifecycle() == Lifecycle.PENDING) refreshing = true;
            if (state.limited()) {
                limited = true;
                continue;
            }
            if (display == null) {
                if (unchecked == null) unchecked = id;
                continue;
            }
            boolean current = state.lifecycle() == Lifecycle.KNOWN;
            if (current && state.craftable())
                return new Choice(i, RecipeButtonVisualState.CRAFTABLE, Badge.CRAFTABLE, display.code(), null);
            // 刷新时保留原来有用的路线和颜色，但不把旧原因带到新一轮。
            // Keep a useful route and tint through refresh, never its old explanation.
            int rank = switch (display.status()) {
                case CRAFTABLE -> 3;
                case PARTIAL -> 2;
                case BLOCKED -> display.code() == CraftingResultCode.NO_OUTPUT_SPACE ? 1 : 0;
            };
            if (rank > bestRank) {
                best = i;
                bestRank = rank;
                tint = RecipeButtonVisualState.from(display.status(), true, false);
                reason = display.code();
            }
        }
        if (refreshing) {
            if ((unchecked != null || limited) && tint != RecipeButtonVisualState.CRAFTABLE) tint = RecipeButtonVisualState.UNKNOWN;
            return new Choice(best, tint, Badge.CHECKING, null, null);
        }
        if (unchecked != null || limited) return new Choice(best, RecipeButtonVisualState.UNKNOWN, Badge.UNKNOWN,
                limited ? CraftingResultCode.SEARCH_BUDGET_EXCEEDED : null, unchecked);
        return new Choice(best, tint, tint == RecipeButtonVisualState.PARTIAL ? Badge.PARTIAL : Badge.BLOCKED, reason, null);
    }

    public static RecipeHolder<?> preferredRecipe(RecipeButton button) {
        var frame = ((RecipeBookBrowser.Rotation) button).craftable$frame();
        if (frame != null) return frame.recipe();
        var displayed = button.getRecipe();
        return displayed != null && button.getCollection() instanceof RecipeBookEntry entry
                ? entry.presentation(displayed).recipe() : displayed;
    }

    @Nullable
    public static CraftingStatus status(RecipeButton button) {
        var target = preferredRecipe(button);
        if (target == null) return null;
        var state = ClientRecipeStatusStore.buttonState(target.id());
        return state.limited() || state.display() == null ? null : state.display().status();
    }

    /** 中文：仅提供有界 UI 上下文，绝非使用其他输出配方的授权。
     * English: Bounded UI context only; never a grant to use another output recipe. */
    public static List<ResourceLocation> outputVariants(RecipeCollection collection, RecipeHolder<?> selected) {
        // 中文：保留隐藏/不可用变体供根选择器说明；额外一项仅表示既有 16 张卡片上限的截断。
        // Include hidden/unavailable variants so the root chooser can explain
        // them. The extra entry signals truncation at the existing 16-card cap.
        return java.util.stream.Stream.concat(java.util.stream.Stream.of(selected.id()),
                candidates(collection).stream().map(RecipeHolder::id))
                .distinct().limit(17).toList();
    }

}
