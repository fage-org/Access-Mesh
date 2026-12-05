package cn.ac.fage.accessmesh.access.audit.aop;

import cn.ac.fage.accessmesh.access.audit.service.domain.PlatformAuditDomainService;
import cn.ac.fage.accessmesh.access.auth.security.PlatformActor;
import cn.ac.fage.accessmesh.access.infrastructure.AccessRequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.RequestContext;
import cn.ac.fage.accessmesh.access.tenant.service.TenantGateUnavailableException;
import cn.ac.fage.accessmesh.common.exception.BizException;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link OperationLogAspect} 单元测试（T-ACCESS-164 后口径：切面只服务平台审计）。
 * <p>
 * 锁定四条语义：① 方法成功不记录（成功审计由业务事务内的
 * {@code PlatformAuditDomainService.record} 承载，切面不重复）；② 平台身份调用失败时在
 * 主事务结束后补记 {@code FAILURE}，门禁结果未确认记 {@code PENDING}，原异常原样上抛；
 * ③ 非平台身份/未绑定身份不产生平台审计；④ 审计写入异常只告警，不覆盖原拒绝原因。
 * 目标类型、目标 ID 与动作取自注解，不读取方法参数内容。
 * </p>
 */
class OperationLogAspectTest {

    private PlatformAuditDomainService platformAudit;
    private ProceedingJoinPoint joinPoint;
    private MethodSignature methodSignature;
    private OperationLogAspect aspect;

    record UpdateReq(Long id) {
    }

    record StatusReq(Long id) {
    }

    @OperationLog(action = "TENANT_UPDATE", targetType = "sys_tenant", targetId = "#req.id()")
    public void updateTenant(UpdateReq req) {
    }

    @OperationLog(action = "PLATFORM_ACCOUNT_PASSWORD_RESET", targetType = "platform_account", targetId = "#accountId")
    public void resetPassword(long accountId) {
    }

    @OperationLog(action = "TENANT_STATUS_CHANGE", targetType = "sys_tenant", targetId = "#req.id()")
    public void changeTenantStatus(StatusReq req) {
    }

    @OperationLog(action = "TENANT_DETAIL", targetType = "sys_tenant", targetId = "#targetId")
    public void longTarget(String targetId) {
    }

    @BeforeEach
    void setUp() {
        platformAudit = mock(PlatformAuditDomainService.class);
        joinPoint = mock(ProceedingJoinPoint.class);
        methodSignature = mock(MethodSignature.class);
        aspect = new OperationLogAspect(platformAudit);
        AccessRequestContext.bind(RequestContext.platform(7L));
    }

    @AfterEach
    void tearDown() {
        AccessRequestContext.clear();
    }

    private OperationLog annotation(String methodName, Class<?>... parameterTypes) throws NoSuchMethodException {
        return getClass().getDeclaredMethod(methodName, parameterTypes).getAnnotation(OperationLog.class);
    }

    private void stubJoinPoint(String methodName, Throwable failure, Object... args) throws Throwable {
        Method method = null;
        for (Method candidate : getClass().getDeclaredMethods()) {
            if (candidate.getName().equals(methodName) && candidate.getParameterCount() == args.length) {
                method = candidate;
                break;
            }
        }
        assertNotNull(method, "测试夹具方法不存在: " + methodName);
        when(joinPoint.getSignature()).thenReturn(methodSignature);
        when(methodSignature.getMethod()).thenReturn(method);
        when(joinPoint.getArgs()).thenReturn(args);
        if (failure == null) {
            when(joinPoint.proceed()).thenReturn(null);
        } else {
            when(joinPoint.proceed()).thenThrow(failure);
        }
    }

    private void assertAttempt(String action, String outcome, String summary, Long targetTenant, String targetType,
                               String targetId) {
        verify(platformAudit).recordAttempt(eq(new PlatformActor(7L, null)), eq(targetTenant), eq(targetType),
            eq(targetId), eq(action), eq(outcome), eq(summary));
    }

    @Test
    void shouldNotRecordWhenMethodSucceeds() throws Throwable {
        stubJoinPoint("updateTenant", null, new UpdateReq(5L));

        aspect.around(joinPoint, annotation("updateTenant", UpdateReq.class));

        verifyNoInteractions(platformAudit);
    }

    @Test
    void shouldRecordFailureAndRethrowOriginal() throws Throwable {
        BizException failure = new BizException(11105, "租户编码已存在");
        stubJoinPoint("updateTenant", failure, new UpdateReq(5L));

        RuntimeException thrown = assertThrows(BizException.class,
            () -> aspect.around(joinPoint, annotation("updateTenant", UpdateReq.class)));

        assertSame(failure, thrown, "原异常原样上抛，不被审计替换");
        assertAttempt("TENANT_UPDATE", "FAILURE", "操作失败(code=11105)", 5L, "sys_tenant", "5");
    }

