package io.dev.aae;

import io.dev.aae.mech.*;

import io.dev.aae.glyph.GlyphExecutionException;
import io.dev.aae.glyph.GlyphInstance;
import io.dev.aae.glyph.GlyphPhase;
import io.dev.aae.glyph.GlyphSpec;
import io.dev.aae.track.TrackDirection;

import java.io.Serial;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 指令带驱动的方格网格模拟器。
 *
 * <p>每个周期严格分成两个半周期：第一半周期只执行 {@code GRAB}/{@code RELEASE}，第二半
 * 周期执行移动、旋转、枢轴旋转和活塞伸缩。每个半周期的推进顺序：</p>
 *
 * <ol>
 *   <li>解码：所有机构基于同一个当前周期读取指令；</li>
 *   <li>意图：本条指令把意图投递给目标实体——第一半周期的抓取面向格点上的分子，
 *       释放面向已持有的实体；第二半周期的移动与转向携带被持有的实体；</li>
 *   <li>冲突检查：同一实体收到不兼容意图时停机并记录警告；</li>
 *   <li>变换：机构自身与被携带实体的新状态写入暂存区；</li>
 *   <li>提交：所有变换成功后统一替换当前状态，并落盘被抓住的分子；</li>
 *   <li>延迟产物：在机构运动之后按登记顺序落盘目标格点已经让开的符文产物，仍然被占用的
 *       留队到当前整数周期的第二半周期结束；</li>
 *   <li>生产：占位空闲的输入从 {@link Inventory} 扣减一份原料并把模板原子放进棋盘，原料
 *       不足或与延迟产物格点相交的模板整份跳过；</li>
 *   <li>符文：换用本半周期唯一的棋盘视图（上一个周期的临时键已在周期开始时清除），
 *       按计划声明顺序执行全部符文，后一个能看到前一个已提交的变更；</li>
 *   <li>消费：输出消费类型、长期键与位置完全一致的未抓取分子，并把一份对应产品提交到库存。</li>
 * </ol>
 *
 * <p>尚未落盘的延迟产物格点在同一半周期内就算已占用：机构运动落到这些格点时抛出
 * {@link GlyphExecutionException} 并回滚整个周期；已经落盘的产物则是普通棋盘原子，
 * 机构压到它时走普通同格冲突的警告停机路径。输入模板与预留格点相交时静默跳过整份模板。</p>
 *
 * <p>因此输入和输出可能在同一周期的两个半周期分别生产或消费；两个半周期都结束后
 * {@code cycle} 才加一。整个 {@link #step()} 由变更日志保护：任何异常都会回滚本周期开始的
 * 状态（含符文实例状态、延迟产物队列与库存余量）、把模拟器标记为 {@code halted}，并把同一个
 * 异常对象原样抛给调用方。</p>
 *
 * <p>连续扫掠碰撞检查（分子-分子、基座-基座、分子-基座）默认开启，只能在构造实例时关闭；
 * 普通原子、机械臂基座和半周期新原子的碰撞半径分别为
 * 0.375、0.25 和 0.1875 格；有界棋盘始终检查分子扫掠范围。
 * 一旦停机，后续 {@link #step()} 和
 * {@link #run(long)} 不再推进任何状态，{@link #reset()} 才能恢复运行。</p>
 *
 * <p>符文的实例状态、执行上下文与半周期棋盘视图由包级私有的 {@link GlyphRuntime} 持有；
 * 本类保留机构与原子棋盘的运行态、周期事务和输出消费，只在半周期的符文阶段调用它。
 * 两者共享同一份棋盘与实体索引，拆分的是编排逻辑而不是状态。</p>
 *
 * <p>默认使用无限棋盘。有界棋盘在构造时校验 I/O、符文占位和机构初始位姿；
 * 运行时在提交前检查机构基座、抓握点与分子落点，越界时回滚当前周期并停机。</p>
 */
public final class OrthogonalSimulator {

    private final SimulationPlan plan;
    /** 棋盘坐标范围：无限或原点在西北角的有界棋盘。 */
    private final BoardLimit boardLimit;
    private final String layoutViolation;
    /** 是否检查碰撞 */
    private final boolean sweepCollisionEnabled;
    /** 机械臂的坐标 x */
    private final long[] x;
    /** 机械臂的坐标 y */
    private final long[] y;
    /** 机械臂的朝向 */
    private final byte[] direction;
    /** 机械臂的长度 */
    private final byte[] length;
    /** 机械臂抓取状态 */
    private final boolean[] grabbed;

    /** 下周期机械臂坐标 x */
    private final long[] nextX;
    /** 下周期机械臂坐标 y */
    private final long[] nextY;
    /** 下周期机械臂朝向 */
    private final byte[] nextDirection;
    /** 下周期机械臂长度 */
    private final byte[] nextLength;
    /** 下周期机械臂抓取状态 */
    private final boolean[] nextGrabbed;
    /** 待执行的指令 */
    private final Instruction[] pendingInstructions;
    private final long[] pendingTrackDeltaX;
    private final long[] pendingTrackDeltaY;
    /**
     * 统一指令带长度：计划中最长循环指令带的长度。
     *
     * <p>初始化时按循环带的 {@code tape.length()} 取最大值，与各指令带的 {@code startCycle} 无关；
     * 较短指令带在这个长度内以等待补齐，最长指令带的内容与节拍保持不变，单次播放的带不参与。</p>
     */
    private final int tapeLength;

    /** 原子棋盘。被抓住的原子留在棋盘上，由抓取计数区分是否被持有。 */
    private final AtomGrid board = new AtomGrid();
    private final Map<GridPoint, Long> entityAtPosition = new LinkedHashMap<>();
    private final Map<Long, GridPoint> positionOfEntity = new LinkedHashMap<>();
    private final Map<Long, Integer> grabCounts = new LinkedHashMap<>();
    /** 机构级共享持有集合：同一实体只计一次抓取，顺序由首次命中决定。 */
    private final List<Set<Long>> heldByMechanism;
    private final long[] outputCounts;

    /** 原料与产品库存：输入从这里的原料取料，输出把产品提交到这里。 */
    private final Inventory inventory;

    /** 符文运行态：实例状态、执行上下文与半周期棋盘视图都由它持有。 */
    private final GlyphRuntime glyphs;

    private long nextEntityId;
    private boolean halted;
    private final List<String> warnings = new ArrayList<>();

    private long cycle;

    /** 用计划声明的初始原料配额建立一份新库存；棋盘无限，扫掠碰撞检查开启。 */
    public OrthogonalSimulator(SimulationPlan plan) {
        this(plan, true);
    }

    /**
     * 用计划声明的初始原料配额建立一份新库存；棋盘无限。
     *
     * @param sweepCollisionEnabled 是否检查连续扫掠碰撞；实例创建后不可更改
     */
    public OrthogonalSimulator(SimulationPlan plan, boolean sweepCollisionEnabled) {
        this(plan, new Inventory(), sweepCollisionEnabled);
    }

    /**
     * 用计划声明的初始原料配额建立一份新库存，并限定棋盘为宽 {@code width}、高
     * {@code height} 的有界棋盘，原点在西北角；扫掠碰撞检查开启。
     *
     * @throws IllegalArgumentException 宽或高不为正
     */
    public OrthogonalSimulator(SimulationPlan plan, long width, long height) {
        this(plan, width, height, true);
    }

    /**
     * 同 {@link #OrthogonalSimulator(SimulationPlan, long, long)}，但由构造参数决定是否检查
     * 连续扫掠碰撞。
     *
     * @throws IllegalArgumentException 宽或高不为正
     */
    public OrthogonalSimulator(SimulationPlan plan, long width, long height,
                               boolean sweepCollisionEnabled) {
        this(plan, new Inventory(), BoardLimit.of(width, height), sweepCollisionEnabled);
    }

    /**
     * 用调用方提供的库存运行计划；棋盘无限，扫掠碰撞检查开启。
     *
     * <p>构造时把计划里各 {@link InputSpec#stock()} 声明的初始原料配额注入库存（在已有余量
     * 上原子累加）。运行期请通过 {@link #inventory()} 维护原料与产品；模拟器重置不会清空
     * 或恢复库存。</p>
     */
    public OrthogonalSimulator(SimulationPlan plan, Inventory inventory) {
        this(plan, inventory, true);
    }

    /**
     * 同 {@link #OrthogonalSimulator(SimulationPlan, Inventory)}，但由构造参数决定是否检查
     * 连续扫掠碰撞。
     */
    public OrthogonalSimulator(SimulationPlan plan, Inventory inventory,
                               boolean sweepCollisionEnabled) {
        this(plan, inventory, BoardLimit.unbounded(), sweepCollisionEnabled);
    }

    /**
     * 用调用方提供的库存运行计划，并限定棋盘为宽 {@code width}、高 {@code height} 的有界棋盘；
     * 扫掠碰撞检查开启。
     *
     * <p>库存配额注入与无限棋盘一致。坐标约束见
     * {@link #OrthogonalSimulator(SimulationPlan, Inventory, BoardLimit, boolean)}。</p>
     *
     * @throws IllegalArgumentException 宽或高不为正
     */
    public OrthogonalSimulator(SimulationPlan plan, Inventory inventory, long width, long height) {
        this(plan, inventory, width, height, true);
    }

    /**
     * 同 {@link #OrthogonalSimulator(SimulationPlan, Inventory, long, long)}，但由构造参数决定
     * 是否检查连续扫掠碰撞。
     *
     * @throws IllegalArgumentException 宽或高不为正
     */
    public OrthogonalSimulator(SimulationPlan plan, Inventory inventory, long width, long height,
                               boolean sweepCollisionEnabled) {
        this(plan, inventory, BoardLimit.of(width, height), sweepCollisionEnabled);
    }

    /**
     * 用调用方提供的库存与棋盘范围运行计划；扫掠碰撞检查开启。
     *
     * <p>有界棋盘锁定原点 {@code (0,0)} 为西北角、只向正 x 与正 y 展开：机械臂的每个启用抓握点
     * 与棋盘上每个原子的格点都必须落在 {@code [0,width) × [0,height)} 内，越界即按确定性停机
     * 规则记录警告并停止推进。无界棋盘（{@link BoardLimit#unbounded()}）不做任何坐标限制。</p>
     */
    public OrthogonalSimulator(SimulationPlan plan, Inventory inventory, BoardLimit limit) {
        this(plan, inventory, limit, true);
    }

    /**
     * 用调用方提供的库存与棋盘范围运行计划。
     *
     * <p>有界棋盘锁定原点 {@code (0,0)} 为西北角、只向正 x 与正 y 展开：机械臂的每个启用抓握点
     * 与棋盘上每个原子的格点都必须落在 {@code [0,width) × [0,height)} 内，越界即按确定性停机
     * 规则记录警告并停止推进。无界棋盘（{@link BoardLimit#unbounded()}）不做任何坐标限制。</p>
     *
     * @param sweepCollisionEnabled 是否检查分子-分子、基座-基座与分子-基座的连续扫掠碰撞；
     *         关闭后终点同格冲突、静态布局校验与有界棋盘的扫掠越界检查仍然生效
     */
    public OrthogonalSimulator(SimulationPlan plan, Inventory inventory, BoardLimit limit,
                               boolean sweepCollisionEnabled) {
        this.sweepCollisionEnabled = sweepCollisionEnabled;
        this.plan = Objects.requireNonNull(plan, "plan");
        this.inventory = Objects.requireNonNull(inventory, "inventory");
        this.boardLimit = Objects.requireNonNull(limit, "limit");
        this.layoutViolation = findLayoutViolation();

        int size = plan.size();
        this.x = new long[size];
        this.y = new long[size];
        this.direction = new byte[size];
        this.length = new byte[size];
        this.grabbed = new boolean[size];
        this.nextX = new long[size];
        this.nextY = new long[size];
        this.nextDirection = new byte[size];
        this.nextLength = new byte[size];
        this.nextGrabbed = new boolean[size];
        this.pendingInstructions = new Instruction[size];
        this.pendingTrackDeltaX = new long[size];
        this.pendingTrackDeltaY = new long[size];
        this.tapeLength = synchronizedTapeLength(plan);
        this.heldByMechanism = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            this.heldByMechanism.add(new LinkedHashSet<>(8));
        }
        this.outputCounts = new long[plan.outputs().size()];
        this.glyphs = new GlyphRuntime(
                plan,
                board,
                entityAtPosition,
                positionOfEntity,
                grabCounts,
                this::heldEntityIds,
                this::getNextEntityId);
        reset();
        inventory.replenishInitialStocks(plan.inputs());
    }

    /** 全部机构当前持有的实体并集，供符文棋盘视图判断“被抓取”。 */
    private Set<Long> heldEntityIds() {
        return heldByMechanism.stream()
                .flatMap(Set::stream)
                .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * 统一指令带长度：计划中最长循环指令带的长度。
     *
     * <p>只比较 {@link InstructionTape.Playback#LOOPING} 带的 {@link InstructionTape#length()}，
     * 因此 {@code startCycle} 不参与最大值计算，单次播放的带也不参与：它们按自身长度播完即停，
     * 不会因为别的带更长而被无限重复。没有循环带时返回 {@code 0}。</p>
     */
    private static int synchronizedTapeLength(SimulationPlan plan) {
        int longest = 0;
        for (MechanismSpec mechanism : plan.mechanisms()) {
            InstructionTape tape = mechanism.tape();
            if (tape.playback() != InstructionTape.Playback.LOOPING) {
                continue;
            }
            longest = Math.max(longest, tape.length());
        }
        return longest;
    }

    private long getNextEntityId() {
        return nextEntityId++;
    }

    public SimulationPlan plan() {
        return plan;
    }

    /**
     * 本次运行使用的棋盘坐标范围。
     *
     * <p>无限棋盘返回 {@link BoardLimit#unbounded()}；有界棋盘的原点在西北角，合法格点是
     * {@code [0,width) × [0,height)}。渲染层与调用方据此决定可绘制区域。</p>
     */
    public BoardLimit boardLimit() {
        return boardLimit;
    }

    /**
     * 是否检查连续（扫掠）碰撞：分子-分子、基座-基座、分子-基座；默认开启。
     *
     * <p>该配置只能在构造实例时设定，{@link #reset()} 不会改变它。</p>
     */
    public boolean isSweepCollisionEnabled() {
        return sweepCollisionEnabled;
    }

    /**
     * 本次运行使用的原料/产品库存。
     *
     * <p>调用方通过它补货（{@link Inventory#replenish(InputSpec, long)}）、查询余量并取走产品
     * （{@link Inventory#takeProduct(OutputSpec, long)}）。库存参与周期事务：{@link #step()}
     * 抛出异常回滚时，本周期内扣减的原料与提交的产品也会一并撤销。</p>
     */
    public Inventory inventory() {
        return inventory;
    }

    public long cycle() {
        return cycle;
    }

    public int mechanismCount() {
        return x.length;
    }

    /**
     * 统一指令带长度：计划中最长循环指令带的长度，初始化时固定，与各带的 {@code startCycle} 无关。
     *
     * <p>单次播放的带不参与该长度，按自身内容播完即停。模拟推进、运动预览与动画插值都应
     * 使用它读取指令，才能与 {@link #step()} 的节拍一致。</p>
     */
    public int tapeLength() {
        return tapeLength;
    }

    /** 计划里的符文数量。 */
    public int glyphCount() {
        return glyphs.count();
    }

    public void init() {
        reset();
        if (!halted) {
            spawnInputs();
        }
    }

    /**
     * 恢复模拟器的机构、棋盘、符文和输出计数运行态。
     *
     * <p>库存属于外部运行资源：{@code reset()} 不清空、不回滚、也不重新注入计划配额，
     * 因此在 {@code init()} 或 {@code reset()} 之前补入的原料以及已提交但尚未取走的产品都会保留。</p>
     */
    public void reset() {
        cycle = 0;
        halted = false;
        warnings.clear();
        board.clear();
        entityAtPosition.clear();
        positionOfEntity.clear();
        grabCounts.clear();
        heldByMechanism.forEach(Set::clear);
        Arrays.fill(grabbed, false);
        Arrays.fill(nextGrabbed, false);
        Arrays.fill(outputCounts, 0);
        nextEntityId = 1;
        List<MechanismSpec> mechanisms = plan.mechanisms();
        for (int i = 0; i < mechanisms.size(); i++) {
            MechanismSpec mechanism = mechanisms.get(i);
            x[i] = mechanism.initialPosition().x();
            y[i] = mechanism.initialPosition().y();
            direction[i] = (byte) mechanism.initialDirection().ordinal();
            length[i] = (byte) mechanism.initialLength();
        }
        glyphs.reset();
        if (layoutViolation != null) {
            recordHalt(layoutViolation);
        }
    }

    /**
     * 推进一个周期。
     *
     * <p>符文回调抛出的业务异常、{@link GlyphExecutionException}，以及“机构运动落到符文
     * 预留格点”这类延迟产物一致性错误，都会让整个周期回滚、把模拟器标记为 {@code halted}，
     * 然后把同一个异常对象原样重新抛出；这里不吞异常、也不包装异常。</p>
     */
    public void step() {
        if (halted) {
            return;
        }
        if (cycle == Long.MAX_VALUE) {
            throw new IllegalStateException("cycle counter exhausted");
        }
        Snapshot snapshot = captureState();
        glyphs.beginCycle(cycle);
        try {
            List<MechanismSpec> mechanisms = plan.mechanisms();
            // 1. 解码：同一周期、同一条指令带语义。
            for (int i = 0; i < mechanisms.size(); i++) {
                pendingInstructions[i] = mechanisms.get(i).instructionAt(cycle, tapeLength);
                resolveTrackMotion(i, pendingInstructions[i]);
            }

            runHalfCycle(GlyphPhase.FIRST_HALF);
            if (halted) {
                return;
            }
            runHalfCycle(GlyphPhase.SECOND_HALF);
            if (halted) {
                return;
            }
        } catch (HaltSignal stop) {
            restoreState(snapshot);
            halted = true;
            cycle++;
            return;
        } catch (RuntimeException | Error failure) {
            restoreState(snapshot);
            halted = true;
            warnings.add("cycle " + cycle + ": " + failure.getClass().getSimpleName()
                    + " from a glyph callback or a deferred product conflict: "
                    + failure.getMessage());
            throw failure;
        }
        cycle++;
    }

    /**
     * 执行一个半周期。
     *
     * <p>顺序：机构指令解码、意图批次、按实体的兼容检查、机构变换暂存、延迟产物落盘、
     * 延迟产物一致性检查、统一提交、输入生产、按计划顺序执行符文、消费输出。
     * 临时键由 {@link OrthogonalSimulator#step()} 在本周期开始时清除。</p>
     *
     * <p>延迟产物在运动检查之前落盘，因此“产物优先于机构运动”是确定的：机构或实体运动
     * 落到尚未落盘的预留格点、或本半周期刚落盘的产物格点时抛出
     * {@link GlyphExecutionException} 并回滚整个周期。</p>
     */
    private void runHalfCycle(GlyphPhase phase) {
        long firstNewEntity = nextEntityId;
        List<MechanismSpec> mechanisms = plan.mechanisms();

        // 1. 解码：同一周期、同一条指令带语义。
//        for (int i = 0; i < mechanisms.size(); i++) {
//            pendingInstructions[i] = mechanisms.get(i).instructionAt(cycle);
//            resolveTrackMotion(i, pendingInstructions[i]);
//        }

        // 2. 收集本半周期的意图批次。
        List<EntityIntent> intents = new ArrayList<>();
        for (int i = 0; i < mechanisms.size(); i++) {
            collectIntents(i, pendingInstructions[i], phase, intents);
        }

        // 3. 按实体分组，并在生成顺序上做兼容检查。
        Map<Long, List<EntityIntent>> intentsByEntity = new LinkedHashMap<>();
        for (EntityIntent intent : intents) {
            List<EntityIntent> prior = intentsByEntity.get(intent.entity());
            if (prior == null) {
                prior = new ArrayList<>();
                intentsByEntity.put(intent.entity(), prior);
            } else {
                for (EntityIntent other : prior) {
                    if (!intent.compatibleWith(other)) {
                        haltForIncompatibleIntents(intent, other);
                        return;
                    }
                }
            }
            prior.add(intent);
        }

        // 4. 机构与实体变换全部写入暂存区；溢出或冲突时没有任何状态被提交。
        if (phase.isSecondHalf()) {
            for (int i = 0; i < mechanisms.size(); i++) {
                transform(i, pendingInstructions[i]);
                if (boardLimit.isBounded()) {
                    String violation = mechanismBoundsViolation(i, new GridPoint(nextX[i], nextY[i]),
                            Direction.fromOrdinal(nextDirection[i]), nextLength[i]);
                    if (violation != null) {
                        haltWithWarning(violation);
                    }
                }
            }
        }
        // 5. 延迟产物落盘：按登记顺序把目标格点已经让开的产物写进棋盘，仍然被占用的留队，
        //    只在当前整数周期内等待。落盘早于运动检查，因此“刚落盘的延迟产物”与“机构运动”的
        //    同格优先级是确定的：产物优先。
        glyphs.flushPendingSpawns();

        // 6. 重叠检查：尚未落盘的预留格点与“刚落盘的延迟产物”格点都属于延迟产物一致性范围，
        //    若实体运动落到其上则抛出 GlyphExecutionException 回滚整周期；普通同格冲突
        //    与尚未落盘的延迟产物压到静止原子上则走警告停机路径。
        Set<GridPoint> reservedCells = glyphs.reservedCells();
        List<AtomChange> changes;
        try {
            changes = computeAtomChanges(intentsByEntity);
        } catch (ArithmeticException overflow) {
            if (boardLimit.isBounded()) {
                haltWithWarning("atom destination exceeds coordinate range, outside " + boardLimit);
            }
            throw overflow;
        }
        if (boardLimit.isBounded()) {
            for (AtomChange change : changes) {
                if (!boardLimit.contains(change.newPosition())) {
                    haltWithWarning("entity #" + change.entity() + " would move to "
                            + change.newPosition() + ", outside " + boardLimit);
                }
            }
        }
        if (!checkAtomOverlaps(changes, reservedCells)) {
            glyphs.clearJustClaimed();
            return;
        }
        if (phase.isSecondHalf()) {
            if (!checkRuntimeOverlaps(changes)) {
                glyphs.clearJustClaimed();
                return;
            }
            checkMotionSweeps(changes, intentsByEntity, firstNewEntity);
        }

        // 7. 提交机构状态。
        if (phase.isSecondHalf()) {
            System.arraycopy(nextX, 0, x, 0, x.length);
            System.arraycopy(nextY, 0, y, 0, y.length);
            System.arraycopy(nextDirection, 0, direction, 0, direction.length);
            System.arraycopy(nextLength, 0, length, 0, length.length);
            System.arraycopy(nextGrabbed, 0, grabbed, 0, grabbed.length);
        }

        // 8. 提交实体状态与持有关系。
        commitAtomChanges(changes);
        for (EntityIntent intent : intents) {
            int i = intent.mechanismIndex();
            Set<Long> held = heldByMechanism.get(i);
            long entity = intent.entity();
            switch (intent.kind()) {
                case GRAB -> {
                    nextGrabbed[i] = true;
                    held.add(entity);
                }
                case RELEASE -> {
                    nextGrabbed[i] = false;
                    held.clear();
                }
                case STAY, MOVE, ROTATE -> {
                    nextGrabbed[i] = grabbed[i];
                    // 持有约束与运动不改变持有关系。
                }
            }
        }
        glyphs.clearJustClaimed();

        // 9. 输入生产：从库存取原料，模板任一格冲突或原料不足就整份跳过。
        long firstInputEntity = nextEntityId;
        spawnInputs();
        checkProducedBaseOverlaps(firstInputEntity);

        // 10. 符文阶段：换用本半周期的棋盘视图（半周期内全部符文共用同一个视图），按计划
        //     顺序执行全部符文；后一个符文能看到前一个在同一半周期提交的变更。
        long firstGlyphEntity = nextEntityId;
        glyphs.runGlyphStage(phase);
        checkProducedBaseOverlaps(firstGlyphEntity);

        // 11. 消费输出：把产品提交到库存。
        consumeOutputs();
    }

    public void run(long cycleCount) {
        if (cycleCount < 0) {
            throw new IllegalArgumentException("cycleCount must be non-negative");
        }
        if (cycleCount > Long.MAX_VALUE - cycle) {
            throw new IllegalArgumentException("cycle count exceeds supported range");
        }
        for (long index = 0; index < cycleCount && !halted; index++) {
            step();
        }
    }

    /** 按计划声明顺序返回机构状态的不可变快照。 */
    public List<MechanismView> mechanisms() {
        List<MechanismView> views = new ArrayList<>(mechanismCount());
        for (int i = 0; i < mechanismCount(); i++) {
            views.add(mechanism(i));
        }
        return List.copyOf(views);
    }

    /** 计划里的符文声明，按声明顺序。 */
    public List<GlyphSpec> glyphSpecs() {
        return glyphs.specs();
    }

    /**
     * 尚未落盘的符文产物数量。
     *
     * <p>符文产物在目标格点被占用时会留在当前整数周期的延迟队列里；第二半周期结束仍未落盘
     * 的产物会被丢弃。队列内容
     * 参与周期事务回滚。</p>
     */
    public int pendingGlyphSpawnCount() {
        return glyphs.pendingSpawns().size();
    }

    /** 按计划声明下标（从 0 开始）读取符文状态；越界抛出 {@link IndexOutOfBoundsException}。 */
    public Object glyphState(int glyphIndex) {
        return glyphs.state(glyphIndex);
    }

    /** 棋盘上指定格点的原子；没有原子时返回 {@code null}。 */
    public Atom atomAt(GridPoint position) {
        return board.get(position);
    }

    /**
     * 返回棋盘上指定格点的稳定实体标识；没有原子时返回 {@code 0L}。
     *
     * <p>渲染层用这个标识把原子与当前机构的持有集合关联起来。格点只是实体
     * 的瞬时位置，不能用来判断一个机构到底持有哪一个原子。</p>
     */
    public long entityAt(GridPoint position) {
        return entityAtPosition.getOrDefault(Objects.requireNonNull(position, "position"), 0L);
    }

    /** 棋盘上全部占用格点，按插入顺序。 */
    public Set<GridPoint> atomPositions() {
        return board.positions();
    }

    /** 棋盘上的原子数量。 */
    public int boardSize() {
        return board.size();
    }

    /** 包含指定格点的分子；该格点没有原子时返回 {@link Molecule#empty()}。 */
    public Molecule moleculeAt(GridPoint position) {
        return MoleculeBfs.moleculeAt(board, position);
    }

    /** 把棋盘上的全部原子划分成分子，按首次出现的原子顺序返回。 */
    public List<Molecule> molecules() {
        return MoleculeBfs.molecules(board);
    }

    /** 指定格点上原子的抓取计数（被几个机构持有）；没有原子时返回 0。 */
    public int grabsAt(GridPoint position) {
        long entity = entityAtPosition.getOrDefault(position, 0L);
        return grabCounts.getOrDefault(entity, 0);
    }

    /** 返回计划中指定下标（从 0 开始）的机构当前持有实体的不可变快照。 */
    public List<Long> heldEntities(int index) {
        return List.copyOf(heldByMechanism.get(Objects.checkIndex(index, mechanismCount())));
    }

    /** 按计划声明下标（从 0 开始）读取输出计数；越界抛出 {@link IndexOutOfBoundsException}。 */
    public long outputCount(int outputIndex) {
        return outputCounts[Objects.checkIndex(outputIndex, outputCounts.length)];
    }

    /** 全部输出计数的独立快照，按计划 outputs() 声明顺序；修改返回数组不影响模拟器。 */
    public long[] outputCounts() {
        return Arrays.copyOf(outputCounts, outputCounts.length);
    }

    /** 每个输出必须达到的消费次数。 */
    public long targetOutputs() {
        return plan.targetOutputs();
    }

    /** 是否所有输出都已达到目标消费次数；没有输出时永远不完成。 */
    public boolean isComplete() {
        if (plan.outputs().isEmpty()) {
            return false;
        }
        for (long count : outputCounts) {
            if (count < plan.targetOutputs()) {
                return false;
            }
        }
        return true;
    }

    public long getSubmitCount() {
        return Arrays.stream(outputCounts).sum();
    }

    /** 模拟器是否已因不兼容意图、原子重叠或符文异常而停机。 */
    public boolean isHalted() {
        return halted;
    }

    /** 已记录的警告，按发生顺序排列。 */
    public List<String> warnings() {
        return List.copyOf(warnings);
    }

    /** 返回一个稳定值，便于在基准测试中消费模拟结果。 */
    public long checksum() {
        long hash = 0x9e3779b97f4a7c15L ^ cycle;
        for (int i = 0; i < mechanismCount(); i++) {
            hash ^= Long.rotateLeft(x[i] * 0xc2b2ae3d27d4eb4fL, i & 63);
            hash ^= Long.rotateRight(y[i] * 0x165667b19e3779f9L, i & 63);
            hash = Long.rotateLeft(hash, 17)
                    ^ direction[i]
                    ^ ((long) length[i] << Byte.SIZE)
                    ^ ((long) plan.mechanisms().get(i).combination().code() << 16);
            for (long entity : heldByMechanism.get(i)) {
                hash = Long.rotateLeft(hash, 17) ^ entity;
            }
        }
        return hash;
    }

    /** 返回计划中指定下标（从 0 开始）的机构状态。 */
    public MechanismView mechanism(int index) {
        Objects.checkIndex(index, mechanismCount());
        return new MechanismView(
                new GridPoint(x[index], y[index]),
                Direction.fromOrdinal(direction[index]),
                length[index],
                plan.mechanisms().get(index).combination(),
                grabbed[index]);
    }

    private void haltForIncompatibleIntents(EntityIntent intent, EntityIntent other) {
        haltWithWarning("entity #" + intent.entity()
                + " received incompatible intents "
                + other.describe() + " (from mechanism[" + other.mechanismIndex()
                + "]) and " + intent.describe()
                + " (from mechanism[" + intent.mechanismIndex() + "])");
    }

    private void haltForMultiEntityDestinationConflict(GridPoint pos, long entity1, long entity2) {
        if (entity1 != 0 && entity2 != 0) {
            haltWithWarning("entity #" + entity1
                            + " would move onto cell " + pos
                            + " already occupied by entity #" + entity2);
        } else {
            haltWithWarning("multiple entities would move onto cell " + pos);
        }
    }

    private void haltForMechanismConflict(int mech, int other, GridPoint pos) {
        haltWithWarning("mechanism[" + mech + "] conflicts with mechanism[" + other + "] at " + pos);
    }

    private void haltForMechanismEntityConflict(int mechIndex, long occupant, GridPoint pos) {
        haltWithWarning("mechanism[" + mechIndex + "] overlaps entity #" + occupant + " at " + pos);
    }

    /** 运行中停机时用信号中止周期，由 step() 统一回滚。 */
    private void haltWithWarning(String warning) {
        recordHalt(warning);
        throw new HaltSignal();
    }

    private void recordHalt(String warning) {
        warnings.add("cycle " + cycle + ": " + warning + "; simulator halted");
        System.err.println("[orthogonal] WARNING: " + warning);
        halted = true;
    }

    /** 静态占位只校验一次：符文的即时和延迟产物都只能使用这些占位。 */
    private String findLayoutViolation() {
        if (!boardLimit.isBounded()) {
            return null;
        }
        String violation = ioBoundsViolation("input", plan.inputs());
        if (violation != null) {
            return violation;
        }
        violation = ioBoundsViolation("output", plan.outputs());
        if (violation != null) {
            return violation;
        }
        for (int i = 0; i < plan.glyphs().size(); i++) {
            GlyphSpec glyph = plan.glyphs().get(i);
            for (GridPoint offset : plan.glyphDefinition(glyph.typeId()).placeholder()) {
                GridPoint cell = glyph.worldPoint(offset);
                if (!boardLimit.contains(cell)) {
                    return "glyph[" + i + "] placeholder " + cell + " is outside " + boardLimit;
                }
            }
        }
        for (int i = 0; i < plan.size(); i++) {
            MechanismSpec mechanism = plan.mechanisms().get(i);
            violation = mechanismBoundsViolation(i, mechanism.initialPosition(),
                    mechanism.initialDirection(), mechanism.initialLength());
            if (violation != null) {
                return violation;
            }
        }
        return null;
    }

    private String ioBoundsViolation(String kind, List<? extends IOSpec> specs) {
        for (int i = 0; i < specs.size(); i++) {
            for (AtomPlacement atom : specs.get(i).atoms()) {
                if (!boardLimit.contains(atom.position())) {
                    return kind + "[" + i + "] template atom " + atom.position() + " is outside " + boardLimit;
                }
            }
        }
        return null;
    }

    private String mechanismBoundsViolation(int index, GridPoint base, Direction facing, int armLength) {
        if (!boardLimit.contains(base)) {
            return "mechanism[" + index + "] base " + base + " is outside " + boardLimit;
        }
        ArmCombination combination = plan.mechanisms().get(index).combination();
        try {
            for (GridPoint claw : combination.grabPosArray(base, facing, armLength)) {
                if (claw != null && !boardLimit.contains(claw)) {
                    return "mechanism[" + index + "] grab point " + claw + " is outside " + boardLimit;
                }
            }
        } catch (ArithmeticException overflow) {
            return "mechanism[" + index + "] grab point exceeds coordinate range, outside " + boardLimit;
        }
        return null;
    }

    private void collectIntents(
            int mechIndex,
            Instruction instruction,
            GlyphPhase phase,
            List<EntityIntent> intents) {

        if (phase.isSecondHalf()) {
            intents.addAll(buildMotionIntents(mechIndex, instruction));
            return;
        }

        Set<Long> held = heldByMechanism.get(mechIndex);
        switch (instruction) {
            case GRAB -> {
                // 已抓握则不处理
                if (grabbed[mechIndex]) {
                    return;
                }
                held.addAll(collectGrabbing(mechIndex));
                for (long entity : held) {
                    intents.add(EntityIntent.grab(entity, mechIndex));
                }
            }
            case RELEASE -> {
                // 未抓握则不处理
                if (!grabbed[mechIndex]) {
                    return;
                }
                for (long entity : held) {
                    intents.add(EntityIntent.release(entity, mechIndex));
                }
                held.clear();
            }
            default -> {
                // 其它指令在第二半周期执行。
            }
        }
    }

    /**
     * 按分支臂顺序收集抓取关联
     *
     * @param index 机械下标
     * @return 待抓握实体集合
     */
    private Set<Long> collectGrabbing(int index) {
        ArmCombination combination = plan.mechanisms().get(index).combination();
        Direction facing = Direction.fromOrdinal(direction[index]);
        GridPoint base = new GridPoint(x[index], y[index]);
        GridPoint[] claws = combination.grabPosArray(base, facing, length[index]);
        Set<Long> grabbing = new HashSet<>();

        for (GridPoint target : claws) {
            if (target != null) {
                collectEntities(target, grabbing);
            }
        }
        return grabbing;
    }

    /**
     * 当前已提交持有状态对当前指令的运动意图，不预测抓取，也不推进或修改模拟器。
     * 返回不可变快照，仅含 STAY/MOVE/ROTATE；释放指令返回空列表。
     *
     * <p>预览与实际推进共用统一指令带长度，短指令带在当前周期进入填充槽位时按等待返回空意图。</p>
     */
    public List<EntityIntent> motionIntents(int index) {
        Objects.checkIndex(index, mechanismCount());
        return List.copyOf(buildMotionIntents(
                index, plan.mechanisms().get(index).instructionAt(cycle, tapeLength)));
    }

    /** 执行与预览共用的纯构建路径，连通变化只传播运动关联而不扩大持有集合。 */
    private List<EntityIntent> buildMotionIntents(int index, Instruction instruction) {
        Set<Long> held = heldByMechanism.get(index);
        if (held.isEmpty() || instruction == Instruction.RELEASE) {
            return List.of();
        }

        MechanismSpec m = plan.mechanisms().get(index);
        MechanismView mech = mechanism(index);
        GridPoint[] claws = mech.grabPosArray();
        Set<EntityIntent> intents = new LinkedHashSet<>();
        GridPoint trackDelta = trackDelta(index, instruction);
        // 不支持的指令按等待处理
        boolean stay = !m.supportsInstruction(instruction) || switch (instruction) {
            case MOVE_FORWARD, MOVE_BACKWARD -> trackDelta.x() == 0 && trackDelta.y() == 0;
            case RETRACT_PISTON -> length[index] <= MechanismSpec.MIN_LENGTH;
            case EXTEND_PISTON -> length[index] >= MechanismSpec.MAX_LENGTH;
            case GRAB, WAIT -> true;
            default -> false;
        };
        if (stay) {
            Set<Long> heldEntities = new HashSet<>();
            for (GridPoint p : claws) {
                if (p != null) {
                    collectEntities(p, heldEntities);
                }
            }
            for (long e : heldEntities) {
                intents.add(EntityIntent.stay(e, index));
            }
            return List.copyOf(intents);
        }

        int sign = instruction == Instruction.EXTEND_PISTON ? 1 : -1;
        int turn = instruction == Instruction.PIVOT_CCW ? -1 : 1;
        switch (instruction) {
            case EXTEND_PISTON, RETRACT_PISTON, PIVOT_CCW, PIVOT_CW -> {
                List<Set<Long>> heldEntities = collectHeldEntities(index);
                GridPoint[] worldOffset = mech.worldOffset();
                for (int iArm = 0; iArm < 8; iArm++) {
                    GridPoint pivot = claws[iArm];
                    if (pivot == null) {
                        continue;
                    }
                    for (long entity : heldEntities.get(iArm)) {
                        switch (instruction) {
                            case EXTEND_PISTON, RETRACT_PISTON -> {
                                GridPoint offset = worldOffset[iArm];
                                intents.add(EntityIntent.move(entity, index,
                                        sign * offset.x(),
                                        sign * offset.y()));
                            }
                            case PIVOT_CCW, PIVOT_CW -> intents.add(EntityIntent.rotate(entity, index, pivot, turn));
                            default -> {}
                        }
                    }
                }
                return List.copyOf(intents);
            }
            default -> {}
        }

        Set<Long> heldEntities = new HashSet<>();
        for (GridPoint p : claws) {
            if (p != null) {
                collectEntities(p, heldEntities);
            }
        }
        for (long entity : heldEntities) {
            switch (instruction) {
                case MOVE_FORWARD, MOVE_BACKWARD -> intents.add(EntityIntent.move(
                        entity, index, trackDelta.x(), trackDelta.y()));
                case ROTATE_CCW, ROTATE_CW -> intents.add(EntityIntent.rotate(
                        entity, index, mech.position(), instruction == Instruction.ROTATE_CCW ? -1 : 1));
                default -> {}
            }
        }
        return List.copyOf(intents);
    }

    /** 按分支 bit、分子原子顺序收集抓取关联，重叠命中只合并掩码。 */
    private List<Set<Long>> collectHeldEntities(int index) {
        List<Set<Long>> result = new ArrayList<>(8);
        ArmCombination combination = plan.mechanisms().get(index).combination();
        Direction facing = Direction.fromOrdinal(direction[index]);
        GridPoint base = new GridPoint(x[index], y[index]);

        for (GridPoint target : combination.grabPosArray(base, facing, length[index])) {
            if (target != null) {
                result.add(collectEntities(target));
            } else {
                result.add(Collections.emptySet());
            }
        }
        return result;
    }

    private Set<Long> collectEntities(GridPoint target) {
        Set<Long> result = new HashSet<>();
        collectEntities(target, result);
        return result;
    }

    private void collectEntities(GridPoint target, Set<Long> result) {
        // 预览与符文成拆键之间棋盘可能变化；每次读取当前连通分子，不跨阶段缓存。
        for (AtomPlacement atom : moleculeAt(target).atoms()) {
            result.add(entityAtPosition.get(atom.position()));
        }
    }

    private void transform(int index, Instruction instruction) {
        long transformedX = x[index];
        long transformedY = y[index];
        int transformedDirection = direction[index] & 3;
        int transformedLength = length[index];

        switch (instruction) {
            case MOVE_FORWARD, MOVE_BACKWARD -> {
                transformedX = Math.addExact(transformedX, pendingTrackDeltaX[index]);
                transformedY = Math.addExact(transformedY, pendingTrackDeltaY[index]);
            }
            case ROTATE_CCW -> transformedDirection = (transformedDirection + 3) & 3;
            case ROTATE_CW -> transformedDirection = (transformedDirection + 1) & 3;
            case EXTEND_PISTON -> {
                if (transformedLength < MechanismSpec.MAX_LENGTH) {
                    transformedLength++;
                }
            }
            case RETRACT_PISTON -> {
                if (transformedLength > MechanismSpec.MIN_LENGTH) {
                    transformedLength--;
                }
            }
            case PIVOT_CCW, PIVOT_CW, GRAB, RELEASE, WAIT -> {
                // 枢轴旋转、抓取与释放不改变机构基座、朝向或长度。
            }
        }

        nextX[index] = transformedX;
        nextY[index] = transformedY;
        nextDirection[index] = (byte) transformedDirection;
        nextLength[index] = (byte) transformedLength;
    }

    /** 解码当前格点唯一的轨道位移；端点和非轨道格点都解析为原地等待。 */
    private void resolveTrackMotion(int index, Instruction instruction) {
        GridPoint delta = trackDelta(index, instruction);
        pendingTrackDeltaX[index] = delta.x();
        pendingTrackDeltaY[index] = delta.y();
    }

    /** 轨道查询本身不修改待提交区，供运动预览和实际执行共同使用。 */
    private GridPoint trackDelta(int index, Instruction instruction) {
        TrackDirection trackDirection = switch (instruction) {
            case MOVE_FORWARD -> TrackDirection.PLUS;
            case MOVE_BACKWARD -> TrackDirection.MINUS;
            default -> null;
        };
        if (trackDirection == null) {
            return new GridPoint(0, 0);
        }
        GridPoint position = new GridPoint(x[index], y[index]);
        GridPoint destination = plan.trackDestination(position, trackDirection);
        return new GridPoint(
                Math.subtractExact(destination.x(), position.x()),
                Math.subtractExact(destination.y(), position.y()));
    }

    private List<AtomChange> computeAtomChanges(Map<Long, List<EntityIntent>> intentsByEntity) {
        List<AtomChange> changes = new ArrayList<>(intentsByEntity.size());
        for (Map.Entry<Long, List<EntityIntent>> entry : intentsByEntity.entrySet()) {
            long entity = entry.getKey();
            List<EntityIntent> intents = entry.getValue();
            GridPoint oldPosition = positionOfEntity.get(entity);
            Atom oldAtom = oldPosition == null ? null : board.get(oldPosition);
            if (oldPosition == null || oldAtom == null) {
                // 实体已经不在棋盘上（例如刚被符文消费掉），本半周期不再改动它。
                continue;
            }
            GridPoint newPosition = oldPosition;
            Atom newAtom = oldAtom;
            int grabDelta = 0;
            // 兼容检查保证一个实体最多收到一种运动；相同运动只应用一次。
            boolean moved = false;
            boolean rotated = false;
            for (EntityIntent intent : intents) {
                switch (intent.kind()) {
                    case MOVE -> {
                        if (!moved && !rotated) {
                            newPosition = new GridPoint(
                                    Math.addExact(newPosition.x(), intent.deltaX()),
                                    Math.addExact(newPosition.y(), intent.deltaY()));
                            moved = true;
                        }
                    }
                    case ROTATE -> {
                        if (!moved && !rotated) {
                            newPosition = rotateAround(
                                    newPosition, intent.rotationCenter(), intent.quarterTurns());
                            newAtom = newAtom.rotateBonds(intent.quarterTurns());
                            rotated = true;
                        }
                    }
                    case STAY -> {
                        // 兼容检查已保证本实体没有非零运动。
                    }
                    case GRAB -> grabDelta++;
                    case RELEASE -> grabDelta--;
                }
            }
            changes.add(new AtomChange(
                    entity, oldPosition, newPosition, oldAtom, newAtom, grabDelta));
        }
        return changes;
    }

    /** 顺时针旋转 90 度的坐标变换：{@code (dx, dy) -> (-dy, dx)}。 */
    private static GridPoint rotateAround(
            GridPoint position, GridPoint center, int quarterTurns) {
        long dx = Math.subtractExact(position.x(), center.x());
        long dy = Math.subtractExact(position.y(), center.y());
        for (int turn = 0; turn < quarterTurns; turn++) {
            long rotatedX = Math.negateExact(dy);
            long rotatedY = dx;
            dx = rotatedX;
            dy = rotatedY;
        }
        return new GridPoint(Math.addExact(center.x(), dx), Math.addExact(center.y(), dy));
    }

    /**
     * 提交前的原子重叠检查：两个原子不能落到同一格，也不能落到被静止原子
     * 占据的格点。这是数据完整性规则——棋盘每个格点只保存一个原子，重叠会
     * 导致静默覆盖。
     *
     * <p>这里还检查符文的预留格点：{@code reservedCells} 是尚未落盘的产物格点，任一实际移动的
     * 目标格属于预留集合、或正是本半周期刚落盘的延迟产物时，抛出{@link GlyphExecutionException}
     * ，由 {@link #step()} 回滚整个周期——延迟产物的一致性错误不能用“警告停机”降级处理。
     * 普通的多实体目标重叠和已占用格冲突继续沿用警告停机语义。</p>
     *
     * @param changes       本半周期全部实体的变化
     * @param reservedCells 尚未落盘的延迟产物格点
     */
    private boolean checkAtomOverlaps(List<AtomChange> changes, Set<GridPoint> reservedCells) {
        for (AtomChange change : changes) {
            if (change.newPosition().equals(change.oldPosition())) {
                continue;
            }
            if (reservedCells.contains(change.newPosition())
                    || glyphs.wasJustClaimed(change.newPosition())) {
                throw new GlyphExecutionException(
                        "cycle " + cycle + ": entity #" + change.entity()
                                + " would move onto cell " + change.newPosition()
                                + " claimed by a glyph product in this half cycle");
            }
        }
        Set<GridPoint> destinations = new HashSet<>();
        for (AtomChange change : changes) {
            if (change.newPosition().equals(change.oldPosition())) {
                continue;
            }
            if (!destinations.add(change.newPosition())) {
                haltForMultiEntityDestinationConflict(change.newPosition(), 0, 0);
                return false;
            }
        }
        for (AtomChange change : changes) {
            if (change.newPosition().equals(change.oldPosition())) {
                continue;
            }
            if (!board.contains(change.newPosition())) {
                continue;
            }
            long occupant = entityAtPosition.getOrDefault(change.newPosition(), 0L);
            if (occupant == 0) {
                continue;
            }
            boolean occupantMovesAway = false;
            for (AtomChange other : changes) {
                if (other.entity() == occupant
                        && other.oldPosition().equals(change.newPosition())
                        && !other.newPosition().equals(other.oldPosition())) {
                    occupantMovesAway = true;
                    break;
                }
            }
            if (!occupantMovesAway) {
                haltForMultiEntityDestinationConflict(change.newPosition(), change.entity(), occupant);
                return false;
            }
        }
        return true;
    }

    private void checkMotionSweeps(List<AtomChange> changes,
                                   Map<Long, List<EntityIntent>> intentsByEntity, long firstNewEntity) {
        if (!boardLimit.isBounded() && !sweepCollisionEnabled) {
            return;
        }
        Map<Long, MotionSweep.Collider> movingAtoms = new LinkedHashMap<>();
        for (AtomChange change : changes) {
            if (change.oldPosition().equals(change.newPosition())) {
                continue;
            }
            MotionSweep.Path path = motionPath(change, intentsByEntity.get(change.entity()));
            if (boardLimit.isBounded() && path.sweepsOutside(boardLimit)) {
                haltWithWarning("entity #" + change.entity() + " would sweep outside " + boardLimit);
            }
            if (sweepCollisionEnabled) {
                movingAtoms.put(change.entity(), new MotionSweep.Collider(path, MotionSweep.TRANSIENT_ATOM_RADIUS));
            }
        }

        if (!sweepCollisionEnabled) {
            return;
        }

        if (!movingAtoms.isEmpty()) {
            checkMoleculeSweeps(movingAtoms, firstNewEntity);
        }
        List<MotionSweep.Collider> bases = new ArrayList<>(mechanismCount());
        List<Integer> movingBases = new ArrayList<>();
        for (int i = 0; i < mechanismCount(); i++) {
            MotionSweep.Collider base = new MotionSweep.Collider(
                    MotionSweep.Path.line(new GridPoint(x[i], y[i]), new GridPoint(nextX[i], nextY[i])),
                    MotionSweep.BASE_RADIUS);
            bases.add(base);
            if (base.moves()) {
                movingBases.add(i);
            }
        }
        // (移动基座数 * 原子数)靠 collides 的包围盒早退收敛
        for (int first : movingBases) {
            MotionSweep.Collider base = bases.get(first);
            for (int second = 0; second < bases.size(); second++) {
                if (first != second && (!bases.get(second).moves() || first < second)
                        && MotionSweep.basesCollide(base.path(), bases.get(second).path())) {
                    haltWithWarning("base collision between mechanism[" + first
                            + "] and mechanism[" + second + "]");
                }
            }
            for (var atom : positionOfEntity.entrySet()) {
                MotionSweep.Collider collider = movingAtoms.get(atom.getKey());
                if (collider == null) {
                    collider = stationaryAtom(atom.getValue(), atom.getKey() >= firstNewEntity);
                }
                checkBaseAtomSweep(first, base, atom.getKey(), collider);
            }
        }
        if (!movingAtoms.isEmpty()) {
            for (int index = 0; index < bases.size(); index++) {
                MotionSweep.Collider base = bases.get(index);
                if (!base.moves()) {
                    for (var atom : movingAtoms.entrySet()) {
                        checkBaseAtomSweep(index, base, atom.getKey(), atom.getValue());
                    }
                }
            }
        }
    }

    /** (运动组 * 静止原子)笛卡尔积 */
    private void checkMoleculeSweeps(
            Map<Long, MotionSweep.Collider> movingAtoms, long firstNewEntity) {
        // 相同位移，或绕同一枢轴同向旋转，都会保持组内原子的距离。直接生成组间候选对。
        Map<MotionKey, List<SweepAtom>> byMotion = new LinkedHashMap<>();
        for (var moving : movingAtoms.entrySet()) {
            var collider = moving.getValue();
            byMotion.computeIfAbsent(MotionKey.of(collider.path()), ignored -> new ArrayList<>())
                    .add(new SweepAtom(moving.getKey(), collider));
        }
        List<SweepAtom> stationary = new ArrayList<>();
        for (var other : positionOfEntity.entrySet()) {
            long entity = other.getKey();
            if (!movingAtoms.containsKey(entity)) {
                stationary.add(new SweepAtom(entity, stationaryAtom(other.getValue(), entity >= firstNewEntity)));
            }
        }
        List<List<SweepAtom>> groups = new ArrayList<>(byMotion.values());
        for (int i = 0; i < groups.size(); i++) {
            List<SweepAtom> group = groups.get(i);
            checkMoleculeSweepPairs(group, stationary);
            for (int j = i + 1; j < groups.size(); j++) {
                checkMoleculeSweepPairs(group, groups.get(j));
            }
        }
    }

    private void checkMoleculeSweepPairs(List<SweepAtom> first, List<SweepAtom> second) {
        for (SweepAtom a : first) {
            for (SweepAtom b : second) {
                if (MotionSweep.collides(a.collider(), b.collider())) {
                    haltWithWarning("molecule collision between entity #" + a.entity()
                            + " and entity #" + b.entity());
                }
            }
        }
    }

    private record SweepAtom(long entity, MotionSweep.Collider collider) {}

    private record MotionKey(long dx, long dy, GridPoint pivot, int turn) {
        static MotionKey of(MotionSweep.Path path) {
            if (path.turn() != 0) {
                return new MotionKey(0, 0, path.pivot(), path.turn());
            }
            // 平移终点已通过 Math.addExact 计算，差值等于原始位移。
            return new MotionKey(path.end().x() - path.start().x(), path.end().y() - path.start().y(), null, 0);
        }
    }

    private static MotionSweep.Collider stationaryAtom(GridPoint cell, boolean produced) {
        return new MotionSweep.Collider(MotionSweep.Path.line(cell, cell),
                produced ? MotionSweep.TRANSIENT_ATOM_RADIUS : MotionSweep.ATOM_RADIUS);
    }

    /** 运动提交之后生成的原子只在生成时参与，不回溯到尚未生成的运动时段。不受碰撞检查开关影响。 */
    private void checkProducedBaseOverlaps(long firstNewEntity) {
        if (firstNewEntity == nextEntityId) {
            return;
        }
        for (int index = 0; index < mechanismCount(); index++) {
            GridPoint cell = new GridPoint(x[index], y[index]);
            long entity = entityAtPosition.getOrDefault(cell, 0L);
            // 棋盘上的中心都是格点，半径和不足一格，因此只有同格才可能碰撞。
            if (entity >= firstNewEntity) {
                haltWithWarning("base collision between mechanism[" + index + "] and entity #" + entity);
            }
        }
    }

    private void checkBaseAtomSweep(
            int index, MotionSweep.Collider base, long entity, MotionSweep.Collider atom) {
        if (MotionSweep.collides(base, atom)) {
            haltWithWarning("base collision between mechanism[" + index + "] and entity #" + entity);
        }
    }

    private MotionSweep.Path motionPath(AtomChange change, List<EntityIntent> intents) {
        for (EntityIntent intent : intents) {
            if (intent.kind() == EntityIntent.Kind.MOVE) {
                return MotionSweep.Path.line(change.oldPosition(), change.newPosition());
            }
            if (intent.kind() == EntityIntent.Kind.ROTATE) {
                return MotionSweep.Path.arc(change.oldPosition(), change.newPosition(),
                        intent.rotationCenter(), intent.quarterTurns() == 1 ? 1 : -1);
            }
        }
        return MotionSweep.Path.line(change.oldPosition(), change.newPosition());
    }

    private boolean checkRuntimeOverlaps(List<AtomChange> changes) {
        Map<Long, AtomChange> changesByEntity = new LinkedHashMap<>();
        for (AtomChange change : changes) {
            changesByEntity.put(change.entity(), change);
        }
        Map<GridPoint, Long> resultAt = new LinkedHashMap<>();
        for (Map.Entry<Long, GridPoint> entry : positionOfEntity.entrySet()) {
            long entity = entry.getKey();
            AtomChange change = changesByEntity.get(entity);
            GridPoint result = change == null ? entry.getValue() : change.newPosition();
            resultAt.put(result, entity);
        }
        // 从后往前索引，保留原先先报告声明顺序靠前的冲突。
        Map<GridPoint, Integer> baseAt = new HashMap<>();
        Integer[] nextAtSameCell = new Integer[mechanismCount()];
        for (int i = mechanismCount() - 1; i >= 0; i--) {
            nextAtSameCell[i] = baseAt.put(new GridPoint(nextX[i], nextY[i]), i);
        }
        for (int i = 0; i < mechanismCount(); i++) {
            GridPoint mechBase = new GridPoint(nextX[i], nextY[i]);
            Integer other = nextAtSameCell[i];
            if (other != null) {
                haltForMechanismConflict(i, other, mechBase);
                return false;
            }
            long occupant = resultAt.getOrDefault(mechBase, 0L);
            if (occupant != 0) {
                haltForMechanismEntityConflict(i, occupant, mechBase);
                return false;
            }
        }
        return true;
    }

    private void commitAtomChanges(List<AtomChange> changes) {
        // 先移除全部旧位置，原子交换位置才能原子化完成。
        for (AtomChange change : changes) {
            if (!change.newPosition().equals(change.oldPosition())) {
                board.remove(change.oldPosition());
                positionOfEntity.remove(
                        entityAtPosition.remove(change.oldPosition()));
            }
        }
        for (AtomChange change : changes) {
            long entity = change.entity();
            if (change.newPosition().equals(change.oldPosition())) {
                if (!change.newAtom().equals(change.oldAtom())) {
                    board.put(change.oldPosition(), change.newAtom());
                }
            } else addEntityPositions(entity, change.newPosition(), change.newAtom());
            int delta = change.grabDelta();
            if (delta != 0) {
                int count = grabCounts.getOrDefault(entity, 0) + delta;
                if (count > 0) {
                    grabCounts.put(entity, count);
                } else {
                    grabCounts.remove(entity);
                }
            }
        }
    }

    /**
     * 输入生产：模板足迹空闲时从库存扣减一份原料并把模板放上棋盘。
     *
     * <p>先检查足迹再扣料，因此占位被占用时不会消耗原料；原料不足时整份输入跳过，
     * 也不放置原子。原料被扣减后模板块的放置必然成功，不存在“扣了料却没生产”的中间态。</p>
     */
    private void spawnInputs() {
        blocked: for (InputSpec input : plan.inputs()) {
            for (AtomPlacement placement : input.atoms()) {
                if (board.contains(placement.position())) {
                    continue blocked;
                }
            }
            if (!inventory.consumeRaw(input, 1)) {
                continue;
            }
            for (AtomPlacement placement : input.atoms()) {
                long entity = getNextEntityId();
                addEntityPositions(entity, placement.position(), placement.atom());
            }
        }
    }

    /** 输出消费：匹配成功时移除棋盘原子、把一份产品提交到库存，并累加输出计数。 */
    private void consumeOutputs() {
        List<OutputSpec> outputs = plan.outputs();
        for (int index = 0; index < outputs.size(); index++) {
            OutputSpec output = outputs.get(index);
            if (!matchesOutput(output)) {
                continue;
            }
            for (AtomPlacement placement : output.atoms()) {
                board.remove(placement.position());
                long entity = entityAtPosition.remove(placement.position());
                positionOfEntity.remove(entity);
                grabCounts.remove(entity);
            }
            inventory.submitProduct(output);
            outputCounts[index]++;
        }
    }

    private boolean matchesOutput(OutputSpec output) {
        for (AtomPlacement placement : output.atoms()) {
            long entity = entityAtPosition.getOrDefault(placement.position(), 0L);
            Atom actual = board.get(placement.position());
            if (entity == 0L || actual == null
                    || grabCounts.getOrDefault(entity, 0) > 0
                    || !actual.equals(placement.atom())) {
                return false;
            }
        }
        return true;
    }

    // ---------- 事务 ----------

    /** 本周期开始时的完整状态快照；回滚时用它恢复。 */
    private Snapshot captureState() {
        List<List<Long>> held = heldByMechanism.stream()
                .map(List::copyOf)
                .collect(Collectors.toList());
        return new Snapshot(
                Arrays.copyOf(x, x.length),
                Arrays.copyOf(y, y.length),
                Arrays.copyOf(direction, direction.length),
                Arrays.copyOf(length, length.length),
                new LinkedHashMap<>(board.asMap()),
                new LinkedHashMap<>(entityAtPosition),
                new LinkedHashMap<>(positionOfEntity),
                new LinkedHashMap<>(grabCounts),
                held,
                Arrays.copyOf(outputCounts, outputCounts.length),
                nextEntityId,
                inventory.captureState(),
                glyphs.captureStates(),
                glyphs.pendingSpawns());
    }

    private void addEntityPositions(long id, GridPoint pos, Atom atom) {
        board.put(pos, atom);
        entityAtPosition.put(pos, id);
        positionOfEntity.put(id, pos);
    }

    /** 恢复快照；周期号、停机标志和警告列表都不在快照范围内。 */
    private void restoreState(Snapshot snapshot) {
        System.arraycopy(snapshot.mechanismX(), 0, x, 0, x.length);
        System.arraycopy(snapshot.mechanismY(), 0, y, 0, y.length);
        System.arraycopy(snapshot.direction(), 0, direction, 0, direction.length);
        System.arraycopy(snapshot.length(), 0, length, 0, length.length);
        board.clear();
        board.putAll(snapshot.atoms());
        entityAtPosition.clear();
        entityAtPosition.putAll(snapshot.entityAtPosition());
        positionOfEntity.clear();
        positionOfEntity.putAll(snapshot.positionOfEntity());
        grabCounts.clear();
        grabCounts.putAll(snapshot.grabCounts());
        for (int i = 0; i < heldByMechanism.size(); i++) {
            Set<Long> held = heldByMechanism.get(i);
            held.clear();
            held.addAll(snapshot.held().get(i));
        }
        System.arraycopy(snapshot.outputCounts(), 0, outputCounts, 0, outputCounts.length);
        nextEntityId = snapshot.nextEntityId();
        inventory.restoreState(snapshot.inventory());
        glyphs.restoreStates(snapshot.glyphInstances());
        glyphs.rewindAfterRollback();
        glyphs.restorePendingSpawns(snapshot.pendingSpawns());
    }

    /** 一个周期开始时的状态。 */
    private record Snapshot(
            long[] mechanismX,
            long[] mechanismY,
            byte[] direction,
            byte[] length,
            Map<GridPoint, Atom> atoms,
            Map<GridPoint, Long> entityAtPosition,
            Map<Long, GridPoint> positionOfEntity,
            Map<Long, Integer> grabCounts,
            List<List<Long>> held,
            long[] outputCounts,
            long nextEntityId,
            Inventory.Snapshot inventory,
            List<GlyphInstance<?>> glyphInstances,
            List<GlyphBoardView.PendingSpawn> pendingSpawns) {
    }

    /** 一个实体在本周期内的全部变化；全部先计算后提交。 */
    private record AtomChange(
            long entity,
            GridPoint oldPosition,
            GridPoint newPosition,
            Atom oldAtom,
            Atom newAtom,
            int grabDelta) {
    }

    /** 内部控制流：普通业务冲突需要回滚并停机，但不应作为异常暴露给调用方。 */
    private static final class HaltSignal extends RuntimeException {
        @Serial
        private static final long serialVersionUID = 1L;

        private HaltSignal() {
            super(null, null, false, false);
        }
    }
}
