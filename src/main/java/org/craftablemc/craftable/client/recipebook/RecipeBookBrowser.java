package org.craftablemc.craftable.client.recipebook;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.recipebook.RecipeBookComponent;
import net.minecraft.client.gui.screens.recipebook.RecipeBookPage;
import net.minecraft.client.gui.screens.recipebook.RecipeCollection;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.RecipeBookMenu;
import org.craftablemc.craftable.client.mixin.RecipeBookPageAccessor;
import org.craftablemc.craftable.config.CraftableClientConfig;

/** 每本书独立保留浏览位置。筛选决定轮播成员，不改变成品身份或可用路线。
 * Each book owns its browsing position. Filters select rotation members without changing products or routes. */
public final class RecipeBookBrowser {
    public interface Host {
        RecipeBookBrowser craftable$browser();
    }

    public interface Rotation {
        void craftable$show(ResourceLocation recipe);
        RecipeButtonPresentation craftable$frame();
    }

    private record Selection(RecipeBookCatalog catalog, ResourceLocation tab, String query, long favorites) {}
    private final RecipeBookTabs tabs;
    private Selection selection;
    private List<RecipeCollection> scope = List.of();
    private List<ResourceLocation> routes = List.of();
    private List<RecipeCollection> shown = List.of();
    private boolean filtering, grouped, rebind;

    public RecipeBookBrowser(RecipeBookComponent component) {
        tabs = new RecipeBookTabs(() -> {
            RecipeBookInputHandler.pageChanged();
            component.recipesUpdated();
        });
    }

    public static RecipeBookBrowser of(RecipeBookComponent book) { return ((Host) book).craftable$browser(); }
    public RecipeBookTabs tabs() { return tabs; }
    List<RecipeCollection> scope() { return scope; }
    List<ResourceLocation> routes() { return routes; }
    public void resized() { rebind = true; }

    public boolean stale() {
        return selection == null || !selection.catalog.currentSource(Minecraft.getInstance().player.getRecipeBook())
                || grouped != CraftableClientConfig.mergeGroupedRecipes() || selection.favorites != favorites();
    }

    private long favorites() {
        return tabs.selected().equals(RecipeBookTabs.FAVORITES) ? RecipeFavorites.revision() : 0;
    }

    public void update(RecipeBookPage page, RecipeBookMenu<?, ?> menu, String text) {
        var catalog = RecipeBookProjection.catalog();
        if (selection == null || selection.catalog != catalog) tabs.update(catalog.tabs());
        var next = new Selection(catalog, tabs.selected(), text.strip().toLowerCase(Locale.ROOT), favorites());
        boolean sameScope = next.equals(selection);
        boolean merge = CraftableClientConfig.mergeGroupedRecipes();
        boolean filter = page.getRecipeBook().isFiltering(menu);
        var access = (RecipeBookPageAccessor) page;
        boolean reset = selection == null || !next.tab.equals(selection.tab) || !next.query.equals(selection.query)
                || filter != filtering;
        var anchor = !reset && merge != grouped ? anchor(access) : null;
        if (!sameScope) {
            scope = catalog.scope(next.tab, next.query);
            routes = scope.stream().flatMap(entry -> entry.getRecipes().stream()).map(r -> r.id()).toList();
        } else if (!reset && merge == grouped && !filter && !rebind) {
            return;
        }

        var incoming = visible(scope, filter, merge, grouped ? shown : List.of());
        if (filter && sameScope && !reset && merge == grouped) {
            // 只在材料刷新时保留已有位置，新出现的按钮接在末尾。
            // On material refresh keep existing buttons in place and append newly available ones.
            var remaining = new LinkedHashMap<RecipeCollection, RecipeCollection>();
            for (var entry : incoming) remaining.put(merge ? ((RecipeBookEntry) entry).group : entry, entry);
            var stable = new ArrayList<RecipeCollection>(incoming.size());
            for (var old : shown) {
                var entry = remaining.remove(merge ? ((RecipeBookEntry) old).group : old);
                if (entry != null) stable.add(entry);
            }
            stable.addAll(remaining.values());
            incoming = stable;
        }
        selection = next;
        grouped = merge;
        filtering = filter;
        if (!reset && !rebind && incoming.equals(shown)) return;
        rebind = false;
        shown = List.copyOf(incoming);
        int size = access.craftable$getButtons().size();
        int current = reset ? 0 : Math.min(access.craftable$getPage(), Math.max(0, shown.size() - 1) / size);
        if (anchor != null) {
            for (int i = 0; i < shown.size(); i++)
                if (shown.get(i).getRecipes().stream().anyMatch(r -> r.id().equals(anchor))) {
                    current = i / size;
                    break;
                }
        }
        access.craftable$setPage(current);
        page.updateCollections(shown, false);
        if (anchor != null && merge) {
            for (var button : access.craftable$getButtons()) if (button.visible)
                ((Rotation) button).craftable$show(anchor);
        }
    }

    // 先筛精确成品，再组合轮播。只有成员完全相同的旧组才能复用。
    // Filter exact products before rotating. Reuse a group only when its entire membership matches.
    static List<RecipeCollection> visible(List<RecipeCollection> scope, boolean filter, boolean merge,
            List<RecipeCollection> previousGrouped) {
        var products = filter ? scope.stream().filter(RecipeCollection::hasCraftable).toList() : scope;
        if (!merge) return products;
        var previous = new java.util.HashMap<RecipeCollection, RecipeBookEntry>();
        for (var old : previousGrouped) {
            var entry = (RecipeBookEntry) old;
            previous.put(entry.group, entry);
        }
        var groups = new LinkedHashMap<RecipeCollection, List<RecipeBookEntry>>();
        for (var product : products) {
            var entry = (RecipeBookEntry) product;
            groups.computeIfAbsent(entry.group, key -> new ArrayList<>()).add(entry);
        }
        var combined = new ArrayList<RecipeCollection>(groups.size());
        groups.forEach((key, members) -> {
            var old = previous.get(key);
            if (members.size() == 1) combined.add(members.getFirst());
            else if (old != null && old.members.equals(members)) combined.add(old);
            else combined.add(new RecipeBookEntry(members));
        });
        return combined;
    }

    private static ResourceLocation anchor(RecipeBookPageAccessor page) {
        var button = page.craftable$getHoveredButton();
        if (button == null || !button.visible) button = page.craftable$getButtons().getFirst();
        var recipe = button.visible ? button.getRecipe() : null;
        return recipe == null ? null : recipe.id();
    }

    public boolean interceptProductClick(RecipeBookPage page, double x, double y, int mouseButton) {
        for (var button : ((RecipeBookPageAccessor) page).craftable$getButtons()) {
            if (!button.visible || !button.isMouseOver(x, y)) continue;
            // 取消收藏或切栏时，顶上来的成品还没画出来，不能把连点交给它。
            // A second click must not reach an unseen replacement after unfavoriting or changing tabs.
            var shown = ((Rotation) button).craftable$frame();
            if (stale() || shown == null) return true;
            if (mouseButton != 1) return false;
            if (!RecipeFavorites.toggle(shown.output()))
                Minecraft.getInstance().player.displayClientMessage(Component.translatable("screen.craftable.book.save_failed"), true);
            return true;
        }
        return false;
    }
}
