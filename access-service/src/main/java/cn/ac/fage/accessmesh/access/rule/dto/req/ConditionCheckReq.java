package cn.ac.fage.accessmesh.access.rule.dto.req;

/**
 * 条件表达式实时校验请求体（编辑器高级模式输入时调用，T-ACCESS-175）
 * <p>
 * 不做 Bean 校验：空输入按「未通过」返回（编辑器在输入过程中会反复调用）。
 * </p>
 *
 * @param expression 待校验的 CEL 表达式原文
 */
public record ConditionCheckReq(String expression) {}
