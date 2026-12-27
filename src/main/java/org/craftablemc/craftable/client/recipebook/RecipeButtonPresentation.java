package org.craftablemc.craftable.client.recipebook;

import com.mojang.blaze3d.systems.RenderSystem;
import java.util.List;
import java.util.Locale;
import javax.annotation.Nullable;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.craftablemc.craftable.Craftable;
import org.craftablemc.craftable.api.CraftingResultCode;
import org.craftablemc.craftable.client.CraftableKeyMappings;

/** 本帧绘出的成品。刷新只能沿用底色，不能借用过期原因，更不授予执行权限。
 * The drawn product. Refresh may retain its tint, never a stale reason or permission to craft. */
public record RecipeButtonPresentation(RecipeHolder<?> displayed, RecipeHolder<?> recipe, ItemStack output, RecipeButtonVisualState visual,
        Badge badge, @Nullable CraftingResultCode reason, boolean favorite) {
    private static final ResourceLocation STAR = Craftable.id("recipe_book/favorite_badge");

    public enum Badge {
        CRAFTABLE, PARTIAL, BLOCKED, UNKNOWN, CHECKING;

        private final ResourceLocation sprite = ResourceLocation.fromNamespaceAndPath(
                Craftable.MOD_ID, "recipe_book/status_" + name().toLowerCase(Locale.ROOT));
    }

    static RecipeButtonPresentation of(RecipeHolder<?> displayed, RecipeHolder<?> recipe, ItemStack output, RecipeButtonTargetResolver.Choice choice,
            boolean readyVariant, List<RecipeHolder<?>> routes) {
        if (ClientBrowsePlanner.catalogLimited())
            return new RecipeButtonPresentation(displayed, recipe, output, RecipeButtonVisualState.UNKNOWN, Badge.UNKNOWN,
                    CraftingResultCode.SEARCH_BUDGET_EXCEEDED, RecipeFavorites.contains(output));
        var badge = choice.badge();
        var tint = choice.visual();
        var diagnostic = ClientBrowsePlanner.diagnosing();
        if (choice.unchecked() != null && ClientBrowsePlanner.queued(choice.unchecked())) {
            badge = Badge.CHECKING;
        } else if (diagnostic != null && badge == Badge.BLOCKED) {
            for (var route : routes) if (diagnostic.equals(route.id())) {
                badge = Badge.CHECKING;
                break;
            }
        }
        if (badge == Badge.BLOCKED && readyVariant) tint = RecipeButtonVisualState.OTHER_VARIANT_CRAFTABLE;
        return new RecipeButtonPresentation(displayed, recipe, output, tint, badge, badge == Badge.CHECKING ? null : choice.reason(),
                RecipeFavorites.contains(output));
    }

    public void drawOverlays(GuiGraphics gui, int x, int y) {
        gui.pose().pushPose();
        RenderSystem.enableBlend();
        try {
            // 角标包含投影，25 像素按钮两侧各留一像素。
            // Both 7px sprites include their shadow and sit one pixel inside the 25px button.
            gui.pose().translate(0, 0, 250);
            if (favorite) gui.blitSprite(STAR, x + 1, y + 1, 7, 7);
            gui.blitSprite(badge.sprite, x + 17, y + 1, 7, 7);
        } finally {
            RenderSystem.disableBlend();
            gui.pose().popPose();
        }
    }

    // 只在悬停或旁白需要时拼装文字。每次只给一个当前结论。
    // Construct text only on demand, with exactly one current verdict.
    Component verdict() {
        return switch (badge) {
            case CHECKING -> Component.translatable("tooltip.craftable.pending");
            case UNKNOWN -> Component.translatable(reason == CraftingResultCode.SEARCH_BUDGET_EXCEEDED
                    ? "reason.craftable.search_budget_exceeded" : "status.craftable.limited");
            case BLOCKED -> Component.translatable("tooltip.craftable.blocked_reason",
                    Component.translatable("status.craftable.blocked"),
                    Component.translatable("reason.craftable." + reason.name().toLowerCase(Locale.ROOT)));
            case PARTIAL -> Component.translatable("status.craftable.partial");
            case CRAFTABLE -> Component.translatable("status.craftable.craftable");
        };
    }

    private Component favoriteHint() {
        return Component.translatable(favorite ? "screen.craftable.book.unfavorite" : "screen.craftable.book.favorite");
    }

    public void appendTooltip(List<Component> lines) {
        lines.add(verdict());
        if (visual == RecipeButtonVisualState.OTHER_VARIANT_CRAFTABLE)
            lines.add(Component.translatable("tooltip.craftable.other_variant_craftable"));
        var create = Component.translatable("tooltip.craftable.create_one", CraftableKeyMappings.CREATE_ONE.getTranslatedKeyMessage());
        if (output.getCount() > 1) create.append(" ×" + output.getCount());
        lines.add(create);
        lines.add(Component.translatable("tooltip.craftable.recipe_details", CraftableKeyMappings.CREATE_ONE.getTranslatedKeyMessage()));
        lines.add(favoriteHint());
    }

    public void narrate(NarrationElementOutput out) {
        out.add(NarratedElementType.TITLE, Component.translatable("narration.recipe", output.getHoverName()));
        var hint = Component.literal("×" + output.getCount() + " ").append(verdict());
        if (visual == RecipeButtonVisualState.OTHER_VARIANT_CRAFTABLE)
            hint.append(" ").append(Component.translatable("tooltip.craftable.other_variant_craftable"));
        out.add(NarratedElementType.HINT, hint.append(" ").append(favoriteHint()));
        out.add(NarratedElementType.USAGE, Component.translatable("narration.button.usage.hovered"),
                Component.translatable("tooltip.craftable.create_one", CraftableKeyMappings.CREATE_ONE.getTranslatedKeyMessage()),
                Component.translatable("tooltip.craftable.recipe_details", CraftableKeyMappings.CREATE_ONE.getTranslatedKeyMessage()));
    }
}
