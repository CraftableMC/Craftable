package org.craftablemc.craftable.client;

import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeType;
import net.neoforged.neoforge.common.ModConfigSpec;
import net.neoforged.neoforge.network.PacketDistributor;
import org.craftablemc.craftable.config.ConfigSettings;
import org.craftablemc.craftable.config.CraftableServerConfig;
import org.craftablemc.craftable.network.CreateRecipeRequestPayload;
import org.craftablemc.craftable.planner.CraftRequest;

final class TimedOrderFixture {
    private TimedOrderFixture() {}

    @SuppressWarnings("unchecked")
    static ModConfigSpec.ConfigValue<Boolean> compressionSetting() {
        return (ModConfigSpec.ConfigValue<Boolean>) ConfigSettings.values(CraftableServerConfig.SPEC).stream()
                .filter(value -> value.getPath().getLast().equals("timeCompression")).findFirst().orElseThrow();
    }

    static ResourceLocation stoneRecipe(Minecraft mc) {
        return mc.level.getRecipeManager().getAllRecipesFor(RecipeType.SMELTING).stream()
                .filter(r -> r.value().getResultItem(mc.level.registryAccess()).is(Items.STONE)
                        && r.value().getIngredients().getFirst().test(new ItemStack(Items.COBBLESTONE)))
                .findFirst().orElseThrow().id();
    }

    static void start(ResourceLocation recipe) {
        PacketDistributor.sendToServer(new CreateRecipeRequestPayload(recipe, ClientRequestSequence.next(), -1,
                false, CraftRequest.PartialPolicy.NEVER));
    }
}
