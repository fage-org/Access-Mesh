package cn.ac.fage.accessmesh.access.engine.constant;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;

/**
 * 验证 {@link OrgOperationCodeMapper} 的 null 安全性和 orgType 分发逻辑。
 * <p>
 * orgType 为强约束整数两值（{@code sys_org.org_type SMALLINT NOT NULL CHECK (org_type IN (1, 2))}，
 * T-ACCESS-170）：只认 {@value OrgOperationCodeMapper#ORG} / {@value OrgOperationCodeMapper#POSITION}，
 * null 按普通组织处理（不 NPE）。
 */
class OrgOperationCodeMapperTest {

    // ===== resolve: CRUD 操作码映射 =====

    @Nested
    @DisplayName("resolve — CRUD/VIEW 操作码")
    class Resolve {

        @Test
        @DisplayName("null orgType + CREATE → 回退到基础操作码 CREATE（不 NPE）")
        void resolve_nullOrgType_CREATE_noNPE() {
            assertThatNoException().isThrownBy(() ->
                OrgOperationCodeMapper.resolve(null, OperationCode.CREATE));
            assertThat(OrgOperationCodeMapper.resolve(null, OperationCode.CREATE))
                .isEqualTo(OperationCode.CREATE);
        }

        @Test
        @DisplayName("null orgType + UPDATE → 回退到 UPDATE（不 NPE）")
        void resolve_nullOrgType_UPDATE_noNPE() {
            assertThat(OrgOperationCodeMapper.resolve(null, OperationCode.UPDATE))
                .isEqualTo(OperationCode.UPDATE);
        }

        @Test
        @DisplayName("null orgType + DELETE → 回退到 DELETE")
        void resolve_nullOrgType_DELETE_noNPE() {
            assertThat(OrgOperationCodeMapper.resolve(null, OperationCode.DELETE))
                .isEqualTo(OperationCode.DELETE);
        }

        @Test
        @DisplayName("null orgType + VIEW → 回退到 VIEW")
        void resolve_nullOrgType_VIEW_noNPE() {
            assertThat(OrgOperationCodeMapper.resolve(null, OperationCode.VIEW))
                .isEqualTo(OperationCode.VIEW);
        }

        @Test
        @DisplayName("ORG + CREATE → CREATE（普通组织）")
        void resolve_regular_CREATE() {
            assertThat(OrgOperationCodeMapper.resolve(OrgOperationCodeMapper.ORG, OperationCode.CREATE))
                .isEqualTo(OperationCode.CREATE);
        }

        @Test
        @DisplayName("ORG + UPDATE → UPDATE")
        void resolve_regular_UPDATE() {
            assertThat(OrgOperationCodeMapper.resolve(OrgOperationCodeMapper.ORG, OperationCode.UPDATE))
                .isEqualTo(OperationCode.UPDATE);
        }

        @Test
        @DisplayName("POSITION + CREATE → CREATE_POSITION")
        void resolve_position_CREATE() {
            assertThat(OrgOperationCodeMapper.resolve(OrgOperationCodeMapper.POSITION, OperationCode.CREATE))
                .isEqualTo(OperationCode.CREATE_POSITION);
        }

        @Test
        @DisplayName("POSITION + VIEW → VIEW_POSITION")
        void resolve_position_VIEW() {
            assertThat(OrgOperationCodeMapper.resolve(OrgOperationCodeMapper.POSITION, OperationCode.VIEW))
                .isEqualTo(OperationCode.VIEW_POSITION);
        }

        @Test
        @DisplayName("POSITION + UPDATE → UPDATE_POSITION")
        void resolve_position_UPDATE() {
            assertThat(OrgOperationCodeMapper.resolve(OrgOperationCodeMapper.POSITION, OperationCode.UPDATE))
                .isEqualTo(OperationCode.UPDATE_POSITION);
        }

        @Test
        @DisplayName("POSITION + DELETE → DELETE_POSITION")
        void resolve_position_DELETE() {
            assertThat(OrgOperationCodeMapper.resolve(OrgOperationCodeMapper.POSITION, OperationCode.DELETE))
                .isEqualTo(OperationCode.DELETE_POSITION);
        }
    }

    // ===== resolveForUserOrg: 成员关系操作码映射 =====

    @Nested
    @DisplayName("resolveForUserOrg — 成员关系操作码")
    class ResolveForUserOrg {

        @Test
        @DisplayName("null orgType + UPDATE → MANAGE_MEMBER（不 NPE，核心回归守卫）")
        void resolveForUserOrg_nullOrgType_UPDATE_noNPE() {
            assertThatNoException().isThrownBy(() ->
                OrgOperationCodeMapper.resolveForUserOrg(null, OperationCode.UPDATE));
            assertThat(OrgOperationCodeMapper.resolveForUserOrg(null, OperationCode.UPDATE))
                .isEqualTo(OperationCode.MANAGE_MEMBER);
        }

        @Test
        @DisplayName("ORG + UPDATE → MANAGE_MEMBER")
        void resolveForUserOrg_regular_UPDATE() {
            assertThat(OrgOperationCodeMapper.resolveForUserOrg(OrgOperationCodeMapper.ORG, OperationCode.UPDATE))
                .isEqualTo(OperationCode.MANAGE_MEMBER);
        }

        @Test
        @DisplayName("POSITION + UPDATE → ASSIGN_POSITION_USER")
        void resolveForUserOrg_position_UPDATE() {
            assertThat(OrgOperationCodeMapper.resolveForUserOrg(OrgOperationCodeMapper.POSITION, OperationCode.UPDATE))
                .isEqualTo(OperationCode.ASSIGN_POSITION_USER);
        }

        @Test
        @DisplayName("null orgType + CREATE → 回退到 resolve（CREATE）")
        void resolveForUserOrg_nullOrgType_CREATE_fallback() {
            assertThat(OrgOperationCodeMapper.resolveForUserOrg(null, OperationCode.CREATE))
                .isEqualTo(OperationCode.CREATE);
        }

        @Test
        @DisplayName("POSITION + DELETE → 回退到 resolve（DELETE_POSITION）")
        void resolveForUserOrg_position_DELETE_fallback() {
            assertThat(OrgOperationCodeMapper.resolveForUserOrg(OrgOperationCodeMapper.POSITION, OperationCode.DELETE))
                .isEqualTo(OperationCode.DELETE_POSITION);
        }
    }

    // ===== isPositionOrg =====

    @Nested
    @DisplayName("isPositionOrg")
    class IsPositionOrg {

        @Test
        @DisplayName("null → false")
        void isPositionOrg_null() {
            assertThat(OrgOperationCodeMapper.isPositionOrg(null)).isFalse();
        }

        @Test
        @DisplayName("ORG → false")
        void isPositionOrg_regular() {
            assertThat(OrgOperationCodeMapper.isPositionOrg(OrgOperationCodeMapper.ORG)).isFalse();
        }

        @Test
        @DisplayName("POSITION → true")
        void isPositionOrg_position() {
            assertThat(OrgOperationCodeMapper.isPositionOrg(OrgOperationCodeMapper.POSITION)).isTrue();
        }

        @Test
        @DisplayName("常量值锁定 DDL CHECK (org_type IN (1, 2))：1=普通组织、2=岗位")
        void constants_match_ddl_check() {
            assertThat(OrgOperationCodeMapper.ORG).isEqualTo(1);
            assertThat(OrgOperationCodeMapper.POSITION).isEqualTo(2);
        }
    }
}
