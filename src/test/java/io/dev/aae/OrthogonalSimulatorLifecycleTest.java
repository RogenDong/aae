package io.dev.aae;

import io.dev.aae.mech.ArmCombination;
import io.dev.aae.mech.Instruction;
import io.dev.aae.mech.InstructionTape;
import io.dev.aae.mech.MechanismSpec;
import io.dev.aae.mech.MechanismView;
import io.dev.aae.mech.PistonSpec;
import io.dev.aae.mech.StationarySpec;

import io.dev.aae.glyph.GlyphDefinition;
import io.dev.aae.glyph.GlyphRegistry;
import io.dev.aae.glyph.GlyphSpec;
import io.dev.aae.track.TrackBuilder;
import io.dev.aae.track.TrackSpec;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class OrthogonalSimulatorLifecycleTest {

    // ---------- 输入生产 ----------

    @Test
    void mechanismsShareTheLongestTapeLengthWithoutRewritingTheirTapes() {
        // 初始化以最长原始指令带为准同步每个机械臂的指令带长度：短循环带在自身内容后补等待，
        // 统一长度取 max(3, 1) = 3，因此短带每三个周期才再次读到唯一的收缩指令；
        // startCycle 只决定从哪个周期开始播放，既不参与统一长度，也不对齐各带的播放起点。
        InstructionTape longer = InstructionTape.parse("s..", 0, InstructionTape.Playback.LOOPING);
        InstructionTape shorter = InstructionTape.parse("s", 1, InstructionTape.Playback.LOOPING);
        OrthogonalSimulator simulator = TestInventory.simulator(new SimulationPlan(List.of(
                new PistonSpec(new GridPoint(0, 0), Direction.NORTH, 3, longer),
                new PistonSpec(new GridPoint(5, 0), Direction.NORTH, 3, shorter))));
        simulator.init();

        // 周期 1：最长带按原节拍收缩到 2；短带尚未到达起始周期，保持 3。
        simulator.step();
        assertFalse(simulator.isHalted(), () -> "halted: " + simulator.warnings());
        assertEquals(2, simulator.mechanism(0).length());
        assertEquals(3, simulator.mechanism(1).length());

        // 周期 2：短带到达起始周期并收缩到 2。
        simulator.step();
        assertEquals(2, simulator.mechanism(0).length());
        assertEquals(2, simulator.mechanism(1).length());

        // 周期 3、4：短带进入统一长度的填充槽位并原地等待；若没有统一长度，它会在周期 3 就再次收缩。
        simulator.step();
        assertEquals(2, simulator.mechanism(0).length());
        assertEquals(2, simulator.mechanism(1).length(), "填充槽位把第二次收缩推迟到统一周期的末尾");
        simulator.step();
        assertEquals(1, simulator.mechanism(0).length());
        assertEquals(2, simulator.mechanism(1).length());

        // 周期 5：短带走完统一长度 3 个槽位后重新读到唯一的收缩指令，收缩到 1。
        simulator.step();
        assertEquals(1, simulator.mechanism(0).length());
        assertEquals(1, simulator.mechanism(1).length());

        // 原始指令带完全未被改写：长度、起始周期、播放模式与单带读取结果都保持构造时的语义。
        assertEquals(longer, simulator.plan().mechanisms().get(0).tape());
        assertEquals(shorter, simulator.plan().mechanisms().get(1).tape());
        assertEquals(3, longer.length());
        assertEquals(1, shorter.length());
        assertEquals(0, longer.startCycle());
        assertEquals(1, shorter.startCycle());
        assertEquals(InstructionTape.Playback.LOOPING, shorter.playback());
        // 单带自身语义不变：起始周期之前是等待，之后按原始长度 1 每周期重复同一条收缩指令。
        assertEquals(Instruction.WAIT, shorter.instructionAt(0));
        assertEquals(Instruction.RETRACT_PISTON, shorter.instructionAt(1));
        assertEquals(Instruction.RETRACT_PISTON, shorter.instructionAt(2));

        // 运行视图不可变：重置并重跑同样的周期，得到完全一致的长度轨迹。
        List<Integer> firstRun = List.copyOf(mechanismLengths(simulator));
        simulator.reset();
        simulator.run(5);
        assertEquals(firstRun, mechanismLengths(simulator));
    }

    private static List<Integer> mechanismLengths(OrthogonalSimulator simulator) {
        List<Integer> lengths = new ArrayList<>();
        for (MechanismView view : simulator.mechanisms()) {
            lengths.add(view.length());
        }
        return lengths;
    }

    @Test
    void oneShotTapesStayOutOfTheUnifiedLengthAndStillRun() {
        // 统一长度只统计循环带，单次带再长也不参与：较短的循环带不会被拉长，
        // 单次带仍按自身内容播完即停，不会因为统一长度更短而被拒绝读取。
        InstructionTape once = InstructionTape.parse("ss", 0, InstructionTape.Playback.ONCE);
        InstructionTape looping = InstructionTape.parse("s", 0, InstructionTape.Playback.LOOPING);
        OrthogonalSimulator simulator = new OrthogonalSimulator(new SimulationPlan(List.of(
                new PistonSpec(new GridPoint(0, 0), Direction.NORTH, 3, once),
                new PistonSpec(new GridPoint(5, 0), Direction.NORTH, 3, looping))));
        simulator.init();

        assertEquals(1, simulator.tapeLength(), "统一长度只由循环带决定，应等于 1");

        simulator.step();
        assertEquals(2, simulator.mechanism(0).length());
        assertEquals(2, simulator.mechanism(1).length());

        simulator.step();
        assertEquals(1, simulator.mechanism(0).length());
        assertEquals(1, simulator.mechanism(1).length());

        // 单次带已播完，循环带继续按自己的周期推进；两者都留在最小长度。
        simulator.step();
        assertEquals(1, simulator.mechanism(0).length());
        assertEquals(1, simulator.mechanism(1).length());
        assertFalse(simulator.isHalted());

        // 全部为单次带时统一长度为 0，模拟仍按各带自身内容运行。
        OrthogonalSimulator single = new OrthogonalSimulator(SimulationPlan.of(
                new PistonSpec(new GridPoint(0, 0), Direction.NORTH, 2,
                        InstructionTape.parse("s", 0, InstructionTape.Playback.ONCE))));
        assertEquals(0, single.tapeLength());
        single.step();
        assertEquals(1, single.mechanism(0).length());
        assertTrue(single.motionIntents(0).isEmpty());
        // 单次内容播完，之后保持等待，不会回到起点重播。
        single.step();
        assertEquals(1, single.mechanism(0).length());
    }

    @Test
    void inputRefillsAfterTransportAndOutputConsumesAfterRelease() {
        // 输入、输出与抓点贴着 2×2 棋盘的边缘，合法布局仍可完成原有运输流程。
        SimulationPlan plan = shuttlePlan(2, List.of());
        OrthogonalSimulator simulator = new OrthogonalSimulator(plan, TestInventory.ample(plan), 2, 2);
        assertEquals(0, simulator.boardSize());
        assertFalse(simulator.isComplete());
        simulator.step();
        assertEquals(sampleAtom(), simulator.atomAt(new GridPoint(0, 0)));
        simulator.run(2);
        assertEquals(sampleAtom(), simulator.atomAt(new GridPoint(1, 0)));
        assertEquals(sampleAtom(), simulator.atomAt(new GridPoint(0, 0)));
        assertFalse(simulator.isHalted());
        assertEquals(new GridPoint(1, 1), simulator.mechanism(0).position());
        assertEquals(1, simulator.grabsAt(new GridPoint(1, 0)));
        assertEquals(1, simulator.heldEntities(0).size());
        assertEquals(0, simulator.outputCount(0));
        long inputEntity = simulator.entityAt(new GridPoint(0, 0));
        simulator.step();
        assertTrue(simulator.heldEntities(0).isEmpty());
        assertNull(simulator.atomAt(new GridPoint(1, 0)));
        assertEquals(0L, simulator.entityAt(new GridPoint(1, 0)));
        assertEquals(0, simulator.grabsAt(new GridPoint(1, 0)));
        assertEquals(inputEntity, simulator.entityAt(new GridPoint(0, 0)));
        assertEquals(sampleAtom(), simulator.atomAt(new GridPoint(0, 0)));
        assertEquals(1, simulator.outputCount(0));
        assertFalse(simulator.isComplete());
        simulator.run(5);
        assertEquals(2, simulator.outputCount(0));
        assertTrue(simulator.isComplete());
        assertEquals(9, simulator.cycle());
    }

    @Test
    void inputRefillsInSecondHalfAndReleasedOutputIsConsumedInFirstHalf() {
        List<Long> inputIds = new ArrayList<>();
        List<Long> outputCounts = new ArrayList<>();
        OrthogonalSimulator[] observed = new OrthogonalSimulator[1];
        String type = "test.lifecycle:observe-halves";
        try (var handle = GlyphRegistry.global().register(GlyphDefinition.single(type, context -> {
            if (context.cycle() == 2) inputIds.add(observed[0].entityAt(new GridPoint(0, 0)));
            if (context.cycle() == 3) outputCounts.add(observed[0].outputCount(0));
        }))) {
            observed[0] = TestInventory.simulator(shuttlePlan(1,
                    List.of(new GlyphSpec(type, new GridPoint(9, 9)))));
            observed[0].run(4);
            assertEquals(2, inputIds.size());
            assertNotEquals(inputIds.get(0), inputIds.get(1));
            assertTrue(inputIds.stream().allMatch(id -> id > 0));
            // 符文阶段在消费之前：第二半周期已经能观察到第一半周期的输出消费。
            assertEquals(List.of(0L, 1L), outputCounts);
            assertTrue(observed[0].isComplete());
        }
    }

    @Test
    void inputWaitsWhileItsPlaceholderIsOccupiedByAnAtom() {
        // 机械臂在周期 1 抓住示例原子、周期 2 在原位释放，释放后的原子一直
        // 挡在输入占位上，输入不能再生产。
        SimulationPlan plan = new SimulationPlan(
                List.of(mechanism(1, 0, Direction.WEST, ".fr")),
                List.of(InputSpec.single(new GridPoint(0, 0), sampleAtom())),
                List.of(),
                1);

        OrthogonalSimulator simulator = TestInventory.simulator(plan);
        simulator.run(3);

        assertEquals(1, simulator.boardSize());
        assertEquals(sampleAtom(), simulator.atomAt(new GridPoint(0, 0)));
        assertEquals(0, simulator.grabsAt(new GridPoint(0, 0)));
    }

    @Test
    void inputProducesMultiatomBondedMolecules() {
        Atom eastBonded = Atom.of(1).withBond(Direction.EAST, 2);
        Atom westBonded = Atom.of(5).withBond(Direction.WEST, 2);
        InputSpec input = InputSpec.of(
                AtomPlacement.of(0, 0, eastBonded),
                AtomPlacement.of(1, 0, westBonded));

        OrthogonalSimulator simulator = TestInventory.simulator(
                new SimulationPlan(List.of(), List.of(input), List.of(), 1));
        simulator.step();

        assertEquals(2, simulator.boardSize());
        assertEquals(2, simulator.moleculeAt(new GridPoint(0, 0)).size());
        assertEquals(2, simulator.moleculeAt(new GridPoint(1, 0)).size());
    }

    // ---------- 输出匹配 ----------

    @Test
    void outputConsumesOnlyAnExactTypeBondAndShapeMatch() throws ReflectiveOperationException {
        // 不合法键形状只注入运行时棋盘，不再作为 I/O 模板；输出仍须逐字节匹配且整份消费。
        Atom eastBonded = Atom.of(0).withBond(Direction.EAST, 2);
        Atom mismatchedWest = Atom.of(0x0201).withBond(Direction.WEST, 2);
        Atom westBonded = Atom.of(0x0101).withBond(Direction.WEST, 2);

        OrthogonalSimulator matching = pairSimulator(
                List.of(eastBonded, westBonded), List.of(eastBonded, westBonded));
        matching.run(4);
        assertEquals(0, matching.outputCount(0));
        assertTrue(matching.grabsAt(new GridPoint(-2, 0)) > 0);
        assertTrue(matching.grabsAt(new GridPoint(-1, 0)) > 0);
        long outsideEntity = matching.entityAt(new GridPoint(0, 0));
        matching.step();

        // 匹配分子在释放后消费；输入处保留补充生产的另一份模板。
        assertEquals(1, matching.outputCount(0));
        assertEquals(2, matching.boardSize());
        assertNull(matching.atomAt(new GridPoint(-2, 0)));
        assertNull(matching.atomAt(new GridPoint(-1, 0)));
        assertEquals(0L, matching.entityAt(new GridPoint(-2, 0)));
        assertEquals(0L, matching.entityAt(new GridPoint(-1, 0)));
        assertEquals(outsideEntity, matching.entityAt(new GridPoint(0, 0)));
        assertEquals(eastBonded, matching.atomAt(new GridPoint(0, 0)));

        for (List<Atom> actual : List.of(
                List.of(eastBonded, mismatchedWest),
                List.of(Atom.of(0), Atom.of(0x0101)),
                List.of(eastBonded, Atom.of(0x0101).withBond(Direction.WEST, 3)),
                List.of(eastBonded, Atom.of(0x0101).withBond(Direction.NORTH, 2)),
                List.of(eastBonded, westBonded.withBond(Direction.EAST, 2)),
                List.of(eastBonded))) {
            List<Atom> transportAtoms = actual.size() == 2
                    ? List.of(eastBonded, westBonded.withType(actual.get(1).type()))
                    : List.of(Atom.of(actual.get(0).type()));
            OrthogonalSimulator mismatch = pairSimulator(transportAtoms, List.of(eastBonded, westBonded));
            mismatch.run(4);
            // 先搬运合法分子，再注入不互惠键、悬空键或缺键，隔离输出校验与输入合法性校验。
            var boardField = OrthogonalSimulator.class.getDeclaredField("board");
            boardField.setAccessible(true);
            AtomGrid board = (AtomGrid) boardField.get(mismatch);
            for (int i = 0; i < actual.size(); i++) {
                board.put(new GridPoint(-2 + i, 0), actual.get(i));
            }
            assertFalse(mismatch.isHalted());
            long westEntity = mismatch.entityAt(new GridPoint(-2, 0));
            long eastEntity = mismatch.entityAt(new GridPoint(-1, 0));
            mismatch.step();
            assertFalse(mismatch.isHalted());
            assertEquals(0, mismatch.outputCount(0));
            assertEquals(westEntity, mismatch.entityAt(new GridPoint(-2, 0)));
            assertEquals(eastEntity, mismatch.entityAt(new GridPoint(-1, 0)));
            assertEquals(actual.get(0), mismatch.atomAt(new GridPoint(-2, 0)));
            if (actual.size() == 2) {
                assertEquals(actual.get(1), mismatch.atomAt(new GridPoint(-1, 0)));
                assertEquals(4, mismatch.boardSize());
            } else {
                assertNull(mismatch.atomAt(new GridPoint(-1, 0)));
                assertEquals(2, mismatch.boardSize());
            }
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void outputRejectsTemporaryBondsAndMissingEntitiesBeforeRemovingAnyAtom()
            throws ReflectiveOperationException {
        GridPoint west = new GridPoint(-2, 0);
        GridPoint east = new GridPoint(-1, 0);
        Atom eastBonded = Atom.of(0).withBond(Direction.EAST, 2);
        Atom westBonded = Atom.of(0x0101).withBond(Direction.WEST, 2);
        OrthogonalSimulator simulator = pairSimulator(
                List.of(eastBonded, westBonded.withType(0x0201)), List.of(eastBonded, westBonded));
        simulator.run(5);
        long westEntity = simulator.entityAt(west);
        long eastEntity = simulator.entityAt(east);
        long outsideEntity = simulator.entityAt(new GridPoint(0, 0));
        assertTrue(westEntity > 0);
        assertTrue(eastEntity > 0);
        assertEquals(0, simulator.grabsAt(east));

        // 节点：已释放但类型不符的双原子输出；导航顺序：搬运至输出，再直接调用消费阶段。
        // 符文占位不能与输出相交，因此通过反射注入临时键/缺失索引；预期任一校验失败都保留整份模板。
        var boardField = OrthogonalSimulator.class.getDeclaredField("board");
        boardField.setAccessible(true);
        AtomGrid board = (AtomGrid) boardField.get(simulator);
        var entitiesField = OrthogonalSimulator.class.getDeclaredField("entityAtPosition");
        entitiesField.setAccessible(true);
        Map<GridPoint, Long> entities = (Map<GridPoint, Long>) entitiesField.get(simulator);
        var positionsField = OrthogonalSimulator.class.getDeclaredField("positionOfEntity");
        positionsField.setAccessible(true);
        Map<Long, GridPoint> positions = (Map<Long, GridPoint>) positionsField.get(simulator);
        var grabsField = OrthogonalSimulator.class.getDeclaredField("grabCounts");
        grabsField.setAccessible(true);
        Map<Long, Integer> grabs = (Map<Long, Integer>) grabsField.get(simulator);
        var consume = OrthogonalSimulator.class.getDeclaredMethod("consumeOutputs");
        consume.setAccessible(true);

        for (Direction direction : Direction.values()) {
            Atom temporary = westBonded.withBond(direction, Atom.TEMPORARY_BOND);
            board.put(east, temporary);
            consume.invoke(simulator);
            assertEquals(0, simulator.outputCount(0));
            assertEquals(eastBonded, simulator.atomAt(west));
            assertEquals(temporary, simulator.atomAt(east));
            assertEquals(westEntity, simulator.entityAt(west));
            assertEquals(eastEntity, simulator.entityAt(east));
        }

        board.put(east, westBonded);
        entities.remove(east);
        consume.invoke(simulator);
        assertEquals(0, simulator.outputCount(0));
        assertEquals(eastBonded, simulator.atomAt(west));
        assertEquals(westBonded, simulator.atomAt(east));
        assertEquals(westEntity, simulator.entityAt(west));
        assertEquals(west, positions.get(westEntity));
        assertEquals(east, positions.get(eastEntity));

        entities.put(east, eastEntity);
        consume.invoke(simulator);
        assertEquals(1, simulator.outputCount(0));
        assertNull(simulator.atomAt(west));
        assertNull(simulator.atomAt(east));
        assertEquals(0L, simulator.entityAt(west));
        assertEquals(0L, simulator.entityAt(east));
        assertFalse(positions.containsKey(westEntity));
        assertFalse(positions.containsKey(eastEntity));
        assertFalse(grabs.containsKey(westEntity));
        assertFalse(grabs.containsKey(eastEntity));
        assertEquals(outsideEntity, simulator.entityAt(new GridPoint(0, 0)));
        assertEquals(eastBonded, simulator.atomAt(new GridPoint(0, 0)));
    }

    @Test
    void completionRequiresEveryOutputToReachTheTarget() {
        // 初始化把两条指令带同步到最长长度 6：较短的 ".fgrt" 尾部补一个等待槽位，
        // 单次往返由 5 个周期变成 6 个周期，因此两个输出分别在周期 3/4 首次落地。
        OrthogonalSimulator simulator = completionSimulator(2);
        simulator.run(10);
        assertEquals(2, simulator.outputCount(0));
        assertEquals(1, simulator.outputCount(1));
        long[] snapshot = simulator.outputCounts();
        assertArrayEquals(new long[] {2, 1}, snapshot);
        long[] modified = simulator.outputCounts();
        modified[0] = 999;
        assertEquals(2, simulator.outputCount(0));
        assertFalse(simulator.isComplete());
        simulator.run(2);
        assertEquals(2, simulator.outputCount(1));
        assertTrue(simulator.isComplete());
        assertEquals(2, simulator.targetOutputs());
        assertArrayEquals(new long[] {2, 2}, simulator.outputCounts());
        simulator.reset();
        assertArrayEquals(new long[2], simulator.outputCounts());
        assertArrayEquals(new long[] {2, 1}, snapshot);

        OrthogonalSimulator strict = completionSimulator(3);
        strict.run(16);
        assertEquals(3, strict.outputCount(0));
        assertEquals(2, strict.outputCount(1));
        assertFalse(strict.isComplete());
        strict.run(3);
        assertEquals(3, strict.outputCount(1));
        assertTrue(strict.isComplete());
    }

    @Test
    void planWithoutOutputsIsNeverComplete() {
        var simulator = TestInventory.simulator(SimulationPlan.of());
        assertFalse(simulator.isComplete());
        assertArrayEquals(new long[0], simulator.outputCounts());
    }

    @Test
    void outputCountsRestoreTheirDeclarationSlotsWhenACycleRollsBack() {
        String type = "test.lifecycle:output-rollback";
        RuntimeException failure = new IllegalStateException("after first-half consumption");
        OrthogonalSimulator[] observed = new OrthogonalSimulator[1];
        GridPoint consumed = new GridPoint(6, 5);
        long[] consumedEntity = new long[1];
        try (var handle = GlyphRegistry.global().register(GlyphDefinition.single(type, context -> {
            if (context.cycle() == 4 && context.phase().isSecondHalf()) {
                assertArrayEquals(new long[] {1, 1}, observed[0].outputCounts());
                assertNull(observed[0].atomAt(consumed));
                assertEquals(0L, observed[0].entityAt(consumed));
                assertEquals(0, observed[0].grabsAt(consumed));
                assertFalse(observed[0].heldEntities(1).contains(consumedEntity[0]));
                throw failure;
            }
        }))) {
            SimulationPlan base = completionSimulator(2).plan();
            var simulator = TestInventory.simulator(new SimulationPlan(base.mechanisms(), base.tracks(),
                    base.inputs(), base.outputs(), List.of(new GlyphSpec(type, new GridPoint(20, 20))), 2));
            observed[0] = simulator;
            simulator.run(4);
            assertArrayEquals(new long[] {1, 0}, simulator.outputCounts());
            List<GridPoint> positions = List.copyOf(simulator.atomPositions());
            List<Atom> atoms = positions.stream().map(simulator::atomAt).toList();
            List<Long> entities = positions.stream().map(simulator::entityAt).toList();
            List<Integer> grabs = positions.stream().map(simulator::grabsAt).toList();
            List<Long> held = simulator.heldEntities(1);
            consumedEntity[0] = simulator.entityAt(consumed);
            assertTrue(consumedEntity[0] > 0);
            assertSame(failure, assertThrows(RuntimeException.class, simulator::step));
            assertTrue(simulator.isHalted());
            assertArrayEquals(new long[] {1, 0}, simulator.outputCounts());
            assertEquals(positions, List.copyOf(simulator.atomPositions()));
            assertEquals(atoms, positions.stream().map(simulator::atomAt).toList());
            assertEquals(entities, positions.stream().map(simulator::entityAt).toList());
            assertEquals(grabs, positions.stream().map(simulator::grabsAt).toList());
            assertEquals(held, simulator.heldEntities(1));
        }
    }

    @Test
    void outputCountRejectsIndexesOutsideEmptyAndNonemptyLists() {
        for (var simulator : List.of(TestInventory.simulator(SimulationPlan.of()), completionSimulator(1))) {
            assertThrows(IndexOutOfBoundsException.class, () -> simulator.outputCount(-1));
            assertThrows(IndexOutOfBoundsException.class,
                    () -> simulator.outputCount(simulator.plan().outputs().size()));
        }
    }

    // ---------- 抓取、释放与携带 ----------

    @Test
    void grabbedMoleculesRotateAroundTheMechanismWithTheirBonds() {
        // 正交与对角抓点命中同一分子的两个节点：整分子按首次命中顺序共享去重，旋转和统一释放均只处理一次。
        Atom eastBonded = Atom.of(0).withBond(Direction.EAST, 2);
        Atom westBonded = Atom.of(0xFFFF).withBond(Direction.WEST, 2);
        SimulationPlan plan = new SimulationPlan(
                List.of(mechanism(0, 1, Direction.NORTH, ".fd")),
                List.of(InputSpec.of(
                        AtomPlacement.of(0, 0, eastBonded),
                        AtomPlacement.of(1, 0, westBonded))),
                List.of(),
                1);

        OrthogonalSimulator simulator = TestInventory.simulator(plan);
        simulator.run(3);

        assertEquals(Direction.EAST, simulator.mechanism(0).direction());
        Atom rotatedSalt = simulator.atomAt(new GridPoint(1, 1));
        Atom rotatedWater = simulator.atomAt(new GridPoint(1, 2));
        assertEquals(0, rotatedSalt.type());
        assertEquals((byte) 2, rotatedSalt.bondType(Direction.SOUTH));
        assertEquals(0xFFFF, rotatedWater.type());
        assertEquals((byte) 2, rotatedWater.bondType(Direction.NORTH));
        assertEquals(1, simulator.grabsAt(new GridPoint(1, 1)));
        assertEquals(1, simulator.grabsAt(new GridPoint(1, 2)));

        OrthogonalSimulator multi = TestInventory.simulator(new SimulationPlan(
                List.of(new StationarySpec(new GridPoint(0, 0), Direction.EAST, 1,
                        new ArmCombination(0x11), InstructionTape.once("fdr"))),
                List.of(InputSpec.of(
                        AtomPlacement.of(1, 0, sampleAtom().withBond(Direction.SOUTH, 2)),
                        AtomPlacement.of(1, 1, otherAtom().withBond(Direction.NORTH, 2)))),
                List.of(), 1));
        multi.init();
        long first = multi.entityAt(new GridPoint(1, 0));
        long second = multi.entityAt(new GridPoint(1, 1));
        multi.step();
        List<Long> held = multi.heldEntities(0);
        assertEquals(List.of(first, second), held);
        assertThrows(UnsupportedOperationException.class, () -> held.clear());
        assertEquals(1, multi.grabsAt(new GridPoint(1, 0)));
        assertEquals(1, multi.grabsAt(new GridPoint(1, 1)));
        List<EntityIntent> rotation = multi.motionIntents(0);
        assertEquals(List.of(EntityIntent.rotate(first, 0, new GridPoint(0, 0), 1),
                EntityIntent.rotate(second, 0, new GridPoint(0, 0), 1)), rotation);
        assertThrows(UnsupportedOperationException.class, rotation::clear);
        multi.step();
        assertEquals(first, multi.entityAt(new GridPoint(0, 1)));
        assertEquals(second, multi.entityAt(new GridPoint(-1, 1)));
        assertTrue(multi.motionIntents(0).isEmpty());
        multi.step();
        assertTrue(multi.heldEntities(0).isEmpty());
        assertFalse(multi.mechanism(0).grabbing());
        assertEquals(0, multi.grabsAt(new GridPoint(0, 1)));
        assertEquals(0, multi.grabsAt(new GridPoint(-1, 1)));
        assertEquals(List.of(first, second), held);
        assertEquals(List.of(EntityIntent.rotate(first, 0, new GridPoint(0, 0), 1),
                EntityIntent.rotate(second, 0, new GridPoint(0, 0), 1)), rotation);
    }

    @Test
    void grabIsNoOpWhenAlreadyHoldingAndReleaseIsNoOpWhenHoldingNothing() {
        // 重复抓取不累加共享计数，重复释放不产生负计数，并保留释放前的不可变持有快照。
        OrthogonalSimulator simulator = TestInventory.simulator(new SimulationPlan(
                List.of(new StationarySpec(new GridPoint(1, 0), Direction.WEST,
                        InstructionTape.once("rffrr"))),
                List.of(InputSpec.single(new GridPoint(0, 0), sampleAtom())),
                List.of(),
                1));

        simulator.init();
        simulator.step();
        assertTrue(simulator.heldEntities(0).isEmpty());
        simulator.run(2);

        // 重复抓取不累加计数；重复释放也不会让计数变成负数。
        assertEquals(1, simulator.boardSize());
        assertEquals(1, simulator.grabsAt(new GridPoint(0, 0)));
        assertEquals(1, simulator.heldEntities(0).size());
        List<Long> held = simulator.heldEntities(0);
        simulator.run(2);
        assertEquals(1, held.size());
        assertFalse(simulator.isHalted());
        assertEquals(1, simulator.boardSize());
        assertEquals(0, simulator.grabsAt(new GridPoint(0, 0)));
        assertTrue(simulator.heldEntities(0).isEmpty());
    }

    @Test
    void sharedGrabAndReleaseUsesOneOrderedEntitySetAndStableSnapshots() {
        // 两个相对抓点同时命中同一实体：持有集合共享去重，但抓取计数按机构各加一次；释放也统一清零。
        Atom atom = sampleAtom();
        SimulationPlan plan = new SimulationPlan(
                List.of(
                        new StationarySpec(new GridPoint(-1, 0), Direction.EAST, ArmCombination.DEFAULT,
                                InstructionTape.once("fr")),
                        new StationarySpec(new GridPoint(1, 0), Direction.WEST, ArmCombination.DEFAULT,
                                InstructionTape.once("fr"))),
                List.of(InputSpec.single(new GridPoint(0, 0), atom)), List.of(), 1);
        OrthogonalSimulator simulator = TestInventory.simulator(plan);
        simulator.init();
        simulator.step();
        long entity = simulator.entityAt(new GridPoint(0, 0));
        assertEquals(List.of(entity), simulator.heldEntities(0));
        assertEquals(List.of(entity), simulator.heldEntities(1));
        assertEquals(2, simulator.grabsAt(new GridPoint(0, 0)));
        List<Long> snapshot = simulator.heldEntities(0);
        assertThrows(UnsupportedOperationException.class, () -> snapshot.add(99L));

        simulator.step();
        assertTrue(simulator.heldEntities(0).isEmpty());
        assertTrue(simulator.heldEntities(1).isEmpty());
        assertEquals(0, simulator.grabsAt(new GridPoint(0, 0)));
        assertEquals(List.of(entity), snapshot);
    }

    @Test
    void partialMultiArmGrabStillReportsSharedGrabbingAndDoesNotRequireEveryPoint() {
        // 多臂机构只有一个抓点命中原子时也进入 grabbing 状态，空抓点不产生虚拟实体或额外计数。
        ArmCombination combination = new ArmCombination(0x03);
        OrthogonalSimulator simulator = TestInventory.simulator(new SimulationPlan(
                List.of(new StationarySpec(new GridPoint(0, 0), Direction.EAST, 1,
                        combination, InstructionTape.once("f."))),
                List.of(InputSpec.single(new GridPoint(1, 0), sampleAtom())), List.of(), 1));

        simulator.init();
        simulator.step();
        long entity = simulator.entityAt(new GridPoint(1, 0));
        assertEquals(List.of(entity), simulator.heldEntities(0));
        assertEquals(1, simulator.grabsAt(new GridPoint(1, 0)));
        assertEquals(0, simulator.grabsAt(new GridPoint(0, 1)));
        assertTrue(simulator.mechanism(0).grabbing());
    }

    @Test
    void nonEmptySharedGrabDoesNotSupplementAnotherArmAfterRotation() {
        // 用两个合法单原子输入分别提供正交点与旋转后的对角点；重复 f 不能为已抓握机构补抓另一分支。
        ArmCombination combination = new ArmCombination(0x11);
        OrthogonalSimulator simulator = TestInventory.simulator(new SimulationPlan(
                List.of(new StationarySpec(new GridPoint(0, 0), Direction.EAST, 1,
                        combination, InstructionTape.once("fdf"))),
                List.of(InputSpec.single(new GridPoint(1, 0), sampleAtom()),
                        InputSpec.single(new GridPoint(-1, 1), otherAtom())), List.of(), 1));

        simulator.init();
        simulator.step();
        long entity = simulator.entityAt(new GridPoint(1, 0));
        assertEquals(List.of(entity), simulator.heldEntities(0));
        simulator.step();
        assertEquals(entity, simulator.entityAt(new GridPoint(0, 1)));
        simulator.step();
        assertEquals(List.of(entity), simulator.heldEntities(0));
        assertEquals(0, simulator.grabsAt(new GridPoint(-1, 1)));
        assertEquals(1, simulator.grabsAt(new GridPoint(0, 1)));
    }

    @Test
    void motionConflictRollsBackMultiArmStateAndMotionIntentSnapshot() {
        // 两个机构共同抓住同一实体后给出不同旋转中心；冲突停机仍须恢复实体、计数、运动意图及多臂定义。
        ArmCombination combination = new ArmCombination(0x11);
        SimulationPlan plan = new SimulationPlan(
                List.of(
                        new StationarySpec(new GridPoint(-1, 0), Direction.EAST, 1,
                                combination, InstructionTape.once("fdd")),
                        new StationarySpec(new GridPoint(1, 0), Direction.WEST, 1,
                                combination, InstructionTape.once("fdd"))),
                List.of(InputSpec.single(new GridPoint(0, 0), sampleAtom())), List.of(), 1);
        OrthogonalSimulator simulator = TestInventory.simulator(plan);
        simulator.init();
        simulator.step();
        long entity = simulator.entityAt(new GridPoint(0, 0));
        MechanismView viewBefore = simulator.mechanism(0);
        List<EntityIntent> intentsBefore = simulator.motionIntents(0);
        assertEquals(2, simulator.grabsAt(new GridPoint(0, 0)));

        simulator.step();
        assertTrue(simulator.isHalted());
        assertEquals(entity, simulator.entityAt(new GridPoint(0, 0)));
        assertEquals(2, simulator.grabsAt(new GridPoint(0, 0)));
        assertEquals(viewBefore, simulator.mechanism(0));
        assertEquals(viewBefore.combination(), simulator.mechanism(0).combination());
        assertEquals(intentsBefore, simulator.motionIntents(0));
        assertEquals(List.of(entity), simulator.heldEntities(0));
        assertEquals(List.of(entity), simulator.heldEntities(1));
    }

    // ---------- 意图冲突与停机 ----------

    @Test
    void atomsMovingOntoTheSameCellHaltInsteadOfOverwriting() {
        // 即使关闭扫掠检测，两个原子的终点仍不能占用同一个格点。
        SimulationPlan plan = new SimulationPlan(
                List.of(
                        mechanism(1, 1, Direction.NORTH, ".fg"),
                        mechanism(3, -1, Direction.SOUTH, ".fg")),
                List.of(
                        track(1, 1, 2, 1),
                        track(3, -1, 2, -1)),
                List.of(
                        InputSpec.single(new GridPoint(1, 0), sampleAtom()),
                        InputSpec.single(new GridPoint(3, 0), otherAtom())),
                List.of(),
                1);

        OrthogonalSimulator simulator = TestInventory.simulator(plan, false);
        simulator.run(3);

        assertTrue(simulator.isHalted());
        // 冲突发生在第三个周期的第二半周期，因此 cycle 停在 3。
        assertEquals(3, simulator.cycle());
        assertEquals(2, simulator.boardSize());
        assertEquals(sampleAtom(), simulator.atomAt(new GridPoint(1, 0)));
        assertEquals(otherAtom(), simulator.atomAt(new GridPoint(3, 0)));
    }

    @ParameterizedTest
    @CsvSource({"true,0", "false,0", "true,1"})
    void atomSwapDependsOnCollisionSwitch(boolean sweepCollision, int rowOffset) {
        // 对向平移时，同一行的两个原子在途中相撞；错开一行时，间距大于半径和。
        GridPoint left = new GridPoint(0, 0);
        GridPoint right = new GridPoint(1, rowOffset);
        SimulationPlan plan = new SimulationPlan(
                List.of(mechanism(0, -1, Direction.SOUTH, "fg"),
                        mechanism(1, rowOffset + 1, Direction.NORTH, "fg")),
                List.of(track(0, -1, 1, -1), track(1, rowOffset + 1, 0, rowOffset + 1)),
                List.of(InputSpec.single(1, left, sampleAtom()), InputSpec.single(1, right, otherAtom())),
                List.of(), 1);
        OrthogonalSimulator simulator = new OrthogonalSimulator(plan, sweepCollision);
        simulator.init();
        simulator.step();
        assertFalse(simulator.isHalted());
        long leftEntity = simulator.entityAt(left);
        long rightEntity = simulator.entityAt(right);
        List<MechanismView> before = simulator.mechanisms();

        simulator.step();

        assertEquals(2, simulator.cycle());
        assertEquals(2, simulator.boardSize());
        assertEquals(List.of(leftEntity), simulator.heldEntities(0));
        assertEquals(List.of(rightEntity), simulator.heldEntities(1));
        if (sweepCollision && rowOffset == 0) {
            assertHaltWarning(simulator, "molecule collision");
            assertEquals(before, simulator.mechanisms());
            assertEquals(leftEntity, simulator.entityAt(left));
            assertEquals(rightEntity, simulator.entityAt(right));
        } else {
            assertFalse(simulator.isHalted());
            assertTrue(simulator.warnings().isEmpty());
            assertEquals(leftEntity, simulator.entityAt(new GridPoint(1, 0)));
            assertEquals(rightEntity, simulator.entityAt(new GridPoint(0, rowOffset)));
        }
    }

    @ParameterizedTest
    @CsvSource({"true", "false"})
    void rotatingAtomSweepsIntoStationaryAtom(boolean sweepCollision) {
        // 圆弧经过 (0,2) 附近；障碍放在 (1,2)，以覆盖新的 0.375 + 0.1875 半径阈值。
        GridPoint start = new GridPoint(2, 0);
        GridPoint end = new GridPoint(0, 2);
        GridPoint obstacle = new GridPoint(1, 2);
        SimulationPlan plan = new SimulationPlan(
                List.of(new StationarySpec(new GridPoint(0, 0), Direction.EAST, 2, InstructionTape.once("fd"))),
                List.of(InputSpec.single(1, start, sampleAtom()), InputSpec.single(1, obstacle, otherAtom())),
                List.of(), 1);
        OrthogonalSimulator simulator = new OrthogonalSimulator(plan, sweepCollision);
        simulator.init();
        simulator.step();
        assertFalse(simulator.isHalted());
        long entity = simulator.entityAt(start);
        MechanismView before = simulator.mechanism(0);

        simulator.step();

        assertEquals(2, simulator.cycle());
        assertEquals(otherAtom(), simulator.atomAt(obstacle));
        assertEquals(List.of(entity), simulator.heldEntities(0));
        if (sweepCollision) {
            assertHaltWarning(simulator, "molecule collision");
            assertEquals(before, simulator.mechanism(0));
            assertEquals(entity, simulator.entityAt(start));
            assertNull(simulator.atomAt(end));
        } else {
            assertFalse(simulator.isHalted());
            assertTrue(simulator.warnings().isEmpty());
            assertEquals(Direction.SOUTH, simulator.mechanism(0).direction());
            assertEquals(entity, simulator.entityAt(end));
            assertNull(simulator.atomAt(start));
        }
    }

    @ParameterizedTest
    @CsvSource({"0", "1"})
    void movingBaseClearsStationaryAtomWithSmallerRadius(long nextY) {
        // 即使斜线与障碍的最小距离也有 √0.5，大于基座和普通原子的半径和 0.625。
        GridPoint start = new GridPoint(0, 0);
        GridPoint end = new GridPoint(1, nextY);
        GridPoint obstacle = new GridPoint(0, 1);
        SimulationPlan plan = new SimulationPlan(
                List.of(mechanism(0, 0, Direction.NORTH, "g")), List.of(new TrackSpec(start, end)),
                List.of(InputSpec.single(1, obstacle, sampleAtom())), List.of(), 1);
        OrthogonalSimulator simulator = new OrthogonalSimulator(plan);
        simulator.init();

        simulator.step();

        assertFalse(simulator.isHalted());
        assertEquals(sampleAtom(), simulator.atomAt(obstacle));
        assertEquals(end, simulator.mechanism(0).position());
    }

    @Test
    void movingAtomSweepsIntoStationaryBase() {
        // 原子绕原点转动，离静止基座 (2,2) 最近约 0.172 格，小于半径和 0.4375；终点不重叠。
        GridPoint start = new GridPoint(3, 0);
        GridPoint end = new GridPoint(0, 3);
        SimulationPlan plan = new SimulationPlan(
                List.of(new StationarySpec(new GridPoint(0, 0), Direction.EAST, 3, InstructionTape.once("fd")),
                        mechanism(2, 2, Direction.WEST, "..")),
                List.of(InputSpec.single(1, start, sampleAtom())), List.of(), 1);
        OrthogonalSimulator simulator = new OrthogonalSimulator(plan);
        simulator.init();
        simulator.step();
        assertFalse(simulator.isHalted());
        List<MechanismView> before = simulator.mechanisms();
        long entity = simulator.entityAt(start);

        simulator.step();

        assertHaltWarning(simulator, "base collision");
        assertEquals(2, simulator.cycle());
        assertEquals(before, simulator.mechanisms());
        assertEquals(List.of(entity), simulator.heldEntities(0));
        assertEquals(entity, simulator.entityAt(start));
        assertNull(simulator.atomAt(end));
    }

    @Test
    void baseAndAtomCannotShareADestinationWithSweptChecksDisabled() {
        // 把原子送往静止基座所在的格；关闭扫掠检测也必须回滚终点重叠。
        GridPoint start = new GridPoint(0, 0);
        GridPoint occupied = new GridPoint(1, 1);
        SimulationPlan plan = new SimulationPlan(
                List.of(mechanism(0, -1, Direction.SOUTH, "fg"), mechanism(1, 1, Direction.WEST, "..")),
                List.of(track(0, -1, 1, 0)), List.of(InputSpec.single(1, start, sampleAtom())), List.of(), 1);
        OrthogonalSimulator simulator = new OrthogonalSimulator(plan, false);
        simulator.init();
        simulator.step();
        assertFalse(simulator.isHalted());
        List<MechanismView> before = simulator.mechanisms();

        simulator.step();

        assertEquals(2, simulator.cycle());
        assertTrue(simulator.isHalted());
        assertEquals(1, simulator.warnings().size());
        assertEquals(before, simulator.mechanisms());
        assertEquals(sampleAtom(), simulator.atomAt(start));
        assertNull(simulator.atomAt(occupied));
    }

    @ParameterizedTest
    @CsvSource({"input,true", "immediate,true", "deferred,false"})
    void producedAtomUsesSmallRadiusOnlyInItsBirthHalf(String source, boolean collision) {
        // 扫掠最小间距 √13−√10 ≈ 0.443；刚落盘时半径和为 0.375，下一半周期为 0.5625。
        GridPoint near = new GridPoint(3, 0);
        GridPoint far = new GridPoint(3, -1);
        GridPoint obstacle = new GridPoint(2, 3);
        InputSpec moving = InputSpec.of(1,
                new AtomPlacement(near, sampleAtom().withBond(Direction.NORTH, 2)),
                new AtomPlacement(far, sampleAtom().withBond(Direction.SOUTH, 2)));
        String type = "test.lifecycle:sweep-product-" + source;
        try (var handle = GlyphRegistry.global().register(GlyphDefinition.single(type, context -> {
            if (context.cycle() == 1 && !context.phase().isSecondHalf()) {
                if (source.equals("deferred")) {
                    context.board().queueSpawn(0, otherAtom());
                } else {
                    context.board().spawn(0, otherAtom());
                }
            }
        }))) {
            boolean fromInput = source.equals("input");
            InputSpec obstacleInput = InputSpec.single(obstacle, otherAtom());
            SimulationPlan plan = new SimulationPlan(List.of(new StationarySpec(
                    new GridPoint(0, 0), Direction.EAST, 3, InstructionTape.once("fd"))),
                    List.of(), fromInput ? List.of(moving, obstacleInput) : List.of(moving),
                    List.of(), fromInput ? List.of() : List.of(new GlyphSpec(type, obstacle)), 1);
            OrthogonalSimulator simulator = new OrthogonalSimulator(plan);
            simulator.init();
            simulator.step();
            assertFalse(simulator.isHalted());
            long entity = simulator.entityAt(far);
            if (fromInput) {
                // 第一个半周期才有料可产；第二个半周期已经按普通原子参与扫掠。
                simulator.inventory().replenish(obstacleInput, 1);
            }

            simulator.step();

            assertEquals(2, simulator.cycle());
            if (collision) {
                assertHaltWarning(simulator, "molecule collision");
                assertEquals(entity, simulator.entityAt(far));
                assertNull(simulator.atomAt(obstacle));
                if (fromInput) {
                    assertEquals(1, simulator.inventory().rawCount(obstacleInput));
                }
            } else {
                assertFalse(simulator.isHalted());
                assertEquals(otherAtom(), simulator.atomAt(obstacle));
                assertEquals(entity, simulator.entityAt(new GridPoint(1, 3)));
            }
        }
    }

    @ParameterizedTest
    @CsvSource({"true", "false"})
    void movingBaseAndMovingAtomCrossAtTheSameTime(boolean sweepCollision) {
        // 两条对角线同步交叉；统一开关决定是否回滚，关闭时允许通过。
        GridPoint start = new GridPoint(0, 0);
        GridPoint end = new GridPoint(1, 1);
        SimulationPlan plan = new SimulationPlan(List.of(
                new StationarySpec(new GridPoint(0, -2), Direction.SOUTH, 2, InstructionTape.once("fg")),
                mechanism(0, 1, Direction.SOUTH, ".g")),
                List.of(track(0, -2, 1, -1), track(0, 1, 1, 0)),
                List.of(InputSpec.single(1, start, sampleAtom())), List.of(), 1);
        OrthogonalSimulator simulator = new OrthogonalSimulator(plan, sweepCollision);
        simulator.init();
        simulator.step();
        long entity = simulator.entityAt(start);
        var before = simulator.mechanisms();

        simulator.step();

        assertEquals(2, simulator.cycle());
        if (sweepCollision) {
            assertHaltWarning(simulator, "base collision");
            assertEquals(before, simulator.mechanisms());
            assertEquals(entity, simulator.entityAt(start));
        } else {
            assertFalse(simulator.isHalted());
            assertEquals(entity, simulator.entityAt(end));
        }
    }

    private static void assertHaltWarning(OrthogonalSimulator simulator, String warning) {
        assertTrue(simulator.isHalted());
        assertEquals(1, simulator.warnings().size());
        assertTrue(simulator.warnings().get(0).contains(warning), simulator.warnings()::toString);
    }

    @Test
    void haltStopsAllFurtherStepsAndResetRecovers() {
        // 机构抓着 (1,0) 的原子沿轨道撞上 (2,0) 而停机；reset 必须清空抓握状态并能复现同一停机。
        SimulationPlan plan = new SimulationPlan(
                List.of(mechanism(1, 1, Direction.NORTH, ".fg")),
                List.of(track(1, 1, 2, 1)),
                List.of(
                        InputSpec.single(new GridPoint(1, 0), sampleAtom()),
                        InputSpec.single(new GridPoint(2, 0), otherAtom())),
                List.of(),
                1);

        OrthogonalSimulator simulator = TestInventory.simulator(plan);
        simulator.run(4);
        assertTrue(simulator.isHalted());
        long haltedCycle = simulator.cycle();
        assertTrue(simulator.warnings().get(0).contains("already occupied by entity"));
        assertEquals(new GridPoint(1, 1), simulator.mechanism(0).position());
        assertEquals(sampleAtom(), simulator.atomAt(new GridPoint(1, 0)));
        assertEquals(otherAtom(), simulator.atomAt(new GridPoint(2, 0)));
        assertEquals(1, simulator.grabsAt(new GridPoint(1, 0)));

        simulator.step();
        simulator.run(10);
        assertEquals(haltedCycle, simulator.cycle());
        assertEquals(1, simulator.warnings().size());

        simulator.reset();
        assertFalse(simulator.isHalted());
        assertEquals(0, simulator.cycle());
        assertTrue(simulator.warnings().isEmpty());
        assertEquals(0, simulator.boardSize());
        assertFalse(simulator.mechanism(0).grabbing());
        assertTrue(simulator.heldEntities(0).isEmpty());

        simulator.run(4);
        assertTrue(simulator.isHalted());
        assertEquals(haltedCycle, simulator.cycle());
    }

    @Test
    void boardQueriesReflectTheAtomicState() {
        OrthogonalSimulator simulator = TestInventory.simulator(new SimulationPlan(
                List.of(),
                List.of(InputSpec.single(new GridPoint(0, 0), sampleAtom())),
                List.of(),
                1));

        assertNull(simulator.atomAt(new GridPoint(0, 0)));
        assertTrue(simulator.atomPositions().isEmpty());
        assertTrue(simulator.moleculeAt(new GridPoint(0, 0)).isEmpty());

        simulator.step();

        assertEquals(1, simulator.boardSize());
        assertEquals(sampleAtom(), simulator.atomAt(new GridPoint(0, 0)));
        assertEquals(List.of(new GridPoint(0, 0)), List.copyOf(simulator.atomPositions()));
        assertEquals(1, simulator.moleculeAt(new GridPoint(0, 0)).size());
        assertEquals(1, simulator.molecules().size());
    }

    // ---------- 辅助 ----------

    private static OrthogonalSimulator pairSimulator(
            List<Atom> inputAtoms, List<Atom> outputAtoms) {
        // 两步向西搬运调用方提供的合法模板；异常键由输出测试等搬运完成后注入，不绕过 I/O 校验。
        List<AtomPlacement> inputs = new ArrayList<>();
        for (int i = 0; i < inputAtoms.size(); i++) {
            inputs.add(AtomPlacement.of(i, 0, inputAtoms.get(i)));
        }
        SimulationPlan plan = new SimulationPlan(
                List.of(mechanism(0, 1, Direction.NORTH, ".fggr"),
                        mechanism(1, -1, Direction.SOUTH, ".fggr")),
                List.of(TrackBuilder.start(0, 1).west().west().noLoop(),
                        TrackBuilder.start(1, -1).west().west().noLoop()),
                List.of(new InputSpec(inputs)),
                List.of(OutputSpec.of(
                        AtomPlacement.of(-2, 0, outputAtoms.get(0)),
                        AtomPlacement.of(-1, 0, outputAtoms.get(1)))), 1);
        return TestInventory.simulator(plan);
    }

    @Test
    void boundedBoardRejectsInvalidStaticLayoutBeforeProducingInputs() {
        // 即使先声明了合法输入，后续越界也必须在取料前发现；符文锚点在界内并不足够。
        InputSpec validInput = InputSpec.single(1, new GridPoint(0, 0), sampleAtom());
        InputSpec outsideInput = InputSpec.single(new GridPoint(2, 0), otherAtom());
        OutputSpec outsideOutput = OutputSpec.single(new GridPoint(0, 2), sampleAtom());
        assertInvalidBoundedLayout(new SimulationPlan(List.of(), List.of(validInput, outsideInput),
                List.of(), 1), validInput, "input[1] template atom (2,0)");
        assertInvalidBoundedLayout(new SimulationPlan(List.of(), List.of(validInput),
                List.of(outsideOutput), 1), validInput, "output[0] template atom (0,2)");

        String type = "test.lifecycle:bounded-layout";
        try (var handle = GlyphRegistry.global().register(GlyphDefinition.of(type,
                List.of(new GridPoint(0, 0), new GridPoint(1, 0)),
                context -> { throw new AssertionError("invalid glyph layout must not run"); }))) {
            assertInvalidBoundedLayout(new SimulationPlan(List.of(), List.of(), List.of(validInput),
                    List.of(), List.of(new GlyphSpec(type, new GridPoint(1, 0), Direction.NORTH)), 1),
                    validInput, "glyph[0] placeholder (1,-1)");
        }
        // 朝东分支合法，但同一机构的另一个启用分支朝西越界。
        var multiArm = new StationarySpec(new GridPoint(0, 1), Direction.EAST, 1,
                new ArmCombination(0b0101), InstructionTape.empty());
        assertInvalidBoundedLayout(new SimulationPlan(List.of(multiArm), List.of(validInput), List.of(), 1),
                validInput, "mechanism[0] grab point (-1,1)");
    }

    private static void assertInvalidBoundedLayout(SimulationPlan plan, InputSpec validInput, String warning) {
        OrthogonalSimulator simulator = new OrthogonalSimulator(plan, 2, 2);
        assertTrue(simulator.isHalted());
        simulator.init();
        simulator.step();

        assertTrue(simulator.isHalted());
        assertEquals(0, simulator.cycle());
        assertEquals(1, simulator.warnings().size());
        assertTrue(simulator.warnings().get(0).contains(warning));
        assertEquals(0, simulator.boardSize());
        assertEquals(1, simulator.inventory().rawCount(validInput));
    }

    @Test
    void boundedBoardRollsBackWhenOnlyTheFarEndOfAMoleculeLeaves() {
        // 基座与抓握点均在界内，只有分子未直接命中抓握点的一端在第二次平移后越界。
        GridPoint near = new GridPoint(0, 2);
        GridPoint far = new GridPoint(0, 3);
        Atom upper = sampleAtom().withBond(Direction.SOUTH, 2);
        Atom lower = otherAtom().withBond(Direction.NORTH, 2);
        InputSpec input = InputSpec.of(1, new AtomPlacement(near, upper), new AtomPlacement(far, lower));
        SimulationPlan plan = new SimulationPlan(
                List.of(new StationarySpec(new GridPoint(1, 2), Direction.WEST, InstructionTape.once("fgg"))),
                List.of(TrackBuilder.start(1, 2).south().south().noLoop()), List.of(input), List.of(), 1);
        OrthogonalSimulator simulator = new OrthogonalSimulator(plan, 2, 5);
        simulator.init();
        simulator.run(2);
        assertFalse(simulator.isHalted());
        assertEquals(upper, simulator.atomAt(far));
        GridPoint edge = new GridPoint(0, 4);
        assertEquals(lower, simulator.atomAt(edge));
        List<Long> held = simulator.heldEntities(0);

        simulator.step();

        assertTrue(simulator.isHalted());
        assertTrue(simulator.warnings().get(0).contains("would move to (0,5)"));
        assertEquals(new GridPoint(1, 3), simulator.mechanism(0).position());
        assertEquals(upper, simulator.atomAt(far));
        assertEquals(lower, simulator.atomAt(edge));
        assertNull(simulator.atomAt(new GridPoint(0, 5)));
        assertEquals(held, simulator.heldEntities(0));
    }

    @ParameterizedTest
    @CsvSource({"true", "false"})
    void rotatingMoleculeCannotSweepOutsideEvenWhenAllEndpointsFit(boolean sweepCollision) {
        // 末端原子从 (2,1) 转到 (2,5)，经过圆弧最右侧时 x 达到 √8；只有三列棋盘会越界。
        GridPoint held = new GridPoint(1, 3);
        GridPoint far = new GridPoint(2, 1);
        GridPoint farDestination = new GridPoint(2, 5);
        InputSpec input = InputSpec.of(1,
                new AtomPlacement(held, sampleAtom().withBond(Direction.EAST, 2)),
                AtomPlacement.of(2, 3, sampleAtom().withBond(Direction.WEST, 2).withBond(Direction.NORTH, 2)),
                AtomPlacement.of(2, 2, sampleAtom().withBond(Direction.SOUTH, 2).withBond(Direction.NORTH, 2)),
                new AtomPlacement(far, otherAtom().withBond(Direction.SOUTH, 2)));
        SimulationPlan plan = new SimulationPlan(
                List.of(mechanism(0, 3, Direction.EAST, "fd")), List.of(input), List.of(), 1);
        OrthogonalSimulator narrow = new OrthogonalSimulator(plan, 3, 6, sweepCollision);
        OrthogonalSimulator wide = new OrthogonalSimulator(plan, 4, 6, sweepCollision);
        for (OrthogonalSimulator simulator : List.of(narrow, wide)) {
            simulator.init();
            simulator.step();
            assertFalse(simulator.isHalted());
        }
        long farEntity = narrow.entityAt(far);
        List<Long> heldBefore = narrow.heldEntities(0);
        MechanismView before = narrow.mechanism(0);
        var moleculeBefore = narrow.moleculeAt(held);

        narrow.step();
        wide.step();

        assertHaltWarning(narrow, "would sweep outside");
        assertEquals(2, narrow.cycle());
        assertEquals(before, narrow.mechanism(0));
        assertEquals(moleculeBefore, narrow.moleculeAt(held));
        assertEquals(4, heldBefore.size());
        assertEquals(heldBefore, narrow.heldEntities(0));
        assertEquals(1, narrow.grabsAt(held));
        assertEquals(farEntity, narrow.entityAt(far));
        assertNull(narrow.atomAt(farDestination));

        assertFalse(wide.isHalted());
        assertTrue(wide.warnings().isEmpty());
        assertEquals(2, wide.cycle());
        assertEquals(Direction.SOUTH, wide.mechanism(0).direction());
        assertEquals(4, wide.boardSize());
        assertEquals(otherAtom().withBond(Direction.WEST, 2), wide.atomAt(farDestination));
        assertTrue(wide.atomPositions().stream().allMatch(narrow.boardLimit()::contains));
    }

    private static SimulationPlan shuttlePlan(long target, List<GlyphSpec> glyphs) {
        return new SimulationPlan(List.of(mechanism(0, 1, Direction.NORTH, ".fgrt")),
                List.of(track(0, 1, 1, 1)),
                List.of(InputSpec.single(new GridPoint(0, 0), sampleAtom())),
                List.of(OutputSpec.single(new GridPoint(1, 0), sampleAtom())), glyphs, target);
    }

    private static OrthogonalSimulator completionSimulator(long target) {
        return TestInventory.simulator(new SimulationPlan(
                List.of(mechanism(0, 1, Direction.NORTH, ".fgrt"),
                        mechanism(5, 6, Direction.NORTH, "..fgrt")),
                List.of(track(0, 1, 1, 1), track(5, 6, 6, 6)),
                List.of(InputSpec.single(new GridPoint(0, 0), sampleAtom()),
                        InputSpec.single(new GridPoint(5, 5), otherAtom())),
                List.of(OutputSpec.single(new GridPoint(1, 0), sampleAtom()),
                        OutputSpec.single(new GridPoint(6, 5), otherAtom())), target));
    }

    private static MechanismSpec mechanism(
            long x, long y, Direction direction, String program) {
        // 输入、输出与持有生命周期沿用定长机构，旋转和轨道运输仍按原周期执行。
        return new StationarySpec(new GridPoint(x, y), direction, program);
    }

    private static TrackSpec track(long... coordinates) {
        if ((coordinates.length & 1) != 0) {
            throw new IllegalArgumentException("track coordinates must be x/y pairs");
        }
        GridPoint[] points = new GridPoint[coordinates.length / 2];
        for (int index = 0; index < points.length; index++) {
            points[index] = new GridPoint(coordinates[index * 2], coordinates[index * 2 + 1]);
        }
        return new TrackSpec(points);
    }

    private static Atom sampleAtom() {
        return Atom.of(0);
    }

    private static Atom otherAtom() {
        return Atom.of(0x8000);
    }
}
