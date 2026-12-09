package cn.ac.fage.accessmesh.access.engine.service.impl;

import tools.jackson.databind.json.JsonMapper;

import cn.ac.fage.accessmesh.perm.common.dto.req.AuthCheckReq;
import cn.ac.fage.accessmesh.perm.common.dto.req.BatchAuthCheckReq;
import cn.ac.fage.accessmesh.access.engine.dto.BatchAuthCheckResp;
import cn.ac.fage.accessmesh.access.engine.executor.DecisionBatchResult;
import cn.ac.fage.accessmesh.access.engine.executor.DecisionExecutor;
import cn.ac.fage.accessmesh.access.engine.executor.DecisionOutcome;
import cn.ac.fage.accessmesh.access.engine.executor.DecisionRequest;
import cn.ac.fage.accessmesh.access.engine.executor.DecisionTarget;
import cn.ac.fage.accessmesh.access.engine.kernel.ByCode;
import cn.ac.fage.accessmesh.access.engine.kernel.DenyReason;
import cn.ac.fage.accessmesh.access.engine.kernel.QueryValidationException;
import cn.ac.fage.accessmesh.access.engine.kernel.TargetClause;
import cn.ac.fage.accessmesh.access.engine.kernel.TypeOperation;
import cn.ac.fage.accessmesh.access.engine.kernel.User;
import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 权限检查应用服务测试类
 * <p>
 * check/batchCheck 全部表达为判定请求交给判定执行器（T-PERM-089 / T-ACCESS-173）：
 * 外部响应断言保留作回归锁，另锁适配层请求形状（两档目标、inheritMode 映射、
 * 空白编码归一、原序/重复项、退化 context 保留键拒绝、父上下文归一）。
 * </p>
 */
@ExtendWith(MockitoExtension.class)
class PermissionCheckAppServiceImplTest {

    private static final TypeOperation REPORT_VIEW = new TypeOperation("REPORT", "VIEW");

    @Mock private TypeResolutionService typeResolutionService;
    @Mock private DecisionExecutor decisions;

