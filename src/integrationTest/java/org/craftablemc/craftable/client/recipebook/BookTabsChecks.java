package org.craftablemc.craftable.client.recipebook;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.craftablemc.craftable.Craftable;
import org.lwjgl.glfw.GLFW;

/** 模拟模组增加栏目，不改真实创造目录。相同图标不能把不同注册名的栏目合并。
 * Simulate extra mod tabs without touching creative registries. Identical icons must not merge registry IDs. */
public final class BookTabsChecks {
    private BookTabsChecks() {}

    public static void verify() {
        var categories = IntStream.range(0, 79).mapToObj(n -> new RecipeBookTabs.Tab(
                ResourceLocation.fromNamespaceAndPath("test", "category_" + n),
                Component.literal("Category " + n), new ItemStack(Items.STONE))).toList();
        verifyCapacity(categories);
        verifyPaging(categories, 86, 37, 320, 240);
        // 书紧贴右边，或右侧接背包。上下少一像素时改用左栏，书本身可超出极矮的窗口。
        // Flush right or next to the inventory. Lose one vertical pixel and switch to the gutter, even if the book is clipped.
        verifyPaging(categories, 30, 28, 177, 222);
        verifyPaging(categories, 24, 28, 171, 222);
        verifyPaging(categories, 30, 27, 379, 221);
        verifyPaging(categories, 24, 7, 171, 180);
        verifyPaging(categories, 24, -23, 171, 120);
        verifyPaging(categories, 24, -43, 171, 80);
        Craftable.LOGGER.warn("BOOK_TABS PASS 0/9/10/11/79 categories, paging, keyboard, resize and reload");
    }

    private static void verifyCapacity(List<RecipeBookTabs.Tab> categories) {
        int[] changes = {0};
        var tabs = new RecipeBookTabs(() -> changes[0]++);
        tabs.position(86, 37, 320, 240);
        press(tabs, tabs.bounds(RecipeBookTabs.FAVORITES));
        check(tabs.selected().equals(RecipeBookTabs.FAVORITES) && tabs.visibleTabs().size() == 2,
                "Favorites unavailable with an empty catalog");
        press(tabs, tabs.bounds(RecipeBookTabs.ALL));
        tabs.update(categories.subList(0, 11));
        check(tabs.pageCount() == 2 && tabs.visibleTabs().size() == 12, "Paging displaced real categories");
        verifyBounds(tabs, 86, 37, 320, 240);
        var previous = tabs.arrowBounds(-1);
        var next = tabs.arrowBounds(1);
        var last = tabs.bounds(categories.get(9).id());
        var first = tabs.bounds(categories.getFirst().id());
        var second = tabs.bounds(categories.get(1).id());
        if (first.right() < second.left()) checkInert(tabs, first.right(), first.top() + 5);
        checkInert(tabs, previous.left() + 5, previous.bottom());
        check(tabs.pageIndex() == 0 && changes[0] == 2, "Tab gap changed category or page");
        press(tabs, previous);
        check(tabs.pageIndex() == 0, "Disabled previous arrow escaped page zero");
        press(tabs, next);
        check(tabs.pageIndex() == 1 && tabs.visibleTabs().size() == 3 && tabs.bounds(categories.get(10).id()) != null,
                "Wrong final category page");
        checkInert(tabs, last.left() + 5, last.top() + 5);
        check(tabs.pageIndex() == 1 && changes[0] == 2, "An empty category slot changed the selection or page");
        press(tabs, next);
        check(tabs.pageIndex() == 1 && changes[0] == 2, "Disabled next arrow changed the selection or page");
        var all = tabs.bounds(RecipeBookTabs.ALL);
        check(tabs.scroll(all.left(), all.top(), 1) && tabs.pageIndex() == 0, "Tab wheel did not move back");
        check(!tabs.scroll(100, 100, -1) && !tabs.keyPressed(GLFW.GLFW_KEY_RIGHT, 0), "Tabs stole a book gesture");

        // 重载到一页时，先前箭头的区域也要交回底层界面。
        // After shrinking to one page the old arrow positions no longer own input.
        for (int count : new int[] {10, 9, 0}) {
            tabs.update(categories.subList(0, count));
            check(tabs.pageCount() == 1 && tabs.visibleTabs().size() == count + 2
                    && tabs.arrowBounds(-1) == null && tabs.arrowBounds(1) == null, "Stale pagination at " + count);
            verifyBounds(tabs, 86, 37, 320, 240);
            for (var old : List.of(previous, next)) {
                int x = old.left() + old.width() / 2, y = old.top() + old.height() / 2;
                check(!tabs.over(x, y) && !tabs.click(x, y, 0) && !tabs.scroll(x, y, -1), "Hidden arrow kept its hit box");
            }
        }
        tabs.position(24, -43, 171, 80);
        tabs.update(categories.subList(0, 1));
        check(tabs.pageCount() == 1 && tabs.arrowBounds(1) == null && tabs.arrowBounds(-1) == null,
                "One category left disabled arrows in a short window");
        verifyBounds(tabs, 24, -43, 171, 80);
    }

