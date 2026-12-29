package org.craftablemc.craftable.client.mixin;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.recipebook.RecipeBookPage;
import net.minecraft.client.gui.screens.recipebook.RecipeButton;
import net.minecraft.client.gui.screens.recipebook.RecipeCollection;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.craftablemc.craftable.client.recipebook.RecipeBookBrowser;
import org.craftablemc.craftable.client.recipebook.RecipeBookEntry;
import org.craftablemc.craftable.client.recipebook.RecipeBookProjection;
import org.craftablemc.craftable.client.recipebook.RecipeButtonPresentation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** 原版仍绘制物品和弹跳动画。记录画出的这一帧，直到重绑或下一次绘制。
 * Vanilla draws the item and its animation. Hold the displayed frame until rebind or the next draw. */
@Mixin(RecipeButton.class)
public abstract class RecipeButtonMixin extends AbstractWidget implements RecipeBookBrowser.Rotation {
    @Unique private RecipeButtonPresentation craftable$frame;
    @Unique private List<RecipeHolder<?>> craftable$renderRoutes;
    @Shadow private int currentIndex;
    @Shadow private float time;
    @Shadow private List<RecipeHolder<?>> getOrderedRecipes() { throw new AssertionError(); }
    @Shadow public abstract RecipeCollection getCollection();

    protected RecipeButtonMixin(int x, int y, int width, int height, Component message) { super(x, y, width, height, message); }

    @Override public RecipeButtonPresentation craftable$frame() { return craftable$frame; }

    @Override
    public void craftable$show(ResourceLocation recipe) {
        var frames = getOrderedRecipes();
        for (int i = 0; i < frames.size(); i++) {
            if (!frames.get(i).id().equals(recipe)) continue;
            currentIndex = i;
            time = i * RecipeButton.TICKS_TO_SWAP;
            break;
        }
    }

    @Inject(method = "init", at = @At("TAIL"))
    private void craftable$rebindIndex(RecipeCollection collection, RecipeBookPage page, CallbackInfo ci) {
        craftable$frame = null;
        if (collection instanceof RecipeBookEntry) currentIndex = 0;
    }

    @Inject(method = "renderWidget", at = @At("HEAD"), cancellable = true)
    private void craftable$validRender(GuiGraphics gui, int x, int y, float delta, CallbackInfo ci) {
        craftable$frame = null;
        craftable$renderRoutes = null;
        if (RecipeBookProjection.component(Minecraft.getInstance().screen) == null) return;
        var ordered = getOrderedRecipes();
        if (ordered.isEmpty()) ci.cancel();
        else if (getCollection() instanceof RecipeBookEntry) craftable$renderRoutes = ordered;
    }

    // 背景、物品和错位叠放共用原版本帧的排序。时间推进和 Ctrl 暂停仍归原版。
    // Share vanilla ordering for tint, item and stacking within this draw. Vanilla owns the clock and Ctrl pause.
    @Redirect(method = "renderWidget", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/screens/recipebook/RecipeButton;getOrderedRecipes()Ljava/util/List;"))
    private List<RecipeHolder<?>> craftable$reuseOrder(RecipeButton button) {
        return craftable$renderRoutes != null ? craftable$renderRoutes : getOrderedRecipes();
    }

    @Redirect(method = "renderWidget", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/GuiGraphics;blitSprite(Lnet/minecraft/resources/ResourceLocation;IIII)V"))
    private void craftable$background(GuiGraphics gui, ResourceLocation sprite, int x, int y, int width, int height) {
        if (!(getCollection() instanceof RecipeBookEntry entry) || !RecipeBookProjection.active()) {
            gui.blitSprite(sprite, x, y, width, height);
            return;
        }
        // 原版在背景之后才更新索引。用同一个已推进的时钟取即将画出的成品。
        // Vanilla updates the index just after the background. Read the same advanced clock.
        int index = Math.floorMod(Mth.floor(time / RecipeButton.TICKS_TO_SWAP), craftable$renderRoutes.size());
        craftable$frame = entry.presentation(craftable$renderRoutes.get(index));
        craftable$frame.visual().drawButton(gui, craftable$renderRoutes.size() > 1, x, y, width, height);
    }

    @Inject(method = "renderWidget", at = @At("TAIL"))
    private void craftable$overlays(GuiGraphics gui, int x, int y, float partialTick, CallbackInfo ci) {
        craftable$renderRoutes = null;
        if (craftable$frame != null) craftable$frame.drawOverlays(gui, getX(), getY());
    }

    @Inject(method = "getRecipe", at = @At("HEAD"), cancellable = true)
    private void craftable$validSelection(CallbackInfoReturnable<RecipeHolder<?>> ci) {
        if (RecipeBookProjection.component(Minecraft.getInstance().screen) == null) return;
        if (craftable$frame != null) ci.setReturnValue(craftable$frame.displayed());
        else {
            var ordered = getOrderedRecipes();
            ci.setReturnValue(ordered.isEmpty() ? null : ordered.get(Math.floorMod(currentIndex, ordered.size())));
        }
    }

    // 测量、新菜单同步或旁白可能早于首次绘制。只读预览不使这个格子可点击。
    // An early tooltip or narration may precede the first frame. Reading it cannot enable clicks.
    @Unique
    private RecipeButtonPresentation craftable$description(RecipeBookEntry entry) {
        if (craftable$frame != null) return craftable$frame;
        var ordered = getOrderedRecipes();
        return ordered.isEmpty() ? null : entry.presentation(ordered.get(Math.floorMod(currentIndex, ordered.size())));
    }

    @Inject(method = "getTooltipText", at = @At("HEAD"), cancellable = true)
    private void craftable$tooltip(CallbackInfoReturnable<List<Component>> ci) {
        if (RecipeBookProjection.component(Minecraft.getInstance().screen) == null) return;
        if (getCollection() instanceof RecipeBookEntry entry && RecipeBookProjection.active()) {
            var shown = craftable$description(entry);
            // 每次悬停都交给物品处理当前修饰键和进阶提示，不追加按钮说明。
            // Ask the item on each hover so modifiers and advanced tooltips stay live.
            ci.setReturnValue(shown == null ? new ArrayList<>() : Screen.getTooltipFromItem(Minecraft.getInstance(), shown.output()));
        } else if (!craftable$validIndex()) ci.setReturnValue(new ArrayList<>());
    }

    @Inject(method = "updateWidgetNarration", at = @At("HEAD"), cancellable = true)
    private void craftable$narrate(NarrationElementOutput output, CallbackInfo ci) {
        if (RecipeBookProjection.component(Minecraft.getInstance().screen) == null) return;
        if (getCollection() instanceof RecipeBookEntry entry && RecipeBookProjection.active()) {
            var shown = craftable$description(entry);
            if (shown != null) shown.narrate(output);
            ci.cancel();
        } else if (!craftable$validIndex()) ci.cancel();
    }

    // 退出增强、重载及换页的一帧内仍需保护原版索引。
    // Guard vanilla indices even during mode changes, reloads and page transitions.
    @Unique
    private boolean craftable$validIndex() {
        int size = getOrderedRecipes().size();
        if (size == 0) return false;
        currentIndex = Math.floorMod(currentIndex, size);
        return true;
    }
}
