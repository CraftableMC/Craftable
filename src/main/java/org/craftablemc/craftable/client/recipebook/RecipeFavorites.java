package org.craftablemc.craftable.client.recipebook;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackLinkedSet;
import net.neoforged.fml.loading.FMLPaths;
import org.craftablemc.craftable.Craftable;

/** 客户端只收藏成品。配方、产量和可行性仍来自当前允许浏览的目录。
 * Client-only favorites identify results. Recipes, yields and availability come from the current permitted catalog. */
public final class RecipeFavorites {
    private static final int MAX_ENTRIES = 1024;
    private static final int MAX_BYTES = 1 << 20;
    private static RecipeFavorites current;
    private static long revision;

    private final HolderLookup.Provider registries;
    private final Path file;
    private final Set<ItemStack> items = ItemStackLinkedSet.createTypeAndComponentsSet();
    private final List<Entry> entries = new ArrayList<>();
    private boolean writable;

    private record Entry(ItemStack item, Tag encoded) {}

    public static void bind(HolderLookup.Provider registries) {
        if (current != null && current.registries == registries) return;
        current = new RecipeFavorites(registries, FMLPaths.CONFIGDIR.get().resolve("craftable-favorites.nbt"));
        revision++;
    }

    public static void clear() {
        current = null;
        revision++;
    }

    public static long revision() { return revision; }

    public static boolean contains(ItemStack result) {
        return current != null && current.has(result);
    }

    /** 只有成功保存才刷新浏览列表。 / Publish a new browse revision only after a successful save. */
    public static boolean toggle(ItemStack result) {
        if (current == null || !current.change(result)) return false;
        revision++;
        return true;
    }

    RecipeFavorites(HolderLookup.Provider registries, Path file) {
        this.registries = registries;
        this.file = file;
        try {
            if (!Files.notExists(file)) {
                var root = read(file);
                if (!(root.get("Items") instanceof ListTag list) || list.size() > MAX_ENTRIES
                        || !list.isEmpty() && list.getElementType() != Tag.TAG_COMPOUND)
                    throw new IOException("Invalid favorites list");
                var ops = registries.createSerializationContext(NbtOps.INSTANCE);
                for (var raw : list) {
                    // 暂时缺少模组或注册项时原样保留，绝不按物品名退回另一种成品。
                    // Preserve absent mods' entries verbatim. Never substitute a different variant by item ID.
                    var item = ItemStack.SINGLE_ITEM_CODEC.parse(ops, raw).result().orElse(ItemStack.EMPTY);
                    if (item.isEmpty() || items.add(item)) entries.add(new Entry(item, raw));
                }
            }
            writable = true;
        } catch (IOException | RuntimeException failure) {
            items.clear();
            entries.clear();
            Craftable.LOGGER.warn("Cannot read recipe favorites, keeping the original file", failure);
        }
    }

    boolean has(ItemStack result) {
        return !result.isEmpty() && items.contains(result);
    }

    boolean change(ItemStack result) {
        if (!writable || result.isEmpty()) return false;
        try {
            boolean remove = has(result);
            var next = new ArrayList<>(entries);
            if (remove) {
                next.removeIf(entry -> ItemStack.isSameItemSameComponents(entry.item(), result));
            } else {
                if (next.size() >= MAX_ENTRIES) return false;
                // 不持久化产量。不能无损保存的组件不能让不同成品共用一个收藏。
                // Ignore yield. Reject lossy component codecs rather than aliasing two results after reload.
                var ops = registries.createSerializationContext(NbtOps.INSTANCE);
                var raw = ItemStack.SINGLE_ITEM_CODEC.encodeStart(ops, result).getOrThrow();
                var restored = ItemStack.SINGLE_ITEM_CODEC.parse(ops, raw).getOrThrow();
                if (!ItemStack.isSameItemSameComponents(restored, result)) return false;
                next.add(new Entry(restored, raw));
            }
            var list = new ListTag();
            for (var entry : next) list.add(entry.encoded());
            var root = new CompoundTag();
            root.put("Items", list);
            if (root.sizeInBytes() > MAX_BYTES) return false;
            var temporary = Files.createTempFile(file.getParent(), "craftable-favorites-", ".tmp");
            try {
                NbtIo.write(root, temporary);
                if (!root.equals(read(temporary))) return false;
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temporary);
            }
            entries.clear();
            entries.addAll(next);
            if (remove) items.remove(result);
            else items.add(next.getLast().item());
            return true;
        } catch (IOException | RuntimeException failure) {
            Craftable.LOGGER.warn("Cannot save recipe favorites", failure);
            return false;
        }
    }

    private static CompoundTag read(Path path) throws IOException {
        if (Files.size(path) > MAX_BYTES) throw new IOException("Recipe favorites exceed size limit");
        try (var input = new DataInputStream(new BufferedInputStream(Files.newInputStream(path)))) {
            return NbtIo.read(input, NbtAccounter.create(MAX_BYTES));
        }
    }
}
