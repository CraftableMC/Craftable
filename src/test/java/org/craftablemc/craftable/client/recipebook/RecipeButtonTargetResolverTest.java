package org.craftablemc.craftable.client.recipebook;

import static org.junit.jupiter.api.Assertions.*;

import net.minecraft.resources.ResourceLocation;
import org.craftablemc.craftable.api.CraftingResultCode;
import org.craftablemc.craftable.api.CraftingStatus;
import org.craftablemc.craftable.client.recipebook.RecipeButtonPresentation.Badge;
import org.craftablemc.craftable.planner.CraftRequest;
import org.craftablemc.craftable.planner.SearchResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 用真实状态表核对同成品路线，不借用另一种材质的状态。
 * Use the actual display store and only routes to the same product. */
class RecipeButtonTargetResolverTest {
    private static final ResourceLocation A = ResourceLocation.withDefaultNamespace("stick");
    private static final ResourceLocation B = ResourceLocation.withDefaultNamespace("stick_from_bamboo_item");

    @BeforeEach void open() { ClientRecipeStatusStore.beginLocal(); }
    @AfterEach void close() { ClientRecipeStatusStore.clear(); }

    private static RecipeButtonTargetResolver.Choice choice(ResourceLocation... ids) {
        return RecipeButtonTargetResolver.choose(ids.length, i -> ids[i]);
    }

    private static void put(ResourceLocation id, CraftingResultCode code) {
        var status = switch (code) {
            case CREATED -> CraftingStatus.CRAFTABLE;
            case PARTIAL_CREATED -> CraftingStatus.PARTIAL;
            default -> CraftingStatus.BLOCKED;
        };
        ClientRecipeStatusStore.completeLocal(id, status, code, null, status == CraftingStatus.PARTIAL);
    }

    @Test void firstCheckDoesNotPublishFallbackFailure() {
        var first = choice(A, B);
        assertEquals(Badge.CHECKING, first.badge());
        assertEquals(RecipeButtonVisualState.UNKNOWN, first.visual());
        assertNull(first.reason());
        ClientRecipeStatusStore.authorizeLocal(true);
        assertEquals(A, choice(A).unchecked());
        assertEquals(Badge.UNKNOWN, choice(A).badge());
        assertNull(choice(A).reason());
        assertThrows(IllegalArgumentException.class, () -> choice());
    }

    @Test void oneRefusalIsNotARefusalForEveryRoute() {
        ClientRecipeStatusStore.authorizeLocal(true);
        put(A, CraftingResultCode.MISSING_INGREDIENTS);
        assertEquals(B, choice(A, B).unchecked());
        assertEquals(RecipeButtonVisualState.UNKNOWN, choice(A, B).visual());
        assertNull(choice(A, B).reason());
        put(B, CraftingResultCode.NO_OUTPUT_SPACE);
        var result = choice(A, B);
        assertEquals(1, result.index());
        assertEquals(Badge.BLOCKED, result.badge());
        assertEquals(CraftingResultCode.NO_OUTPUT_SPACE, result.reason());
        assertEquals(0, choice(B, A).index());
    }

    @Test void successfulRouteIsEnoughEvenWhenOthersAreUnresolved() {
        ClientRecipeStatusStore.authorizeLocal(true);
        put(B, CraftingResultCode.CREATED);
        assertEquals(Badge.CRAFTABLE, choice(A, B).badge());
        assertEquals(1, choice(A, B).index());
        put(A, CraftingResultCode.SEARCH_BUDGET_EXCEEDED);
        assertEquals(Badge.CRAFTABLE, choice(A, B).badge());
        assertEquals(RecipeButtonVisualState.CRAFTABLE, choice(B, A).visual());
        assertEquals(0, choice(B, A).index());
    }

    @Test void partialIsDifferentFromRefreshAndBeatsCapacityFailure() {
        ClientRecipeStatusStore.authorizeLocal(true);
        put(A, CraftingResultCode.NO_OUTPUT_SPACE);
        put(B, CraftingResultCode.PARTIAL_CREATED);
        var result = choice(A, B);
        assertEquals(1, result.index());
        assertEquals(Badge.PARTIAL, result.badge());
        assertEquals(RecipeButtonVisualState.PARTIAL, result.visual());
        ClientRecipeStatusStore.beginRefresh();
        var refreshing = choice(A, B);
        assertEquals(Badge.CHECKING, refreshing.badge());
        assertEquals(RecipeButtonVisualState.PARTIAL, refreshing.visual());
        assertNull(refreshing.reason());
        ClientRecipeStatusStore.authorizeLocal(true);
        put(A, CraftingResultCode.CREATED);
        assertEquals(Badge.CRAFTABLE, choice(B, A).badge());
    }

    @Test void expirationRetainsTintButNeverTheOldReason() {
        ClientRecipeStatusStore.authorizeLocal(true);
        put(A, CraftingResultCode.MISSING_FUEL);
        assertEquals(CraftingResultCode.MISSING_FUEL, choice(A).reason());
        ClientRecipeStatusStore.authorizeLocal(false);
        assertEquals(RecipeButtonVisualState.BLOCKED, choice(A).visual());
        assertEquals(Badge.CHECKING, choice(A).badge());
        assertNull(choice(A).reason());
        ClientRecipeStatusStore.authorizeLocal(true);
        assertEquals(Badge.BLOCKED, choice(A).badge());
        ClientRecipeStatusStore.beginRefresh();
        ClientRecipeStatusStore.authorizeLocal(true);
        assertNull(choice(A).reason());
        put(A, CraftingResultCode.CREATED);
        assertEquals(Badge.CRAFTABLE, choice(A).badge());
    }

