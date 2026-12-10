package cn.ac.fage.accessmesh.access.rule.service.impl;

import com.mybatisflex.core.util.UpdateEntity;

import cn.ac.fage.accessmesh.access.engine.constant.OperationCode;
import cn.ac.fage.accessmesh.access.engine.query.QueryGate;
import cn.ac.fage.accessmesh.access.infrastructure.PermissionChange;
import cn.ac.fage.accessmesh.access.infrastructure.PermissionChangeContext;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.infrastructure.util.OperatorUtil;
import cn.ac.fage.accessmesh.access.projection.LocalProjectionDomainService;
import cn.ac.fage.accessmesh.access.rule.dto.req.ConditionCreateReq;
import cn.ac.fage.accessmesh.access.rule.dto.req.ConditionUpdateReq;
import cn.ac.fage.accessmesh.access.rule.dto.resp.ConditionCheckResp;
import cn.ac.fage.accessmesh.access.rule.dto.resp.ConditionResp;
import cn.ac.fage.accessmesh.access.rule.entity.PermissionCondition;
import cn.ac.fage.accessmesh.access.rule.mapper.PermissionConditionMapper;
import cn.ac.fage.accessmesh.access.rule.service.ConditionAppService;
import cn.ac.fage.accessmesh.access.rule.service.domain.PermissionConditionDomainService;
import cn.ac.fage.accessmesh.access.type.enums.ResourceTypeCode;
import cn.ac.fage.accessmesh.access.grant.service.domain.RoleResourcePermissionDomainService;
import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.ac.fage.accessmesh.perm.common.cel.CompiledCelCondition;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 权限条件管理服务实现类（公共条件模板）
 * <p>
 * 提供公共条件模板（permission_condition）的CRUD与表达式实时校验（T-ACCESS-175）。条件是 CEL 表达式：
 * 写入口经共享运行时编译并规范化后落库，可下发属性由编译期 AST 静态分析得出，客户端不可指定；
 * 语法错误/未声明变量/超复杂度/非 bool 返回直接拒绝（统一信封码 20031）。授权页内联条件随授权行
 * （apply-grant-plan），不在本入口管理。
 * 读取（list/detail）无门禁（2026-08-08 产品确认：条件规则全租户开放、非敏感）；
 * 写门禁（T-PERM-048 定案④）：create 类型级 CONDITION:CREATE；update/delete 实例级
 * CONDITION:UPDATE/DELETE@{code}（业务编码轨同款；bootstrap 固定图与存量授权全为 scope_all 天然覆盖）。
 * 删除引用守卫（T-PERM-048 定案③，20059）：condition_id 挂靠引用或投影行下实例授权引用
 * 任一命中整批拒绝，零引用才放行——挂条件的授权评估 fail-close，静默删除会使其「静默失效」。
 * 条件创建/更新/删除同事务维护 resource_entity(CONDITION) 实例投影（code=条件 code，status 镜像 enabled）。
 * 缓存失效在事务提交后执行（@PermissionChange AOP），防止缓存被回滚数据污染。
 * 管理端点定位一律使用业务键 code（uk tenant+code，T-PERM-029 从内部主键切换）。
 * </p>
 */
@Service
public class ConditionAppServiceImpl implements ConditionAppService {

    private final PermissionConditionMapper conditionMapper;
    private final RoleResourcePermissionDomainService roleResourcePermissionDomainService;
    private final QueryGate queryGate;
    private final LocalProjectionDomainService localProjectionDomainService;
    private final PermissionConditionDomainService conditionDomainService;

    /**
     * 构造函数注入依赖
     *
     * @param conditionMapper             权限条件数据访问层
     * @param roleResourcePermissionDomainService 授权事实领域服务（引用守卫与实例授权判定；条件→服务反查由 AOP flush 通道承载，T-ACCESS-060）
     * @param queryGate                   权限查询引擎
     * @param localProjectionDomainService 本地投影领域服务（CONDITION 实例投影，T-PERM-048）
     * @param conditionDomainService      条件领域服务（表达式编译与规范化）
     */
    public ConditionAppServiceImpl(PermissionConditionMapper conditionMapper,
                                   RoleResourcePermissionDomainService roleResourcePermissionDomainService,
                                   QueryGate queryGate,
                                   LocalProjectionDomainService localProjectionDomainService,
                                   PermissionConditionDomainService conditionDomainService) {
        this.conditionMapper = conditionMapper;
        this.roleResourcePermissionDomainService = roleResourcePermissionDomainService;
        this.queryGate = queryGate;
        this.localProjectionDomainService = localProjectionDomainService;
        this.conditionDomainService = conditionDomainService;
    }

