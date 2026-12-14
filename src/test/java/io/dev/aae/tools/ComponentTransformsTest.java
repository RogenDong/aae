package io.dev.aae.tools;

import io.dev.aae.Atom;
import io.dev.aae.AtomPlacement;
import io.dev.aae.Direction;
import io.dev.aae.GridPoint;
import io.dev.aae.InputSpec;
import io.dev.aae.OutputSpec;
import io.dev.aae.SimulationPlan;
import io.dev.aae.glyph.GlyphSpec;
import io.dev.aae.mech.ArmCombination;
import io.dev.aae.mech.InstructionTape;
import io.dev.aae.mech.MechanismSpec;
import io.dev.aae.mech.PistonSpec;
import io.dev.aae.mech.StationarySpec;
import io.dev.aae.track.TrackSpec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class ComponentTransformsTest {

    private static final String GLYPH_TYPE = "test.transforms:asymmetric";

    @Test
    void translationMovesGeometryAndKeepsTapesAndTemplates() {
        // 平移只重写坐标：指令带对象、播放配置、初始臂长与 I/O 原子内容都原样保留。
        InstructionTape tape = InstructionTape.parse("fgr", 3, InstructionTape.Playback.ONCE);
        StationarySpec arm = new StationarySpec(
                new GridPoint(1, 2), Direction.NORTH, 2, new ArmCombination(0x11), tape);
        TrackSpec track = new TrackSpec(true,
                new GridPoint(1, 2), new GridPoint(2, 2),
                new GridPoint(2, 3), new GridPoint(1, 3));
        GlyphSpec glyph = new GlyphSpec(GLYPH_TYPE, new GridPoint(4, 5), Direction.SOUTH);
        InputSpec input = new InputSpec(7, List.of(
                AtomPlacement.of(0, 0, Atom.of(1).withBond(Direction.EAST, 2)),
                AtomPlacement.of(1, 0, Atom.of(9).withBond(Direction.WEST, 2))));
        OutputSpec output = OutputSpec.of(AtomPlacement.of(6, 6, Atom.of(4)));

        var translated = ComponentTransforms.translate(
                components(List.of(arm), List.of(track), List.of(glyph),
                        List.of(input), List.of(output)),
                7, -3);

        MechanismSpec movedArm = translated.mechanisms().get(0);
        assertEquals(new GridPoint(8, -1), movedArm.initialPosition());
        assertEquals(Direction.NORTH, movedArm.initialDirection());
        assertEquals(2, movedArm.initialLength());
        assertSame(tape, movedArm.tape());
        assertEquals(3, movedArm.tape().startCycle());
        assertEquals(new ArmCombination(0x11), movedArm.combination());

        TrackSpec movedTrack = translated.tracks().get(0);
        assertTrue(movedTrack.isLoop());
        assertEquals(List.of(
                new GridPoint(8, -1), new GridPoint(9, -1),
                new GridPoint(9, 0), new GridPoint(8, 0)), movedTrack.points());

        GlyphSpec movedGlyph = translated.glyphs().get(0);
        assertEquals(new GridPoint(11, 2), movedGlyph.position());
        assertEquals(Direction.SOUTH, movedGlyph.direction());
        assertFalse(movedGlyph.mirrored());

        assertEquals(7, translated.inputs().get(0).stock());
        assertEquals(List.of(
                AtomPlacement.of(7, -3, Atom.of(1).withBond(Direction.EAST, 2)),
                AtomPlacement.of(8, -3, Atom.of(9).withBond(Direction.WEST, 2))),
                translated.inputs().get(0).atoms());
        assertEquals(List.of(AtomPlacement.of(13, 3, Atom.of(4))),
                translated.outputs().get(0).atoms());

        // 原批次保持不可变，变换不产生任何回写。
        assertEquals(new GridPoint(1, 2), arm.initialPosition());
        assertEquals(new GridPoint(4, 5), glyph.position());
    }

    @Test
    void rotationTurnsPositionsFacingAndBondsButNotTapesOrLocalArmLayout() {
        // 绕 (1,1) 顺时针 90 度：东路变南路，键位同向旋转，组合臂的局部布局不随世界旋转改变。
        InstructionTape tape = InstructionTape.once("fg");
        StationarySpec arm = new StationarySpec(
                new GridPoint(2, 1), Direction.EAST, 1, new ArmCombination(0x11), tape);
        TrackSpec track = new TrackSpec(new GridPoint(2, 1), new GridPoint(2, 2));
        GlyphSpec glyph = new GlyphSpec(GLYPH_TYPE, new GridPoint(3, 1), Direction.EAST);
        InputSpec input = InputSpec.of(
                AtomPlacement.of(0, 0, Atom.of(1).withBond(Direction.EAST, 2)),
                AtomPlacement.of(1, 0, Atom.of(2).withBond(Direction.WEST, 2)));

        var rotated = ComponentTransforms.rotate(
                components(List.of(arm), List.of(track), List.of(glyph),
                        List.of(input), List.of()),
                new GridPoint(1, 1), 1);

        MechanismSpec turnedArm = rotated.mechanisms().get(0);
        assertEquals(new GridPoint(1, 2), turnedArm.initialPosition());
        assertEquals(Direction.SOUTH, turnedArm.initialDirection());
        assertSame(tape, turnedArm.tape());
        assertEquals(new ArmCombination(0x11), turnedArm.combination());

        assertEquals(List.of(new GridPoint(1, 2), new GridPoint(0, 2)),
                rotated.tracks().get(0).points());

        GlyphSpec turnedGlyph = rotated.glyphs().get(0);
        assertEquals(new GridPoint(1, 3), turnedGlyph.position());
        assertEquals(Direction.SOUTH, turnedGlyph.direction());
        assertFalse(turnedGlyph.mirrored());

        // 键位与位置一起旋转，互反关系保持：原本东侧的邻居旋转后落在南侧。
        // (0,0) 相对枢轴 (-1,-1) 转到 (1,-1)，(1,0) 相对 (0,-1) 转到 (1,0)。
        assertEquals(List.of(
                AtomPlacement.of(2, 0, Atom.of(1).withBond(Direction.SOUTH, 2)),
                AtomPlacement.of(2, 1, Atom.of(2).withBond(Direction.NORTH, 2))),
                rotated.inputs().get(0).atoms());
    }

    @Test
    void horizontalMirrorUpdatesBasesButKeepsArmCombinationAndSkipsIo() {
        // 绕 x = 1 水平镜像：基座左右互换、朝向翻转；组合编码原样沿用，分支只随
        // 基准朝向整体转动而不逐点镜像，因此非对称组合也不会交换左右分支位。
        // 符文镜像标记打开；I/O 模板不支持镜像，原对象、原位置、原顺序都保持不变。
        InstructionTape tape = InstructionTape.once("fr");
        StationarySpec arm = new StationarySpec(
                new GridPoint(3, 2), Direction.EAST, 1, new ArmCombination(0x91), tape);
        TrackSpec track = new TrackSpec(new GridPoint(3, 2), new GridPoint(4, 2));
        GlyphSpec glyph = new GlyphSpec(GLYPH_TYPE, new GridPoint(5, 5), Direction.EAST);
        InputSpec input = InputSpec.single(new GridPoint(6, 6), Atom.of(1));
        OutputSpec output = OutputSpec.single(new GridPoint(7, 7), Atom.of(2));
        var components = components(List.of(arm), List.of(track), List.of(glyph),
                List.of(input), List.of(output));

        var mirrored = ComponentTransforms.mirrorHorizontal(components, 1);

        MechanismSpec mirroredArm = mirrored.mechanisms().get(0);
        assertEquals(new GridPoint(-1, 2), mirroredArm.initialPosition());
        assertEquals(Direction.WEST, mirroredArm.initialDirection());
        // 0x91 是非对称组合：镜像不翻转、不交换任何分支位。
        assertEquals(new ArmCombination(0x91), mirroredArm.combination());
        assertSame(tape, mirroredArm.tape());

        assertEquals(List.of(new GridPoint(-1, 2), new GridPoint(-2, 2)),
                mirrored.tracks().get(0).points());

        GlyphSpec mirroredGlyph = mirrored.glyphs().get(0);
        assertEquals(new GridPoint(-3, 5), mirroredGlyph.position());
        assertEquals(Direction.WEST, mirroredGlyph.direction());
        assertTrue(mirroredGlyph.mirrored());

        assertSame(components.inputs(), mirrored.inputs());
        assertSame(components.outputs(), mirrored.outputs());
        assertSame(input, mirrored.inputs().get(0));
        assertSame(output, mirrored.outputs().get(0));
    }

    @Test
    void verticalMirrorUpdatesBasesAndMirrorsGlyphPlaceholdersWithoutTouchingIo() {
        // 绕 y = 0 垂直镜像：基座上下翻转、南北朝向互换；非对称组合编码与指令带原样保留，
        // 分支只随基准朝向整体转动。非对称符文的占位仍按世界坐标真实镜像。
        InstructionTape tape = InstructionTape.once("gr");
        StationarySpec arm = new StationarySpec(
                new GridPoint(2, 3), Direction.NORTH, 2, new ArmCombination(0x13), tape);
        GlyphSpec glyph = new GlyphSpec(GLYPH_TYPE, new GridPoint(3, 4), Direction.NORTH);
        GridPoint localAsymmetric = new GridPoint(0, 1);
        GridPoint originalWorld = glyph.worldPoint(localAsymmetric);
        InputSpec input = InputSpec.of(
                AtomPlacement.of(0, 0, Atom.of(1).withBond(Direction.SOUTH, 2)),
                AtomPlacement.of(0, 1, Atom.of(2).withBond(Direction.NORTH, 2)));
        var components = components(List.of(arm), List.of(), List.of(glyph),
                List.of(input), List.of());

        var mirrored = ComponentTransforms.mirrorVertical(components, 0);

        MechanismSpec mirroredArm = mirrored.mechanisms().get(0);
        assertEquals(new GridPoint(2, -3), mirroredArm.initialPosition());
        assertEquals(Direction.SOUTH, mirroredArm.initialDirection());
        assertEquals(new ArmCombination(0x13), mirroredArm.combination());
        assertSame(tape, mirroredArm.tape());

        GlyphSpec mirroredGlyph = mirrored.glyphs().get(0);
        assertEquals(new GridPoint(3, -4), mirroredGlyph.position());
        assertEquals(Direction.SOUTH, mirroredGlyph.direction());
        assertTrue(mirroredGlyph.mirrored());
        // 期望值由“原世界坐标按同一轴镜像”手写得出，而不是复用生产换算。
        GridPoint expectedWorld = new GridPoint(originalWorld.x(), -originalWorld.y());
        assertEquals(expectedWorld, mirroredGlyph.worldPoint(localAsymmetric));
        // toLocal 接收相对锚点的偏移，因此这里也按镜像后的锚点手写偏移。
        GridPoint expectedOffset = new GridPoint(
                expectedWorld.x() - mirroredGlyph.position().x(),
                expectedWorld.y() - mirroredGlyph.position().y());
        assertEquals(localAsymmetric, GlyphSpec.toLocal(
                mirroredGlyph.direction(), expectedOffset, true));

        // 局部占位落在 long 下界时，镜像实例的换算仍只检查最终世界坐标：
        // 朝北实例绕 y = 0 翻转后是朝南的镜像实例，局部 (0, Long.MIN_VALUE) 的世界 x 就是该下界、
        // 完全可以表示，所以不能在“先对局部 y 取反”的中间量上提前失败。
        GlyphSpec extremeGlyph = new GlyphSpec(GLYPH_TYPE, new GridPoint(0, 0), Direction.NORTH);
        GridPoint extremeLocal = new GridPoint(0, Long.MIN_VALUE);
        GridPoint extremeWorld = extremeGlyph.worldPoint(extremeLocal);
        var extremeMirrored = ComponentTransforms.mirrorVertical(
                components(List.of(), List.of(), List.of(extremeGlyph), List.of(), List.of()), 0);
        assertEquals(new GridPoint(extremeWorld.x(), -extremeWorld.y()),
                extremeMirrored.glyphs().get(0).worldPoint(extremeLocal));

        assertSame(input, mirrored.inputs().get(0));
    }

    @Test
    void twoMirrorsAndFullTurnRestoreTheOriginalGeometry() {
        // 同一轴镜像两次、旋转四次都必须是恒等变换；这是镜像标记、组合编码与朝向原样沿用的回归保护。
        StationarySpec arm = new StationarySpec(
                new GridPoint(2, -1), Direction.NORTH, 2,
                new ArmCombination(0x91), InstructionTape.once("fr"));
        TrackSpec track = new TrackSpec(new GridPoint(2, -1), new GridPoint(3, -1));
        GlyphSpec glyph = new GlyphSpec(GLYPH_TYPE, new GridPoint(4, 4), Direction.WEST);
        var components = components(List.of(arm), List.of(track), List.of(glyph),
                List.of(), List.of());

        var twice = ComponentTransforms.mirrorHorizontal(
                ComponentTransforms.mirrorHorizontal(components, 0), 0);
        assertEquals(components.mechanisms(), twice.mechanisms());
        assertEquals(components.tracks(), twice.tracks());
        assertEquals(components.glyphs(), twice.glyphs());
        assertSame(arm.tape(), twice.mechanisms().get(0).tape());

        var verticalTwice = ComponentTransforms.mirrorVertical(
                ComponentTransforms.mirrorVertical(components, 7), 7);
        assertEquals(components.mechanisms(), verticalTwice.mechanisms());
        assertEquals(components.glyphs(), verticalTwice.glyphs());

        var turned = ComponentTransforms.rotate(components, new GridPoint(1, 1), 4);
        assertEquals(components.mechanisms(), turned.mechanisms());
        assertEquals(components.tracks(), turned.tracks());
        assertEquals(components.glyphs(), turned.glyphs());
        var counterTurn = ComponentTransforms.rotate(components, new GridPoint(1, 1), -1);
        var threeTurns = ComponentTransforms.rotate(components, new GridPoint(1, 1), 3);
        assertEquals(threeTurns.mechanisms(), counterTurn.mechanisms());
        assertEquals(threeTurns.glyphs(), counterTurn.glyphs());
    }

    @Test
    void emptyBatchesAndPlanSnapshotsRoundTripWithoutGhostComponents() {
        var empty = ComponentTransforms.Components.empty();
        assertEquals(empty, ComponentTransforms.translate(empty, 5, 5));
        assertEquals(empty, ComponentTransforms.rotate(empty, new GridPoint(0, 0), 1));
        assertEquals(empty, ComponentTransforms.mirrorHorizontal(empty, 0));
        assertEquals(empty, ComponentTransforms.mirrorVertical(empty, 0));

        PistonSpec piston = new PistonSpec(
                new GridPoint(0, 0), Direction.EAST, 3, InstructionTape.once("fw"));
        SimulationPlan plan = new SimulationPlan(
                List.of(piston), List.of(),
                List.of(InputSpec.single(new GridPoint(1, 0), Atom.of(1))),
                List.of(OutputSpec.single(new GridPoint(2, 0), Atom.of(1))),
                List.of(), 1);
        var components = ComponentTransforms.Components.of(plan);
        assertEquals(plan.mechanisms(), components.mechanisms());
        assertEquals(plan.inputs(), components.inputs());

        var moved = ComponentTransforms.translate(components, 10, 0);
        assertTrue(moved.mechanisms().get(0) instanceof PistonSpec);
        assertEquals(3, moved.mechanisms().get(0).initialLength());
        assertSame(piston.tape(), moved.mechanisms().get(0).tape());
        assertEquals(new GridPoint(11, 0), moved.inputs().get(0).atoms().get(0).position());
    }

    @Test
    void extremeCoordinatesOnlyOverflowWhenTheFinalCoordinateIsOutOfRange() {
        // 边界上的合法结果必须成功：轴上的点镜像后原地不动，位于旋转中心的组件旋转后也原地不动。
        // 构造仿射常量时的 2 * 轴、2 * 中心等中间值即使越界，也不能影响最终合法的坐标。
        var onAxis = components(
                List.of(new StationarySpec(
                        new GridPoint(Long.MAX_VALUE, 0), Direction.EAST,
                        InstructionTape.once("g"))),
                List.of(), List.of(), List.of(), List.of());

        MechanismSpec mirroredOnAxis = ComponentTransforms.mirrorHorizontal(
                onAxis, Long.MAX_VALUE).mechanisms().get(0);
        assertEquals(new GridPoint(Long.MAX_VALUE, 0), mirroredOnAxis.initialPosition());
        assertEquals(Direction.WEST, mirroredOnAxis.initialDirection());

        var onVerticalAxis = components(
                List.of(new StationarySpec(
                        new GridPoint(0, Long.MIN_VALUE), Direction.NORTH,
                        InstructionTape.once("g"))),
                List.of(), List.of(), List.of(), List.of());
        MechanismSpec mirroredOnVerticalAxis = ComponentTransforms.mirrorVertical(
                onVerticalAxis, Long.MIN_VALUE).mechanisms().get(0);
        assertEquals(new GridPoint(0, Long.MIN_VALUE), mirroredOnVerticalAxis.initialPosition());
        assertEquals(Direction.SOUTH, mirroredOnVerticalAxis.initialDirection());

        // 旋转中心取 long 两端：中心点旋转后保持原位，正负边界都不因取反或加倍而失败。
        MechanismSpec atMaxPivot = rotateSingleArm(
                new GridPoint(Long.MAX_VALUE, Long.MAX_VALUE),
                new GridPoint(Long.MAX_VALUE, Long.MAX_VALUE), 1);
        assertEquals(new GridPoint(Long.MAX_VALUE, Long.MAX_VALUE), atMaxPivot.initialPosition());
        assertEquals(Direction.SOUTH, atMaxPivot.initialDirection());

        MechanismSpec atMinPivot = rotateSingleArm(
                new GridPoint(Long.MIN_VALUE, Long.MIN_VALUE),
                new GridPoint(Long.MIN_VALUE, Long.MIN_VALUE), 3);
        assertEquals(new GridPoint(Long.MIN_VALUE, Long.MIN_VALUE), atMinPivot.initialPosition());
        assertEquals(Direction.NORTH, atMinPivot.initialDirection());
        assertEquals(new ArmCombination(0x91), atMinPivot.combination());

        // 确实越界时仍必须抛错：平移出界、镜像结果越界与旋转结果越界，不静默回绕。
        assertThrows(ArithmeticException.class, () -> ComponentTransforms.translate(onAxis, 1, 0));
        assertThrows(ArithmeticException.class, () -> ComponentTransforms.mirrorHorizontal(
                ComponentTransforms.translate(onAxis, -1, 0), Long.MAX_VALUE));
        assertThrows(ArithmeticException.class, () -> ComponentTransforms.rotate(
                onAxis, new GridPoint(Long.MIN_VALUE, 0), 1));
    }

    private static MechanismSpec rotateSingleArm(
            GridPoint base, GridPoint pivot, int quarterTurns) {
        var components = components(
                List.of(new StationarySpec(
                        base, Direction.EAST, 2, new ArmCombination(0x91),
                        InstructionTape.once("g"))),
                List.of(), List.of(), List.of(), List.of());
        return ComponentTransforms.rotate(components, pivot, quarterTurns).mechanisms().get(0);
    }

    private static ComponentTransforms.Components components(
            List<MechanismSpec> mechanisms,
            List<TrackSpec> tracks,
            List<GlyphSpec> glyphs,
            List<InputSpec> inputs,
            List<OutputSpec> outputs) {
        return new ComponentTransforms.Components(mechanisms, tracks, glyphs, inputs, outputs);
    }
}
