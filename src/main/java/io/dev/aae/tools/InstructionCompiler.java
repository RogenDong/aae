package io.dev.aae.tools;

import io.dev.aae.mech.InstructionTape;

import java.util.List;

/**
 * 指令编译工具集：把来源程序编译成不可变的指令带。
 *
 * <p>单条与批量入口共用同一编译语义，来源按输入顺序对应输出。
 * 当前只声明接口，具体编译尚未实现。</p>
 */
public final class InstructionCompiler {

    private InstructionCompiler() {
        throw new AssertionError("no instances");
    }

    /**
     * 编译一条指令带。
     *
     * @param tape 指令符号串
     * @return 编译后的不可变指令带
     */
    public static InstructionTape compile(String tape) {
        throw new UnsupportedOperationException("compile is not implemented yet");
    }

    /**
     * 批量编译多条指令带。
     *
     * <p>输出与输入一一对应并保持声明顺序；批量入口不合并、不对齐起始周期。</p>
     *
     * @param tapes 指令带列表
     * @return 与输入等长、顺序一致的不可变指令带列表
     */
    public static List<InstructionTape> compileAll(List<String> tapes) {
        throw new UnsupportedOperationException("compileAll is not implemented yet");
    }
}
