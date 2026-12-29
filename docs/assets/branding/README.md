# Craftable Icon Assets

## English

- `craftable-icon-source-20x18.png`: 20×18 original pixel artwork, adapted from the vanilla Minecraft recipe book icon by removing the background and adding a double-layered golden upgrade arrow.
- `craftable-icon-1000-transparent.png`: 1000×1000 transparent icon, enlarged 40× using nearest-neighbor interpolation and centered with transparent padding.
- `craftable-avatar-500.png`: 500×500 avatar version with a light-colored background.

The mod uses `src/main/resources/icon.png` as its icon. Its content is identical to `craftable-icon-1000-transparent.png`.

**Editing:** Modify the 20×18 original pixel artwork and regenerate the high-resolution assets. Avoid using the small original directly as the mod's display icon, as in-game scaling will cause the image to become blurry.

**Attribution:** The original recipe book artwork comes from Minecraft. The associated intellectual property rights belong to Mojang Studios and Microsoft.

### Recipe book favorites

The two gold stars were drawn pixel by pixel at their in-game sizes. Keep each original PNG below identical to its corresponding in-game sprite.

| Original | GUI sprite |
|---|---|
| [Favorites tab, 16×16](craftable-favorites-tab-source-16x16.png) | [favorites.png](../../../src/main/resources/assets/craftable/textures/gui/sprites/recipe_book/favorites.png) |
| [Favorite product badge, 7×7](craftable-favorite-badge-source-7x7.png) | [favorite_badge.png](../../../src/main/resources/assets/craftable/textures/gui/sprites/recipe_book/favorite_badge.png) |

### Recipe book status badges

Each badge fits on a transparent 7×7 canvas, including its shadow. Offset the white symbol (`#FFFFFFFF`) by one pixel down and right to draw the dark gray shadow (`#AA333333`, ARGB). The three dots do not animate.

| Status | Original | GUI sprite |
|---|---|---|
| Can craft | [`+`](craftable-status-craftable-source-7x7.png) | [status_craftable.png](../../../src/main/resources/assets/craftable/textures/gui/sprites/recipe_book/status_craftable.png) |
| Can prepare part of the recipe | [`~`](craftable-status-partial-source-7x7.png) | [status_partial.png](../../../src/main/resources/assets/craftable/textures/gui/sprites/recipe_book/status_partial.png) |
| Can't craft | [`!`](craftable-status-blocked-source-7x7.png) | [status_blocked.png](../../../src/main/resources/assets/craftable/textures/gui/sprites/recipe_book/status_blocked.png) |
| Not determined | [`?`](craftable-status-unknown-source-7x7.png) | [status_unknown.png](../../../src/main/resources/assets/craftable/textures/gui/sprites/recipe_book/status_unknown.png) |
| Checking | [`…`](craftable-status-checking-source-7x7.png) | [status_checking.png](../../../src/main/resources/assets/craftable/textures/gui/sprites/recipe_book/status_checking.png) |

## 简体中文

- `craftable-icon-source-20x18.png`：20×18 原始像素图，基于 Minecraft 原版配方书图标修改，移除背景并添加双层金色升级箭头。
- `craftable-icon-1000-transparent.png`：1000×1000 透明图标，使用最近邻插值放大 40 倍，并通过透明留白居中。
- `craftable-avatar-500.png`：500×500 浅色背景头像版本。

模组使用 `src/main/resources/icon.png` 作为图标，其内容与 `craftable-icon-1000-transparent.png` 完全一致。

**编辑说明：** 请修改 20×18 原始像素图，并重新生成高清资源。避免直接将小尺寸原图作为模组展示图标，因为游戏内缩放会导致图片模糊。

**素材归属：** 原始配方书图案来自 Minecraft，相关知识产权归 Mojang Studios 和 Microsoft 所有。

### 配方书收藏图标

两颗金星都用透明背景，分别按游戏里的实际尺寸逐像素绘制。下列原稿和游戏贴图请成对更新，保持文件内容一致。

| 原稿 | 游戏贴图 |
|---|---|
| [收藏页签，16×16](craftable-favorites-tab-source-16x16.png) | [favorites.png](../../../src/main/resources/assets/craftable/textures/gui/sprites/recipe_book/favorites.png) |
| [成品收藏角标，7×7](craftable-favorite-badge-source-7x7.png) | [favorite_badge.png](../../../src/main/resources/assets/craftable/textures/gui/sprites/recipe_book/favorite_badge.png) |

### 配方书状态角标

每个角标连同投影占 7×7 像素，背景透明。白色图案（`#FFFFFFFF`）向右、向下各移一像素，就是深灰色投影（`#AA333333`，ARGB）的位置。三个点不做动画。

| 状态 | 原稿 | 游戏贴图 |
|---|---|---|
| 可合成 | [`+`](craftable-status-craftable-source-7x7.png) | [status_craftable.png](../../../src/main/resources/assets/craftable/textures/gui/sprites/recipe_book/status_craftable.png) |
| 可部分准备 | [`~`](craftable-status-partial-source-7x7.png) | [status_partial.png](../../../src/main/resources/assets/craftable/textures/gui/sprites/recipe_book/status_partial.png) |
| 不可合成 | [`!`](craftable-status-blocked-source-7x7.png) | [status_blocked.png](../../../src/main/resources/assets/craftable/textures/gui/sprites/recipe_book/status_blocked.png) |
| 尚未确定 | [`?`](craftable-status-unknown-source-7x7.png) | [status_unknown.png](../../../src/main/resources/assets/craftable/textures/gui/sprites/recipe_book/status_unknown.png) |
| 正在检查 | [`…`](craftable-status-checking-source-7x7.png) | [status_checking.png](../../../src/main/resources/assets/craftable/textures/gui/sprites/recipe_book/status_checking.png) |
