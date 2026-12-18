package io.dev.aae.tools;

import io.dev.aae.Direction;
import io.dev.aae.GridPoint;
import io.dev.aae.mech.MechanismSpec;

import java.util.Objects;

/**
 * 单条指令带的作者草稿：编译器的唯一源码与回程推演输入。
 *
 * <p>草稿只保存编写期信息，不创建运行期机构或指令带。{@code rawTape} 原样保留作者源码，
 * 由 {@link InstructionCompiler} 负责解析并报告源码错误；{@code isPiston} 决定 {@code C} 宏
 * 是否推演伸缩，{@code length} 为初始臂长。</p>
 *
 * @param position 初始基座坐标
 * @param direction 初始朝向
 * @param length 初始臂长，范围为 {@link MechanismSpec#MIN_LENGTH}..{@link MechanismSpec#MAX_LENGTH}
 * @param isPiston 是否为活塞臂
 * @param rawTape 原始作者源码，可含宏、空白与尚未校验的符号
 */
public record MechanismDraft(
        GridPoint position,
        Direction direction,
        int length,
        boolean isPiston,
        String rawTape) {

    public MechanismDraft {
        position = Objects.requireNonNull(position, "position");
        direction = Objects.requireNonNull(direction, "direction");
        rawTape = Objects.requireNonNull(rawTape, "rawTape");
        if (length < MechanismSpec.MIN_LENGTH || length > MechanismSpec.MAX_LENGTH) {
            throw new IllegalArgumentException("length must be in [" + MechanismSpec.MIN_LENGTH
                    + ", " + (MechanismSpec.MAX_LENGTH + 1) + ")");
        }
    }
}
