package io.dev.aae.tools;

import io.dev.aae.GridPoint;
import io.dev.aae.InputSpec;
import io.dev.aae.OutputSpec;
import io.dev.aae.glyph.GlyphSpec;
import io.dev.aae.mech.MechanismSpec;
import io.dev.aae.track.TrackSpec;

import java.util.List;

/**
 * 组件批量变换工具集：对任意选中的一批计划组件做整体平移、旋转与镜像。
 *
 * <p>各方法都是无状态静态入口，返回新的 {@link Components} 快照，不修改入参；
 * 当前只声明接口，具体几何变换尚未实现。</p>
 */
public final class ComponentTransforms {

    private ComponentTransforms() {
        throw new AssertionError("no instances");
    }

    /**
     * 任意选中的一批计划组件。
     *
     * <p>与完整计划解耦，因此可以只变换机构、只变换轨道，或只变换部分 I/O 与符文。
     * 各列表按原计划声明顺序保存，未选中的组件不出现在这里。</p>
     */
    public record Components(
            List<MechanismSpec> mechanisms,
            List<TrackSpec> tracks,
            List<InputSpec> inputs,
            List<OutputSpec> outputs,
            List<GlyphSpec> glyphs) {

        public Components {
            mechanisms = List.copyOf(mechanisms);
            tracks = List.copyOf(tracks);
            inputs = List.copyOf(inputs);
            outputs = List.copyOf(outputs);
            glyphs = List.copyOf(glyphs);
        }

        /** 不含任何组件的空批次。 */
        public static Components empty() {
            return new Components(List.of(), List.of(), List.of(), List.of(), List.of());
        }
    }

    /**
     * 按网格偏移批量平移。
     *
     * @param components 待变换的组件批次
     * @param deltaX     x 方向偏移，正方向向东
     * @param deltaY     y 方向偏移，正方向向南
     * @return 平移后的组件批次
     */
    public static Components translate(Components components, long deltaX, long deltaY) {
        throw new UnsupportedOperationException("translate is not implemented yet");
    }

    /**
     * 绕指定格点按顺时针 90° 的倍数批量旋转。
     *
     * @param components            待变换的组件批次
     * @param pivot                 旋转中心格点
     * @param clockwiseQuarterTurns 顺时针 90° 的次数
     * @return 旋转后的组件批次
     */
    public static Components rotate(
            Components components, GridPoint pivot, int clockwiseQuarterTurns) {
        throw new UnsupportedOperationException("rotate is not implemented yet");
    }

    /**
     * 关于竖直轴 {@code x = axisX} 批量左右镜像（水平翻转）。
     *
     * <p>轴上的格点保持不动；原子键与朝向按镜像轴重新映射。</p>
     *
     * @param components 待变换的组件批次
     * @param axisX      竖轴所在的 x 坐标
     * @return 镜像后的组件批次
     */
    public static Components mirrorAboutVerticalAxis(Components components, long axisX) {
        throw new UnsupportedOperationException(
                "mirrorAboutVerticalAxis is not implemented yet");
    }

    /**
     * 关于水平轴 {@code y = axisY} 批量上下翻转（垂直镜像）。
     *
     * <p>轴上的格点保持不动；原子键与朝向按翻转轴重新映射。</p>
     *
     * @param components 待变换的组件批次
     * @param axisY      横轴所在的 y 坐标
     * @return 翻转后的组件批次
     */
    public static Components flipAboutHorizontalAxis(Components components, long axisY) {
        throw new UnsupportedOperationException(
                "flipAboutHorizontalAxis is not implemented yet");
    }
}