    @Test
    void shouldRecordPendingWhenGateOutcomeUnknown() throws Throwable {
        stubJoinPoint("changeTenantStatus", new TenantGateUnavailableException(), new StatusReq(9L));

        assertThrows(TenantGateUnavailableException.class,
            () -> aspect.around(joinPoint, annotation("changeTenantStatus", StatusReq.class)));

        assertAttempt("TENANT_STATUS_CHANGE", "PENDING", "操作结果未确认(code=11113)", 9L, "sys_tenant", "9");
    }

    @Test
    void shouldLeaveTargetTenantNullForNonTenantTarget() throws Throwable {
        stubJoinPoint("resetPassword", new BizException(11101, "平台账号不存在"), 42L);

        assertThrows(BizException.class,
            () -> aspect.around(joinPoint, annotation("resetPassword", long.class)));

        assertAttempt("PLATFORM_ACCOUNT_PASSWORD_RESET", "FAILURE", "操作失败(code=11101)",
            null, "platform_account", "42");
    }

    @ParameterizedTest
    @CsvSource({"security,403,SecurityException", "argument,400,IllegalArgumentException",
        "unexpected,99999,IllegalStateException"})
    void shouldMapFailureToPublicEnvelopeCode(String kind, int expectedCode, String exceptionType) throws Throwable {
        Throwable failure = switch (exceptionType) {
            case "SecurityException" -> new SecurityException("denied");
            case "IllegalArgumentException" -> new IllegalArgumentException("bad input");
            default -> new IllegalStateException("unexpected");
        };
        stubJoinPoint("updateTenant", failure, new UpdateReq(5L));

        assertThrows(RuntimeException.class,
            () -> aspect.around(joinPoint, annotation("updateTenant", UpdateReq.class)));

        ArgumentCaptor<String> summary = ArgumentCaptor.forClass(String.class);
        verify(platformAudit).recordAttempt(any(), eq(5L), eq("sys_tenant"), eq("5"), eq("TENANT_UPDATE"),
            eq("FAILURE"), summary.capture());
        assertEquals("操作失败(code=" + expectedCode + ")", summary.getValue());
    }

    @Test
    void shouldTruncateTargetIdToPlatformAuditColumn() throws Throwable {
        String longId = "x".repeat(300);
        stubJoinPoint("longTarget", new IllegalStateException("boom"), longId);

        assertThrows(IllegalStateException.class,
            () -> aspect.around(joinPoint, annotation("longTarget", String.class)));

        // platform_audit_log.target_id 为 VARCHAR(128)：超长 ID 截断后入库，不因列宽丢整条失败审计
        verify(platformAudit).recordAttempt(any(), isNull(), eq("sys_tenant"), eq("x".repeat(128)),
            eq("TENANT_DETAIL"), eq("FAILURE"), eq("操作失败(code=99999)"));
    }

    @Test
    void shouldSkipWhenCallerIsNotPlatform() throws Throwable {
        AccessRequestContext.bind(RequestContext.user(1L, 100L));
        stubJoinPoint("updateTenant", new IllegalStateException("boom"), new UpdateReq(5L));

        assertThrows(IllegalStateException.class,
            () -> aspect.around(joinPoint, annotation("updateTenant", UpdateReq.class)));

        verifyNoInteractions(platformAudit);
    }

    @Test
    void shouldSkipWhenNoIdentityBound() throws Throwable {
        AccessRequestContext.clear();
        stubJoinPoint("updateTenant", new IllegalStateException("boom"), new UpdateReq(5L));

        assertThrows(IllegalStateException.class,
            () -> aspect.around(joinPoint, annotation("updateTenant", UpdateReq.class)));

        verifyNoInteractions(platformAudit);
    }

    @Test
    void shouldSwallowAuditFailureAndKeepOriginalRejection() throws Throwable {
        BizException failure = new BizException(11105, "租户编码已存在");
        stubJoinPoint("updateTenant", failure, new UpdateReq(5L));
        doThrow(new IllegalStateException("audit unavailable")).when(platformAudit)
            .recordAttempt(any(), any(), any(), any(), any(), any(), any());

        RuntimeException thrown = assertThrows(BizException.class,
            () -> aspect.around(joinPoint, annotation("updateTenant", UpdateReq.class)));

        assertSame(failure, thrown, "审计写入失败不得覆盖原拒绝原因");
    }

    @Test
    void shouldOrderOutsideTransactionAspect() {
        Order order = OperationLogAspect.class.getAnnotation(Order.class);
        assertNotNull(order, "OperationLogAspect 必须有 @Order 显式定序");
        assertEquals(Ordered.LOWEST_PRECEDENCE - 1, order.value(),
            "位于事务切面（默认 LOWEST_PRECEDENCE）外层，主事务结束后再记录失败尝试");
    }
}
