package cn.ac.fage.accessmesh.access.user.service;

import cn.ac.fage.accessmesh.access.engine.AdminPermissionValidator;
import cn.ac.fage.accessmesh.access.engine.constant.OperationCode;
import cn.ac.fage.accessmesh.access.org.service.OrgVisibilityQueryAppService;
import cn.ac.fage.accessmesh.access.org.service.domain.OrgDomainService;
import cn.ac.fage.accessmesh.access.org.service.domain.OrgTreeConfigDomainService;
import cn.ac.fage.accessmesh.access.tenant.service.TenantSessionCredentials;
import cn.ac.fage.accessmesh.access.user.entity.SysUser;
import cn.ac.fage.accessmesh.access.user.mapper.SysUserMapper;
import cn.ac.fage.accessmesh.access.user.service.domain.UserDomainService;
import cn.ac.fage.accessmesh.access.org.service.domain.UserOrgDomainService;
import cn.ac.fage.accessmesh.access.user.service.impl.UserAppServiceImpl;
import cn.ac.fage.accessmesh.access.type.enums.ResourceTypeCode;
import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.dev33.satoken.stp.StpUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * /user/reset-password 门禁与凭据代次单测（T-PERM-067 Q-002 收窄定案 + T-ACCESS-167）：
 * 自身路径为自助改密通道——免 RESET_PASSWORD 门禁与默认树边界（豁免显式定位保留）；
 * 非自身为管理员重置，须持 USER:RESET_PASSWORD 实例级操作位。密码写入同时把凭据代次 +1，
 * 并按入口轮换会话：自助改密续用当前令牌（其它设备凭代次落后失效），管理员重置与强制改密登出全部令牌。
 */
@ExtendWith(MockitoExtension.class)
class UserAppServiceResetPasswordGateTest {

    private static final Long OPERATOR = 900L;
    private static final Long TARGET = 77L;
    private static final long CURRENT_VERSION = 5L;

    @Mock private SysUserMapper userMapper;
    @Mock private UserDomainService userDomainService;
    @Mock private UserOrgDomainService userOrgDomainService;
    @Mock private OrgTreeConfigDomainService orgTreeConfigDomainService;
    @Mock private OrgDomainService orgDomainService;
    @Mock private UserWriteAppService userWriteAppService;
    @Mock private AdminPermissionValidator permissionValidator;
    @Mock private OrgVisibilityQueryAppService orgVisibilityQueryService;
    @Mock private cn.ac.fage.accessmesh.access.infrastructure.PasswordResetLockSupport passwordResetLocks;
    @Mock private TenantSessionCredentials sessionCredentials;