    private PermissionCheckAppServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new PermissionCheckAppServiceImpl(typeResolutionService, decisions);
    }

    @Test
    void shouldDenyCheckWhenUserNotFound() {
        when(typeResolutionService.resolveUserId(1L, "USER", "u-1")).thenReturn(null);

        var req = new AuthCheckReq("USER", "u-1", "REPORT", "report:1", "VIEW", null, null, null, null, null, null, null, null);
        var resp = service.check(1L, req);

        assertFalse(resp.allowed());
        assertEquals("USER_NOT_FOUND", resp.reason());
    }

    @Test
    void shouldAllowCheckWhenPermissionGranted() {
        when(typeResolutionService.resolveUserId(1L, "USER", "u-1")).thenReturn(10L);
        when(decisions.check(any(DecisionRequest.class))).thenReturn(result(allow("check", List.of(20L), List.of(401L), false)));

        var req = new AuthCheckReq("USER", "u-1", "REPORT", "report:1", "VIEW", null, null, null, null, null, null, null, null);
        var resp = service.check(1L, req);

        assertTrue(resp.allowed());
        // T-API-003：matched id 字段族恢复回传（裁剪态下这些断言失败）
        assertEquals(List.of(20L), resp.matchedRoleIds());
        assertEquals(List.of(401L), resp.matchedPermissionIds());
        assertFalse(resp.conditionEvaluated());

        // 适配层请求形状锁：单子句实例目标（ByCode）＋判面继承默认关
        DecisionRequest request = capturedRequest();
        assertEquals(1L, request.tenantId());
        assertEquals(new User(10L), request.subject());
        assertEquals(List.of(new DecisionTarget("check",
            List.of(new TargetClause(REPORT_VIEW, new ByCode("report:1", null, null))), false, null, false)),
            request.targets());
    }

    @Test
    void shouldCarryConditionEvaluatedWhenCandidateFactHasCondition() {
        when(typeResolutionService.resolveUserId(1L, "USER", "u-1")).thenReturn(10L);
        when(decisions.check(any(DecisionRequest.class))).thenReturn(result(allow("check", List.of(21L), List.of(402L), true)));

        var req = new AuthCheckReq("USER", "u-1", "REPORT", "report:1", "VIEW", null, null, null, null, null, null, null, null);
        var resp = service.check(1L, req);

        assertTrue(resp.allowed());
        assertTrue(resp.conditionEvaluated());
    }

    @Test
    void checkMustBuildTypeLevelTargetForBlankResourceCodeAndInheritanceFromInheritMode() {
        when(typeResolutionService.resolveUserId(1L, "USER", "u-1")).thenReturn(10L);
        when(decisions.check(any(DecisionRequest.class))).thenReturn(result(allow("check", List.of(22L), List.of(403L), false)));

        // 空白 resourceCode 归一类型级目标（2026-09-27 用户拍板）；inheritMode=PARENT → 判面继承开
        var blank = new AuthCheckReq("USER", "u-1", "REPORT", "", "VIEW", null, null, null, null, null, null, null, null);
        assertTrue(service.check(1L, blank).allowed());
        assertEquals(List.of(DecisionTarget.typeLevel("check", List.of(REPORT_VIEW))), capturedRequest().targets());

        var inherited = new AuthCheckReq("USER", "u-1", "REPORT", "report:1", "VIEW", null, null, "PARENT", null, null, null, null, null);
        assertTrue(service.check(1L, inherited).allowed());
        DecisionTarget target = capturedRequest().targets().getFirst();
        assertTrue(target.inheritAncestors());
        assertEquals(new ByCode("report:1", null, null), target.clauses().getFirst().resource());
    }

    @Test
    void checkMustRejectReservedContextKeysWithStructuralError() {
        when(typeResolutionService.resolveUserId(1L, "USER", "u-1")).thenReturn(10L);
        when(decisions.check(any(DecisionRequest.class))).thenReturn(result(allow("check", List.of(23L), List.of(404L), false)));

        // 2026-09-27 用户拍板：顶层 evaluatedAt/timestamp 保留键不再静默处理——CallerContext
        // 结构拒绝（400）；clientIp 为 SDK 文档化契约键，提取为受信 IP 后不受影响
        var forged = new AuthCheckReq("USER", "u-1", "REPORT", "report:1", "VIEW",
            null, null, null, null, null, null, null, Map.of("timestamp", "2026-01-01T00:00:00"));
        assertThrows(QueryValidationException.class, () -> service.check(1L, forged));

        var withClientIp = new AuthCheckReq("USER", "u-1", "REPORT", "report:1", "VIEW",
            null, null, null, null, null, null, null, Map.of("clientIp", "10.0.0.9"));
        assertTrue(service.check(1L, withClientIp).allowed());
        assertEquals("10.0.0.9", capturedRequest().callerContext().clientIp());
    }

    @Test
    void checkMustNormalizeBlankParentCodeToNoParentInsteadOfStructuralRejection() {
        when(typeResolutionService.resolveUserId(1L, "USER", "u-1")).thenReturn(10L);
        when(decisions.check(any(DecisionRequest.class))).thenReturn(result(allow("check", List.of(25L), List.of(406L), false)));

        // 外评 P2（2026-09-27 claude+grok）：父编码空白串不得构造 ByCode（结构拒绝→500）；
        // 归一无父＝旧链路空白父编码解析落空（父判定不命中、主行照常判定），depend_on 子行 fail-closed
        var req = new AuthCheckReq("USER", "u-1", "REPORT", "report:1", "VIEW",
            null, null, null, "REPORT", " ", "default", List.of("VIEW"), null);
        var resp = service.check(1L, req);

        assertTrue(resp.allowed());
        assertNull(capturedRequest().targets().getFirst().parentContext());
    }

    @Test
    void batchCheckMustCarryMatchedRecordsAndEmptyOnUserNotFound() {
        when(typeResolutionService.resolveUserId(1L, "USER", "u-1")).thenReturn(10L);
        // 一次 check 批量表达（禁循环 N 次）——单测只锁适配层请求/响应形状，引擎批量语义由容器轨锁钉
        when(decisions.check(any(DecisionRequest.class))).thenReturn(result(allow("0", List.of(20L), List.of(401L), false)));

        var req = new BatchAuthCheckReq("USER", "u-1",
            List.of(new BatchAuthCheckReq.AuthCheckItem("REPORT", "report:1", "VIEW", null, null, null)),
            null, null, null, null, Map.of());
        BatchAuthCheckResp resp = service.batchCheck(1L, req);

        assertEquals(1, resp.items().size());
        BatchAuthCheckResp.AuthCheckItemResult item = resp.items().get(0);
        assertTrue(item.allowed());
        // T-API-003：单项结果记录恢复回传（裁剪态下这些断言失败）
        assertEquals(List.of(20L), item.matchedRoleIds());
        assertEquals(List.of(401L), item.matchedPermissionIds());

        // 主体不存在分支：拒绝 + 结果记录为空列表（非 null），不触发判定
        when(typeResolutionService.resolveUserId(1L, "USER", "ghost")).thenReturn(null);
        BatchAuthCheckResp notFound = service.batchCheck(1L, new BatchAuthCheckReq("USER", "ghost",
            List.of(new BatchAuthCheckReq.AuthCheckItem("REPORT", "report:1", "VIEW", null, null, null)),
            null, null, null, null, Map.of()));
        assertFalse(notFound.items().get(0).allowed());
        assertEquals("USER_NOT_FOUND", notFound.items().get(0).reason());
        assertEquals(List.of(), notFound.items().get(0).matchedRoleIds());
        assertEquals(List.of(), notFound.items().get(0).matchedPermissionIds());
        verify(decisions).check(any(DecisionRequest.class));
    }

    @Test
    void batchCheckMustPreserveInputOrderAndDuplicateItemsWithIndexKeys() {
        when(typeResolutionService.resolveUserId(1L, "USER", "u-1")).thenReturn(10L);
        when(decisions.check(any(DecisionRequest.class))).thenReturn(result(
            allow("0", List.of(24L), List.of(405L), false), deny("1", "NO_PERMISSION", false), allow("2", List.of(24L), List.of(405L), false)));

        // 原序 + 重复项（同输入两次）：下标 key 天然唯一，结果按输入序回填
        BatchAuthCheckResp resp = service.batchCheck(1L, new BatchAuthCheckReq("USER", "u-1",
            List.of(new BatchAuthCheckReq.AuthCheckItem("REPORT", "report:1", "VIEW", null, null, null),
                new BatchAuthCheckReq.AuthCheckItem("REPORT", "report:9", "VIEW", null, null, null),
                new BatchAuthCheckReq.AuthCheckItem("REPORT", "report:1", "VIEW", null, null, null)),
            null, null, null, null, Map.of()));

        assertEquals(3, resp.items().size());
        assertTrue(resp.items().get(0).allowed());
        assertFalse(resp.items().get(1).allowed());
        assertEquals("NO_PERMISSION", resp.items().get(1).reason());
        assertTrue(resp.items().get(2).allowed());
        DecisionRequest request = capturedRequest();
        assertEquals(List.of("0", "1", "2"), request.targets().stream().map(DecisionTarget::key).toList());
        assertEquals(request.targets().get(0).clauses(), request.targets().get(2).clauses());
        assertEquals(new ByCode("report:9", null, null), request.targets().get(1).clauses().getFirst().resource());
    }

    private DecisionRequest capturedRequest() {
        ArgumentCaptor<DecisionRequest> captor = ArgumentCaptor.forClass(DecisionRequest.class);
        verify(decisions, atLeastOnce()).check(captor.capture());
        assertTrue(captor.getAllValues().stream().flatMap(request -> request.targets().stream())
            .noneMatch(DecisionTarget::includeExplain), "外部 check/batch-check 不开放诊断轨迹");
        return captor.getValue();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"true,CONDITION_NOT_MET", "false,PERMISSION_CONFLICT", "true,PERMISSION_CONFLICT"})
    void checkAndBatchExposeSameConditionEvaluationOnDeniedFacts(boolean conditional, String reason) {
        when(typeResolutionService.resolveUserId(1L, "USER", "u-1")).thenReturn(10L);
        when(decisions.check(any(DecisionRequest.class)))
            .thenReturn(result(deny("check", reason, conditional)), result(deny("0", reason, conditional)));
        var single = service.check(1L, new AuthCheckReq("USER", "u-1", "REPORT", "report:1", "VIEW",
            null, null, null, null, null, null, null, null));
        var batch = service.batchCheck(1L, new BatchAuthCheckReq("USER", "u-1",
            List.of(new BatchAuthCheckReq.AuthCheckItem("REPORT", "report:1", "VIEW", null, null, null)),
            null, null, null, null, Map.of()));
        assertEquals(conditional, single.conditionEvaluated());
        var itemJson = JsonMapper.builder().configureForJackson2().build().valueToTree(batch.items().getFirst());
        assertTrue(itemJson.path("conditionEvaluated").isBoolean());
        assertEquals(conditional, itemJson.path("conditionEvaluated").booleanValue());
        assertEquals(single.reason(), batch.items().getFirst().reason());
        assertTrue(batch.items().getFirst().matchedPermissionIds().isEmpty());
    }

    private static DecisionBatchResult result(DecisionOutcome... outcomes) {
        Map<String, DecisionOutcome> byKey = new LinkedHashMap<>();
        for (DecisionOutcome outcome : outcomes) {
            byKey.put(outcome.key(), outcome);
        }
        return new DecisionBatchResult("exec", LocalDateTime.now(), byKey);
    }

    private static DecisionOutcome allow(String key, List<Long> roleIds, List<Long> permissionIds, boolean conditionEvaluated) {
        return new DecisionOutcome(key, true, null, roleIds, permissionIds, conditionEvaluated, null);
    }

    private static DecisionOutcome deny(String key, String reason, boolean conditionEvaluated) {
        return new DecisionOutcome(key, false, DenyReason.valueOf(reason), List.of(), List.of(), conditionEvaluated, null);
    }
}
