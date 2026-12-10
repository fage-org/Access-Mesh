package cn.ac.fage.accessmesh.access.rule.dto.req;

/**
 * 权限条件列表请求（空请求体）。
 * <p>
 * 权限条件表只存公共条件模板；授权页内联条件随授权行返回（T-ACCESS-175），不再有「是否包含内联」开关。
 * </p>
 */
public record ConditionListReq() {}