    private static void verifyPaging(List<RecipeBookTabs.Tab> categories, int x, int y, int width, int height) {
        int[] changes = {0};
        var tabs = new RecipeBookTabs(() -> changes[0]++);
        tabs.update(categories);
        tabs.position(x, y, width, height);
        var all = tabs.bounds(RecipeBookTabs.ALL);
        var favorites = tabs.bounds(RecipeBookTabs.FAVORITES);
        int pages = tabs.pageCount();
        check(pages > 1 && pages <= categories.size() && (height < 222 || pages == 8), "Wrong page count: " + pages);
        var seen = new ArrayList<RecipeBookTabs.Tab>();
        for (int i = 0; i < pages; i++) {
            check(tabs.pageIndex() == i && tabs.bounds(RecipeBookTabs.ALL).equals(all)
                    && tabs.bounds(RecipeBookTabs.FAVORITES).equals(favorites), "Pinned tabs moved at " + i);
            verifyBounds(tabs, x, y, width, height);
            if (i > 0) check(tabs.narration().equals(Component.translatable("screen.craftable.book.category_page", i + 1, pages)),
                    "Keyboard turn narrated the selection instead of the current category page");
            check(tabs.visibleTabs().size() > 2, "Empty category page " + i);
            seen.addAll(tabs.visibleTabs().subList(2, tabs.visibleTabs().size()));
            check(tabs.keyPressed(GLFW.GLFW_KEY_PAGE_DOWN, GLFW.GLFW_MOD_ALT), "Unhandled category page key");
        }
        check(changes[0] == 0 && seen.equals(categories) && tabs.selected().equals(RecipeBookTabs.ALL),
                "Category paging skipped, reordered or selected an entry");
        var target = categories.getLast();
        press(tabs, tabs.bounds(target.id()));
        check(changes[0] == 1 && tabs.selected().equals(target.id()) && tabs.narration().equals(target.name()),
                "Final page click selected the wrong category");
        check(tabs.keyPressed(GLFW.GLFW_KEY_PAGE_UP, GLFW.GLFW_MOD_ALT) && tabs.pageIndex() == pages - 2
                && tabs.selected().equals(target.id()) && changes[0] == 1, "Paging replaced the off-page selection");
        tabs.keyPressed(GLFW.GLFW_KEY_PAGE_DOWN, GLFW.GLFW_MOD_ALT);
        tabs.keyPressed(GLFW.GLFW_KEY_RIGHT, GLFW.GLFW_MOD_ALT);
        check(tabs.selected().equals(RecipeBookTabs.ALL), "Could not reach All by keyboard");
        press(tabs, tabs.bounds(RecipeBookTabs.FAVORITES));
        check(tabs.selected().equals(RecipeBookTabs.FAVORITES), "Favorites not selectable from the last page");
        tabs.keyPressed(GLFW.GLFW_KEY_RIGHT, GLFW.GLFW_MOD_ALT);
        check(tabs.pageIndex() == 0 && tabs.bounds(categories.getFirst().id()) != null,
                "Keyboard selection did not reveal the first category");

        // 选择跟随栏目身份，不能随窗口和目录变化落到同序号的另一栏。
        // A resize or reordered catalog must not silently retarget a selection by ordinal.
        tabs.position(30, 7, 379, 180);
        verifyBounds(tabs, 30, 7, 379, 180);
        tabs.update(categories.reversed());
        var active = categories.getFirst().id();
        check(tabs.selected().equals(active) && tabs.bounds(active) != null, "Reload lost selected category");
        tabs.position(154, 97, 627, 360);
        verifyBounds(tabs, 154, 97, 627, 360);
        check(tabs.selected().equals(active) && tabs.bounds(active) != null, "Resize lost selected category");
        tabs.update(List.of());
        check(tabs.pageIndex() == 0 && tabs.selected().equals(RecipeBookTabs.ALL) && tabs.visibleTabs().size() == 2
                && tabs.arrowBounds(1) == null && changes[0] == 4, "Empty catalog kept stale controls or triggered a callback");
    }

