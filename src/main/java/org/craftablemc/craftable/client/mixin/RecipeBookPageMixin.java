package org.craftablemc.craftable.client.mixin;

import net.minecraft.client.gui.screens.recipebook.RecipeBookPage;
import net.minecraft.client.gui.screens.recipebook.RecipeButton;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.craftablemc.craftable.client.recipebook.RecipeBookBrowser;
import org.craftablemc.craftable.client.recipebook.RecipeBookEntry;
import org.craftablemc.craftable.client.recipebook.RecipeBookProjection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(RecipeBookPage.class)
abstract class RecipeBookPageMixin {
    @Shadow public abstract void setInvisible();
    @Shadow private RecipeButton hoveredButton;

    // 翻页和筛选会复用同一按钮。重绘之前，旧的悬停位置不能对新成品发出制作请求。
    // Reused buttons must not inherit a craft shortcut from the previous page before their first draw.
    @Inject(method = "updateButtonsForPage", at = @At("HEAD"))
    private void craftable$forgetHover(CallbackInfo ci) {
        if (RecipeBookProjection.active()) hoveredButton = null;
    }

    // 增强模式接手时，原版已打开的小窗也不能继续收鼠标或盖在详情上。
    // An open vanilla popup must stop drawing and receiving clicks when enhancements take over.
    @Inject(method = "render", at = @At("HEAD"))
    private void craftable$hideVanillaPopup(CallbackInfo ci) {
        if (RecipeBookProjection.active()) setInvisible();
    }

    @Inject(method = "mouseClicked", at = @At("HEAD"))
    private void craftable$clearVanillaPopupBeforeInput(CallbackInfoReturnable<Boolean> ci) {
        if (RecipeBookProjection.active()) setInvisible();
    }

    @Redirect(method = "mouseClicked", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/screens/recipebook/RecipeButton;isOnlyOption()Z"))
    private boolean craftable$skipVanillaAlternatives(RecipeButton button) {
        return RecipeBookProjection.active() || button.isOnlyOption();
    }

    // 只改左键交给原版页面的配方。轮播仍读原帧，点击时不重新选路。
    // Redirect only the page's left click. Keep the displayed route intact and never resolve again on input.
    @Redirect(method = "mouseClicked", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/screens/recipebook/RecipeButton;getRecipe()Lnet/minecraft/world/item/crafting/RecipeHolder;"))
    private RecipeHolder<?> craftable$leftClick(RecipeButton button) {
        if (!RecipeBookProjection.active() || !(button.getCollection() instanceof RecipeBookEntry entry))
            return button.getRecipe();
        var frame = ((RecipeBookBrowser.Rotation) button).craftable$frame();
        return frame == null ? null : entry.leftClick(frame);
    }
}
