package io.dev.aae;

import io.dev.aae.mech.Instruction;
import io.dev.aae.mech.InstructionTape;
import io.dev.aae.mech.MechanismSpec;
import io.dev.aae.tools.InstructionCompiler;
import io.dev.aae.tools.InstructionCompiler.CompileResult;
import io.dev.aae.tools.MechanismDraft;
import io.dev.aae.track.TrackSpec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class InstructionCompilerTest {

    @Test
    void whitespaceDoesNotOccupyColumnsAndLeadingWaitsBecomeStartCycle() {
        // 空白只是排版：编译结果与写成同一行的源码一致；前导显式等待折算成该带自己的起点偏移，
        // 不进入展开长度。内部的显式等待仍占列并保留。
        MechanismDraft draft = stationary("  .. f d . a");
        // 草稿原样保存作者源码，不裁剪空白也不解析；编译结果只影响展开串。
        assertEquals("  .. f d . a", draft.rawTape());
        assertEquals(1, draft.length());
        assertEquals(Direction.NORTH, draft.direction());
        assertEquals(new GridPoint(0, 0), draft.position());
        CompileResult compiled = InstructionCompiler.compile(draft, List.of());

        assertTrue(compiled.isSuccess(), () -> compiled.diagnostics().toString());
        assertEquals("fd.a", compiled.instructions());
        assertEquals(2, compiled.startCycle());
        assertEquals(InstructionTape.Playback.LOOPING, compiled.playback());
        assertEquals("  .. f d . a", draft.rawTape());

        CompileResult onlyWaits = InstructionCompiler.compile(stationary(" . . "), List.of());
        assertTrue(onlyWaits.isSuccess());
        assertEquals("", onlyWaits.instructions());
        assertEquals(2, onlyWaits.startCycle());

        // 构造草稿时检查坐标、朝向与源码非空引用，并按 1..3 校验初始臂长。
        assertThrows(NullPointerException.class, () -> new MechanismDraft(
                null, Direction.NORTH, 1, false, ""));
        assertThrows(NullPointerException.class, () -> new MechanismDraft(
                new GridPoint(0, 0), null, 1, false, ""));
        assertThrows(NullPointerException.class, () -> new MechanismDraft(
                new GridPoint(0, 0), Direction.NORTH, 1, false, null));
        assertThrows(IllegalArgumentException.class, () -> new MechanismDraft(
                new GridPoint(0, 0), Direction.NORTH, MechanismSpec.MIN_LENGTH - 1, false, ""));
        assertThrows(IllegalArgumentException.class, () -> new MechanismDraft(
                new GridPoint(0, 0), Direction.NORTH, MechanismSpec.MAX_LENGTH + 1, false, ""));
        assertEquals(MechanismSpec.MIN_LENGTH, new MechanismDraft(
                new GridPoint(0, 0), Direction.NORTH, MechanismSpec.MIN_LENGTH, false, "").length());
        assertEquals(MechanismSpec.MAX_LENGTH, new MechanismDraft(
                new GridPoint(0, 0), Direction.NORTH, MechanismSpec.MAX_LENGTH, true, "").length());
    }

    @Test
    void repeatCopiesOneSnapshotAtEachAuthorColumn() {
        // 单次 V 复制上一块，源块含内部等待。多个 V 若只由 . 隔开仍属同一组，共用一份
        // 原始块快照且不递归复制：每个 V 从自己的作者列开始写入，多留的 . 保留为等待。
        assertEquals("fdafda", success("fdaV").instructions());
        assertEquals("fd.afd.a", success("f d . a V").instructions());
        assertEquals("fdafdafda", success("fdaV..V").instructions());
        assertEquals("fdafda.fda", success("fdaV...V").instructions());
        // 组结束后进入新块：后面的 d 成为下一份 V 的快照，不会再连成前面的大块。
        assertEquals("fdafda.fdad..d", success("fdaV...V..d..V").instructions());
    }

    @Test
    void repeatRequiresRoomAtEachAuthorColumn() {
        // 每个 V 从自己的作者列写入，不再把整组 V 的列标为可覆盖，也不把副本顺延到前一份
        // 末尾：相邻或仅隔一个 . 的后一个 V 列在第 4 列冲突（列号从 0 起），空白不占列所以
        // fdaVV 与 fdaV V 一致；冲突通过诊断返回，不保留部分指令串。
        for (String source : List.of("fdaVV", "fdaV V")) {
            CompileResult conflict = InstructionCompiler.compile(stationary(source), List.of());
            assertFalse(conflict.isSuccess());
            assertEquals("", conflict.instructions());
            assertTrue(conflict.diagnostics().get(0).contains("collides with column 4"),
                    () -> conflict.diagnostics().toString());
        }

        // fdaV.V 只留了一个等待列，仍少一列：第二个 V 的列被第一份副本覆盖，在第 5 列冲突。
        CompileResult shortGap = InstructionCompiler.compile(stationary("fdaV.V"), List.of());
        assertFalse(shortGap.isSuccess());
        assertEquals("", shortGap.instructions());
        assertTrue(shortGap.diagnostics().get(0).contains("collides with column 5"),
                () -> shortGap.diagnostics().toString());

        // 普通指令同样只可占用预留等待或空位：fdaV.d 的副本占满 3..5 列，与第 5 列的 d 冲突。
        CompileResult ordinary = InstructionCompiler.compile(stationary("fdaV.d"), List.of());
        assertFalse(ordinary.isSuccess());
        assertEquals("", ordinary.instructions());
        assertTrue(ordinary.diagnostics().get(0).contains("collides with column 5"),
                () -> ordinary.diagnostics().toString());
    }

    @Test
    void resetEmitsReturnInstructionsAndMayOverwriteReservedWaits() {
        // 活塞臂 f d w 之后是抓住、顺时针 90°、伸长一格；回程先释放、再缩回、再最短回转。
        // 两个显式等待只是给回程预留列，宏展开允许占用它们。
        CompileResult compiled = InstructionCompiler.compile(piston("fdwC..f"), List.of());

        assertTrue(compiled.isSuccess(), () -> compiled.diagnostics().toString());
        assertEquals("fdwrsaf", compiled.instructions());

        // 同一 wC 在初始长度为 1 时：活塞臂推演伸长一格并回缩为 ws；定长臂的 w 仍占原列，
        // 但不改变模拟臂长，Reset 无回程动作而输出等待 w.。
        assertEquals("ws", success(piston(1, "wC"), List.of()).instructions());
        assertEquals("w.", success(new MechanismDraft(
                new GridPoint(0, 0), Direction.NORTH, 1, false, "wC"), List.of()).instructions());
    }

    @Test
    void resetConflictsWhenItsExpansionRunsIntoTheNextInstruction() {
        // 回程需要两列，但作者把 f 写在紧邻的下一列；不整体顺延，因此报冲突。
        CompileResult conflict = InstructionCompiler.compile(piston("fdwCf"), List.of());

        assertFalse(conflict.isSuccess());
        assertTrue(conflict.diagnostics().get(0).contains("collides with column 4"),
                () -> conflict.diagnostics().toString());
    }

    @Test
    void resetReturnsRotationByTheShortestDirectionAndKeepsNoWorkAsWait() {
        // 四向旋转按最短方向回程；正好半圈时沿推演方向的反方向回程：
        // 顺时针两次用逆时针两次归还，逆时针两次用顺时针两次归还。
        assertEquals("ddaa", success("ddC").instructions());
        assertEquals("aadd", success("aaC").instructions());
        // 抓住之后先释放再回程，不会把分子带回家。
        assertEquals("fr", success("fC").instructions());
        // 没有回程工作也要占一个周期，输出等待。
        assertEquals(".", success("C").instructions());
    }

    @Test
    void resetReturnsAlongOpenAndClosedTracks() {
        // 开轨在端点夹紧，回程只补夹紧后的位移；闭轨按格数取模，可以绕更短的方向回去。
        TrackSpec open = new TrackSpec(List.of(
                new GridPoint(0, 0), new GridPoint(1, 0), new GridPoint(2, 0)), false);
        assertEquals("gggtt", success(armAt(new GridPoint(0, 0), "gggC"), List.of(open)).instructions());
        assertEquals("ttt.", success(armAt(new GridPoint(0, 0), "tttC"), List.of(open)).instructions());

        TrackSpec loop = new TrackSpec(true,
                new GridPoint(0, 0), new GridPoint(1, 0), new GridPoint(1, 1), new GridPoint(0, 1));
        // 环绕一整圈回到原点：位移为零，回程为空。
        assertEquals("gggg.", success(armAt(new GridPoint(0, 0), "ggggC"), List.of(loop)).instructions());
        // 从第二格出发前进三格等价于后退一格，回程走更短的正向一步。
        assertEquals("gggg", success(armAt(new GridPoint(1, 0), "gggC"), List.of(loop)).instructions());
    }

    @Test
    void haltMarksOneShotPlaybackAndTruncatesTheRest() {
        // B 同时是单次播放标记与截断点：它自身及之后的作者列都不进入可执行串。
        CompileResult compiled = success("fdBg");

        assertEquals("fd", compiled.instructions());
        assertEquals(InstructionTape.Playback.ONCE, compiled.playback());
        assertEquals(InstructionTape.Playback.LOOPING, success("fdg").playback());
    }

    @Test
    void idleFillsWaitColumnsUpToItsOwnColumn() {
        // O 从上一段工作末尾等待到自己所在列（含本列）：相邻书写只有一拍，
        // 中间的空列与连续 O 各占一拍；这段等待也会进入后续复制与展开长度。
        assertEquals("f.", success("fO").instructions());
        assertEquals("f..d", success("fOOd").instructions());
        assertEquals("f...d", success("f..Od").instructions());
        assertEquals("f.f.", success("fOV").instructions());
    }

    @Test
    void compileAllAlignsOnlyLoopingTapesAndReportsConflictsPerTape() {
        // 批量入口只把循环带补齐到最长的循环展开长度，单次带不补齐；失败项不参与对齐，
        // 其余带照常返回编译结果，诊断带上该带的下标。
        List<CompileResult> compiled = InstructionCompiler.compileAll(
                List.of(stationary("fda"), stationary("fdaVVd"),
                        stationary("fd"), stationary("fdB")),
                List.of());

        assertEquals(4, compiled.size());
        assertEquals("fda", compiled.get(0).instructions());
        assertFalse(compiled.get(1).isSuccess());
        assertTrue(compiled.get(1).diagnostics().get(0).startsWith("tape[1] "),
                () -> compiled.get(1).diagnostics().toString());
        assertEquals("fd.", compiled.get(2).instructions());
        assertEquals(InstructionTape.Playback.ONCE, compiled.get(3).playback());
        // 单次带按自身内容播放，不受最长循环带影响。
        assertEquals("fd", compiled.get(3).instructions());

        // 批量草稿的轨道歧义只隔离该条带：被多条轨道匹配的草稿带 tape[下标] 诊断，
        // 唯一匹配与无匹配的草稿不受影响，循环带仍按最长成功展开长度补齐。
        TrackSpec horizontal = new TrackSpec(new GridPoint(0, 0), new GridPoint(1, 0));
        TrackSpec vertical = new TrackSpec(new GridPoint(0, 0), new GridPoint(0, 1));
        List<CompileResult> isolated = InstructionCompiler.compileAll(
                List.of(
                        armAt(new GridPoint(1, 0), "fda"),
                        stationary("fd"),
                        armAt(new GridPoint(5, 5), "fd")),
                List.of(horizontal, vertical));
        assertEquals(3, isolated.size());
        assertTrue(isolated.get(0).isSuccess());
        assertEquals("fda", isolated.get(0).instructions());
        assertFalse(isolated.get(1).isSuccess());
        assertEquals("", isolated.get(1).instructions());
        assertTrue(isolated.get(1).diagnostics().get(0).startsWith("tape[1] "),
                () -> isolated.get(1).diagnostics().toString());
        assertTrue(isolated.get(1).diagnostics().get(0).contains("ambiguous track"),
                () -> isolated.get(1).diagnostics().toString());
        assertTrue(isolated.get(2).isSuccess());
        assertEquals("fd.", isolated.get(2).instructions());
    }

    @Test
    void compileAllLeavesEveryTapeAloneWhenNothingLoops() {
        // 全部单次播放时统一长度为 0：任何带都不补齐，起点也各自保留。
        List<CompileResult> compiled = InstructionCompiler.compileAll(
                List.of(stationary("fB"), stationary(" . d B")), List.of());

        assertEquals("f", compiled.get(0).instructions());
        assertEquals(0, compiled.get(0).startCycle());
        assertEquals("d", compiled.get(1).instructions());
        assertEquals(1, compiled.get(1).startCycle());
        assertEquals(InstructionTape.Playback.ONCE, compiled.get(1).playback());
    }

    @Test
    void compileResultBuildsTheRuntimeTapeAndRejectsFailures() {
        CompileResult compiled = success(" .. fd");
        InstructionTape tape = compiled.toTape();

        assertEquals(2, tape.startCycle());
        assertEquals(2, tape.length());
        assertEquals(Instruction.GRAB, tape.instructionAt(2));
        assertEquals(Instruction.ROTATE_CW, tape.instructionAt(3));
        assertEquals(Instruction.GRAB, tape.instructionAt(4));

        CompileResult failed = InstructionCompiler.compile(piston("fdwCf"), List.of());
        assertThrows(IllegalStateException.class, failed::toTape);
    }

    @Test
    void expansionsAboveTheTapeLimitBecomeDiagnostics() {
        // 编译期展开与运行期共用同一上限：过长源码、以及长度超过上限一半的源块加单个 V
        // 都在写槽之前按实际作者列加快照长度返回诊断，不会先分配巨量槽位或整数溢出。
        CompileResult tooLongSource = InstructionCompiler.compile(
                stationary("f".repeat(InstructionTape.MAX_LENGTH + 1)), List.of());
        assertFalse(tooLongSource.isSuccess());
        assertTrue(tooLongSource.diagnostics().get(0).contains("above the maximum"),
                () -> tooLongSource.diagnostics().toString());

        String oversizedBlock = "f".repeat(InstructionTape.MAX_LENGTH / 2 + 1) + "V";
        CompileResult tooLongExpansion = InstructionCompiler.compile(
                stationary(oversizedBlock), List.of());
        assertFalse(tooLongExpansion.isSuccess());
        assertTrue(tooLongExpansion.diagnostics().get(0).contains("above the maximum"),
                () -> tooLongExpansion.diagnostics().toString());
    }

    private static CompileResult success(String source) {
        return success(stationary(source), List.of());
    }

    private static CompileResult success(
            MechanismDraft mechanism, List<TrackSpec> tracks) {
        CompileResult compiled = InstructionCompiler.compile(mechanism, tracks);
        assertTrue(compiled.isSuccess(), () -> compiled.diagnostics().toString());
        return compiled;
    }

    private static MechanismDraft stationary(String source) {
        return new MechanismDraft(
                new GridPoint(0, 0), Direction.NORTH, 1, false, source);
    }

    private static MechanismDraft piston(String source) {
        return piston(1, source);
    }

    private static MechanismDraft piston(int length, String source) {
        return new MechanismDraft(
                new GridPoint(0, 0), Direction.NORTH, length, true, source);
    }

    private static MechanismDraft armAt(GridPoint base, String source) {
        // 回程推演使用草稿的初始基座、朝向与源码，草稿不创建运行期机构或指令带。
        return new MechanismDraft(base, Direction.NORTH, 1, false, source);
    }
}
