package io.dev.aae.tools;

import io.dev.aae.mech.Instruction;
import io.dev.aae.mech.InstructionTape;
import io.dev.aae.mech.MechanismSpec;
import io.dev.aae.track.TrackSpec;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 指令带编译器：把带宏的作者源码编译成普通指令串。
 *
 * <p>宏只在编译期存在，运行期只看到普通 {@link Instruction}。可用的单字节宏：</p>
 *
 * <ul>
 *   <li>{@code C} 回程 Reset：按编译期静态推演的手臂状态补齐返回指令；</li>
 *   <li>{@code V} 重复 Repeat：把当前已编译块原样复制到后续列；</li>
 *   <li>{@code B} 停机 Halt：把整条带标记为单次播放，并截断其后的作者内容；</li>
 *   <li>{@code O} 闲置 Idle：从上一段工作末尾等待到 {@code O} 所在列。</li>
 * </ul>
 *
 * <p>ASCII 空白不占列；前导显式 {@code .} 折算成该带自己的起始周期偏移；其余 {@code .}
 * 是作者预留的等待列，可被宏展开覆盖。编译结果与冲突诊断一起返回，不抛出编译异常。</p>
 */
public final class InstructionCompiler {

    private InstructionCompiler() {
        throw new AssertionError("no instances");
    }

    /**
     * 一条指令带的编译结果。
     *
     * <p>成功时 {@link #instructions()} 是展开后的普通指令串，可直接交给
     * {@link InstructionTape#parse(String, long, InstructionTape.Playback)}；失败时它为空串，
     * 具体原因在 {@link #diagnostics()} 中，且不提供可执行的部分结果。</p>
     *
     * @param instructions 展开后的普通指令串（只含普通指令符号）
     * @param startCycle   前导显式等待折算出的起始周期
     * @param playback     播放模式：出现 {@code B} 为单次，否则循环
     * @param diagnostics  冲突或作者错误描述；空表示编译成功
     */
    public record CompileResult(
            String instructions,
            long startCycle,
            InstructionTape.Playback playback,
            List<String> diagnostics) {

        public CompileResult {
            Objects.requireNonNull(instructions, "instructions");
            Objects.requireNonNull(playback, "playback");
            diagnostics = List.copyOf(Objects.requireNonNull(diagnostics, "diagnostics"));
        }

        /** 是否编译成功。 */
        public boolean isSuccess() {
            return diagnostics.isEmpty();
        }

        /**
         * 把成功的编译结果转成不可变指令带。
         *
         * @throws IllegalStateException 该结果包含编译冲突
         */
        public InstructionTape toTape() {
            if (!isSuccess()) {
                throw new IllegalStateException(
                        "cannot build a tape from a failed compile result: " + diagnostics);
            }
            return InstructionTape.parse(instructions, startCycle, playback);
        }
    }

