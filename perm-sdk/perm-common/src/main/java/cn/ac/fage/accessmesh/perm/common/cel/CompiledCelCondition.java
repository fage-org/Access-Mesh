package cn.ac.fage.accessmesh.perm.common.cel;

import java.util.Set;

/**
 * 编译通过的 CEL 条件。
 *
 * @param normalizedExpression 规范化文本（与原表达式语义等价的规范形态；持久化与下发都用它）
 * @param hash                规范化文本 UTF-8 的 SHA-256（64 位小写十六进制）
 * @param gatewayEvaluable    是否只引用 {@code request.*}：为 true 时网关本地即可求值
 * @param referencedVariables 表达式引用的变量全名集合（不可变）
 */
public record CompiledCelCondition(
    String normalizedExpression,
    String hash,
    boolean gatewayEvaluable,
    Set<String> referencedVariables) {

    public CompiledCelCondition {
        referencedVariables = Set.copyOf(referencedVariables);
    }
}
