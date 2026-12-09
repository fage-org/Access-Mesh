package cn.ac.fage.accessmesh.access.engine.util;

import cn.ac.fage.accessmesh.access.engine.dto.AuthCheckResp;
import cn.ac.fage.accessmesh.access.engine.executor.DecisionOutcome;
import cn.ac.fage.accessmesh.access.engine.kernel.DenyReason;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 判定结果 → check 族响应的投影契约锁（T-PERM-107 起 allow 侧也回传 conditionEvaluated 与命中 id 字段族）。
 * <p>
 * conditionEvaluated 的取值基准（绑定后原始候选里是否出现过条件事实）由判定核心保证，
 * 区分性用例见 {@code DecisionStagesTest}；本类只锁线格式投影不丢字段、不串允许/拒绝形态。
 * </p>
 */
class PermResultUtilsConditionEvaluatedTest {

    @Test
    @DisplayName("allow：回传命中角色/授权与 conditionEvaluated，不带拒绝原因")
    void allowProjectsMatchedIdsAndConditionEvaluated() {
        DecisionOutcome allow = new DecisionOutcome("k", true, null, List.of(2L), List.of(1L, 2L), true, null);

        AuthCheckResp resp = PermResultUtils.toAuthCheckResp(allow);

        assertThat(resp.allowed()).isTrue();
        assertThat(resp.reason()).isNull();
        assertThat(resp.matchedRoleIds()).containsExactly(2L);
        assertThat(resp.matchedPermissionIds()).containsExactly(1L, 2L);
        assertThat(resp.conditionEvaluated()).isTrue();
    }

    @Test
    @DisplayName("deny：回传拒绝原因与 conditionEvaluated，不回传命中 id")
    void denyProjectsReasonWithoutMatchedIds() {
        DecisionOutcome deny = new DecisionOutcome("k", false, DenyReason.CONDITION_NOT_MET, List.of(), List.of(), true, null);

        AuthCheckResp resp = PermResultUtils.toAuthCheckResp(deny);

        assertThat(resp.allowed()).isFalse();
        assertThat(resp.reason()).isEqualTo("CONDITION_NOT_MET");
        assertThat(resp.matchedRoleIds()).isEmpty();
        assertThat(resp.matchedPermissionIds()).isEmpty();
        assertThat(resp.conditionEvaluated()).isTrue();
    }

    @Test
    @DisplayName("无任何条件事实的 allow → conditionEvaluated=false")
    void plainAllowReportsFalse() {
        DecisionOutcome allow = new DecisionOutcome("k", true, null, List.of(2L), List.of(2L), false, null);

        assertThat(PermResultUtils.toAuthCheckResp(allow).conditionEvaluated()).isFalse();
    }
}