    /**
     * 编译一条来源指令带。
     *
     * <p>{@code mechanism} 只提供类型、初始臂长与初始基座，用来推演 {@code C} 的回程；
     * 它已有的指令带不参与编译，也不会被修改。{@code tracks} 中唯一包含初始基座的轨道
     * 被视为该臂的选定轨道；没有匹配按无轨道处理，多条匹配返回诊断。</p>
     *
     * @param source    作者源码，可含空白、普通指令符号与 {@code C/V/B/O}
     * @param mechanism 提供回程推演上下文的机械臂定义
     * @param tracks    候选轨道，按声明顺序
     * @return 编译结果；冲突通过诊断返回
     */
    public static CompileResult compile(
            String source, MechanismSpec mechanism, List<TrackSpec> tracks) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(mechanism, "mechanism");
        Objects.requireNonNull(tracks, "tracks");
        return new Expansion(source, mechanism, tracks).run();
    }

    /**
     * 批量编译多条来源指令带。
     *
     * <p>输出与输入一一对应并保持声明顺序。全部展开完成后，只把循环播放的带补齐到其中
     * 最长的展开长度：其它循环带在新结果里尾部补 {@code .}，单次带不补齐，起始周期不变。
     * 编译失败项保留自己的诊断，其余带不受影响。</p>
     *
     * @param sources    作者源码列表
     * @param mechanisms 与 {@code sources} 等长的机械臂定义列表
     * @param tracks     候选轨道，供每条带独立选择
     * @return 与输入等长、顺序一致的不可变结果列表
     * @throws IllegalArgumentException 源码与机械臂数量不一致
     */
    public static List<CompileResult> compileAll(
            List<String> sources,
            List<? extends MechanismSpec> mechanisms,
            List<TrackSpec> tracks) {
        Objects.requireNonNull(sources, "sources");
        Objects.requireNonNull(mechanisms, "mechanisms");
        Objects.requireNonNull(tracks, "tracks");
        if (sources.size() != mechanisms.size()) {
            throw new IllegalArgumentException(
                    "sources and mechanisms must have the same size: "
                            + sources.size() + " != " + mechanisms.size());
        }

        List<CompileResult> compiled = new ArrayList<>(sources.size());
        int unifiedLength = 0;
        for (int index = 0; index < sources.size(); index++) {
            CompileResult result = compile(sources.get(index), mechanisms.get(index), tracks);
            if (result.isSuccess() && result.playback() == InstructionTape.Playback.LOOPING) {
                unifiedLength = Math.max(unifiedLength, result.instructions().length());
            }
            compiled.add(result);
        }

        List<CompileResult> aligned = new ArrayList<>(compiled.size());
        for (int index = 0; index < compiled.size(); index++) {
            CompileResult result = compiled.get(index);
            if (!result.isSuccess()) {
                // 批量结果的诊断必须能回到具体那条带。
                List<String> located = new ArrayList<>(result.diagnostics().size());
                for (String diagnostic : result.diagnostics()) {
                    located.add("tape[" + index + "] " + diagnostic);
                }
                aligned.add(new CompileResult(
                        "", result.startCycle(), result.playback(), located));
            } else if (result.playback() == InstructionTape.Playback.LOOPING
                    && result.instructions().length() < unifiedLength) {
                aligned.add(new CompileResult(
                        pad(result.instructions(), unifiedLength),
                        result.startCycle(),
                        result.playback(),
                        result.diagnostics()));
            } else {
                aligned.add(result);
            }
        }
        return List.copyOf(aligned);
    }

    private static String pad(String program, int length) {
        return program + ".".repeat(length - program.length());
    }

    /** 编译中的冲突：内部用于中止当前带，并转成诊断返回。 */
    private static final class Conflict extends RuntimeException {
        private Conflict(String message) {
            super(message, null, false, false);
        }
    }

    /** 单条带的展开过程。 */
    private static final class Expansion {

        /** 缓冲槽位的占用状态；只有宏展开与作者动作会写槽，作者预留的等待可被覆盖。 */
        private enum Kind {
            /** 没有作者内容，可被宏展开写入。 */
            FREE,
            /** 作者列上的动作或宏，尚未处理。 */
            PENDING,
            /** 作者预留的等待列，未覆盖时输出等待。 */
            RESERVED,
            /** 已写入普通指令。 */
            FILLED
        }

        private static final class Slot {
            private Kind kind = Kind.FREE;
            private Instruction instruction;
        }

        private final List<String> diagnostics = new ArrayList<>();
        private final char[] author;
        /** 前导显式等待的数量：既是该带的起始周期，也是诊断里作者列编号的偏移。 */
        private final long startCycle;
        private final MechanismSpec mechanism;
        private final TrackSpec track;
        private final int initialTrackIndex;
        private final List<Slot> slots = new ArrayList<>();

        private InstructionTape.Playback playback = InstructionTape.Playback.LOOPING;
        private int lastEnd;
        private int lastRepeat;
        private int resetFrom;
        private boolean newBlock;
        private int truncateAt = Integer.MAX_VALUE;

        private Expansion(String source, MechanismSpec mechanism, List<TrackSpec> tracks) {
            this.mechanism = mechanism;
            long waits = 0;
            StringBuilder authorBuilder = new StringBuilder(source.length());
            boolean leading = true;
            for (int index = 0; index < source.length(); index++) {
                char symbol = source.charAt(index);
                if (Character.isWhitespace(symbol)) {
                    continue;
                }
                if (leading && symbol == '.') {
                    waits++;
                    continue;
                }
                leading = false;
                authorBuilder.append(symbol);
            }
            this.startCycle = waits;
            this.author = authorBuilder.toString().toCharArray();
            if (author.length > InstructionTape.MAX_LENGTH) {
                diagnostics.add("source has " + author.length + " author columns, above the maximum "
                        + InstructionTape.MAX_LENGTH);
            }
            for (int index = 0; index < author.length; index++) {
                Slot slot = new Slot();
                slot.kind = author[index] == '.' ? Kind.RESERVED : Kind.PENDING;
                slots.add(slot);
            }

            TrackSpec selected = null;
            int selectedIndex = 0;
            for (TrackSpec candidate : tracks) {
                int position = candidate.points().indexOf(mechanism.initialPosition());
                if (position < 0) {
                    continue;
                }
                if (selected != null) {
                    selected = null;
                    selectedIndex = -2;
                    break;
                }
                selected = candidate;
                selectedIndex = position;
            }
            if (selectedIndex == -2) {
                diagnostics.add("ambiguous track: more than one track contains base "
                        + mechanism.initialPosition());
                this.track = null;
                this.initialTrackIndex = 0;
            } else {
                this.track = selected;
                this.initialTrackIndex = selectedIndex;
            }
        }

        private CompileResult run() {
            if (!diagnostics.isEmpty()) {
                return failure();
            }
            try {
                expand();
            } catch (Conflict conflict) {
                diagnostics.add("tape conflict: " + conflict.getMessage());
                return failure();
            }
            String program = finish();
            return new CompileResult(program, startCycle, playback, diagnostics);
        }

        private CompileResult failure() {
            return new CompileResult("", startCycle, playback, diagnostics);
        }

        /** 按作者列顺序展开普通指令与宏。 */
        private void expand() {
            for (int index = 0; index < author.length; index++) {
                char symbol = author[index];
                if (symbol == '.') {
                    continue;
                }
                if (newBlock) {
                    lastRepeat = index;
                    resetFrom = index;
                    newBlock = false;
                }
                switch (symbol) {
                    case 'V' -> index = expandRepeat(index);
                    case 'C' -> expandReset(index);
                    case 'B' -> {
                        halt(index);
                        return;
                    }
                    case 'O' -> idle(index);
                    default -> {
                        place(index, instructionOf(symbol, index));
                        lastEnd = Math.max(lastEnd, index + 1);
                    }
                }
            }
        }

        private Instruction instructionOf(char symbol, int index) {
            try {
                return Instruction.fromSymbol(symbol);
            } catch (IllegalArgumentException failure) {
                throw conflict(index, "unknown author symbol '" + symbol + "'");
            }
        }

        /**
         * 展开一组连续 {@code V}：整组只用一份原块快照，第一份写在自己的作者列，
         * 后续副本紧跟前一份末尾；返回组内最后一个作者列。
         */
        private int expandRepeat(int first) {
            int end = first;
            while (end < author.length && author[end] == 'V') {
                end++;
            }
            // 组内作者列改为可覆盖的空位，避免第一份副本自身的列被当成后续动作。
            for (int column = first; column < end; column++) {
                slots.get(column).kind = Kind.RESERVED;
            }

            int sourceEnd = Math.max(lastEnd, lastRepeat);
            List<Instruction> snapshot = new ArrayList<>();
            for (int column = lastRepeat; column < sourceEnd; column++) {
                snapshot.add(column < slots.size() ? symbolAt(column) : Instruction.WAIT);
            }

            // 先在写槽之前按 long 预估整组展开长度：无界复制要变成诊断，而不是耗尽内存或溢出。
            int target = first;
            long projectedEnd = (long) first + (long) snapshot.size() * (end - first);
            if (projectedEnd > InstructionTape.MAX_LENGTH) {
                throw conflict(first, "Repeat expands the tape to " + projectedEnd
                        + " instructions, above the maximum " + InstructionTape.MAX_LENGTH);
            }
            for (int column = first; column < end; column++) {
                if (target < lastEnd) {
                    throw conflict(column, "Repeat target overlaps the previous compiled block");
                }
                for (int offset = 0; offset < snapshot.size(); offset++) {
                    write(target + offset, snapshot.get(offset), -1, column);
                }
                target += snapshot.size();
            }
            lastEnd = target;
            newBlock = true;
            return end - 1;
        }

        /**
         * 展开 {@code C}：只从 {@code resetFrom} 到本列静态推演已编译槽位，沿途记录抓握、
         * 旋转、臂长与轨道位置，再按释放、缩臂、最短回转、轨道回程、伸臂的顺序补齐；
         * 展开可覆盖作者预留的等待，与后续动作冲突时报错。
         */
        private void expandReset(int column) {
            if (column < resetFrom) {
                throw conflict(column, "Reset starts inside the previous macro expansion");
            }
            boolean grabbing = false;
            long rotation = 0;
            int length = mechanism.initialLength();
            int trackPosition = initialTrackIndex;
            boolean piston = mechanism.supportsInstruction(Instruction.EXTEND_PISTON);
            int pointCount = track == null ? 0 : track.points().size();

            for (int index = resetFrom; index < column; index++) {
                Instruction value = symbolAt(index);
                switch (value) {
                    case GRAB -> grabbing = true;
                    case RELEASE -> grabbing = false;
                    case ROTATE_CW -> rotation++;
                    case ROTATE_CCW -> rotation--;
                    case EXTEND_PISTON -> {
                        if (piston) {
                            length = Math.min(MechanismSpec.MAX_LENGTH, length + 1);
                        }
                    }
                    case RETRACT_PISTON -> {
                        if (piston) {
                            length = Math.max(MechanismSpec.MIN_LENGTH, length - 1);
                        }
                    }
                    case MOVE_FORWARD -> trackPosition++;
                    case MOVE_BACKWARD -> trackPosition--;
                    default -> {
                        // 等待与枢轴旋转不影响回程推演的量。
                    }
                }
                if (track != null && !track.isLoop()) {
                    trackPosition = Math.max(0, Math.min(pointCount - 1, trackPosition));
                }
            }

            List<Instruction> reset = new ArrayList<>();
            if (grabbing) {
                reset.add(Instruction.RELEASE);
            }
            while (length > mechanism.initialLength()) {
                reset.add(Instruction.RETRACT_PISTON);
                length--;
            }
            appendRotation(reset, rotation);
            appendTrackReturn(reset, trackPosition - initialTrackIndex, pointCount);
            while (length < mechanism.initialLength()) {
                reset.add(Instruction.EXTEND_PISTON);
                length++;
            }
            if (reset.isEmpty()) {
                reset.add(Instruction.WAIT);
            }
            if ((long) column + reset.size() > InstructionTape.MAX_LENGTH) {
                throw conflict(column, "Reset expands the tape to "
                        + ((long) column + reset.size()) + " instructions, above the maximum "
                        + InstructionTape.MAX_LENGTH);
            }

            for (int offset = 0; offset < reset.size(); offset++) {
                write(column + offset, reset.get(offset), column, column);
            }
            lastEnd = column + reset.size();
            resetFrom = lastEnd;
        }

        /** 按最短方向补齐旋转；正好半圈时沿推演方向的反方向回程。 */
        private void appendRotation(List<Instruction> reset, long rotation) {
            long normalized = Math.floorMod(rotation, 4);
            if (normalized == 1) {
                reset.add(Instruction.ROTATE_CCW);
            } else if (normalized == 3) {
                reset.add(Instruction.ROTATE_CW);
            } else if (normalized == 2) {
                Instruction step = rotation > 0 ? Instruction.ROTATE_CCW : Instruction.ROTATE_CW;
                reset.add(step);
                reset.add(step);
            }
        }

        /** 按最短路径补齐轨道回程：开轨用夹紧后的位移，闭轨按格数取模。 */
        private void appendTrackReturn(List<Instruction> reset, int steps, int pointCount) {
            if (track == null || steps == 0) {
                return;
            }
            int returnSteps = steps;
            if (track.isLoop() && pointCount > 0) {
                returnSteps = Math.floorMod(steps, pointCount);
                if (2 * returnSteps > pointCount) {
                    returnSteps -= pointCount;
                }
            }
            Instruction step = returnSteps > 0 ? Instruction.MOVE_BACKWARD : Instruction.MOVE_FORWARD;
            for (int count = 0; count < Math.abs(returnSteps); count++) {
                reset.add(step);
            }
        }

        /** {@code B}：标记单次播放并截断其后的作者内容；落在宏展开区间内时报错。 */
        private void halt(int column) {
            if (column < slots.size() && slots.get(column).kind == Kind.FILLED) {
                throw conflict(column, "Halt column is covered by a macro expansion");
            }
            playback = InstructionTape.Playback.ONCE;
            truncateAt = column;
        }

        /** {@code O}：把上一段工作末尾到本列的槽位补成等待，不吞掉已编译动作。 */
        private void idle(int column) {
            if (column < lastEnd) {
                throw conflict(column, "Idle column is covered by a macro expansion");
            }
            for (int index = lastEnd; index <= column; index++) {
                if (slotAt(index).kind == Kind.FILLED) {
                    throw conflict(column, "Idle overlaps a compiled instruction");
                }
            }
            for (int index = lastEnd; index <= column; index++) {
                Slot slot = slotAt(index);
                slot.kind = Kind.FILLED;
                slot.instruction = Instruction.WAIT;
            }
            lastEnd = column + 1;
        }

        /** 把普通指令写到自己的作者列；覆盖预留等待是错误，标题列只允许写自己。 */
        private void place(int column, Instruction instruction) {
            write(column, instruction, column, column);
        }

        private void write(int column, Instruction instruction, int ownedColumn, int authorColumn) {
            Slot slot = slotAt(column);
            switch (slot.kind) {
                case FILLED, PENDING -> {
                    if (column != ownedColumn) {
                        throw conflict(authorColumn, "expansion collides with column "
                                + (column + startCycle));
                    }
                }
                case RESERVED, FREE -> {
                    // 展开可以占用未使用的等待与空位。
                }
            }
            slot.kind = Kind.FILLED;
            slot.instruction = instruction;
        }

        private Slot slotAt(int column) {
            while (slots.size() <= column) {
                slots.add(new Slot());
            }
            return slots.get(column);
        }

        /** 槽位当前的可执行符号：未写入的内容一律读作等待。 */
        private Instruction symbolAt(int column) {
            if (column < 0 || column >= slots.size()) {
                return Instruction.WAIT;
            }
            Slot slot = slots.get(column);
            return slot.kind == Kind.FILLED && slot.instruction != null
                    ? slot.instruction
                    : Instruction.WAIT;
        }

        /** 输出展开结果：未覆盖的预留列转成等待，{@code B} 之后的内容被丢弃。 */
        private String finish() {
            int length = Math.min(truncateAt, slots.size());
            StringBuilder program = new StringBuilder(length);
            for (int index = 0; index < length; index++) {
                program.append(symbolAt(index).symbol());
            }
            return program.toString();
        }

        private Conflict conflict(int column, String message) {
            return new Conflict("author column " + (column + startCycle) + ": " + message);
        }
    }
}
