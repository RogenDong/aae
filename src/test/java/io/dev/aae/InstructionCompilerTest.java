package io.dev.aae;

import io.dev.aae.mech.Instruction;
import io.dev.aae.mech.InstructionTape;
import io.dev.aae.mech.MechanismSpec;
import io.dev.aae.mech.PistonSpec;
import io.dev.aae.mech.StationarySpec;
import io.dev.aae.tools.InstructionCompiler;
import io.dev.aae.tools.InstructionCompiler.CompileResult;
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
        CompileResult compiled = InstructionCompiler.compile("  .. f d . a", stationary(), List.of());

        assertTrue(compiled.isSuccess(), () -> compiled.diagnostics().toString());
        assertEquals("fd.a", compiled.instructions());
        assertEquals(2, compiled.startCycle());
        assertEquals(InstructionTape.Playback.LOOPING, compiled.playback());

        CompileResult onlyWaits = InstructionCompiler.compile(" . . ", stationary(), List.of());
        assertTrue(onlyWaits.isSuccess());
        assertEquals("", onlyWaits.instructions());
        assertEquals(2, onlyWaits.startCycle());
    }

    @Test
    void repeatCopiesOneSnapshotAndPacksLaterCopies() {
        // 单次 V 复制上一块：源块含内部等待。连续多个 V 算同一组，只用一份原始快照，
        // 后续副本紧跟前一份末尾，而不是在各自作者列上递归复制。
        assertEquals("fdafda", success("fdaV").instructions());
        assertEquals("fd.afd.a", success("f d . a V").instructions());
        assertEquals("fdafdafda", success("fdaV V").instructions());
        assertEquals(success("fdaV V").instructions(), success("fdaVV").instructions());
    }

    @Test
    void repeatConflictsWithFollowingAuthorColumns() {
        // 复制会把后续作者列挤到展开区间里：作者必须留够列距，冲突通过诊断返回而不是抛异常。
        CompileResult conflict = InstructionCompiler.compile("fdaVVd", stationary(), List.of());

        assertFalse(conflict.isSuccess());
        assertEquals("", conflict.instructions());
        assertTrue(conflict.diagnostics().get(0).contains("collides with column 5"),
                () -> conflict.diagnostics().toString());
    }

    @Test
    void resetEmitsReturnInstructionsAndMayOverwriteReservedWaits() {
        // 活塞臂 f d w 之后是抓住、顺时针 90°、伸长一格；回程先释放、再缩回、再最短回转。
        // 两个显式等待只是给回程预留列，宏展开允许占用它们。
        CompileResult compiled = InstructionCompiler.compile("fdwC..f", piston(), List.of());

        assertTrue(compiled.isSuccess(), () -> compiled.diagnostics().toString());
        assertEquals("fdwrsaf", compiled.instructions());
    }

    @Test
    void resetConflictsWhenItsExpansionRunsIntoTheNextInstruction() {
        // 回程需要两列，但作者把 f 写在紧邻的下一列；不整体顺延，因此报冲突。
        CompileResult conflict = InstructionCompiler.compile("fdwCf", piston(), List.of());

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
        MechanismSpec openBase = armAt(new GridPoint(0, 0));
        assertEquals("gggtt", success(openBase, "gggC", List.of(open)).instructions());
        assertEquals("ttt.", success(openBase, "tttC", List.of(open)).instructions());

        TrackSpec loop = new TrackSpec(true,
                new GridPoint(0, 0), new GridPoint(1, 0), new GridPoint(1, 1), new GridPoint(0, 1));
        // 环绕一整圈回到原点：位移为零，回程为空。
        assertEquals("gggg.", success(armAt(new GridPoint(0, 0)), "ggggC", List.of(loop)).instructions());
        // 从第二格出发前进三格等价于后退一格，回程走更短的正向一步。
        assertEquals("gggg", success(armAt(new GridPoint(1, 0)), "gggC", List.of(loop)).instructions());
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
                List.of("fda", "fdaVVd", "fd", "fdB"),
                List.of(stationary(), stationary(), stationary(), stationary()),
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

        assertThrows(IllegalArgumentException.class, () -> InstructionCompiler.compileAll(
                List.of("f", "d"), List.of(stationary()), List.of()));
    }

    @Test
    void compileAllLeavesEveryTapeAloneWhenNothingLoops() {
        // 全部单次播放时统一长度为 0：任何带都不补齐，起点也各自保留。
        List<CompileResult> compiled = InstructionCompiler.compileAll(
                List.of("fB", " . d B"), List.of(stationary(), stationary()), List.of());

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

        CompileResult failed = InstructionCompiler.compile("fdwCf", piston(), List.of());
        assertThrows(IllegalStateException.class, failed::toTape);
    }

    @Test
    void expansionsAboveTheTapeLimitBecomeDiagnostics() {
        // 编译期展开与运行期共用同一上限：过长源码、以及作者列不长但复制次数失控的 Repeat
        // 都在写槽之前就返回诊断，不会先分配巨量槽位或整数溢出。
        CompileResult tooLongSource = InstructionCompiler.compile(
                "f".repeat(InstructionTape.MAX_LENGTH + 1), stationary(), List.of());
        assertFalse(tooLongSource.isSuccess());
        assertTrue(tooLongSource.diagnostics().get(0).contains("above the maximum"),
                () -> tooLongSource.diagnostics().toString());

        String runawayRepeat = "fd" + "V".repeat(40_000);
        CompileResult tooLongExpansion = InstructionCompiler.compile(runawayRepeat, stationary(), List.of());
        assertFalse(tooLongExpansion.isSuccess());
        assertTrue(tooLongExpansion.diagnostics().get(0).contains("above the maximum"),
                () -> tooLongExpansion.diagnostics().toString());
    }

    private static CompileResult success(String source) {
        return success(stationary(), source, List.of());
    }

    private static CompileResult success(
            MechanismSpec mechanism, String source, List<TrackSpec> tracks) {
        CompileResult compiled = InstructionCompiler.compile(source, mechanism, tracks);
        assertTrue(compiled.isSuccess(), () -> compiled.diagnostics().toString());
        return compiled;
    }

    private static MechanismSpec stationary() {
        return new StationarySpec(
                new GridPoint(0, 0), Direction.NORTH, InstructionTape.empty());
    }

    private static MechanismSpec piston() {
        return new PistonSpec(new GridPoint(0, 0), Direction.NORTH, InstructionTape.empty());
    }

    private static MechanismSpec armAt(GridPoint base) {
        // 回程推演使用机械臂的初始基座与轨道；编译不读取该定义自己的指令带。
        return new StationarySpec(base, Direction.NORTH, InstructionTape.empty());
    }
}
