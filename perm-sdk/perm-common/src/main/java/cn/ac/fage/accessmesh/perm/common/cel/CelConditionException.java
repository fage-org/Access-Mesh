package cn.ac.fage.accessmesh.perm.common.cel;

/** CEL 条件编译失败：表达式未通过校验，按 {@link Reason} 分类，消息为可直接回显给使用者的问题描述。 */
public class CelConditionException extends RuntimeException {

    /** 编译失败分类。 */
    public enum Reason {
        /** 表达式为空或全空白。 */
        BLANK,
        /** 表达式码点数超过上限。 */
        TOO_LONG,
        /** 语法错误、引用未声明的变量、类型不符或结果不是布尔。 */
        INVALID,
        /** 表达式 AST 节点数超过上限。 */
        TOO_COMPLEX,
        /** 规范化文本与原表达式结构不一致（按防御处理，拒绝该表达式）。 */
        NOT_NORMALIZABLE
    }

    private final Reason reason;

    public CelConditionException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public CelConditionException(Reason reason, String message, Throwable cause) {
        super(message, cause);
        this.reason = reason;
    }

    public Reason getReason() {
        return reason;
    }
}
