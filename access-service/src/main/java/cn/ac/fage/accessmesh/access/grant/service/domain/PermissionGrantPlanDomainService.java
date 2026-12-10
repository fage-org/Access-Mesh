package cn.ac.fage.accessmesh.access.grant.service.domain;

import cn.ac.fage.accessmesh.access.grant.dto.req.ApplyGrantPlanReq;
import cn.ac.fage.accessmesh.access.grant.entity.RoleResourcePermission;
import cn.ac.fage.accessmesh.access.rule.entity.PermissionCondition;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 聚合授权计划的唯一预检与执行入口。
 * <p>主体参数（{@code subjectId}）为权限域投影主体（{@code abstract_user.id}），
 * T-ORG-001 统一后操作者 ID 即主体 ID（{@code abstract_user.id}），无运行时转换层。</p>
 * <p>预览（preview-grant-plan）与保存（apply-grant-plan）共用同一份校验（{@link #prepare}，无数据库写入）：
 * 禁止另写宽松预览算法。内联条件是授权行自己的 CEL 表达式（T-ACCESS-175），随计划行一起构建，
 * 预览与保存看到的是同一份行；保存入口 {@link #prevalidate} 只是 {@link #prepare} 的执行形态。</p>
 */
public interface PermissionGrantPlanDomainService {

    /**
     * 预检授权计划（含 canGrant 委托验证）——保存专用入口，与 {@link #prepare} 同源校验。
     *
     * @param tenantId   租户ID
     * @param subjectId  权限域投影主体ID（abstract_user.id）
     * @param roleId     目标角色ID
     * @param domainCode 业务域编码，可选
     * @param plan       授权计划
     * @return 预检通过的计划
     */
    PreparedGrantPlan prevalidate(Long tenantId, Long subjectId, Long roleId, String domainCode,
                                  ApplyGrantPlanReq.GrantPlan plan);

    /**
     * 纯计划准备：形状/存在性/不变量/委托校验并构建计划行，不写任何数据。
     * <p>预览入口在只读事务内调用本方法；保存入口经 {@link #prevalidate} 取同一结果。</p>
     */
    PlannedGrantPlan prepare(Long tenantId, Long subjectId, Long roleId, String domainCode,
                             ApplyGrantPlanReq.GrantPlan plan);

    void apply(PreparedGrantPlan preparedPlan);

    /**
     * 系统侧种子直写通道（T-PERM-062 下沉；bootstrap 固定图与类型授权根共用）。
     * <p>
     * 「在委托不变量之外建立引导」的专用入口：跳过 prevalidate/verifyDelegation
     * （无操作者、无委托校验），但保留 {@code validateSingleManualGrants} 与
     * {@code validateGrantAttributes} 两条领域校验，并复用 {@link #apply} 落库管线。
     * 幂等 insert-if-absent：与既有有效行同身份键（资源/范围+操作+父权限+来源）的
     * 种子行跳过不写、不覆盖（种子重放时该行已存在，直插会撞 uk_role_resource_permission
     * 误报 20033）。
     * 仅限种子类写入调用方（bootstrap / 类型生命周期钩子）；通用授权链禁止经本入口
     * 绕过委托校验（architecture §14.1/§14.2，种子类写入措辞随 T-PERM-062 扩为
     * 「bootstrap / 类型首授」）。种子行实际落库时同事务递增接收角色的授权版本
     * （T-ACCESS-171），全部跳过时不递增。
     * </p>
     *
     * @param tenantId 租户ID
     * @param roleId   种子接收角色ID
     * @param grants   种子行（grant_source 由调用方携带：bootstrap=BOOTSTRAP_SEED / 类型首授=AUTHORITY_ROOT）
     */
    void seedGrants(Long tenantId, Long roleId, List<RoleResourcePermission> grants);

    /**
     * SUB_PERM 策略唯一公开解析入口（契约 §11.5）：读接口（sub-perm-allowed-types）
     * 直接序列化策略结果，写链路 prevalidate 复用同一解析器——读写同源，
     * 禁止在 AppService/Controller 另行编写 SUB_PERM 判断。
     *
     * @param tenantId               租户ID
     * @param parentResourceTypeCode 父资源类型编码
     * @return 不可变策略对象
     * @throws cn.ac.fage.accessmesh.common.exception.BizException 资源类型不存在（20007）
     */
    SubPermissionPolicy resolveSubPermissionPolicy(Long tenantId, String parentResourceTypeCode);

    /** SUB_PERM 不可变策略对象（mode/reason/允许集，T-ACCESS-169 取消通配 ALLOW_ALL） */
    record SubPermissionPolicy(Mode mode, String reason, List<String> allowedTypeCodes) {

        public enum Mode { ALLOW_LIST, ALLOW_NONE }

        public boolean allows(String childTypeCode) {
            if (mode != Mode.ALLOW_LIST || childTypeCode == null) return false;
            return allowedTypeCodes.stream()
                .anyMatch(allowed -> allowed.equalsIgnoreCase(childTypeCode));
        }
    }

    record PreparedCreate(
        RoleResourcePermission permission,
        List<RoleResourcePermission> children
    ) {}

    /** 可执行计划：内联条件已在 creates/updates 行上（规范化表达式 + 哈希 + 可下发位）。 */
    record PreparedGrantPlan(
        Long tenantId,
        Long roleId,
        List<PreparedCreate> creates,
        List<RoleResourcePermission> updates,
        List<Long> removes,
        Set<PermissionGrantDomainService.GrantCheckKey> delegationKeys
    ) {}

    /**
     * 纯准备结果：与 {@link PreparedGrantPlan} 同源校验产物 + 预览渲染所需的定位信息。
     *
     * @param createItemRefs 与 creates 同长：请求条目引用（如 creates[0]），预览来源定位用
     * @param resolvedConditions 本计划解析到的公共条件（引用轨 + 被更新行的现绑定），预览 EXISTING 渲染用
     */
    record PlannedGrantPlan(
        Long tenantId,
        Long roleId,
        List<PreparedCreate> creates,
        List<String> createItemRefs,
        List<RoleResourcePermission> updates,
        List<Long> removes,
        Set<PermissionGrantDomainService.GrantCheckKey> delegationKeys,
        Map<Long, PermissionCondition> resolvedConditions
    ) {

        /** 保存形态。 */
        public PreparedGrantPlan toPrepared() {
            return new PreparedGrantPlan(tenantId, roleId, creates, updates, removes, delegationKeys);
        }

        /** 空计划（T-ACCESS-174 预览纯读形态）：三个列表全空，无准备产物。 */
        public static PlannedGrantPlan empty(Long tenantId, Long roleId) {
            return new PlannedGrantPlan(tenantId, roleId, List.of(), List.of(), List.of(), List.of(),
                Set.of(), Map.of());
        }
    }
}
