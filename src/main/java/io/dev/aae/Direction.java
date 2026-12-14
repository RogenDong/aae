package io.dev.aae;

import java.util.Objects;

/**
 * 四个基本方位，按顺时针顺序排列。
 *
 * <p>坐标约定为正 x 轴指向东、正 y 轴指向南，因此 NORTH 的 y 增量为 -1，
 * SOUTH 的 y 增量为 +1。</p>
 *
 * <p>本类同时是“局部坐标 ↔ 世界坐标”换算的唯一入口：局部形状按朝东状态定义，
 * 此时正 x 向东、正 y 向南；旋转后正 x 沿本方位，正 y 沿本方位的右侧。
 * {@link GridPoint#translate(Direction)} 负责带方位的基本平移，
 * {@link #localOffsetToWorld(GridPoint)} 与 {@link #worldOffsetToLocal(GridPoint)}
 * 负责局部坐标系下的偏移换算。</p>
 */
public enum Direction {
    NORTH(0, -1),
    EAST(1, 0),
    SOUTH(0, 1),
    WEST(-1, 0);

    private static final Direction[] VALUES = values();

    /** 偏移换算的零锚点：偏移版方法等价于把锚点放在原点。 */
    private static final GridPoint ORIGIN = new GridPoint(0, 0);

    private final long deltaX;
    private final long deltaY;

    Direction(long deltaX, long deltaY) {
        this.deltaX = deltaX;
        this.deltaY = deltaY;
    }

    public long deltaX() {
        return deltaX;
    }

    /** 返回面向该方位时的 y 增量；正 y 指向南。 */
    public long deltaY() {
        return deltaY;
    }

    public Direction turnLeft() {
        return VALUES[(ordinal() + 3) & 3];
    }

    public Direction turnRight() {
        return VALUES[(ordinal() + 1) & 3];
    }

    public Direction opposite() {
        return VALUES[(ordinal() + 2) & 3];
    }

    /**
     * 把局部偏移换算成相对锚点的世界偏移。
     *
     * <p>朝东时保持局部偏移不变，朝南、朝西、朝北分别顺时针旋转 90°、180°、270°。
     * 这是本项目唯一的“局部 → 世界”换算实现，
     * {@link #localToWorld(GridPoint, GridPoint)} 与 {@code GlyphSpec.worldPoint(GridPoint)}
     * 都委托到 {@link #combine(GridPoint, long, long)}，不要再在别处重写这套 switch。</p>
     *
     * @param localOffset 占位局部偏移，{@code (0,0)} 是锚点
     * @return 相对锚点的世界偏移
     */
    public GridPoint localOffsetToWorld(GridPoint localOffset) {
        Objects.requireNonNull(localOffset, "localOffset");
        return combine(ORIGIN, localOffset.x(), localOffset.y());
    }

    /**
     * 把相对锚点的世界偏移换算回局部偏移；{@link #localOffsetToWorld(GridPoint)} 的逆变换。
     *
     * <p>朝南与朝北互为逆旋转，朝东与朝西各自为自身的逆。
     * 选择逆旋转后复用正向映射表。</p>
     *
     * @param worldOffset 相对锚点的世界偏移
     * @return 占位局部偏移
     */
    public GridPoint worldOffsetToLocal(GridPoint worldOffset) {
        Objects.requireNonNull(worldOffset, "worldOffset");
        Direction inverseRotation = switch (this) {
            case EAST, WEST -> this;
            case SOUTH -> NORTH;
            case NORTH -> SOUTH;
        };
        return inverseRotation.localOffsetToWorld(worldOffset);
    }

    /**
     * 把局部偏移换算成相对锚点的世界偏移，可先在实例坐标系里做 {@code (x, y) -> (x, -y)} 的左右翻转。
     *
     * <p>镜像后的映射是反射，反射与自身互逆，因此同一个方法也能把世界偏移换算回局部偏移：
     * 正反两个方向都不必先算出一个取反的中间格点。取反与锚点相加仍合并在同一个
     * {@code Math.*Exact} 调用里，所以只有最终坐标真的越界时才抛出算术异常。</p>
     *
     * @param localOffset 待换算的局部偏移，{@code (0,0)} 是锚点
     * @param mirrored    是否先做左右翻转
     * @return 相对锚点的世界偏移
     */
    public GridPoint localOffsetToWorld(GridPoint localOffset, boolean mirrored) {
        Objects.requireNonNull(localOffset, "localOffset");
        return combine(ORIGIN, localOffset.x(), localOffset.y(), mirrored);
    }