    @Test void completedLimitIsNeitherCheckingNorMissing() {
        ClientRecipeStatusStore.authorizeLocal(true);
        put(A, CraftingResultCode.MISSING_INGREDIENTS);
        put(B, CraftingResultCode.SEARCH_BUDGET_EXCEEDED);
        for (var result : java.util.List.of(choice(B), choice(A, B), choice(B, A))) {
            assertEquals(Badge.UNKNOWN, result.badge());
            assertEquals(CraftingResultCode.SEARCH_BUDGET_EXCEEDED, result.reason());
            assertEquals(RecipeButtonVisualState.UNKNOWN, result.visual());
            assertNull(result.unchecked());
        }
        ClientRecipeStatusStore.beginRefresh();
        assertEquals(Badge.CHECKING, choice(B).badge());
        assertNull(choice(B).reason());
    }

    @Test void refreshCannotTurnAnUnresolvedProductRed() {
        for (boolean limited : new boolean[] {false, true}) {
            ClientRecipeStatusStore.beginLocal();
            ClientRecipeStatusStore.authorizeLocal(true);
            put(A, CraftingResultCode.MISSING_INGREDIENTS);
            if (limited) put(B, CraftingResultCode.SEARCH_BUDGET_EXCEEDED);
            assertEquals(RecipeButtonVisualState.UNKNOWN, choice(A, B).visual());
            ClientRecipeStatusStore.beginRefresh();
            var refreshing = choice(A, B);
            assertEquals(Badge.CHECKING, refreshing.badge());
            assertEquals(RecipeButtonVisualState.UNKNOWN, refreshing.visual());
            assertNull(refreshing.reason());
        }
    }

    @Test void resultCapacityDoesNotLeaveNewOrStaleRoutesCheckingForever() {
        ClientRecipeStatusStore.authorizeLocal(true);
        put(A, CraftingResultCode.CREATED);
        ClientRecipeStatusStore.beginRefresh();
        ClientRecipeStatusStore.authorizeLocal(true);
        for (int i = 0; i < 16_384 && ClientRecipeStatusStore.canRecord(A); i++) {
            var id = ResourceLocation.withDefaultNamespace(Integer.toString(i, 36));
            put(id, CraftingResultCode.CREATED);
        }
        for (var id : new ResourceLocation[] {A, B}) {
            assertFalse(ClientRecipeStatusStore.canRecord(id));
            var result = choice(id);
            assertEquals(Badge.UNKNOWN, result.badge());
            assertEquals(RecipeButtonVisualState.UNKNOWN, result.visual());
            assertEquals(CraftingResultCode.SEARCH_BUDGET_EXCEEDED, result.reason());
            assertNull(result.unchecked());
        }
    }

    @Test void batchResultsCanRetireAStaleSuccessWithoutChangingAnyButtonTint() {
        ClientRecipeStatusStore.authorizeLocal(true);
        put(A, CraftingResultCode.CREATED);
        ClientRecipeStatusStore.beginRefresh();
        ClientRecipeStatusStore.authorizeLocal(true);
        assertTrue(ClientRecipeStatusStore.availableForBook(A));
        var before = ClientRecipeStatusStore.presentationRevision();
        var failure = SearchResult.blocked(CraftingResultCode.MISSING_INGREDIENTS);
        for (int i = 0; i < 16_384 && ClientRecipeStatusStore.canRecord(A); i++) {
            var id = ResourceLocation.withDefaultNamespace(Integer.toString(i, 36));
            ClientRecipeStatusStore.completeLocal(CraftRequest.one(id).withBatches(2), failure, null, false);
        }
        assertFalse(ClientRecipeStatusStore.canRecord(A));
        assertTrue(ClientRecipeStatusStore.presentationRevision() > before);
        assertFalse(ClientRecipeStatusStore.availableForBook(A));
        ClientRecipeStatusStore.authorizeLocal(false);
        assertFalse(ClientRecipeStatusStore.availableForBook(A));
        assertEquals(Badge.UNKNOWN, choice(A).badge());
        ClientRecipeStatusStore.beginRefresh();
        ClientRecipeStatusStore.authorizeLocal(true);
        assertFalse(ClientRecipeStatusStore.availableForBook(A));
        put(A, CraftingResultCode.CREATED);
        assertTrue(ClientRecipeStatusStore.availableForBook(A));
    }

    @Test void staleSuccessCannotDisplaceFreshSuccess() {
        ClientRecipeStatusStore.authorizeLocal(true);
        put(A, CraftingResultCode.CREATED);
        ClientRecipeStatusStore.beginRefresh();
        ClientRecipeStatusStore.authorizeLocal(true);
        assertEquals(RecipeButtonVisualState.CRAFTABLE, choice(A).visual());
        assertEquals(Badge.CHECKING, choice(A).badge());
        put(B, CraftingResultCode.CREATED);
        assertEquals(1, choice(A, B).index());
        assertEquals(Badge.CRAFTABLE, choice(A, B).badge());
    }
}
