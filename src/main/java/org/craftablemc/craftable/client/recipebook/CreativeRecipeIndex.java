package org.craftablemc.craftable.client.recipebook;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.Function;
import net.minecraft.client.Minecraft;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.client.CreativeModeTabSearchRegistry;
import net.neoforged.neoforge.common.CreativeModeTabRegistry;
import org.craftablemc.craftable.Craftable;

/** 创造目录只排列已经可浏览的成品。跨栏共用成品身份，产量仍由具体配方决定。
 * Creative tabs only order browsable results. Tabs share output identity, while yield belongs to the recipe. */
public final class CreativeRecipeIndex {
    public record Output(Item item, DataComponentPatch components) {
        public static Output of(ItemStack stack) { return new Output(stack.getItem(), stack.getComponentsPatch()); }

        public ItemStack stack() {
            var stack = new ItemStack(item);
            if (!components.isEmpty()) stack.applyComponents(components);
            return stack;
        }
    }

    public record Tab(ResourceLocation id, Component name, ItemStack icon, List<Output> outputs) {}

    private final List<Output> all;
    private final List<Tab> tabs;
    private final Source source;

    private CreativeRecipeIndex(List<Output> all, List<Tab> tabs, Source source) {
        this.all = all;
        this.tabs = List.copyOf(tabs);
        this.source = source;
    }

    public List<Output> all() { return all; }
    public List<Tab> tabs() { return tabs; }

    // NeoForge 的栏目顺序可随资源包调整。只比较栏目和世代，浏览、翻页时不再遍历全部物品。
    // Resource packs may reorder NeoForge tabs. Check tab order and generation without rescanning items on each page.
    private record Source(Object generation, CreativeModeTab.ItemDisplayParameters parameters,
                          List<CreativeModeTab> order, Collection<ItemStack> search) {}

    public boolean current() {
        var mc = Minecraft.getInstance();
        var connection = mc.getConnection();
        if (mc.player == null || mc.level == null || connection == null) return source == null;
        return source != null && source.generation == ClientBrowsePlanner.catalogGeneration()
                && !source.parameters.needsUpdate(connection.enabledFeatures(), operator(mc), mc.level.registryAccess())
                && source.search == CreativeModeTabs.searchTab().getDisplayItems()
                && source.order.equals(CreativeModeTabRegistry.getSortedCreativeModeTabs());
    }

    private static boolean operator(Minecraft mc) {
        return mc.player.canUseGameMasterBlocks() && mc.options.operatorItemsTab().get();
    }

    /** 仅在客户端目录换代时调用。输入顺序也是未收录成品的稳定回退顺序。
     * Called on client catalog changes only. Input order also provides the stable fallback for unlisted results. */
    public static CreativeRecipeIndex build(Collection<Output> visible) {
        var mc = Minecraft.getInstance();
        var connection = mc.getConnection();
        if (mc.player == null || mc.level == null || connection == null) return fallback(visible, null);
        var parameters = new CreativeModeTab.ItemDisplayParameters(
                connection.enabledFeatures(), operator(mc), mc.level.registryAccess());
        var eligible = visible.stream().filter(o -> o.item.isEnabled(parameters.enabledFeatures())).toList();
        var order = List.copyOf(CreativeModeTabRegistry.getSortedCreativeModeTabs());
        var generation = ClientBrowsePlanner.catalogGeneration();
        try {
            prepare(mc, parameters);
            var source = new Source(generation, parameters, order, CreativeModeTabs.searchTab().getDisplayItems());
            var categories = order.stream().filter(tab -> tab.getType() == CreativeModeTab.Type.CATEGORY && tab.hasAnyItems())
                    .filter(tab -> parameters.hasPermissions() || tab != CreativeModeTabRegistry.getTab(CreativeModeTabs.OP_BLOCKS.location()))
                    .toList();
            var ranking = rank(eligible, source.search, categories.stream().map(CreativeModeTab::getDisplayItems).toList(), Output::of);
            var tabs = new ArrayList<Tab>();
            for (int i = 0; i < categories.size(); i++) {
                var outputs = ranking.tabs.get(i);
                if (outputs.isEmpty()) continue;
                var category = categories.get(i);
                tabs.add(new Tab(CreativeModeTabRegistry.getName(category), category.getDisplayName(),
                        category.getIconItem().copy(), outputs));
            }
            if (!ranking.other.isEmpty()) tabs.add(other(ranking.other));
            return new CreativeRecipeIndex(ranking.all, tabs, source);
        } catch (RuntimeException unavailable) {
            // 第三方栏目构建失败时保留配方入口，等目录换代后再试。
            // Keep recipes reachable if a modded tab fails and retry on the next catalog generation.
            Craftable.LOGGER.warn("Creative tabs unavailable, using recipe order", unavailable);
            return fallback(eligible, new Source(generation, parameters, order, CreativeModeTabs.searchTab().getDisplayItems()));
        }
    }

    private static CreativeRecipeIndex fallback(Collection<Output> visible, Source source) {
        var all = List.copyOf(new LinkedHashSet<>(visible));
        return new CreativeRecipeIndex(all, all.isEmpty() ? List.of() : List.of(other(all)), source);
    }

    private static Tab other(List<Output> outputs) {
        return new Tab(Craftable.id("other"), Component.translatable("screen.craftable.book.other"),
                new ItemStack(Items.CHEST), outputs);
    }

    private static void prepare(Minecraft mc, CreativeModeTab.ItemDisplayParameters parameters) {
        if (!CreativeModeTabs.tryRebuildTabContents(parameters.enabledFeatures(), parameters.hasPermissions(), parameters.holders())) return;
        // 若背包先建好创造目录，创造界面不会再触发重建。同步原版搜索树，避免随后切换创造时搜不到物品。
        // If survival builds the tabs first, creative skips rebuilding them. Schedule its normal search trees too.
        var trees = mc.player.connection.searchTrees();
        for (var tab : CreativeModeTabs.allTabs()) {
            if (!tab.hasSearchBar()) continue;
            var items = List.copyOf(tab.getDisplayItems());
            trees.updateCreativeTooltips(parameters.holders(), items, CreativeModeTabSearchRegistry.getNameSearchKey(tab));
            trees.updateCreativeTags(items, CreativeModeTabSearchRegistry.getTagSearchKey(tab));
        }
    }

    record Ranking<T>(List<T> all, List<List<T>> tabs, List<T> other) {}

    // 搜索目录和各栏目可以有不同顺序、不同成员。未进搜索目录的成品也要能从“全部”找到。
    // Search and category tabs can differ in membership and order. Even category-only outputs must appear in All.
    static <T, S> Ranking<T> rank(Collection<T> visible, Collection<S> search,
                                  List<? extends Collection<S>> categories, Function<S, T> key) {
        var allowed = new LinkedHashSet<>(visible);
        var all = new LinkedHashSet<T>();
        for (var stack : search) {
            var output = key.apply(stack);
            if (allowed.contains(output)) all.add(output);
        }
        all.addAll(allowed);
        var unassigned = new HashSet<>(allowed);
        var tabs = new ArrayList<List<T>>(categories.size());
        for (var category : categories) {
            var members = new LinkedHashSet<T>();
            for (var stack : category) {
                var output = key.apply(stack);
                if (allowed.contains(output)) members.add(output);
            }
            unassigned.removeAll(members);
            tabs.add(List.copyOf(members));
        }
        return new Ranking<>(List.copyOf(all), List.copyOf(tabs), all.stream().filter(unassigned::contains).toList());
    }
}