    /**
     * 把局部偏移按本方位旋转后加到世界锚点上，可先做实例坐标系的左右翻转。
     *
     * @param origin      世界锚点
     * @param localOffset 占位局部偏移
     * @param mirrored    是否先做左右翻转
     * @return 占位世界格点
     */
    public GridPoint localToWorld(GridPoint origin, GridPoint localOffset, boolean mirrored) {
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(localOffset, "localOffset");
        return combine(origin, localOffset.x(), localOffset.y(), mirrored);
    }

    /**
     * 把世界格点换算回局部格点；{@link #localToWorld(GridPoint, GridPoint)} 的逆变换。
     *
     * <p>这里不先算“世界 − 锚点”的偏移再旋转：锚点靠近 {@link Long} 边界时，中间偏移可能溢出，
     * 而最终局部坐标完全可表示。逆映射的每个轴都是“世界 − 锚点”或“锚点 − 世界”之一，
     * 直接按符号选择减法顺序，范围检查就只落在最终局部坐标上。</p>
     *
     * @param origin     世界锚点
     * @param worldPoint 占位世界格点
     * @return 占位局部格点
     */
    public GridPoint worldToLocal(GridPoint origin, GridPoint worldPoint) {
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(worldPoint, "worldPoint");
        return uncombine(origin, worldPoint.x(), worldPoint.y(), false);
    }

    /**
     * 把世界格点换算回局部格点，可先做实例坐标系的左右翻转；
     * {@link #localToWorld(GridPoint, GridPoint, boolean)} 的逆变换。
     *
     * <p>与 {@link #worldToLocal(GridPoint, GridPoint)} 一样直接按逆映射的符号做减法，
     * 因此只有最终局部坐标真的越界时才抛出算术异常。</p>
     *
     * @param origin     世界锚点
     * @param worldPoint 占位世界格点
     * @param mirrored   正向换算是否先做了左右翻转
     * @return 占位局部格点
     */
    public GridPoint worldToLocal(GridPoint origin, GridPoint worldPoint, boolean mirrored) {
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(worldPoint, "worldPoint");
        return uncombine(origin, worldPoint.x(), worldPoint.y(), mirrored);
    }

    /**
     * 将朝东状态下定义的局部偏移按本方位旋转，再加到世界锚点上。
     *
     * <p>锚点与偏移在同一个算式里加减，而不先算出一个取反后的偏移再相加。以
     * {@code WEST} 为例，{@code origin.x} 与 {@code localOffset.x} 都取
     * {@link Long#MIN_VALUE} 时结果应为 0：这里的 {@code origin.x - localOffset.x} 成立，
     * 而先对偏移取反会溢出。它与 {@link GridPoint#translate(Direction, long)} 保持同一约定。</p>
     */
    public GridPoint localToWorld(GridPoint origin, GridPoint localOffset) {
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(localOffset, "localOffset");
        return combine(origin, localOffset.x(), localOffset.y());
    }

    /**
     * 唯一的映射表：把局部 {@code (localX, localY)} 按本方位加到锚点 {@code origin} 上。
     *
     * <p>四个方位的局部基都是带符号的坐标置换，所以每个世界轴都只是取局部某一轴并可能取反；
     * 取反与相加在同一个 {@code Math.*Exact} 调用里完成，避免中间结果溢出。</p>
     */
    private GridPoint combine(GridPoint origin, long localX, long localY) {
        return switch (this) {
            // 世界偏移 = (x_local, y_local)
            case EAST -> new GridPoint(
                    Math.addExact(origin.x(), localX),
                    Math.addExact(origin.y(), localY));
            // 世界偏移 = (-y_local, x_local)
            case SOUTH -> new GridPoint(
                    Math.subtractExact(origin.x(), localY),
                    Math.addExact(origin.y(), localX));
            // 世界偏移 = (-x_local, -y_local)
            case WEST -> new GridPoint(
                    Math.subtractExact(origin.x(), localX),
                    Math.subtractExact(origin.y(), localY));
            // 世界偏移 = (y_local, -x_local)
            case NORTH -> new GridPoint(
                    Math.addExact(origin.x(), localY),
                    Math.subtractExact(origin.y(), localX));
        };
    }

