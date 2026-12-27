package org.craftablemc.craftable.client.recipebook;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.ChatFormatting;
import net.minecraft.client.ClientRecipeBook;
import net.minecraft.client.Minecraft;
import net.minecraft.client.RecipeBookCategories;
import net.minecraft.client.gui.screens.recipebook.RecipeCollection;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.locale.Language;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.neoforged.neoforge.client.ClientTooltipFlag;
import org.craftablemc.craftable.client.recipebook.CreativeRecipeIndex.Output;
import org.craftablemc.craftable.config.CraftableClientConfig;
import org.craftablemc.craftable.recipe.VanillaBrewingRecipe;

/** 每代目录只收集一次做法。原版集合只提供轮播关系，创造栏只提供顺序。
 * Collect routes once per generation. Vanilla collections define rotation groups, creative tabs only supply order. */
final class RecipeBookCatalog {
    private final List<RecipeCollection> source;
    private final Language language = Language.getInstance();
    private final BitSet unlocked;
    private final Item.TooltipContext context;
    private final CreativeRecipeIndex index;
    private final Map<Output, RecipeBookEntry> entries = new HashMap<>();
    private final Map<Output, String> searchText = new HashMap<>();
    private final Map<ResourceLocation, List<Output>> categories = new HashMap<>();

    RecipeBookCatalog(ClientRecipeBook book) {
        source = book.getCollections();
        unlocked = unlocked(book);
        var registries = Minecraft.getInstance().level.registryAccess();
        context = Item.TooltipContext.of(registries);
        RecipeFavorites.bind(registries);
        var sources = new LinkedHashSet<>(book.getCollection(RecipeBookCategories.CRAFTING_SEARCH));
        sources.addAll(source);
        for (var recipe : VanillaBrewingRecipe.recipes()) sources.add(new RecipeCollection(registries, List.of(recipe)));

        // 同一成品可能来自多个栏目和工作站。优先沿用合成格分组，每条做法只加入一次。
        // Prefer the crafting group when workstations overlap. Include each route once.
        var groups = new LinkedHashMap<Output, RecipeCollection>();
        var routes = new LinkedHashMap<Output, List<RecipeHolder<?>>>();
        var seen = new java.util.HashSet<ResourceLocation>();
        for (var collection : sources) for (var recipe : collection.getRecipes()) {
            if (!RecipeBookProjection.visible(recipe) || !seen.add(recipe.id())) continue;
            var result = recipe.value().getResultItem(registries);
            if (result.isEmpty()) continue;
            var key = Output.of(result);
            groups.putIfAbsent(key, collection);
            routes.computeIfAbsent(key, ignored -> new ArrayList<>()).add(recipe);
        }
        index = CreativeRecipeIndex.build(groups.keySet());
        for (var output : index.all())
            entries.put(output, new RecipeBookEntry(groups.get(output), List.copyOf(routes.get(output))));
        for (var tab : index.tabs()) categories.put(tab.id(), tab.outputs());
    }

    private BitSet unlocked(ClientRecipeBook book) {
        if (!CraftableClientConfig.unlockedOnly()) return null;
        var bits = new BitSet();
        int i = 0;
        for (var collection : source) for (var recipe : collection.getRecipes()) bits.set(i++, book.contains(recipe));
        return bits;
    }

    boolean currentSource(ClientRecipeBook book) {
        return source == book.getCollections() && index.current() && language == Language.getInstance()
                && (unlocked != null) == CraftableClientConfig.unlockedOnly();
    }

    // 原版解锁包会主动刷新页面。日常 tick 只看目录世代，不扫描玩家的整本解锁表。
    // Vanilla calls recipesUpdated on unlock packets. Only check generation during ordinary ticks.
    boolean current(ClientRecipeBook book) {
        return currentSource(book) && java.util.Objects.equals(unlocked, unlocked(book));
    }

    List<RecipeBookTabs.Tab> tabs() {
        return index.tabs().stream().map(t -> new RecipeBookTabs.Tab(t.id(), t.name(), t.icon())).toList();
    }

    List<RecipeCollection> scope(ResourceLocation tab, String query) {
        boolean favorites = tab.equals(RecipeBookTabs.FAVORITES);
        var category = categories.get(tab);
        var order = query.isEmpty() && category != null ? category : index.all();
        var allowed = !query.isEmpty() && category != null ? java.util.Set.copyOf(category) : null;
        var result = new ArrayList<RecipeCollection>();
        for (var output : order) {
            if (allowed != null && !allowed.contains(output)) continue;
            if (favorites && !RecipeFavorites.contains(output.stack())) continue;
            if (query.isEmpty() || matches(output, query)) result.add(entries.get(output));
        }
        return List.copyOf(result);
    }

    private boolean matches(Output output, String query) {
        if (query.startsWith("@"))
            return BuiltInRegistries.ITEM.getKey(output.item()).getNamespace().contains(query.substring(1));
        if (query.startsWith("#"))
            return output.stack().getTags().anyMatch(tag -> tag.location().toString().contains(query.substring(1)));
        return searchText.computeIfAbsent(output, this::describe).contains(query);
    }

    private String describe(Output output) {
        var text = new StringBuilder(BuiltInRegistries.ITEM.getKey(output.item()).toString());
        for (var line : output.stack().getTooltipLines(context, null, ClientTooltipFlag.of(TooltipFlag.Default.NORMAL)))
            text.append('\n').append(ChatFormatting.stripFormatting(line.getString()));
        return text.toString().toLowerCase(Locale.ROOT);
    }
}
