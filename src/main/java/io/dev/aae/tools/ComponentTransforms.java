package io.dev.aae.tools;

import io.dev.aae.Atom;
import io.dev.aae.AtomPlacement;
import io.dev.aae.Direction;
import io.dev.aae.GridPoint;
import io.dev.aae.InputSpec;
import io.dev.aae.OutputSpec;
import io.dev.aae.SimulationPlan;
import io.dev.aae.glyph.GlyphSpec;
import io.dev.aae.mech.InstructionTape;
import io.dev.aae.mech.MechanismSpec;
import io.dev.aae.mech.PistonSpec;
import io.dev.aae.mech.StationarySpec;
import io.dev.aae.track.TrackSpec;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 组件批量变换工具集：批量平移、批量旋转、批量水平镜像与批量垂直镜像。
 *
 * <p>变换只重写几何：机械的基座与朝向，轨道点序，符文锚点、朝向与镜像标记，
 * 以及 I/O 模板的原子坐标和键位。静态臂的组合编码原样沿用：镜像只反射基座并更新
 * 基准朝向，分支随朝向整体转动而不逐点镜像。{@link InstructionTape} 对象与内容原样沿用，
 * 任何指令（包括转向与移动）都不因变换被改写，播放模式与开始周期也保持不变。</p>
 *
 * <p>输入与输出模板不支持镜像：镜像批次里的 I/O 原样保留，既不移动也不改写，
 * 同批次的机械、轨道与符文仍照常镜像。平移和旋转处理全部五类组件。</p>
 *
 * <p>坐标约定与引擎一致：正 x 向东、正 y 向南。旋转以 90 度为单位、正数顺时针；
 * 水平镜像是绕竖直线 {@code x = axisX} 左右翻转，垂直镜像是绕水平线 {@code y = axisY}
 * 上下翻转。范围检查只针对最终坐标：镜像轴或旋转中心靠近 {@code long} 边界时，
 * 轴上的点与旋转中心点仍能正常变换，只有结果坐标超出可表示范围时才抛出
 * {@link ArithmeticException}，不静默回绕。</p>
 */
public final class ComponentTransforms {

    private ComponentTransforms() {
        throw new AssertionError("no instances");
    }

    /**
     * 一批彼此独立的组件声明。
     *
     * <p>它只是变换的载体，不要求选区自身满足 {@link SimulationPlan} 的布局校验；
     * 各类组件按声明顺序保存，变换后顺序不变。</p>
     */
    public record Components(
            List<MechanismSpec> mechanisms,
            List<TrackSpec> tracks,
            List<GlyphSpec> glyphs,
            List<InputSpec> inputs,
            List<OutputSpec> outputs) {

        public Components {
            mechanisms = List.copyOf(Objects.requireNonNull(mechanisms, "mechanisms"));
            tracks = List.copyOf(Objects.requireNonNull(tracks, "tracks"));
            glyphs = List.copyOf(Objects.requireNonNull(glyphs, "glyphs"));
            inputs = List.copyOf(Objects.requireNonNull(inputs, "inputs"));
            outputs = List.copyOf(Objects.requireNonNull(outputs, "outputs"));
        }

        /** 空批次。 */
        public static Components empty() {
            return new Components(List.of(), List.of(), List.of(), List.of(), List.of());
        }

        /** 计划里的全部组件声明，保持各自的声明顺序。 */
        public static Components of(SimulationPlan plan) {
            Objects.requireNonNull(plan, "plan");
            return new Components(
                    plan.mechanisms(), plan.tracks(), plan.glyphs(),
                    plan.inputs(), plan.outputs());
        }
    }

    /** 批量平移：所有组件按世界坐标偏移 {@code (dx, dy)} 移动。 */
    public static Components translate(Components components, long dx, long dy) {
        Objects.requireNonNull(components, "components");
        return apply(components, Affine.translation(dx, dy));
    }

    /**
     * 批量旋转：所有组件绕 {@code pivot} 旋转 {@code quarterTurns} 个 90 度，正数顺时针。
     * 旋转量按模 4 归一化，因此 {@code 4} 与 {@code 0} 都是恒等变换。
     */
    public static Components rotate(Components components, GridPoint pivot, int quarterTurns) {
        Objects.requireNonNull(components, "components");
        Objects.requireNonNull(pivot, "pivot");
        return apply(components, Affine.rotation(pivot, quarterTurns));
    }

    /**
     * 批量水平镜像：机械、轨道与符文绕竖直线 {@code x = axisX} 左右翻转。
     *
     * <p>输入与输出模板不支持镜像，原样保留。</p>
     */
    public static Components mirrorHorizontal(Components components, long axisX) {
        Objects.requireNonNull(components, "components");
        return apply(components, Affine.mirrorX(axisX));
    }

