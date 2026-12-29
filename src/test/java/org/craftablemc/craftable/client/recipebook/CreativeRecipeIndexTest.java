package org.craftablemc.craftable.client.recipebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/** 用固定的虚拟栏目复现模组排序与缺项，不依赖运行中的创造界面。
 * Model modded tab order and omissions without depending on a running creative screen. */
class CreativeRecipeIndexTest {
    private record Result(String item, String variant) {}
    private record Entry(Result result, int quantity) {}

    @Test void differentAmountsShareOneResultButPotionComponentsRemainSeparate() {
        var ingot = new Result("iron_ingot", "");
        var water = new Result("potion", "water");
        var awkward = new Result("potion", "awkward");
        var hidden = new Result("not_unlocked", "");
        var iron = new Entry(ingot, 1);
        var block = new Entry(ingot, 9);
        var brewing = List.of(new Entry(water, 1), new Entry(awkward, 1));
        var ranked = CreativeRecipeIndex.rank(List.of(water, ingot, awkward, ingot),
                List.of(new Entry(hidden, 1), block, brewing.getLast(), iron, brewing.getFirst()),
                List.of(brewing, List.of(iron, block), List.of(new Entry(hidden, 1))), Entry::result);
        assertEquals(List.of(ingot, awkward, water), ranked.all());
        assertEquals(List.of(List.of(water, awkward), List.of(ingot), List.of()), ranked.tabs());
        assertTrue(ranked.other().isEmpty());
    }

    @Test void multiplePagesKeepSharedOutputsAndAppendUnlistedRecipesInSourceOrder() {
        var categories = new ArrayList<List<String>>();
        var visible = new ArrayList<>(List.of("unlisted-z", "search-only", "shared", "unlisted-a"));
        for (int i = 0; i < 23; i++) {
            String output = "category-only-" + i;
            visible.add(output);
            categories.add(List.of(output, "shared", output, "hidden"));
        }
        var ranked = CreativeRecipeIndex.rank(visible, List.of("shared", "hidden", "search-only"), categories, Function.identity());
        assertEquals(visible.size(), ranked.all().size());
        assertEquals(List.of("shared", "search-only", "unlisted-z", "unlisted-a"), ranked.all().subList(0, 4));
        assertEquals(23, ranked.tabs().size());
        for (int i = 0; i < 23; i++) assertEquals(List.of("category-only-" + i, "shared"), ranked.tabs().get(i));
        assertEquals(List.of("search-only", "unlisted-z", "unlisted-a"), ranked.other());
    }

    @Test void temporarilyEmptyDirectoryKeepsEveryAllowedResultReachableOnce() {
        var ranked = CreativeRecipeIndex.rank(List.of("b", "a", "b"), List.<String>of(), List.of(), Function.identity());
        assertEquals(List.of("b", "a"), ranked.all());
        assertEquals(ranked.all(), ranked.other());
        assertTrue(ranked.tabs().isEmpty());
    }
}
