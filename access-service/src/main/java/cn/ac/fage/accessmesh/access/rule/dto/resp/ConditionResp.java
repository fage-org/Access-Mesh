package cn.ac.fage.accessmesh.access.rule.dto.resp;

import java.time.LocalDateTime;

/**
 * 权限条件响应体
 * <p>
 * 返回权限条件（公共条件模板）的详细信息，包括编码、名称、表达式等。
 * </p>
 *
 * @param id               条件ID（内部主键，授权链路 conditionId 引用；管理端点定位一律用业务键 code）
 * @param tenantId         租户ID
 * @param code             条件编码，唯一标识
 * @param name             条件名称，用于显示
 * @param expression       CEL 条件表达式（规范化文本）
 * @param enabled          是否启用
 * @param gatewayEvaluable 是否仅引用 request.*（服务端静态分析自动判定）；true 时可下发 Gateway 本地重评
 * @param description      条件描述
 * @param createdAt        创建时间
 * @param updatedAt        更新时间
 */
public record ConditionResp(
    Long id,
    Long tenantId,
    String code,
    String name,
    String expression,
    Boolean enabled,
    Boolean gatewayEvaluable,
    String description,
    LocalDateTime createdAt,
    LocalDateTime updatedAt
) {}