    /**
     * 批量垂直镜像：机械、轨道与符文绕水平线 {@code y = axisY} 上下翻转。
     *
     * <p>输入与输出模板不支持镜像，原样保留。</p>
     */
    public static Components mirrorVertical(Components components, long axisY) {
        Objects.requireNonNull(components, "components");
        return apply(components, Affine.mirrorY(axisY));
    }

    private static Components apply(Components components, Affine transform) {
        List<MechanismSpec> mechanisms = new ArrayList<>(components.mechanisms().size());
        for (MechanismSpec mechanism : components.mechanisms()) {
            mechanisms.add(transform(mechanism, transform));
        }
        List<TrackSpec> tracks = new ArrayList<>(components.tracks().size());
        for (TrackSpec track : components.tracks()) {
            tracks.add(transform(track, transform));
        }
        List<GlyphSpec> glyphs = new ArrayList<>(components.glyphs().size());
        for (GlyphSpec glyph : components.glyphs()) {
            glyphs.add(transform(glyph, transform));
        }
        // I/O 模板不支持镜像；原对象直接沿用，位置、键位、配额与顺序都不变。
        List<InputSpec> inputs = transform.mirrored()
                ? components.inputs()
                : transformInputs(components.inputs(), transform);
        List<OutputSpec> outputs = transform.mirrored()
                ? components.outputs()
                : transformOutputs(components.outputs(), transform);
        return new Components(mechanisms, tracks, glyphs, inputs, outputs);
    }

    private static MechanismSpec transform(MechanismSpec mechanism, Affine transform) {
        GridPoint position = transform.point(mechanism.initialPosition());
        Direction direction = transform.direction(mechanism.initialDirection());
        // 指令带对象原样沿用：变换不改写任何指令、播放模式或开始周期。
        InstructionTape tape = mechanism.tape();
        int length = mechanism.initialLength();
        if (mechanism instanceof StationarySpec stationary) {
            // 镜像只反射基座并更新朝向，组合编码原样沿用；分支随基准朝向整体转动，不逐点镜像。
            return new StationarySpec(position, direction, length, stationary.combination(), tape);
        }
        if (mechanism instanceof PistonSpec) {
            return new PistonSpec(position, direction, length, tape);
        }
        throw new IllegalStateException(
                "unsupported mechanism type: " + mechanism.getClass().getName());
    }

    private static TrackSpec transform(TrackSpec track, Affine transform) {
        List<GridPoint> points = new ArrayList<>(track.points().size());
        for (GridPoint point : track.points()) {
            points.add(transform.point(point));
        }
        // 点序与闭环标志原样保留，正负向通行关系随之不变。
        return new TrackSpec(points, track.isLoop());
    }

    private static GlyphSpec transform(GlyphSpec glyph, Affine transform) {
        // 反射改变手性：朝向按线性部分映射，镜像标记取反；旋转保持标记不变。
        return new GlyphSpec(
                glyph.typeId(),
                transform.point(glyph.position()),
                transform.direction(glyph.direction()),
                glyph.mirrored() ^ transform.mirrored());
    }

    private static List<InputSpec> transformInputs(List<InputSpec> inputs, Affine transform) {
        List<InputSpec> result = new ArrayList<>(inputs.size());
        for (InputSpec input : inputs) {
            result.add(new InputSpec(input.stock(), transformPlacements(input.atoms(), transform)));
        }
        return result;
    }

    private static List<OutputSpec> transformOutputs(List<OutputSpec> outputs, Affine transform) {
        List<OutputSpec> result = new ArrayList<>(outputs.size());
        for (OutputSpec output : outputs) {
            result.add(new OutputSpec(transformPlacements(output.atoms(), transform)));
        }
        return result;
    }

    private static List<AtomPlacement> transformPlacements(
            List<AtomPlacement> atoms, Affine transform) {
        List<AtomPlacement> result = new ArrayList<>(atoms.size());
        for (AtomPlacement placement : atoms) {
            result.add(new AtomPlacement(
                    transform.point(placement.position()),
                    transform.bonds(placement.atom())));
        }
        return result;
    }

    /**
     * 世界坐标的等距变换：{@code (x, y) -> (xx*x + xy*y + tx, yx*x + yy*y + ty)}。
     *
     * <p>四个系数取 {@code -1/0/1}，行列式为 {@code -1} 时是反射。平移常量用
     * {@link BigInteger} 保存，因此镜像轴取 {@code 2 * axisX}、旋转中心回代时
     * 不会在构造期溢出。计算坐标时先走 long 精确运算，中间量溢出才退回
     * BigInteger 重算，最后只检查结果是否落在 long 范围内：镜像轴上的点、
     * 旋转中心点这类合法结果不会因中间值失败。</p>
     */
    private record Affine(int xx, int xy, int yx, int yy, BigInteger tx, BigInteger ty) {