    /**
     * 映射表同上，但先把 {@code localY} 取反，即整体是 {@code rot_本方位 ∘ 左右翻转}。
     *
     * <p>不能先算出 {@code (x, -y)} 再交给 {@link #combine(GridPoint, long, long)}：
     * 那样 {@code localY} 为 {@link Long#MIN_VALUE} 时中间量会溢出，即使最终世界坐标完全可表示。
     * 这里把符号直接写进每个 {@code Math.*Exact} 调用，只对最终结果做范围检查。
     * 该映射是反射，所以它同时充当自己的逆变换。</p>
     */
    private GridPoint combine(GridPoint origin, long localX, long localY, boolean mirrored) {
        if (!mirrored) {
            return combine(origin, localX, localY);
        }
        return switch (this) {
            // 世界偏移 = (x_local, -y_local)
            case EAST -> new GridPoint(
                    Math.addExact(origin.x(), localX),
                    Math.subtractExact(origin.y(), localY));
            // 世界偏移 = (y_local, x_local)
            case SOUTH -> new GridPoint(
                    Math.addExact(origin.x(), localY),
                    Math.addExact(origin.y(), localX));
            // 世界偏移 = (-x_local, y_local)
            case WEST -> new GridPoint(
                    Math.subtractExact(origin.x(), localX),
                    Math.addExact(origin.y(), localY));
            // 世界偏移 = (-y_local, -x_local)
            case NORTH -> new GridPoint(
                    Math.subtractExact(origin.x(), localY),
                    Math.subtractExact(origin.y(), localX));
        };
    }

    /**
     * {@link #combine(GridPoint, long, long)} 与 {@link #combine(GridPoint, long, long, boolean)} 的逆映射。
     *
     * <p>逆映射限制在四分之一转与左右翻转之内，所以每个局部轴都是世界某一轴的“世界 − 锚点”
     * 或“锚点 − 世界”。这里直接把符号写进减法顺序，不产出世界偏移中间量：
     * 只要最终局部坐标可表示就能算出，锚点靠近 {@link Long} 边界也不会误报。</p>
     */
    private GridPoint uncombine(GridPoint origin, long worldX, long worldY, boolean mirrored) {
        if (!mirrored) {
            return switch (this) {
                // 局部 = (x_world - x_anchor, y_world - y_anchor)
                case EAST -> new GridPoint(
                        Math.subtractExact(worldX, origin.x()),
                        Math.subtractExact(worldY, origin.y()));
                // 局部 = (y_world - y_anchor, x_anchor - x_world)
                case SOUTH -> new GridPoint(
                        Math.subtractExact(worldY, origin.y()),
                        Math.subtractExact(origin.x(), worldX));
                // 局部 = (x_anchor - x_world, y_anchor - y_world)
                case WEST -> new GridPoint(
                        Math.subtractExact(origin.x(), worldX),
                        Math.subtractExact(origin.y(), worldY));
                // 局部 = (y_anchor - y_world, x_world - x_anchor)
                case NORTH -> new GridPoint(
                        Math.subtractExact(origin.y(), worldY),
                        Math.subtractExact(worldX, origin.x()));
            };
        }
        return switch (this) {
            // 世界 = (x_anchor + x_local, y_anchor - y_local)
            case EAST -> new GridPoint(
                    Math.subtractExact(worldX, origin.x()),
                    Math.subtractExact(origin.y(), worldY));
            // 世界 = (x_anchor + y_local, y_anchor + x_local)
            case SOUTH -> new GridPoint(
                    Math.subtractExact(worldY, origin.y()),
                    Math.subtractExact(worldX, origin.x()));
            // 世界 = (x_anchor - x_local, y_anchor + y_local)
            case WEST -> new GridPoint(
                    Math.subtractExact(origin.x(), worldX),
                    Math.subtractExact(worldY, origin.y()));
            // 世界 = (x_anchor - y_local, y_anchor - x_local)
            case NORTH -> new GridPoint(
                    Math.subtractExact(origin.y(), worldY),
                    Math.subtractExact(origin.x(), worldX));
        };
    }

    static Direction fromOrdinal(int ordinal) {
        return VALUES[ordinal & 3];
    }
}
