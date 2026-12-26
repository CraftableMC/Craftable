package org.craftablemc.craftable.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.craftablemc.craftable.client.PlanGraphRouting.Node;
import org.junit.jupiter.api.Test;

final class PlanGraphViewportTest {
    private final Node start = new Node("in", -133, -69);
    private final Node target = new Node("out", 90, 47);
    private final PlanGraphViewport viewport = new PlanGraphViewport(14, 14, 400, 240);

    PlanGraphViewportTest() {
        viewport.measure(List.of(start, target), List.of(), target);
        viewport.reset();
    }

    // 逻辑坐标可为负，鼠标落点也不一定是整数。逐次取整会让取景在往返中逐渐偏移。
    // Negative layout coordinates and fractional mouse positions expose rounding drift across zoom cycles.
    @Test void zoomPreservesPointerAndResizePreservesCenter() {
        double x = 187.35, y = 126.71;
        double wx = viewport.worldX(x), wy = viewport.worldY(y);
        for (int i = 0; i < 100; i++) {
            for (int step : new int[]{-2, 1, 1, 1, 1, -2}) {
                viewport.zoomAt(x, y, step);
                assertEquals(x, viewport.screenX(wx), 1e-8);
                assertEquals(y, viewport.screenY(wy), 1e-8);
                assertEquals(start.x(), viewport.worldX(viewport.screenX(start.x())), 1e-8);
                assertEquals(target.y(), viewport.worldY(viewport.screenY(target.y())), 1e-8);
            }
        }
        viewport.zoomAt(x, y, -1);
        wx = viewport.worldX(214);
        wy = viewport.worldY(134);
        viewport.resize(301, 171);
        assertEquals(.75, viewport.scale());
        assertEquals(wx, viewport.worldX(164.5), 1e-8);
        assertEquals(wy, viewport.worldY(99.5), 1e-8);
    }

    @Test void edgePanAndRevealRespectScreenUnitsEvenWhenAnItemIsTallerThanTheCanvas() {
        viewport.resize(200, 30);
        viewport.zoomAt(114, 29, Integer.MAX_VALUE);
        assertEquals(1.5, viewport.scale());
        viewport.move(10000, 10000);
        double x = viewport.screenX(0);
        viewport.move(-4.25, -4.25);
        assertEquals(x - 4.25, viewport.screenX(0));
        viewport.reveal(target);
        assertTrue(viewport.visible(target));
        viewport.center(start);
        assertEquals(114, viewport.screenX(start.x() + 13), 1e-8);
        assertEquals(29, viewport.screenY(start.y() + 13), 1e-8);
        viewport.zoomAt(114, 29, Integer.MIN_VALUE);
        assertEquals(.5, viewport.scale());
        viewport.reset();
        assertEquals(1, viewport.scale());
        assertTrue(viewport.visible(target));
    }
}