    /**
     * 创建权限条件
     * <p>
     * 创建新的公共条件模板。需要 CONDITION:CREATE 类型级权限。事实行落库后
     * 同事务登记 CONDITION 实例投影（T-PERM-048）。新建条件尚无授权引用，不触发缓存失效。
     * </p>
     *
     * @param tenantId   租户ID
     * @param req        创建请求，包含条件编码、名称、表达式等
     * @param operatorId 操作者ID，可选
     * @return 创建的条件响应
     * @throws SecurityException 无权限时抛出
     * @throws BizException      表达式未通过校验（20031）时抛出
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public ConditionResp createCondition(Long tenantId, ConditionCreateReq req, Long operatorId) {
        operatorId = OperatorUtil.resolveOrDefault(operatorId);
        if (!queryGate.hasPermissionByCode(tenantId, operatorId, ResourceTypeCode.CONDITION, null, OperationCode.CREATE)) {
            throw new SecurityException("Permission denied: CREATE on CONDITION");
        }

        CompiledCelCondition compiled = conditionDomainService.compileExpression(req.expression());
        PermissionCondition condition = new PermissionCondition();
        condition.setTenantId(tenantId);
        condition.setCode(req.code());
        condition.setName(req.name());
        condition.setExpression(compiled.normalizedExpression());
        condition.setEnabled(req.enabled() != null ? req.enabled() : true);
        // 可下发属性由编译期 AST 静态分析得出，不接受客户端指定
        condition.setGatewayEvaluable(compiled.gatewayEvaluable());
        condition.setDescription(req.description());
        condition.setCreatedBy(operatorId);
        LocalDateTime now = LocalDateTime.now();
        condition.setCreatedAt(now);
        condition.setUpdatedAt(now);
        condition.setDeleteFlag(0L);
        conditionMapper.insert(condition);
        // CONDITION 实例投影（T-PERM-048）：同事务登记，code=条件 code，status 镜像 enabled
        localProjectionDomainService.upsertConditionResource(tenantId, condition.getCode(), condition.getName(),
            condition.getEnabled());
        return toConditionResp(condition);
    }

    /**
     * 获取权限条件详情
     * <p>
     * 根据条件编码（业务键，T-PERM-029 从内部主键切换）查询权限条件的完整信息。
     * 读取无门禁（2026-08-08 产品确认：条件规则全租户开放、非敏感）。
     * </p>
     *
     * @param tenantId      租户ID
     * @param conditionCode 条件编码
     * @return 条件响应
     * @throws BizException 条件不存在（20006 CONDITION_NOT_FOUND）
     */
    @Override
    public ConditionResp getCondition(Long tenantId, String conditionCode) {
        PermissionCondition condition = conditionMapper.selectValidByCode(tenantId, conditionCode);
        if (condition == null) {
            throw new BizException(AccessErrorCode.CONDITION_NOT_FOUND.getCode(),
                "Condition not found: " + conditionCode);
        }
        return toConditionResp(condition);
    }

