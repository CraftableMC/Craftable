package org.craftablemc.craftable.client.recipebook;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.gui.screens.recipebook.RecipeCollection;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.RecipeHolder;

/** 原版按做法轮播。每个精确成品独立选路，不能随同一物品的轮播帧改变用料。
 * Vanilla rotates routes. Choose once per exact product so cycling the same item never changes its cost. */
public final class RecipeBookEntry extends RecipeCollection {
    final RecipeCollection group;
    final List<RecipeBookEntry> members;
    private final Map<RecipeHolder<?>, RecipeBookEntry> products;
    private final boolean mergedProcessing;
    private long revision = -1;
    private RecipeButtonTargetResolver.Choice choice;
    private boolean hasReadyVariant;
    private List<RecipeHolder<?>> ready, other;

    RecipeBookEntry(RecipeCollection group, List<RecipeHolder<?>> recipes) {
        super(group.registryAccess(), recipes);
        this.group = group;
        members = List.of(this);
        products = Map.of();
        // M5 的左键例外只适用于跨原版集合合并的加工产物。纯合成组仍按当前帧填格。
        // Only processing routes merged across vanilla collections share C's choice. Pure crafting follows the frame.
        mergedProcessing = recipes.size() > 1 && recipes.stream().anyMatch(r -> !(r.value() instanceof CraftingRecipe))
                && !group.getRecipes().containsAll(recipes);
    }

    RecipeBookEntry(List<RecipeBookEntry> members) {
        this(members, routes(members));
    }

    private RecipeBookEntry(List<RecipeBookEntry> members, Map<RecipeHolder<?>, RecipeBookEntry> routes) {
        super(members.getFirst().registryAccess(), List.copyOf(routes.keySet()));
        group = members.getFirst().group;
        this.members = List.copyOf(members);
        products = routes;
        mergedProcessing = false;
    }

    // 按原版组内顺序取交集，再追加其他工作站的做法。不能把已被搜索或收藏排除的材质带回来。
    // Intersect in vanilla order, then append other stations. Never restore products excluded by search or favorites.
    private static Map<RecipeHolder<?>, RecipeBookEntry> routes(List<RecipeBookEntry> members) {
        var remaining = new LinkedHashMap<RecipeHolder<?>, RecipeBookEntry>();
        for (var member : members) for (var recipe : member.getRecipes()) remaining.put(recipe, member);
        var ordered = new LinkedHashMap<RecipeHolder<?>, RecipeBookEntry>();
        for (var recipe : members.getFirst().group.getRecipes()) {
            var member = remaining.remove(recipe);
            if (member != null) ordered.put(recipe, member);
        }
        ordered.putAll(remaining);
        return ordered;
    }

    @Override public boolean hasKnownRecipes() { return true; }
    @Override public boolean hasFitting() { return true; }

    @Override
    public boolean isCraftable(RecipeHolder<?> recipe) {
        return getRecipes().contains(recipe) && available(recipe);
    }

    private static boolean available(RecipeHolder<?> recipe) {
        return !ClientBrowsePlanner.catalogLimited() && ClientRecipeStatusStore.availableForBook(recipe.id());
    }

    @Override
    public boolean hasCraftable() {
        if (revision == ClientRecipeStatusStore.revision()) return !ready.isEmpty();
        // 全目录筛选只问有无。等按钮真正显示时再分配做法列表。
        // Catalog filtering only needs existence. Allocate route lists for displayed buttons only.
        for (var recipe : getRecipes()) if (available(recipe)) return true;
        return false;
    }

    @Override
    public List<RecipeHolder<?>> getRecipes(boolean onlyCraftable) {
        if (!onlyCraftable) return getRecipes();
        refresh();
        return ready;
    }

    @Override
    public List<RecipeHolder<?>> getDisplayRecipes(boolean craftable) {
        refresh();
        // 原版 getOrderedRecipes 会在返回值上追加不可合成的做法。
        // Vanilla appends the unavailable routes to the first list it receives.
        return new ArrayList<>(craftable ? ready : other);
    }

    private void refresh() {
        if (revision == ClientRecipeStatusStore.revision()) return;
        revision = ClientRecipeStatusStore.revision();
        var routes = getRecipes();
        var yes = new ArrayList<RecipeHolder<?>>();
        var no = new ArrayList<RecipeHolder<?>>();
        for (var recipe : routes) (available(recipe) ? yes : no).add(recipe);
        ready = List.copyOf(yes);
        other = List.copyOf(no);
        if (products.isEmpty()) {
            choice = RecipeButtonTargetResolver.choose(routes.size(), i -> routes.get(i).id());
        } else {
            hasReadyVariant = false;
            for (var member : members) {
                member.refresh();
                hasReadyVariant |= member.choice.badge() == RecipeButtonPresentation.Badge.CRAFTABLE;
            }
        }
    }

    private RecipeBookEntry productOf(RecipeHolder<?> displayed) {
        return products.isEmpty() ? this : products.get(displayed);
    }

    public RecipeHolder<?> leftClick(RecipeButtonPresentation frame) {
        return productOf(frame.displayed()).mergedProcessing ? frame.recipe() : frame.displayed();
    }

    public RecipeButtonPresentation presentation(RecipeHolder<?> displayed) {
        refresh();
        var product = productOf(displayed);
        var routes = product.getRecipes();
        var target = routes.get(product.choice.index());
        return RecipeButtonPresentation.of(displayed, target, target.value().getResultItem(registryAccess()),
                product.choice, hasReadyVariant, routes);
    }
}
