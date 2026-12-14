package io.dev.aae;

import io.dev.aae.glyph.GlyphDefinition;
import io.dev.aae.glyph.GlyphRegistry;
import io.dev.aae.glyph.GlyphSpec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

class GlyphGeometryTest {

    @ParameterizedTest
    @CsvSource({
            "EAST,  7, 10, 4, 9",
            "SOUTH, 2,  9, 3, 6",
            "WEST,  3,  4, 6, 5",
            "NORTH, 8,  5, 7, 8"
    })
    void rotatedGeometryIsSharedByPlaceholdersSlotsAndCallbacks(
            Direction direction, long inputX, long inputY, long outputX, long outputY) {
        // 输入双原子通过互反键构成合法分子；输出占位原子另用单原子模板，不改变旋转与槽位语义。
        GridPoint anchor = new GridPoint(5, 7);
        GridPoint localInput = new GridPoint(2, 3);
        GridPoint localOutput = new GridPoint(-1, 2);
        GridPoint worldInput = new GridPoint(inputX, inputY);
        GridPoint worldOutput = new GridPoint(outputX, outputY);
        byte bondType = 1;
        AtomicInteger calls = new AtomicInteger();
        String typeId = "test.geometry:" + direction + "-" + System.nanoTime();
        GlyphSpec spec = new GlyphSpec(typeId, anchor, direction);
        GlyphDefinition<Void> definition = GlyphDefinition.of(
                typeId,
                List.of(new GridPoint(0, 0), localInput, localOutput,
                        GlyphSpec.toLocal(direction, new GridPoint(inputX + 1 - anchor.x(), inputY - anchor.y()))),
                List.of(GlyphDefinition.InputSlot.bonded(
                        1, (byte) 1, Direction.EAST, bondType)),
                List.of(GlyphDefinition.OutputSlot.of(2)),
                context -> {
                    calls.incrementAndGet();
                    assertEquals(anchor, context.worldPoint(0));
                    assertEquals(worldInput, context.worldPoint(1));
                    assertEquals(worldOutput, context.worldPoint(2));
                    assertEquals(new GridPoint(0, 0), context.toLocal(anchor));
                    assertEquals(localInput, context.toLocal(worldInput));
                    assertEquals(localOutput, context.toLocal(worldOutput));
                    assertEquals(worldInput.translate(Direction.SOUTH),
                            context.neighbor(1, Direction.SOUTH));
                    assertEquals(TryResult.APPLIED,
                            context.board().spawn(2, Atom.of(2)));
                });
        AtomPlacement source = new AtomPlacement(worldInput,
                Atom.of(1).withBond(Direction.EAST, bondType));
        AtomPlacement neighbor = new AtomPlacement(worldInput.translate(Direction.EAST),
                Atom.of(3).withBond(Direction.WEST, bondType));

        try (var handle = GlyphRegistry.global().register(definition)) {
            GridPoint worldOffset = new GridPoint(inputX - anchor.x(), inputY - anchor.y());
            assertEquals(worldOffset, spec.worldOffset(localInput));
            assertEquals(worldOffset, GlyphSpec.fromLocal(direction, localInput));
            assertEquals(localInput, GlyphSpec.toLocal(direction, worldOffset));
            assertEquals(worldOutput, spec.worldPoint(localOutput));

            SimulationPlan plan = new SimulationPlan(List.of(), List.of(spec), 1);
            assertEquals(List.of(anchor, worldInput, worldOutput, worldInput.translate(Direction.EAST)), plan.glyphPlaceholderCells());

            GlyphRuntimeFixture simulator = new GlyphRuntimeFixture(
                    List.of(InputSpec.of(source, neighbor)), List.of(spec));
            simulator.step();

            assertNotNull(simulator.atomAt(worldOutput));
            assertEquals((byte) 2, simulator.atomAt(worldOutput).type());
            // 第二半周期的输出槽已被占用，行为应跳过。
            assertEquals(1, calls.get());

            GlyphRuntimeFixture missingInput = new GlyphRuntimeFixture(List.of(), List.of(spec));
            missingInput.step();
            assertNull(missingInput.atomAt(worldOutput));
            assertEquals(1, calls.get());

            GlyphRuntimeFixture occupiedOutput = new GlyphRuntimeFixture(
                    List.of(InputSpec.of(source, neighbor),
                            InputSpec.single(worldOutput, Atom.of(4))), List.of(spec));
            occupiedOutput.step();
            assertEquals((byte) 4, occupiedOutput.atomAt(worldOutput).type());
            assertEquals(1, calls.get());
        }
    }

