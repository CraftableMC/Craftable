package org.craftablemc.craftable.client.recipebook;

import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinDef;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.recipebook.RecipeBookPage;
import net.minecraft.client.gui.screens.recipebook.RecipeButton;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.craftablemc.craftable.Craftable;
import org.lwjgl.glfw.GLFWNativeWin32;
import org.lwjgl.system.Platform;

/** 记录原版按钮实际送出的两层物品和底图，避免两种做法外观相同掩盖停播。
 * Record the actual button's layers and background. Identical icons alone cannot prove rotation. */
final class BookRotationChecks extends GuiGraphics {
    private boolean many, rear, front;

    private BookRotationChecks(Minecraft mc) { super(mc, mc.renderBuffers().bufferSource()); }

    static void verify(RecipeBookPage page, RecipeBookEntry entry, List<RecipeHolder<?>> ordered) {
        var button = new RecipeButton();
        button.init(entry, page);
        var mc = page.getMinecraft();
        var capture = new BookRotationChecks(mc);
        int size = ordered.size();
        if (size == 0) {
            capture.draw(button, 1, null, false, false);
            return;
        }
        boolean stack = size > 1 && entry.hasSingleResultItem();
        for (int n = 0; n < size; n++) {
            capture.draw(button, n == 0 ? 0 : RecipeButton.TICKS_TO_SWAP, ordered.get(n), size > 1, stack);
        }
        capture.draw(button, RecipeButton.TICKS_TO_SWAP - 1, ordered.getLast(), size > 1, stack);
        // 只向测试客户端自己的窗口同步送 Ctrl，绝不向桌面发全局按键。
        // Send Ctrl only to this test client's own window. Never inject a desktop-wide keystroke.
        if (size == 2 && stack && Platform.get() == Platform.WINDOWS) {
            var window = new WinDef.HWND(Pointer.createConstant(GLFWNativeWin32.glfwGetWin32Window(mc.getWindow().getWindow())));
            var control = new WinDef.WPARAM(0x11);
            try {
                User32.INSTANCE.SendMessage(window, 0x100, control, new WinDef.LPARAM(0x001D0001));
                if (!Screen.hasControlDown()) throw new AssertionError("GLFW missed Ctrl down");
                capture.draw(button, 30, ordered.getLast(), true, true);
            } finally {
                User32.INSTANCE.SendMessage(window, 0x101, control, new WinDef.LPARAM(0xC01D0001L));
            }
            if (Screen.hasControlDown()) throw new AssertionError("GLFW missed Ctrl up");
            Craftable.LOGGER.info("BOOK_CTRL paused at {}", ordered.getLast().id());
        }
        capture.draw(button, 1, ordered.getFirst(), size > 1, stack);
    }

    private void draw(RecipeButton button, float ticks, RecipeHolder<?> expected, boolean multiple, boolean stack) {
        many = rear = front = false;
        button.renderWidget(this, -1, -1, ticks);
        var frame = ((RecipeBookBrowser.Rotation) button).craftable$frame();
        if (button.getRecipe() != expected || (frame == null ? null : frame.displayed()) != expected
                || many != multiple || rear != stack || front != (expected != null))
            throw new AssertionError("Unexpected frame, stack or background for " + expected);
        if (expected != null) BookTooltipChecks.verifyItem(button);
    }

    @Override public void blitSprite(ResourceLocation sprite, int x, int y, int width, int height) {
        if (sprite.getPath().startsWith("recipe_book/slot_many_")) many = true;
    }
    @Override public void renderItem(ItemStack item, int x, int y, int seed, int depth) {
        if (x != 5 || y != 5 || depth != 10 || rear) throw new AssertionError("Wrong secondary item offset");
        rear = true;
    }
    @Override public void renderFakeItem(ItemStack item, int x, int y) {
        if (x != (rear ? 3 : 4) || y != x || front) throw new AssertionError("Wrong primary item offset");
        front = true;
    }
}