    private static void verifyBounds(RecipeBookTabs tabs, int x, int y, int width, int height) {
        var boxes = new ArrayList<ScreenRectangle>();
        var book = new ScreenRectangle(x, y, 147, 166);
        // 选中标签的装饰可以衔接书边，但书内的点击始终归配方书。
        // The selected sprite can bridge the book border, but the book still owns input inside its bounds.
        var interior = new ScreenRectangle(x + 5, y + 5, 137, 156);
        boolean compact = y < 28 || y + 166 + 28 > height;
        for (var entry : tabs.visibleTabs()) {
            var hit = tabs.bounds(entry.id());
            var draw = tabs.drawBounds(entry.id());
            check(draw.left() >= 0 && draw.top() >= 0 && draw.right() <= width && draw.bottom() <= height
                    && !draw.overlaps(interior) && draw.overlaps(hit), "Clipped or misplaced category sprite: " + draw);
            int slot = boxes.size();
            if (slot < 2 || compact)
                check(hit.right() <= x && !tabs.over(x, hit.top() + hit.height() / 2), "Left tab intercepted the book edge");
            else if (slot < 7)
                check(hit.bottom() <= y && !tabs.over(hit.left(), y), "Top row intercepted the book edge");
            else check(hit.top() >= book.bottom() && !tabs.over(hit.left(), book.bottom() - 1), "Bottom row intercepted the book edge");
            boxes.add(hit);
        }
        check(boxes.get(0).bottom() <= boxes.get(1).top(), "Favorites must sit below All");
        if (tabs.pageCount() > 1) {
            var previous = tabs.arrowBounds(-1);
            var next = tabs.arrowBounds(1);
            check(previous.right() <= x && next.right() <= x && previous.top() >= boxes.get(1).bottom()
                    && next.top() >= previous.bottom(), "Category arrows must stack below the pinned tabs");
            boxes.add(previous);
            boxes.add(next);
        }
        for (int i = 0; i < boxes.size(); i++) {
            var box = boxes.get(i);
            check(box.left() >= 0 && box.right() <= width && box.top() >= 0 && box.bottom() <= height
                    && !box.overlaps(book) && tabs.over(box.left(), box.top())
                    && tabs.over(box.right() - 0.1, box.bottom() - 0.1), "Clipped or unreachable category: " + box);
            for (int j = 0; j < i; j++) check(!box.overlaps(boxes.get(j)), "Overlapping categories at " + i);
        }
    }

    private static void checkInert(RecipeBookTabs tabs, int x, int y) {
        int page = tabs.pageIndex();
        check(tabs.over(x, y) && tabs.click(x, y, 0) && tabs.scroll(x, y, page == 0 ? -1 : 1)
                && tabs.pageIndex() == page, "Tab strip gap leaked input or scrolled");
    }

    private static void press(RecipeBookTabs tabs, ScreenRectangle box) {
        check(tabs.click(box.left() + box.width() / 2.0, box.top() + box.height() / 2.0, 0), "Tab click leaked");
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