    /**
     * 更新权限条件
     * <p>
     * 更新公共条件的名称、表达式、启用状态、描述等属性。门禁（T-PERM-048 定案④）：实例级
     * CONDITION:UPDATE@{code}。给出表达式时重新编译规范化并重算可下发属性。
     * 更新后同事务镜像投影（name/enabled），并在事务提交后失效相关缓存。
     * </p>
     *
     * @param tenantId   租户ID
     * @param req        更新请求，以业务键 code 定位（不可改），包含要更新的属性
     * @param operatorId 操作者ID，可选
     * @return 更新后的条件响应
     * @throws SecurityException 无实例级 UPDATE 权限时抛出
     * @throws BizException      条件不存在（20006）/表达式无效（20031）时抛出
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @PermissionChange
    public ConditionResp updateCondition(Long tenantId, ConditionUpdateReq req, Long operatorId) {
        // 业务键 code 定位（T-PERM-029 从内部主键切换；selectValidByCodeForUpdate 已含租户 + delete_flag=0 过滤）
        PermissionCondition condition = conditionMapper.selectValidByCodeForUpdate(tenantId, req.code());
        if (condition == null) {
            throw new BizException(AccessErrorCode.CONDITION_NOT_FOUND.getCode(), "Condition not found: " + req.code());
        }
        operatorId = OperatorUtil.resolveOrDefault(operatorId);
        // 实例级门禁（T-PERM-048 定案④升级，业务编码轨同款）：CONDITION 投影 code=条件 code；
        // scope_all 授权类型级阶段全放行（bootstrap 固定图与存量授权零破坏）
        if (!queryGate.hasPermissionByCode(tenantId, operatorId, ResourceTypeCode.CONDITION, req.code(), OperationCode.UPDATE)) {
            throw new SecurityException("Permission denied: UPDATE on CONDITION:" + req.code());
        }

        if (req.name() != null) condition.setName(req.name());
        if (req.enabled() != null) condition.setEnabled(req.enabled());
        if (req.description() != null) condition.setDescription(req.description());
        PermissionCondition patch = UpdateEntity.of(PermissionCondition.class);
        patch.setId(condition.getId());
        if (req.name() != null) patch.setName(condition.getName());
        if (req.enabled() != null) patch.setEnabled(condition.getEnabled());
        if (req.expression() != null) {
            // 表达式变更：重新编译规范化，可下发属性随之重算（静态分析）
            CompiledCelCondition compiled = conditionDomainService.compileExpression(req.expression());
            condition.setExpression(compiled.normalizedExpression());
            condition.setGatewayEvaluable(compiled.gatewayEvaluable());
            patch.setExpression(condition.getExpression());
            patch.setGatewayEvaluable(condition.getGatewayEvaluable());
        }
        if (req.description() != null) patch.setDescription(condition.getDescription());
        if (Boolean.TRUE.equals(req.descriptionClear())) {
            condition.setDescription(null);
            patch.setDescription(null);
        }
        condition.setUpdatedBy(operatorId);
        condition.setUpdatedAt(LocalDateTime.now());
        patch.setUpdatedBy(condition.getUpdatedBy());
        patch.setUpdatedAt(condition.getUpdatedAt());
        conditionMapper.update(patch);
        // 投影镜像（T-PERM-048）：name/status(enabled) 随事实行同事务同步
        localProjectionDomainService.upsertConditionResource(tenantId, condition.getCode(),
            condition.getName(), Boolean.TRUE.equals(condition.getEnabled()));

        // 登记受影响条件，afterCommit 失效与广播由 @PermissionChange AOP 统一处理（铁律 P1-B）。
        // T-ACCESS-060（N19）：条件→服务反查由 AOP flush 的 markConditions 通道统一承载
        // （安全超集：引用条件的授权类型→该类型所需操作→映射服务），本入口不再自行反查。
        PermissionChangeContext.markConditions(tenantId, Set.of(condition.getId()));
        return toConditionResp(condition);
    }

    /**
     * 查询权限条件列表
     * <p>
     * 查询租户下所有有效的公共条件模板（授权页内联条件随授权行返回，不在本列表）。
     * </p>
     *
     * @param tenantId 租户ID
     * @return 条件响应列表
     */
    @Override
    public List<ConditionResp> listConditions(Long tenantId) {
        return conditionMapper.selectByTenantId(tenantId).stream()
            .map(this::toConditionResp)
            .collect(Collectors.toList());
    }

