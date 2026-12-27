package org.craftablemc.craftable.client.recipebook;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.screens.recipebook.RecipeBookComponent;

/** 只计算这一种窗口尺寸可用的位置。页码和当前分类归配方书管理。
 * Geometry for one viewport. The book owns the selection and page. */
record RecipeBookTabLayout(Slot all, Slot favorites, List<Slot> categories, List<Arrow> arrows,
        List<ScreenRectangle> strips) {
    enum Edge { LEFT, TOP, BOTTOM }

    record Slot(Edge edge, ScreenRectangle box) {
        // 选中的侧签沿用原版向左伸出两像素的效果，空间不足时贴住屏边。
        // A selected vanilla side tab extends two pixels left, bounded by the screen.
        ScreenRectangle hit(boolean selected) {
            if (!selected || edge != Edge.LEFT) return box;
            int extra = Math.min(2, box.left());
            return new ScreenRectangle(box.left() - extra, box.top(), box.width() + extra, box.height());
        }

        // 只有选中底图需要衔接书边。装饰像素不能截走书内的操作。
        // Only the selected sprite bridges the spine. Those pixels never intercept book input.
        ScreenRectangle draw(boolean selected) {
            if (!selected) return box;
            var hit = hit(true);
            return switch (edge) {
                case LEFT -> new ScreenRectangle(hit.left(), hit.top(), hit.width() + 3, hit.height());
                case TOP -> new ScreenRectangle(hit.left(), hit.top(), hit.width(), hit.height() + 4);
                case BOTTOM -> new ScreenRectangle(hit.left(), hit.top() - 4, hit.width(), hit.height() + 4);
            };
        }
    }

    record Arrow(int direction, ScreenRectangle box) {}

    private static final int COLUMNS = 5, WIDTH = 26, HEIGHT = 28, PITCH = 28;
    private static final int SIDE_WIDTH = 30, SIDE_HEIGHT = 27;
    private static final int BUTTON = 20, GAP = 4;

    record Frame(int x, int y, int width, int height) {
        RecipeBookTabLayout arrange(int count) {
            int bottom = y + RecipeBookComponent.IMAGE_HEIGHT;
            boolean compact = y < HEIGHT || bottom + HEIGHT > height;
            int gutter = Math.min(SIDE_WIDTH, x);
            int top = Math.max(0, y);
            int space = Math.min(height, bottom) - top;
            int sideRows = 2;
            int arrowSize = Math.min(Math.min(BUTTON, gutter), Math.max(1, (space - GAP - 3 * 18) / 2));
            int controls = 2 * arrowSize + GAP;
            // 先按无翻页按钮试排。短屏只有真的翻不下时才给两个按钮让位。
            // Try one page first. In the compact gutter reserve paging space only on overflow.
            int singlePage = compact ? Math.max(1, space / SIDE_HEIGHT - sideRows) : 2 * COLUMNS;
            boolean paging = count > singlePage;
            int available = space - (paging ? controls : 0);
            int row = Math.clamp(available / (compact ? sideRows + 1 : sideRows), 1, SIDE_HEIGHT);
            int capacity = compact ? Math.max(1, available / row - sideRows) : 2 * COLUMNS;
            int rows = sideRows + (compact ? capacity : 0);
            top += Math.min(3, (available - rows * row) / 2);
            var all = side(gutter, top, row);
            var favorites = side(gutter, top + row, row);
            int stripWidth = (COLUMNS - 1) * PITCH + WIDTH;
            int start = x + (Math.min(width - x, RecipeBookComponent.IMAGE_WIDTH) - stripWidth) / 2;
            var slots = new ArrayList<Slot>(capacity);
            for (int i = 0; i < capacity; i++) {
                if (compact) {
                    slots.add(side(gutter, favorites.box.bottom() + i * row, row));
                } else {
                    boolean upper = i < COLUMNS;
                    slots.add(new Slot(upper ? Edge.TOP : Edge.BOTTOM, new ScreenRectangle(
                            start + i % COLUMNS * PITCH, upper ? y - HEIGHT : bottom, WIDTH, HEIGHT)));
                }
            }
            // 页内空隙不触发任何动作，也不算在书外丢弃手持物品。单页只保留实际栏目所占的范围。
            // Gaps are inert, not outside-drop targets. A single page only reserves occupied strips.
            var strips = new ArrayList<ScreenRectangle>();
            int reserved = paging ? capacity : count;
            for (int i = 0; i < reserved; i += COLUMNS) {
                var first = slots.get(i).box();
                var last = slots.get(Math.min(i + COLUMNS, reserved) - 1).box();
                strips.add(new ScreenRectangle(first.left(), first.top(), last.right() - first.left(), last.bottom() - first.top()));
            }
            var arrows = List.<Arrow>of();
            if (paging) {
                int left = x - gutter + (gutter - arrowSize) / 2;
                int end = Math.min(bottom, height) - Math.min(5, (available - rows * row) / 2);
                strips.add(new ScreenRectangle(left, end - controls, arrowSize, controls));
                arrows = List.of(new Arrow(-1, new ScreenRectangle(left, end - controls, arrowSize, arrowSize)),
                        new Arrow(1, new ScreenRectangle(left, end - arrowSize, arrowSize, arrowSize)));
            }
            return new RecipeBookTabLayout(all, favorites, List.copyOf(slots), arrows, List.copyOf(strips));
        }

        private Slot side(int gutter, int top, int row) {
            return new Slot(Edge.LEFT, new ScreenRectangle(x - gutter, top, gutter, row));
        }
    }
}
