package io.dev.aae.glyph;

import io.dev.aae.Direction;
import io.dev.aae.GridPoint;
import io.dev.aae.mech.MechanismSpec;

import java.util.Objects;

/**
 * 计划里一个静态、带方向的符文实例声明。
 * 实例按计划 glyphs() 列表的声明下标定位，不保存实例 ID。
 *
 * <p>与可移动的 {@link MechanismSpec} 分离：符文在计划构造时固定位置和朝向，运行期不再
 * 移动。占位用朝东状态下的方格局部坐标表达，{@code (0,0)} 是锚点，此时正 x 向东、正 y 向南。
 * 实例朝向决定绕锚点的旋转，旋转后正 x 沿实例朝向，正 y 沿其右侧；
 * 局部坐标到世界坐标的换算与 {@link Direction#localToWorld(GridPoint, GridPoint)}
 * 完全一致，由 {@link #worldPoint(GridPoint)} 完成。</p>
 *
 * <p>{@code mirrored} 表示占位在实例自身坐标系里左右翻转：局部 {@code (x, y)} 先变成
 * {@code (x, -y)} 再按朝向转换。它让非对称占位也能被整体镜像，而不是只旋转。</p>
 *
 * @param typeId   {@code namespace:name} 形式的类型标识
 * @param position 锚点格点
 * @param direction 朝向；决定局部坐标到世界坐标的换算
 * @param mirrored 是否在实例自身坐标系里左右翻转占位
 */
public record GlyphSpec(String typeId, GridPoint position, Direction direction, boolean mirrored) {

    public GlyphSpec {
        Objects.requireNonNull(typeId, "typeId");
        int separator = typeId.indexOf(':');
        if (separator <= 0
                || separator == typeId.length() - 1
                || typeId.indexOf(':', separator + 1) >= 0) {
            throw new IllegalArgumentException(
                    "glyph type id must use the namespace:name form: " + typeId);
        }
        Objects.requireNonNull(position, "position");
        Objects.requireNonNull(direction, "direction");
    }

    /** 不翻转占位的实例声明。 */
    public GlyphSpec(String typeId, GridPoint position, Direction direction) {
        this(typeId, position, direction, false);
    }

    /** 默认朝东，直接使用定义中的局部形状。 */
    public GlyphSpec(String typeId, GridPoint position) {
        this(typeId, position, Direction.EAST);
    }

    /**
     * 把占位局部坐标换算成相对锚点的世界坐标偏移。
     *
     * @param direction   换算使用的朝向
     * @param localOffset 占位局部偏移，按朝东状态定义：正 x 向东、正 y 向南
     */
    public static GridPoint worldOffset(Direction direction, GridPoint localOffset) {
        return worldOffset(direction, localOffset, false);
    }

    /**
     * 把占位局部坐标换算成相对锚点的世界坐标偏移，可选择先在实例坐标系里左右翻转。
     *
     * <p>翻转与朝向旋转在 {@link Direction} 里一次算完，不额外产出一个取反的中间格点；
     * 因此占位局部 {@code y} 取 {@link Long#MIN_VALUE} 时只有最终世界坐标真的越界才报错。</p>
     *
     * @param direction   换算使用的朝向
     * @param localOffset 占位局部偏移，按朝东状态定义
     * @param mirrored    是否先做 {@code (x, y) -> (x, -y)} 的左右翻转
     */
    public static GridPoint worldOffset(
            Direction direction, GridPoint localOffset, boolean mirrored) {
        Objects.requireNonNull(direction, "direction");
        Objects.requireNonNull(localOffset, "localOffset");
        return direction.localOffsetToWorld(localOffset, mirrored);
    }

    /**
     * 把局部坐标换算成世界坐标偏移。
     *
     * <p>委托 {@link Direction#localOffsetToWorld(GridPoint)}：
     * 朝东时不旋转，其他朝向绕锚点旋转。整套换算只有那一份实现。</p>
     */
    public static GridPoint fromLocal(Direction direction, GridPoint localOffset) {
        return worldOffset(direction, localOffset);
    }

    /** 与 {@link #fromLocal(Direction, GridPoint)} 相同，额外支持局部镜像的实例声明。 */
    public static GridPoint fromLocal(
            Direction direction, GridPoint localOffset, boolean mirrored) {
        return worldOffset(direction, localOffset, mirrored);
    }

    /**
     * 把世界坐标偏移换算回局部坐标；{@link #fromLocal} 的逆变换。
     */
    public static GridPoint toLocal(Direction direction, GridPoint worldOffset) {
        return toLocal(direction, worldOffset, false);
    }

    /**
     * 把世界坐标偏移换算回局部坐标；{@link #fromLocal(Direction, GridPoint, boolean)} 的逆变换。
     *
     * <p>镜像后的映射是反射、与自身互逆，所以同一份融合算式的正向实现就是它的逆，
     * 不必再对局部 {@code y} 单独取反。</p>
     */
    public static GridPoint toLocal(
            Direction direction, GridPoint worldOffset, boolean mirrored) {
        Objects.requireNonNull(direction, "direction");
        Objects.requireNonNull(worldOffset, "worldOffset");
        return mirrored
                ? direction.localOffsetToWorld(worldOffset, true)
                : direction.worldOffsetToLocal(worldOffset);
    }

    /**
     * 把占位局部坐标按朝向换算成相对锚点的世界坐标偏移。
     *
     * <p>只依赖朝向与本声明的镜像标记，与 {@link #position} 无关；需要绝对格点时用
     * {@link #worldPoint(GridPoint)}。</p>
     */
    public GridPoint worldOffset(GridPoint localOffset) {
        return worldOffset(direction, localOffset, mirrored);
    }

    /** 本声明朝向下的局部坐标换算后的世界格点。 */
    public GridPoint worldPoint(GridPoint localOffset) {
        Objects.requireNonNull(localOffset, "localOffset");
        return direction.localToWorld(position, localOffset, mirrored);
    }

    /**
     * {@link #worldPoint(GridPoint)} 的逆变换：把世界格点换算回占位局部格点。
     *
     * <p>换算直接在“世界坐标与锚点”之间做带符号减法，锚点靠近 {@link Long} 边界时
     * 只有最终局部坐标越界才抛出算术异常。</p>
     */
    public GridPoint localPoint(GridPoint worldPoint) {
        Objects.requireNonNull(worldPoint, "worldPoint");
        return direction.worldToLocal(position, worldPoint, mirrored);
    }

    @Override
    public String toString() {
        return "GlyphSpec[" + typeId + " at " + position + " facing " + direction
                + (mirrored ? " mirrored" : "") + "]";
    }
}
