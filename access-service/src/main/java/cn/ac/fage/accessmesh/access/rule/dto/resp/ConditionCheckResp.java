package cn.ac.fage.accessmesh.access.rule.dto.resp;

/**
 * 条件表达式实时校验结果
 * <p>
 * 未通过时只给出 {@code reason}；通过时给出规范化文本与可下发属性（仅引用 request.* 才可下发）。
 * </p>
 *
 * @param valid                表达式是否通过校验
 * @param gatewayEvaluable     是否仅引用 request.*（通过时非空）
 * @param normalizedExpression 规范化文本（通过时非空；保存时落库的就是它）
 * @param reason               未通过原因（通过时为 null）
 */
public record ConditionCheckResp(
    boolean valid,
    Boolean gatewayEvaluable,
    String normalizedExpression,
    String reason
) {}