    /**
     * 按业务键批量删除权限条件（T-PERM-029 从内部主键 ids 切换）
     * <p>
     * 请求中不存在或已删除的编码静默跳过（幂等语义，与 resource-entity/remove 一致）。
     * 顺序：批量解析编码 → 实例级 DELETE 门禁（T-PERM-048 定案④，getDeniedResourceCodes 批量、
     * 整批全有或全无）→ 引用守卫（T-PERM-048 定案③，20059：挂靠引用/投影行下实例授权任一命中
     * 整批拒绝）→ 条件行 + 投影行同事务软删 → 缓存失效登记。
     * </p>
     *
     * @param tenantId   租户ID
     * @param codes      条件编码列表
     * @param operatorId 操作者ID，可选
     * @throws SecurityException 无实例级 CONDITION:DELETE 权限时抛出（全有或全无，整批不变更）
     * @throws BizException      被授权引用（20059）时抛出（整批拒绝）
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @PermissionChange
    public void deleteConditionsByCodes(Long tenantId, List<String> codes, Long operatorId) {
        operatorId = OperatorUtil.resolveOrDefault(operatorId);

        if (codes == null || codes.isEmpty()) {
            return;
        }

        Set<String> validInputCodes = codes.stream()
            .filter(code -> code != null && !code.isBlank())
            .collect(Collectors.toCollection(LinkedHashSet::new));
        if (validInputCodes.isEmpty()) {
            return;
        }

        List<PermissionCondition> entities = conditionMapper.selectValidByCodes(tenantId, validInputCodes);
        if (entities.isEmpty()) {
            return;
        }

        Set<Long> validIds = entities.stream().map(PermissionCondition::getId).collect(Collectors.toSet());
        Set<String> validCodes = entities.stream().map(PermissionCondition::getCode).collect(Collectors.toSet());

        // 实例级门禁（T-PERM-048 定案④升级，deleteUsers 批量先例）：T-PERM-042 引擎纯查询，拒绝由调用方显式抛出
        Set<String> deniedCodes = queryGate.getDeniedResourceCodes(tenantId, operatorId,
            ResourceTypeCode.CONDITION, validCodes, OperationCode.DELETE);
        if (!deniedCodes.isEmpty()) {
            throw new SecurityException("Permission denied: DELETE on CONDITION: " + deniedCodes);
        }

        // 引用守卫①（T-PERM-048 定案③）：condition_id 挂靠引用——挂该条件的授权行评估
        // fail-close，静默删除会使授权「静默失效」，零引用才放行（整批拒绝，message 带冲突 code）
        Set<Long> referencedIds = roleResourcePermissionDomainService.selectReferencedConditionIds(tenantId, validIds);
        if (!referencedIds.isEmpty()) {
            List<String> conflictCodes = entities.stream()
                .filter(condition -> referencedIds.contains(condition.getId()))
                .map(PermissionCondition::getCode)
                .toList();
            throw new BizException(AccessErrorCode.CONDITION_REFERENCED_BY_GRANTS.getCode(),
                "条件被授权记录引用，不可删除（请先解绑/换条件）: " + String.join(", ", conflictCodes));
        }
        // 引用守卫②：投影行下实例授权引用（CONDITION:UPDATE/DELETE@code 等实例级授权行悬空防护）
        List<Long> projectionIds = localProjectionDomainService.findConditionResourceIds(tenantId, validCodes);
        if (!projectionIds.isEmpty()
            && !roleResourcePermissionDomainService.selectValidPermIdsByResourceIds(tenantId, projectionIds).isEmpty()) {
            throw new BizException(AccessErrorCode.CONDITION_REFERENCED_BY_GRANTS.getCode(),
                "条件存在实例级授权引用（投影行下授权行），不可删除: " + String.join(", ", validCodes));
        }

        LocalDateTime now = LocalDateTime.now();
        conditionMapper.softDeleteBatch(tenantId, new ArrayList<>(validIds), now);
        // 投影行同事务软删（引用守卫保证投影行下无有效授权行，级联面收敛为投影行本身）
        localProjectionDomainService.softDeleteConditionResources(tenantId, validCodes);

        // 登记受影响条件，afterCommit 失效与广播由 @PermissionChange AOP 统一处理（铁律 P1-B）
        PermissionChangeContext.markConditions(tenantId, validIds);
    }

    @Override
    public ConditionCheckResp checkExpression(String expression) {
        if (expression == null || expression.isBlank()) {
            return new ConditionCheckResp(false, null, null, "表达式不能为空");
        }
        try {
            CompiledCelCondition compiled = conditionDomainService.compileExpression(expression);
            return new ConditionCheckResp(true, compiled.gatewayEvaluable(), compiled.normalizedExpression(), null);
        } catch (BizException e) {
            return new ConditionCheckResp(false, null, null, e.getMessage());
        }
    }

    /**
     * 将PermissionCondition实体转换为响应对象
     *
     * @param c 权限条件实体
     * @return 条件响应对象
     */
    private ConditionResp toConditionResp(PermissionCondition c) {
        return new ConditionResp(
            c.getId(), c.getTenantId(), c.getCode(), c.getName(),
            c.getExpression(), c.getEnabled(),
            c.getGatewayEvaluable() != null && c.getGatewayEvaluable(),
            c.getDescription(), c.getCreatedAt(), c.getUpdatedAt()
        );
    }
}
