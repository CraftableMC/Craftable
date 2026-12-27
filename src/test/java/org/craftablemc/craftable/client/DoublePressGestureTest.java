package org.craftablemc.craftable.client;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 用确定性时间和菜单身份覆盖双击配对边界，防止长按、三连击或跨目标/菜单复用旧意图；不代替服务端关联校验。
 * Use deterministic times/menu identities to catch held keys, triple presses and cross-target/menu pairing; server correlation is tested separately.
 */
class DoublePressGestureTest {
    @Test void repeatNeedsReleaseAndPairDoesNotExtendIntoTriplePress() {
        var gesture = new DoublePressGesture();
        var menu = new Object();
        assertEquals(-1, gesture.press(menu, "pick", 1, 0, 350).orElseThrow());
        assertTrue(gesture.press(menu, "pick", 2, 100, 350).isEmpty());
        gesture.release();
        assertEquals(1, gesture.press(menu, "pick", 3, 300, 350).orElseThrow());
        gesture.release();
        assertEquals(-1, gesture.press(menu, "pick", 4, 310, 350).orElseThrow());
    }

    @Test void aHeldKeyCannotFollowAReboundButtonOrStartOnAnEmptySlot() {
        var gesture = new DoublePressGesture();
        var menu = new Object();
        gesture.ignorePress();
        assertTrue(gesture.press(menu, "boat", 1, 0, 350).isEmpty());
        gesture.release();
        assertEquals(-1, gesture.press(menu, "boat", 2, 10, 350).orElseThrow());
        gesture.cancelPair();
        assertTrue(gesture.press(menu, "fence", 3, 20, 350).isEmpty());
        gesture.release();
        assertEquals(-1, gesture.press(menu, "boat", 4, 30, 350).orElseThrow());
    }

    @Test void detailsConsumeOneEdgeAndBreakThePreviousPairUntilRelease() {
        var gesture = new DoublePressGesture();
        var menu = new Object();
        assertEquals(-1, gesture.press(menu, "stick", 1, 0, 350).orElseThrow());
        assertFalse(gesture.pressDetails());
        gesture.release();
        assertTrue(gesture.pressDetails());
        gesture.cancelPair();
        assertFalse(gesture.pressDetails());
        assertTrue(gesture.press(menu, "stick", 2, 10, 350).isEmpty());
        gesture.release();
        assertEquals(-1, gesture.press(menu, "stick", 3, 20, 350).orElseThrow());
        gesture.release();
        assertEquals(3, gesture.press(menu, "stick", 4, 30, 350).orElseThrow());
        gesture.release();
        gesture.ignorePress();
        assertFalse(gesture.pressDetails());
    }

    @Test void menuTargetTimeoutAndCloseBreakPairing() {
        var gesture = new DoublePressGesture();
        var menu = new Object();
        gesture.press(menu, "pick", 1, 0, 350); gesture.release();
        assertEquals(-1, gesture.press(menu, "sword", 2, 100, 350).orElseThrow()); gesture.release();
        assertEquals(-1, gesture.press(new Object(), "sword", 3, 200, 350).orElseThrow()); gesture.release();
        assertEquals(-1, gesture.press(menu, "sword", 4, 900, 350).orElseThrow());
        gesture.clear();
        assertEquals(-1, gesture.press(menu, "sword", 5, 910, 350).orElseThrow());
    }
}
