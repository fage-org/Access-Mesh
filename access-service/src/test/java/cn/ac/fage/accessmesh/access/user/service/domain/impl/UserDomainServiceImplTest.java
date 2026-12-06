package cn.ac.fage.accessmesh.access.user.service.domain.impl;

import cn.ac.fage.accessmesh.access.user.entity.SysUser;
import cn.ac.fage.accessmesh.access.user.mapper.SysUserMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * 用户活跃判定回归锁（T-ACCESS-160）：{@link UserDomainServiceImpl#isActive} 是 OAuth2
 * 已签发令牌入口与授权码签发（含授权预览）、兑换及刷新令牌路径共用的唯一判定——用户存在、已启用、未处于强制
 * 重置密码状态，任一不满足即不活跃。
 */
class UserDomainServiceImplTest {

    private SysUserMapper userMapper;
    private UserDomainServiceImpl service;

    @BeforeEach
    void setUp() {
        userMapper = mock(SysUserMapper.class);
        service = new UserDomainServiceImpl(userMapper);
    }

    private static SysUser user(Integer status, Boolean forceResetPwd) {
        SysUser user = new SysUser();
        user.setId(100L);
        user.setStatus(status);
        user.setForceResetPwd(forceResetPwd);
        return user;
    }

    @Test
    @DisplayName("已启用且无需强制改密（标记为 false 或 null）→ 活跃")
    void shouldReturnActive_whenUserEnabledAndNotForcedToResetPassword() {
        assertThat(service.isActive(user(1, false))).isTrue();
        assertThat(service.isActive(user(1, null))).isTrue();
    }

    @Test
    @DisplayName("有效读取未命中（用户不存在）→ 不活跃")
    void shouldReturnInactive_whenUserIsNull() {
        assertThat(service.isActive(null)).isFalse();
    }

    @ParameterizedTest(name = "状态 {0} → 不活跃")
    @NullSource
    @ValueSource(ints = 0)
    @DisplayName("未启用（状态缺失或为 0）→ 不活跃")
    void shouldReturnInactive_whenUserNotEnabled(Integer status) {
        assertThat(service.isActive(user(status, false))).isFalse();
    }

    @Test
    @DisplayName("已启用但处于强制改密 → 不活跃（未改密用户不能签发或使用 OAuth2 委托凭据）")
    void shouldReturnInactive_whenUserForcedToResetPassword() {
        assertThat(service.isActive(user(1, true))).isFalse();
    }

    @Test
    @DisplayName("纯内存判定，不访问数据库（用户行由调用方有效读取取得）")
    void shouldNotAccessDatabase_whenCheckingActive() {
        service.isActive(user(0, true));
        verifyNoInteractions(userMapper);
    }

    @Test
    @DisplayName("新增用户未指定凭据代次 → 写入前补为 1；已指定的保持不变（insert 逐列写入，null 违反列的非空约束，T-ACCESS-167）")
    void shouldDefaultCredentialVersionOnInsert() {
        SysUser created = user(1, false);
        service.insert(created);
        SysUser issued = user(1, false);
        issued.setCredentialVersion(7L);
        service.insert(issued);

        var inserted = org.mockito.ArgumentCaptor.forClass(SysUser.class);
        org.mockito.Mockito.verify(userMapper, org.mockito.Mockito.times(2)).insert(inserted.capture());
        assertThat(inserted.getAllValues()).extracting(SysUser::getCredentialVersion).containsExactly(1L, 7L);
    }
}
