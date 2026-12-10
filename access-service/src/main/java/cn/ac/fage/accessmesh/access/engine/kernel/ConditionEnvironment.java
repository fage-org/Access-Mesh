package cn.ac.fage.accessmesh.access.engine.kernel;

import java.time.LocalDateTime;
import java.util.Map;

/**
 * 条件求值环境（CEL 变量绑定的输入，T-ACCESS-175）。
 * <p>
 * 三个维度各给出处：客户端地址与评估时刻来自可信调用上下文与运行态固定时刻（日期/时间变量按部署级
 * 条件时区换算）；{@code userId} 给出主体维度（Roles 视角为 null，不绑定 {@code subject.*}，
 * 类型码/外部标识/扩展属性由条件求值器按需读取）；{@code attributes} 是业务服务随检查请求给出的上下文，
 * 绑定到 {@code resource.attrs}。
 * </p>
 *
 * @param clientIp    可信客户端 IP，可空=无请求上下文
 * @param evaluatedAt 固定评估时刻（UTC）
 * @param attributes  业务上下文（受限 JSON 值），可空
 * @param userId      评估主体的内部用户 ID；Roles 视角为 null
 * @param resource    被访问资源
 */
public record ConditionEnvironment(String clientIp, LocalDateTime evaluatedAt, Map<String, Object> attributes,
                                   Long userId, ResourceContext resource) {
}