        static Affine translation(long dx, long dy) {
            return new Affine(1, 0, 0, 1, BigInteger.valueOf(dx), BigInteger.valueOf(dy));
        }

        /** 水平镜像：绕 {@code x = axisX} 左右翻转。 */
        static Affine mirrorX(long axisX) {
            return new Affine(-1, 0, 0, 1,
                    BigInteger.valueOf(axisX).shiftLeft(1), BigInteger.ZERO);
        }

        /** 垂直镜像：绕 {@code y = axisY} 上下翻转。 */
        static Affine mirrorY(long axisY) {
            return new Affine(1, 0, 0, -1,
                    BigInteger.ZERO, BigInteger.valueOf(axisY).shiftLeft(1));
        }

        /** 绕 {@code pivot} 顺时针旋转 {@code quarterTurns} 个 90 度。 */
        static Affine rotation(GridPoint pivot, int quarterTurns) {
            int xx = 1;
            int xy = 0;
            int yx = 0;
            int yy = 1;
            for (int turn = 0; turn < (quarterTurns & 3); turn++) {
                // 顺时针 90 度：x' = -y，y' = x；与 Atom.rotateBonds 的移位方向一致。
                int nextXx = -yx;
                int nextXy = -yy;
                int nextYx = xx;
                int nextYy = xy;
                xx = nextXx;
                xy = nextXy;
                yx = nextYx;
                yy = nextYy;
            }
            // 回代常量同样用 BigInteger 精确保存，避免 2 * pivot 在 long 边界溢出。
            BigInteger px = BigInteger.valueOf(pivot.x());
            BigInteger py = BigInteger.valueOf(pivot.y());
            BigInteger tx = px.subtract(
                    px.multiply(BigInteger.valueOf(xx)).add(py.multiply(BigInteger.valueOf(xy))));
            BigInteger ty = py.subtract(
                    px.multiply(BigInteger.valueOf(yx)).add(py.multiply(BigInteger.valueOf(yy))));
            return new Affine(xx, xy, yx, yy, tx, ty);
        }

        boolean mirrored() {
            return xx * yy - xy * yx < 0;
        }

        GridPoint point(GridPoint point) {
            return new GridPoint(
                    coordinate(xx, point.x(), xy, point.y(), tx),
                    coordinate(yx, point.x(), yy, point.y(), ty));
        }

        /**
         * 计算一个坐标轴上的最终值，仅以结果判定越界。
         *
         * <p>快路径用 long 精确运算；任何中间量溢出都退回 BigInteger 重算，
         * 最后用 {@link BigInteger#longValueExact()} 检查结果是否落在 long 范围内。</p>
         */
        private static long coordinate(
                int xFactor, long x, int yFactor, long y, BigInteger offset) {
            try {
                return Math.addExact(
                        Math.addExact(
                                Math.multiplyExact(x, xFactor),
                                Math.multiplyExact(y, yFactor)),
                        offset.longValueExact());
            } catch (ArithmeticException overflow) {
                return BigInteger.valueOf(x).multiply(BigInteger.valueOf(xFactor))
                        .add(BigInteger.valueOf(y).multiply(BigInteger.valueOf(yFactor)))
                        .add(offset)
                        .longValueExact();
            }
        }

        /** 只应用线性部分，供方位这类方向向量使用。 */
        GridPoint vector(GridPoint vector) {
            return new GridPoint(linearX(vector), linearY(vector));
        }

        Direction direction(Direction direction) {
            GridPoint image = vector(new GridPoint(direction.deltaX(), direction.deltaY()));
            for (Direction candidate : Direction.values()) {
                if (candidate.deltaX() == image.x() && candidate.deltaY() == image.y()) {
                    return candidate;
                }
            }
            throw new IllegalStateException(
                    "transformed direction is not a unit direction: " + image);
        }

        /**
         * 变换原子键位。
         *
         * <p>键位按方位存放，因此只需把每个非零键搬到线性部分映射后的方位；
         * 置换保证不会有两个键落到同一方位。无键原子原样返回，避免多余分配。</p>
         */
        Atom bonds(Atom atom) {
            byte[] types = atom.bondTypes();
            boolean hasBond = false;
            for (byte bond : types) {
                if (bond != 0) {
                    hasBond = true;
                    break;
                }
            }
            if (!hasBond) {
                return atom;
            }
            Atom result = atom.withoutBonds();
            for (Direction from : Direction.values()) {
                byte bond = types[from.ordinal()];
                if (bond != 0) {
                    result = result.withBond(direction(from), bond);
                }
            }
            return result;
        }

        private long linearX(GridPoint point) {
            return Math.addExact(
                    Math.multiplyExact(point.x(), xx), Math.multiplyExact(point.y(), xy));
        }

        private long linearY(GridPoint point) {
            return Math.addExact(
                    Math.multiplyExact(point.x(), yx), Math.multiplyExact(point.y(), yy));
        }
    }
}
