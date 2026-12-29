package org.craftablemc.craftable.client.recipebook;

import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.item.component.CustomData;

/** 用当前注册表和独立临时文件验证收藏，不读写玩家的实际收藏。
 * Round-trip favorites with live registries and an isolated file, leaving the player's favorites alone. */
public final class RecipeFavoriteChecks {
    private RecipeFavoriteChecks() {}

    public static void verify(HolderLookup.Provider registries) throws IOException {
        var directory = Files.createTempDirectory("craftable-favorites-");
        var file = directory.resolve("favorites.nbt");
        try {
            var unavailable = new CompoundTag();
            unavailable.putString("id", "missing_favorites_probe:absent");
            var list = new ListTag();
            list.add(unavailable);
            var root = new CompoundTag();
            root.put("Items", list);
            NbtIo.write(root, file);

            var water = PotionContents.createItemStack(Items.POTION, Potions.WATER);
            var awkward = PotionContents.createItemStack(Items.POTION, Potions.AWKWARD);
            var ingot = new ItemStack(Items.IRON_INGOT);
            var first = new RecipeFavorites(registries, file);
            require(!first.change(ItemStack.EMPTY) && first.change(water) && first.change(ingot.copyWithCount(9)),
                    "Could not add favorites to the fixture");
            var second = new RecipeFavorites(registries, file);
            require(second.has(ingot) && second.has(water) && !second.has(awkward),
                    "Favorite matching lost components or included recipe yield");
            require(second.change(awkward) && second.change(water) && second.change(ingot),
                    "Failed to toggle a reloaded favorite");
            var third = new RecipeFavorites(registries, file);
            require(!third.has(ingot) && !third.has(water) && third.has(awkward)
                    && NbtIo.read(file).getList("Items", Tag.TAG_COMPOUND).contains(unavailable),
                    "Removing one favorite lost another variant or an absent mod's entry");

            var saved = Files.readAllBytes(file);
            var oversized = new ItemStack(Items.PAPER);
            var data = new CompoundTag();
            data.putByteArray("padding", new byte[1 << 20]);
            oversized.set(DataComponents.CUSTOM_DATA, CustomData.of(data));
            require(!third.change(oversized) && !third.has(oversized) && third.has(awkward)
                    && Arrays.equals(saved, Files.readAllBytes(file)),
                    "Oversized favorite unexpectedly changed saved or visible results");
        } finally {
            Files.deleteIfExists(file);
            Files.deleteIfExists(directory);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