    @ParameterizedTest
    @EnumSource(Direction.class)
    void mirroredPlaceholderReflectsTheLocalShapeBeforeTheFacingRotation(Direction direction) {
        // 镜像实例应等价于“先把占位在自身坐标系左右翻转，再按朝向旋转”，
        // 因此与人工翻转后的普通实例逐点一致；正反换算仍互为逆变换。
        GridPoint anchor = new GridPoint(2, -3);
        GridPoint local = new GridPoint(1, 2);
        GridPoint reflectedLocal = new GridPoint(local.x(), -local.y());
        GlyphSpec normal = new GlyphSpec("test.geometry:mirror", anchor, direction);
        GlyphSpec mirrored = new GlyphSpec("test.geometry:mirror", anchor, direction, true);

        assertFalse(normal.mirrored());
        assertTrue(mirrored.mirrored());
        assertEquals(normal.worldPoint(reflectedLocal), mirrored.worldPoint(local));
        assertEquals(normal.worldOffset(reflectedLocal), mirrored.worldOffset(local));
        assertEquals(mirrored.worldPoint(local),
                GlyphSpec.fromLocal(direction, local, true).add(anchor));
        assertEquals(local, GlyphSpec.toLocal(direction, mirrored.worldOffset(local), true));
        // 点对点反算与偏移版互逆关系一致，覆盖四个朝向与非零锚点。
        assertEquals(local, mirrored.localPoint(mirrored.worldPoint(local)));
        assertEquals(local, normal.localPoint(normal.worldPoint(local)));
        // 未镜像实例的正反换算保持原有语义，不受新增标记影响。
        assertEquals(local, GlyphSpec.toLocal(direction, normal.worldOffset(local)));
    }

    @Test
    void mirroredPlaceholderOnlyChecksTheFinalCoordinateRange() {
        // 设计思路：镜像换算必须把“取反”和“按朝向旋转”当成一个算式来做，只检查最终坐标。
        // 朝南的镜像实例把局部 (0, Long.MIN_VALUE) 映射到世界 (Long.MIN_VALUE, 0)：
        // 结果完全可表示，因此不能因为中间量“先对局部 y 取反”而抛异常。
        GlyphSpec mirrored = new GlyphSpec(
                "test.geometry:mirror-extreme", new GridPoint(0, 0), Direction.SOUTH, true);
        GridPoint extremeLocal = new GridPoint(0, Long.MIN_VALUE);

        assertEquals(new GridPoint(Long.MIN_VALUE, 0), mirrored.worldPoint(extremeLocal));
        assertEquals(new GridPoint(Long.MIN_VALUE, 0), mirrored.worldOffset(extremeLocal));
        // 镜像映射是反射、与自身互逆，所以反算同样只受最终坐标范围约束。
        assertEquals(extremeLocal, GlyphSpec.toLocal(
                Direction.SOUTH, new GridPoint(Long.MIN_VALUE, 0), true));
        // 真正越界时仍然报错：朝东镜像的最终世界 y 是 -y，Long.MIN_VALUE 取反无处安放。
        assertThrows(ArithmeticException.class,
                () -> GlyphSpec.worldOffset(Direction.EAST, extremeLocal, true));
    }

    @Test
    void contextToLocalOnlyChecksTheFinalLocalCoordinateRange() {
        // 设计思路：GlyphContext.toLocal 必须按逆映射的符号做减法，不能先求“世界 − 锚点”的偏移。
        // 朝东镜像实例锚定在 (0, -1) 时，局部 (0, Long.MIN_VALUE) 正向映射为世界 (0, Long.MAX_VALUE)；
        // 若反算先算 Long.MAX_VALUE - (-1) 就会溢出，而真正的局部结果完全可表示。
        GridPoint anchor = new GridPoint(0, -1);
        GridPoint extremeLocal = new GridPoint(0, Long.MIN_VALUE);
        GridPoint extremeWorld = new GridPoint(0, Long.MAX_VALUE);
        AtomicInteger calls = new AtomicInteger();
        String typeId = "test.geometry:context-extreme";
        GlyphSpec spec = new GlyphSpec(typeId, anchor, Direction.EAST, true);
        GlyphDefinition<Void> definition = GlyphDefinition.of(
                typeId,
                List.of(new GridPoint(0, 0), extremeLocal),
                context -> {
                    calls.incrementAndGet();
                    assertEquals(extremeWorld, context.worldPoint(1));
                    // 回归点：非零锚点 + 可表示的极值，反算不得因中间偏移而抛异常。
                    assertEquals(extremeLocal, context.toLocal(extremeWorld));
                    assertEquals(extremeLocal, context.toLocal(context.worldPoint(1)));
                });

        try (var handle = GlyphRegistry.global().register(definition)) {
            assertEquals(extremeWorld, spec.worldPoint(extremeLocal));
            GlyphRuntimeFixture simulator = new GlyphRuntimeFixture(List.of(), List.of(spec));
            simulator.step();
            assertTrue(calls.get() > 0);
        }
    }
}