    private UserAppServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new UserAppServiceImpl(
            userMapper, userDomainService, userOrgDomainService,
            orgTreeConfigDomainService, orgDomainService, userWriteAppService,
            permissionValidator, orgVisibilityQueryService, passwordResetLocks, sessionCredentials);
    }

    private SysUser user(long id) {
        SysUser user = new SysUser();
        user.setId(id);
        user.setUsername("u" + id);
        user.setStatus(1);
        user.setCredentialVersion(CURRENT_VERSION);
        return user;
    }

    private SysUser writtenPatch() {
        var captor = org.mockito.ArgumentCaptor.forClass(SysUser.class);
        verify(userMapper).update(captor.capture());
        return captor.getValue();
    }

    @Test
    void overlappingResetIsRejectedBeforeRowLockOrPasswordWrite() {
        Mockito.doThrow(new BizException(10015, "重置进行中"))
            .when(passwordResetLocks).lockTenantUser(Mockito.any(), eq(OPERATOR));
        try (MockedStatic<StpUtil> stp = Mockito.mockStatic(StpUtil.class)) {
            stp.when(StpUtil::getLoginIdAsLong).thenReturn(OPERATOR);
            assertThatThrownBy(() -> service.resetPassword(OPERATOR, "new-pass-123"))
                .isInstanceOf(BizException.class).extracting("errorCode").isEqualTo(10015);
        }
        verify(userDomainService, never()).lockValidById(any(), any());
        verify(userMapper, never()).update(any(SysUser.class));
        verify(sessionCredentials, never()).rotate(anyLong(), anyLong(), anyBoolean());
    }

    @Test
    @DisplayName("自助改密通道：自身重置免 RESET_PASSWORD 门禁（豁免定位保留，T-PERM-067），当前会话续用")
    void selfResetPasswordSkipsGateAndKeepsCurrentSession() {
        when(userDomainService.lockValidById(Mockito.any(), eq(OPERATOR))).thenReturn(user(OPERATOR));

        try (MockedStatic<StpUtil> stp = Mockito.mockStatic(StpUtil.class)) {
            stp.when(StpUtil::getLoginIdAsLong).thenReturn(OPERATOR);

            var resp = service.resetPassword(OPERATOR, "new-pass-123");
            assertThat(resp.newPassword()).isEqualTo("new-pass-123");
            // 自助改密不整体登出：其它设备凭代次落后失效，由代次校验拒绝（2026-12-06 用户确认）
            stp.verify(() -> StpUtil.logout(OPERATOR), never());
        }

        verify(permissionValidator, never()).checkInstanceLevel(any(), any(), any());
        // T-PERM-067 外评 claude P3 处置：自身改密置 false（旧实现一律置 true，本断言必红）
        assertThat(writtenPatch().getForceResetPwd()).isFalse();
        assertThat(writtenPatch().getCredentialVersion()).isEqualTo(CURRENT_VERSION + 1);
        verify(sessionCredentials).rotate(OPERATOR, CURRENT_VERSION + 1, true);
    }

    @Test
    @DisplayName("强制改密完成：登出该用户全部令牌，重新登录后才可用新密码")
    void forcedSelfResetLogsOutEveryToken() {
        SysUser target = user(OPERATOR);
        target.setForceResetPwd(true);
        when(userDomainService.lockValidById(Mockito.any(), eq(OPERATOR))).thenReturn(target);

        try (MockedStatic<StpUtil> stp = Mockito.mockStatic(StpUtil.class)) {
            stp.when(StpUtil::getLoginIdAsLong).thenReturn(OPERATOR);
            service.resetPassword(OPERATOR, "new-pass-123");
        }

        assertThat(writtenPatch().getCredentialVersion()).isEqualTo(CURRENT_VERSION + 1);
        verify(sessionCredentials).rotate(OPERATOR, CURRENT_VERSION + 1, false);
    }

    @Test
    void forcedSelfResetMustNotAcceptTheCurrentPassword() {
        SysUser target = user(OPERATOR);
        target.setPassword(cn.dev33.satoken.secure.BCrypt.hashpw("initial-pass-123"));
        target.setForceResetPwd(true);
        when(userDomainService.lockValidById(Mockito.any(), eq(OPERATOR))).thenReturn(target);
        try (MockedStatic<StpUtil> stp = Mockito.mockStatic(StpUtil.class)) {
            stp.when(StpUtil::getLoginIdAsLong).thenReturn(OPERATOR);
            assertThatThrownBy(() -> service.resetPassword(OPERATOR, "initial-pass-123"))
                .isInstanceOf(BizException.class).hasMessageContaining("当前密码");
        }
        verify(userMapper, never()).update(any(SysUser.class));
        verify(sessionCredentials, never()).rotate(anyLong(), anyLong(), anyBoolean());
    }

    @Test
    @DisplayName("非自身重置须持 USER:RESET_PASSWORD：门禁拒绝时无任何写")
    void nonSelfResetPasswordRequiresGate() {
        Mockito.doThrow(new SecurityException("denied: RESET_PASSWORD"))
            .when(permissionValidator).checkInstanceLevel(
                eq(ResourceTypeCode.USER), eq(String.valueOf(TARGET)), eq(OperationCode.RESET_PASSWORD));

        try (MockedStatic<StpUtil> stp = Mockito.mockStatic(StpUtil.class)) {
            stp.when(StpUtil::getLoginIdAsLong).thenReturn(OPERATOR);

            assertThatThrownBy(() -> service.resetPassword(TARGET, null))
                .isInstanceOf(SecurityException.class);
        }

        verify(userDomainService, never()).update(any(SysUser.class));
        verify(sessionCredentials, never()).rotate(anyLong(), anyLong(), anyBoolean());
    }

    @Test
    @DisplayName("非自身重置持码放行：未指定新密码时自动生成随机密码并强制改密，目标用户全部令牌失效")
    void nonSelfResetPasswordWithCodeGeneratesPassword() {
        when(userDomainService.lockValidById(Mockito.any(), eq(TARGET))).thenReturn(user(TARGET));

        try (MockedStatic<StpUtil> stp = Mockito.mockStatic(StpUtil.class)) {
            stp.when(StpUtil::getLoginIdAsLong).thenReturn(OPERATOR);

            var resp = service.resetPassword(TARGET, null);
            assertThat(resp.newPassword()).hasSize(12);
        }

        verify(permissionValidator).checkInstanceLevel(
            eq(ResourceTypeCode.USER), eq(String.valueOf(TARGET)), eq(OperationCode.RESET_PASSWORD));
        // 非自身重置维持「管理员重置后须改密」语义（密码经管理员之手）
        assertThat(writtenPatch().getForceResetPwd()).isTrue();
        assertThat(writtenPatch().getCredentialVersion()).isEqualTo(CURRENT_VERSION + 1);
        verify(sessionCredentials).rotate(TARGET, CURRENT_VERSION + 1, false);
    }

    @Test
    @DisplayName("目标用户不存在拒绝（业务异常非安全异常）")
    void resetPasswordRejectsMissingUser() {
        when(userDomainService.lockValidById(Mockito.any(), eq(OPERATOR))).thenReturn(null);

        try (MockedStatic<StpUtil> stp = Mockito.mockStatic(StpUtil.class)) {
            stp.when(StpUtil::getLoginIdAsLong).thenReturn(OPERATOR);

            assertThatThrownBy(() -> service.resetPassword(OPERATOR, "x"))
                .isInstanceOf(BizException.class);
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"900,12345678", "77,abcdefgh", "900,abcdef!!", "77,1234!!!!"})
    void weakPasswordsAreRejectedForSelfAndAdminReset(long userId, String password) {
        when(userDomainService.lockValidById(Mockito.any(), eq(userId))).thenReturn(user(userId));
        try (MockedStatic<StpUtil> stp = Mockito.mockStatic(StpUtil.class)) {
            stp.when(StpUtil::getLoginIdAsLong).thenReturn(OPERATOR);
            assertThatThrownBy(() -> service.resetPassword(userId, password))
                .isInstanceOf(BizException.class).extracting("errorCode").isEqualTo(10010);
        }
        verify(userMapper, never()).update(any(SysUser.class));
        verify(sessionCredentials, never()).rotate(anyLong(), anyLong(), anyBoolean());
    }

    @Test
    @DisplayName("patch 写仅凭据列：档案列不入写集（旧实现整实体回写必红；2026-10-06 评审 P1-3 对称面）")
    void resetPasswordWritesOnlyCredentialColumnsAsPatch() {
        SysUser existing = user(TARGET);
        existing.setName("档案名");
        existing.setPhone("13800000000");
        existing.setEmail("old@example.com");
        when(userDomainService.lockValidById(Mockito.any(), eq(TARGET))).thenReturn(existing);

        try (MockedStatic<StpUtil> stp = Mockito.mockStatic(StpUtil.class)) {
            stp.when(StpUtil::getLoginIdAsLong).thenReturn(OPERATOR);
            service.resetPassword(TARGET, "new-pass-123");
        }

        SysUser written = writtenPatch();
        // 旧实现传原始实体（非 UpdateEntity 代理）——本断言在旧实现下必红
        assertThat(written).isInstanceOf(com.mybatisflex.core.update.UpdateWrapper.class);
        @SuppressWarnings("unchecked")
        java.util.Map<String, Object> updates =
            ((com.mybatisflex.core.update.UpdateWrapper<SysUser>) written).getUpdates();
        assertThat(updates).containsKeys("password", "forceResetPwd", "credentialVersion", "updatedAt");
        // 档案/身份/审计列不入写集（整实体回写会把交错并发的档案更新静默回滚）
        assertThat(updates).doesNotContainKeys("name", "phone", "email", "username", "status",
            "tenantId", "createdBy", "createdAt", "avatar", "gender", "userType");
    }
}
