package cn.ac.fage.accessmesh.access.engine.kernel;

/**
 * 仅类型级资源引用：判定只消费类型级授权（scope_all 行），不定位任何实例。
 * <p>
 * 一个判定目标的全部子句都是 {@code TypeOnly} 时即类型级目标；不得与实例引用混用
 * （混用属编程错误，由 {@code DecisionTarget} 构造期拒绝）。
 * </p>
 */
public record TypeOnly() implements ResourceRef {

    public static final TypeOnly INSTANCE = new TypeOnly();
}
