package cn.ac.fage.accessmesh.access.engine.core;

import cn.ac.fage.accessmesh.access.user.entity.AbstractUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link SubjectProfileSourceImpl} 单元测试（T-ACCESS-175）：CEL {@code subject.*} 变量的画像来源。
 * <p>
 * 画像取 IAM 用户表的类型、外部标识与 {@code extra} 扩展属性；用户不存在或已停用不给画像，
 * {@code extra} 不是 JSON 对象时按空属性处理而不抛错（引用属性的条件按不通过处理）。
 * </p>
 */
@ExtendWith(MockitoExtension.class)
class SubjectProfileSourceImplTest {

    private static final Long TENANT = 1L;
    private static final Long USER = 100L;

    @Mock private SubjectDomainService subjects;
    @Mock private TypeResolutionService types;

    private SubjectProfileSourceImpl source;

    @BeforeEach
    void setUp() {
        source = new SubjectProfileSourceImpl(subjects, types, JsonMapper.builder().configureForJackson2().build());
    }

    private AbstractUser user(boolean enabled, String extra) {
        AbstractUser user = new AbstractUser();
        user.setId(USER);
        user.setTenantId(TENANT);
        user.setUserType(2);
        user.setExternalId("u-100");
        user.setEnabled(enabled);
        user.setExtra(extra);
        return user;
    }

    @Test
    void loadShouldBuildProfileFromUserRow() {
        when(subjects.selectValidUserById(TENANT, USER)).thenReturn(user(true, "{\"level\":5,\"dept\":\"sales\"}"));
        when(types.resolveTypeCode(TENANT, "user_type", 2)).thenReturn("VIP");

        Optional<SubjectProfileSource.Profile> profile = source.load(TENANT, USER);

        assertThat(profile).contains(new SubjectProfileSource.Profile("VIP", "u-100", Map.of("level", 5, "dept", "sales")));
    }

    @Test
    void loadShouldReturnEmptyWhenUserMissingOrDisabled() {
        when(subjects.selectValidUserById(TENANT, USER)).thenReturn(null, user(false, "{}"));

        assertThat(source.load(TENANT, USER)).isEmpty();
        assertThat(source.load(TENANT, USER)).isEmpty();
        verify(types, never()).resolveTypeCode(TENANT, "user_type", 2);
    }

    @Test
    void loadShouldTreatBlankOrNonObjectExtraAsEmptyAttributes() {
        when(subjects.selectValidUserById(TENANT, USER)).thenReturn(user(true, null), user(true, "   "),
            user(true, "[1,2]"), user(true, "not-json"));
        when(types.resolveTypeCode(TENANT, "user_type", 2)).thenReturn("STAFF");

        for (int i = 0; i < 4; i++) {
            assertThat(source.load(TENANT, USER)).contains(new SubjectProfileSource.Profile("STAFF", "u-100", Map.of()));
        }
    }

    @Test
    void loadShouldLeaveTypeCodeNullWhenUserTypeIsUnset() {
        AbstractUser user = user(true, "{}");
        user.setUserType(null);
        when(subjects.selectValidUserById(TENANT, USER)).thenReturn(user);

        SubjectProfileSource.Profile profile = source.load(TENANT, USER).orElseThrow();

        assertThat(profile.typeCode()).isNull();
        verify(types, never()).resolveTypeCode(TENANT, "user_type", 2);
    }
}
