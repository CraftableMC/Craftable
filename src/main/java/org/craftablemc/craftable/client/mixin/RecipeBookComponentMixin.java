package org.craftablemc.craftable.client.mixin;

import java.util.List;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.ClientRecipeBook;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.recipebook.RecipeBookComponent;
import net.minecraft.client.gui.screens.recipebook.RecipeBookPage;
import net.minecraft.client.gui.screens.recipebook.RecipeBookTabButton;
import net.minecraft.world.inventory.RecipeBookMenu;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.craftablemc.craftable.client.CraftingPlanOverlay;
import org.craftablemc.craftable.client.recipebook.RecipeBookProjection;
import org.craftablemc.craftable.client.recipebook.RecipeButtonTargetResolver;
import org.craftablemc.craftable.menu.AmbientInventoryMenu;
import org.craftablemc.craftable.client.recipebook.RecipeBookBrowser;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Redirect;

/** 中文：原版配方书的声明式 Mixin 接入，保留页面连续性并防止向实际 2x2 菜单放入 3x3 幽灵配方。
 * 注入由 Mixin 配置装配而非普通调用；稳定排序只修改显示集合，不改变解锁或执行规则。
 * English: Declarative vanilla recipe-book hooks preserve page continuity and prevent placing a 3x3 ghost into an actual 2x2 menu.
 * Mixin configuration, not normal calls, installs these hooks; stable ordering affects display collections, not unlock or execution rules. */
@Mixin(RecipeBookComponent.class)
public abstract class RecipeBookComponentMixin implements RecipeBookBrowser.Host {
    @Shadow protected RecipeBookMenu<?, ?> menu;
    @Shadow private ClientRecipeBook book;
    @Shadow private int width;
    @Shadow private int height;
    @Shadow private EditBox searchBox;
    @Shadow @Final private List<RecipeBookTabButton> tabButtons;
    @Shadow @Final private RecipeBookPage recipeBookPage;
    @Shadow public abstract boolean isVisible();
    @Shadow public abstract void recipesUpdated();
    @Unique private RecipeBookBrowser craftable$view;

    @Override
    public RecipeBookBrowser craftable$browser() {
        if (craftable$view == null) craftable$view = new RecipeBookBrowser((RecipeBookComponent) (Object) this);
        return craftable$view;
    }

    @Inject(method = "initVisuals", at = @At("HEAD"))
    private void craftable$newLayout(CallbackInfo ci) {
        if (craftable$view != null) craftable$view.resized();
    }

    @Inject(method = "updateCollections", at = @At("HEAD"), cancellable = true)
    private void craftable$results(boolean reset, CallbackInfo ci) {
        if (!RecipeBookProjection.active()) {
            craftable$view = null;
            return;
        }
        var browser = craftable$browser();
        browser.tabs().position(searchBox.getX() - 25, searchBox.getY() - 13, width, height);
        browser.update(recipeBookPage, menu, searchBox.getValue());
        ci.cancel();
    }

    @Inject(method = "updateTabs", at = @At("HEAD"), cancellable = true)
    private void craftable$categories(CallbackInfo ci) {
        if (!RecipeBookProjection.active()) return;
        for (var tab : tabButtons) tab.visible = false;
        ci.cancel();
    }

    @Unique
    private boolean craftable$showTabs() {
        return isVisible() && craftable$view != null && RecipeBookProjection.active();
    }

    @Inject(method = "tick", at = @At("TAIL"))
    private void craftable$modeChanged(CallbackInfo ci) {
        if (isVisible() && (craftable$view != null) != RecipeBookProjection.active()) recipesUpdated();
    }

    @Inject(method = "render", at = @At("TAIL"))
    private void craftable$drawTabs(GuiGraphics gui, int x, int y, float tick, CallbackInfo ci) {
        if (craftable$showTabs()) craftable$view.tabs().render(gui, x, y);
    }

    @Inject(method = "renderTooltip", at = @At("HEAD"), cancellable = true)
    private void craftable$tabTooltip(GuiGraphics gui, int left, int top, int x, int y, CallbackInfo ci) {
        if (craftable$showTabs() && craftable$view.tabs().tooltip(gui, x, y)) ci.cancel();
    }

    @Inject(method = "mouseClicked", at = @At("HEAD"), cancellable = true)
    private void craftable$click(double x, double y, int button, CallbackInfoReturnable<Boolean> ci) {
        if (!craftable$showTabs()) return;
        if (craftable$view.tabs().click(x, y, button)) {
            searchBox.setFocused(false);
            ci.setReturnValue(true);
        } else if (craftable$view.interceptProductClick(recipeBookPage, x, y, button)) {
            recipesUpdated();
            ci.setReturnValue(true);
        }
    }

    @Inject(method = "hasClickedOutside", at = @At("HEAD"), cancellable = true)
    private void craftable$inside(double x, double y, int left, int top, int w, int h, int button, CallbackInfoReturnable<Boolean> ci) {
        if (craftable$showTabs() && craftable$view.tabs().over(x, y)) ci.setReturnValue(false);
    }

    @Inject(method = "keyPressed", at = @At("HEAD"), cancellable = true)
    private void craftable$tabKeys(int key, int scan, int modifiers, CallbackInfoReturnable<Boolean> ci) {
        if (craftable$showTabs() && !searchBox.isFocused() && craftable$view.tabs().keyPressed(key, modifiers))
            ci.setReturnValue(true);
    }

    @Inject(method = "updateNarration", at = @At("TAIL"))
    private void craftable$narrateTabs(NarrationElementOutput output, CallbackInfo ci) {
        if (craftable$showTabs()) output.add(NarratedElementType.POSITION, craftable$view.tabs().narration());
    }

    @ModifyVariable(method = "renderGhostRecipe", at = @At("HEAD"), argsOnly = true)
    private boolean craftable$compactResultGhost(boolean largeResultSlot) {
        // 中文：网格尺寸不决定输出框尺寸：本模组 3x3 菜单仍用背包紧凑输出框；其他菜单保留原版标志。
        // Grid dimensions and result-frame size are independent: our real 3x3
        // menu uses the inventory's compact output, not CraftingScreen's 24px
        // ghost highlight. Keep the incoming vanilla flag for every other menu.
        return !(menu instanceof AmbientInventoryMenu) && largeResultSlot;
    }

    @Redirect(method = "mouseClicked", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/multiplayer/MultiPlayerGameMode;handlePlaceRecipe(ILnet/minecraft/world/item/crafting/RecipeHolder;Z)V"))
    private void craftable$validGhostGrid(MultiPlayerGameMode gameMode, int id, RecipeHolder<?> recipe, boolean shift) {
        // 原版只在配方已解锁且合成格匹配时能填放或显示虚影，其余路线打开只读详情。
        // Vanilla can place or show ghosts only for unlocked recipes that fit the grid. Other routes open read-only details.
        if (RecipeBookProjection.active() && (!(recipe.value() instanceof CraftingRecipe) || !book.contains(recipe)
                || !recipe.value().canCraftInDimensions(menu.getGridWidth(), menu.getGridHeight()))) {
            var page = ((RecipeBookComponentAccessor) this).craftable$getRecipeBookPage();
            CraftingPlanOverlay.open(Minecraft.getInstance().screen, recipe.id(), false,
                    RecipeButtonTargetResolver.outputVariants(page.getLastClickedRecipeCollection(), recipe));
            return;
        }
        gameMode.handlePlaceRecipe(id, recipe, shift);
    }
}
