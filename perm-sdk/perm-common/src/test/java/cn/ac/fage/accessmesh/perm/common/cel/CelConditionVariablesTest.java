package cn.ac.fage.accessmesh.perm.common.cel;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * CEL 条件变量绑定回归锁（T-ACCESS-175，重构方案 §7.1 + 2026-12-09 用户拍板的三维度来源）：
 * request.* 由 UTC Instant 与部署级条件时区换算；subject.* 与 resource.* 的 attrs 为 JSON 值映射，
 * 整数统一成 CEL int（long），缺失的部分不绑定（表达式引用时按求值失败不通过）。
 */
class CelConditionVariablesTest {

    private static final Instant EVENING_UTC = Instant.parse("2026-12-09T16:30:00Z");

    @Test
    @DisplayName("request(...)：date/time/hour/dayOfWeek 按条件时区换算，clientIp 非空才绑定 request.ip")
    void requestVariables() {
        Map<String, Object> variables = CelConditionVariables.builder()
            .request(EVENING_UTC, ZoneId.of("Asia/Shanghai"), "10.1.2.3")
            .build();
        assertThat(variables).containsExactlyInAnyOrderEntriesOf(Map.of(
            "request.date", "2026-12-10",
            "request.time", "00:30",
            "request.hour", 0L,
            "request.dayOfWeek", 4L,
            "request.ip", "10.1.2.3"));
    }

    @Test
    @DisplayName("clientIp 为 null 或空白时不绑定 request.ip（无请求上下文）")
    void blankClientIpNotBound() {
        assertThat(CelConditionVariables.builder().request(EVENING_UTC, ZoneId.of("UTC"), null).build())
            .doesNotContainKey("request.ip");
        assertThat(CelConditionVariables.builder().request(EVENING_UTC, ZoneId.of("UTC"), "  ").build())
            .doesNotContainKey("request.ip");
        assertThat(CelConditionVariables.builder().requestTime(EVENING_UTC, ZoneId.of("UTC")).build().keySet())
            .containsExactlyInAnyOrder("request.date", "request.time", "request.hour", "request.dayOfWeek");
        assertThat(CelConditionVariables.builder()
            .requestTime(EVENING_UTC, ZoneId.of("UTC")).clientIp("10.1.2.3").build())
            .containsEntry("request.ip", "10.1.2.3");
        // 非空即原样绑定：是否畸形交给 cidrMatch 在求值期 fail-closed
        assertThat(CelConditionVariables.builder()
            .requestTime(EVENING_UTC, ZoneId.of("UTC")).clientIp("unknown").build())
            .containsEntry("request.ip", "unknown");
    }

    @Test
    @DisplayName("request(...)：评估时刻与时区为必填（编程契约，缺失即拒绝构造）")
    void requestRequiresInstantAndZone() {
        assertThatThrownBy(() -> CelConditionVariables.builder().request(null, ZoneId.of("UTC"), null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CelConditionVariables.builder().request(EVENING_UTC, null, null))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("subject(...)：空字段不绑定；attrs 为 null 时绑定空映射；整数统一成 long")
    void subjectVariables() {
        Map<String, Object> variables = CelConditionVariables.builder()
            .subject(1001L, "LOCAL_USER", null, null)
            .build();
        assertThat(variables).containsExactlyInAnyOrderEntriesOf(Map.of(
            "subject.userId", 1001L, "subject.typeCode", "LOCAL_USER", "subject.attrs", Map.of()));

        Map<String, Object> attrs = new LinkedHashMap<>();
        attrs.put("level", 3);
        attrs.put("score", 9.5);
        attrs.put("tags", new ArrayList<>(List.of(1, 2)));
        Map<String, Object> nested = new HashMap<>();
        nested.put("depth", (byte) 7);
        attrs.put("nested", nested);
        Map<String, Object> bound = CelConditionVariables.builder().subject(1L, "USER", "u1", attrs).build();
        @SuppressWarnings("unchecked")
        Map<String, Object> boundAttrs = (Map<String, Object>) bound.get("subject.attrs");
        assertThat(boundAttrs).containsEntry("level", 3L).containsEntry("score", 9.5);
        assertThat(boundAttrs.get("tags")).isEqualTo(List.of(1L, 2L));
        @SuppressWarnings("unchecked")
        Map<String, Object> boundNested = (Map<String, Object>) boundAttrs.get("nested");
        assertThat(boundNested).containsEntry("depth", 7L);
        assertThat(bound).containsEntry("subject.externalId", "u1");
        // 绑定后与源映射隔离
        attrs.put("level", 99);
        assertThat(boundAttrs).containsEntry("level", 3L);
    }

    @Test
    @DisplayName("resource(...)：类型级目标没有编码时只绑定 typeCode；attrs 为 null 绑定空映射")
    void resourceVariables() {
        assertThat(CelConditionVariables.builder().resource("REPORT", null, null).build())
            .containsExactlyInAnyOrderEntriesOf(Map.of(
                "resource.typeCode", "REPORT", "resource.attrs", Map.of()));
        assertThat(CelConditionVariables.builder().resource("REPORT", "HR-2026", Map.of("amount", 5000L)).build())
            .containsEntry("resource.code", "HR-2026");
        // 未给出资源（没有具体资源上下文）时不绑定任何 resource.* 变量
        assertThat(CelConditionVariables.builder().build()).isEmpty();
    }

    @Test
    @DisplayName("build()：返回不可变映射，键限定在已声明的条件变量内")
    void buildIsImmutableAndLimitedToDeclaredVariables() {
        Map<String, Object> variables = CelConditionVariables.builder()
            .request(EVENING_UTC, ZoneId.of("UTC"), "10.1.2.3")
            .subject(1L, "USER", "u1", Map.of("k", "v"))
            .resource("R", "c", Map.of())
            .build();
        assertThat(variables.keySet()).isEqualTo(CelConditionVariables.declared());
        assertThatThrownBy(() -> variables.put("request.hour", 1L))
            .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("部署级条件时区解析：未配置或空白取 UTC；非法时区名拒绝（启动期失败）")
    void conditionZoneResolution() {
        assertThat(CelConditionVariables.resolveZone(null)).isEqualTo(ZoneId.of("UTC"));
        assertThat(CelConditionVariables.resolveZone("  ")).isEqualTo(ZoneId.of("UTC"));
        assertThat(CelConditionVariables.resolveZone("Asia/Shanghai")).isEqualTo(ZoneId.of("Asia/Shanghai"));
        assertThat(CelConditionVariables.resolveZone(" +08:00 ")).isEqualTo(ZoneId.of("+08:00"));
        assertThatThrownBy(() -> CelConditionVariables.resolveZone("Mars/Olympus_Mons"))
            .isInstanceOf(IllegalArgumentException.class);
    }
}
