package cn.ac.fage.accessmesh.access.grant.dto.req;

import cn.ac.fage.accessmesh.perm.common.enums.ScopeMode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;

import java.util.List;

/**
 * 角色权限聚合变更请求。
 *
 * <p>creates、updates、removes 在同一事务中原子执行。条件绑定二选一（T-ACCESS-175）：
 * {@code conditionCode}（引用公共条件模板）或 {@code inlineCondition}（授权行自己的 CEL 表达式，
 * 随授权行同生共死），同记录同时出现拒绝。</p>
 *
 * <p>乐观并发控制（T-ACCESS-171）：请求携带授权页读取时的授权版本，服务端在 RESOURCE_ENTITY
 * 锁内按 {@code WHERE grant_version = expectedGrantVersion} 条件递增，不匹配即并发冲突。</p>
 *
 * @param domainCode          可选；非空仅校验域存在性，不按域过滤
 * @param roleTypeCode        目标角色的角色类型编码
 * @param roleExternalId      目标角色的外部标识
 * @param expectedGrantVersion 期望的授权版本：取自 role-resource-permission/list 响应的 grantVersion，
 *                            尚未发生过授权变更的角色传 0
 * @param plan                记录级授权计划
 */
public record ApplyGrantPlanReq(
    String domainCode,
    @NotBlank String roleTypeCode,
    @NotBlank String roleExternalId,
    @NotNull @PositiveOrZero Long expectedGrantVersion,
    @NotNull @Valid GrantPlan plan
) {

    /**
     * 授权页内联条件定义（T-ACCESS-175）：CEL 表达式直接存在授权行上。
     *
     * <p>内联条件 1:1 属于其授权记录：随 apply-grant-plan 同事务写入授权行，授权行删除/换绑时随行消亡，
     * 不落权限条件表、无需孤儿回收。可下发属性由服务端编译期静态分析得出，客户端不可指定。
     * 门禁随授权入口 ROLE:MANAGE 携带，不单独要求 CONDITION 写权限。</p>
     *
     * @param expression CEL 条件表达式（必填）：服务端编译、规范化后落库，未通过返回 20031
     */
    public record InlineConditionDef(
        @NotBlank String expression
    ) {}

    public record GrantPlan(
        List<@NotNull @Valid CreateItem> creates,
        List<@NotNull @Valid UpdateItem> updates,
        List<@NotNull @Positive Long> removes
    ) {
        public List<CreateItem> createItems() {
            return creates == null ? List.of() : creates;
        }

        public List<UpdateItem> updateItems() {
            return updates == null ? List.of() : updates;
        }

        public List<Long> removeIds() {
            return removes == null ? List.of() : removes;
        }
    }

    public record CreateItem(
        @NotNull @Valid GrantRecordKey key,
        @Positive Long parentPermissionId,
        List<@NotNull @Valid GrantRecordKey> children
    ) {
        public List<GrantRecordKey> childItems() {
            return children == null ? List.of() : children;
        }
    }

    public record GrantRecordKey(
        @NotBlank
        @Pattern(regexp = "^[A-Z][A-Z0-9_]*$", message = "资源类型编码必须以大写字母开头，仅含大写字母/数字/下划线")
        String resourceTypeCode,
        String resourceCode,
        String codeType,
        @NotBlank
        @Pattern(regexp = "^[A-Z][A-Z0-9_]*$", message = "操作编码必须以大写字母开头，仅含大写字母/数字/下划线")
        String operationCode,
        @NotNull ScopeMode scopeMode,
        String conditionCode,
        @Valid InlineConditionDef inlineCondition,
        Boolean canGrant
    ) {}

    public record UpdateItem(
        @NotNull @Positive Long id,
        Boolean canGrant,
        String conditionCode,
        @Valid InlineConditionDef inlineCondition
    ) {}
}
