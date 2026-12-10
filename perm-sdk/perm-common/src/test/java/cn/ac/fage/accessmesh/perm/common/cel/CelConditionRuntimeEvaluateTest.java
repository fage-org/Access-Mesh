package cn.ac.fage.accessmesh.perm.common.cel;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * CEL 条件求值回归锁（T-ACCESS-175，重构方案 §7.1）：request.* 按部署级条件时区由 UTC Instant 换算、
 * cidrMatch 黑白名单对畸形输入同为 fail-closed、subject 与 resource 两组变量取值、has() 存在性判定、
 * 缺失变量与求值异常一律不通过。
 */
class CelConditionRuntimeEvaluateTest {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final ZoneId UTC = ZoneId.of("UTC");

    private final CelConditionRuntime runtime = CelConditionRuntime.create(CelRuntimeOptions.defaults());

    /** 2026-12-09T16:30:00Z：UTC 下是周三 16:30，上海时区已是周四 00:30。 */
    private static final Instant EVENING_UTC = Instant.parse("2026-12-09T16:30:00Z");

    private static Map<String, Object> request(Instant now, ZoneId zone, String clientIp) {
        return CelConditionVariables.builder().request(now, zone, clientIp).build();
    }

    @Test
    @DisplayName("request.date/time/hour/dayOfWeek：UTC 时区按 UTC 墙钟换算，星期一=1 … 星期日=7")
    void requestTimeInUtc() {
        Map<String, Object> variables = request(EVENING_UTC, UTC, "10.1.2.3");
        assertThat(runtime.passes(runtime.compile("request.date == '2026-12-09'"), variables)).isTrue();
        assertThat(runtime.passes(runtime.compile("request.time == '16:30'"), variables)).isTrue();
        assertThat(runtime.passes(runtime.compile("request.hour == 16"), variables)).isTrue();
        assertThat(runtime.passes(runtime.compile("request.dayOfWeek == 3"), variables)).isTrue();
        assertThat(runtime.passes(runtime.compile("request.dayOfWeek == 4"), variables)).isFalse();
    }

    @Test
    @DisplayName("request.date/time/hour/dayOfWeek：配置时区为 Asia/Shanghai 时跨日换算（周四 00:30、hour 0）")
    void requestTimeInConfiguredZone() {
        Map<String, Object> variables = request(EVENING_UTC, SHANGHAI, "10.1.2.3");
        assertThat(runtime.passes(runtime.compile("request.date == '2026-12-10'"), variables)).isTrue();
        assertThat(runtime.passes(runtime.compile("request.time == '00:30'"), variables)).isTrue();
        assertThat(runtime.passes(runtime.compile("request.hour == 0"), variables)).isTrue();
        assertThat(runtime.passes(runtime.compile("request.dayOfWeek == 4"), variables)).isTrue();
        assertThat(runtime.passes(runtime.compile("request.dayOfWeek == 3"), variables)).isFalse();
    }

    @Test
    @DisplayName("工作日工作时间条件：同一时刻在不同条件时区下结论可以相反")
    void workingHoursDependOnConditionZone() {
        CompiledCelCondition workingHours = runtime.compile(
            "request.hour >= 9 && request.hour < 18 && request.dayOfWeek <= 5");
        // 2026-12-09T01:30:00Z：上海周三 09:30（工作中），UTC 周三 01:30（未到上班时间）
        Instant morning = Instant.parse("2026-12-09T01:30:00Z");
        assertThat(runtime.passes(workingHours, request(morning, SHANGHAI, null))).isTrue();
        assertThat(runtime.passes(workingHours, request(morning, UTC, null))).isFalse();
        // 周六（上海 2026-12-12 10:00）不在工作日
        Instant saturday = Instant.parse("2026-12-12T02:00:00Z");
        assertThat(runtime.passes(workingHours, request(saturday, SHANGHAI, null))).isFalse();
    }

    @Test
    @DisplayName("时区偏移带小数的时区（加尔各答 +05:30）照常换算")
    void fractionalOffsetZone() {
        Map<String, Object> variables = request(Instant.parse("2026-12-09T18:00:00Z"), ZoneId.of("Asia/Kolkata"), null);
        assertThat(runtime.passes(runtime.compile("request.time == '23:30'"), variables)).isTrue();
    }

    @Test
    @DisplayName("cidrMatch 白名单：命中放行、未命中拒绝、多网段任一命中即满足")
    void cidrMatchWhitelist() {
        CompiledCelCondition whitelist = runtime.compile(
            "cidrMatch(request.ip, ['10.0.0.0/8', '192.168.1.0/24', '2001:db8::/32'])");
        assertThat(runtime.passes(whitelist, request(EVENING_UTC, UTC, "10.1.2.3"))).isTrue();
        assertThat(runtime.passes(whitelist, request(EVENING_UTC, UTC, "192.168.1.9"))).isTrue();
        assertThat(runtime.passes(whitelist, request(EVENING_UTC, UTC, "2001:db8::1"))).isTrue();
        assertThat(runtime.passes(whitelist, request(EVENING_UTC, UTC, "172.16.0.1"))).isFalse();
        // IPv4-mapped 客户端命中普通 v4 网段
        assertThat(runtime.passes(whitelist, request(EVENING_UTC, UTC, "::ffff:10.1.2.3"))).isTrue();
        assertThat(runtime.passes(runtime.compile("cidrMatch(request.ip, [])"), request(EVENING_UTC, UTC, "10.1.2.3"))).isFalse();
    }

    @Test
    @DisplayName("cidrMatch 黑名单：名单内拒绝、名单外放行")
    void cidrMatchBlacklist() {
        CompiledCelCondition blacklist = runtime.compile("!cidrMatch(request.ip, ['10.0.0.0/8'])");
        assertThat(runtime.passes(blacklist, request(EVENING_UTC, UTC, "10.1.2.3"))).isFalse();
        assertThat(runtime.passes(blacklist, request(EVENING_UTC, UTC, "172.16.0.1"))).isTrue();
    }

    @Test
    @DisplayName("畸形 IP fail-closed：黑白名单在畸形客户端地址下都不通过（错误穿过取反）")
    void malformedIpFailsClosedForBothLists() {
        CompiledCelCondition whitelist = runtime.compile("cidrMatch(request.ip, ['0.0.0.0/0'])");
        CompiledCelCondition blacklist = runtime.compile("!cidrMatch(request.ip, ['10.0.0.0/8'])");
        for (String malformed : new String[] {"unknown", "not-an-ip", "10.1.2.3:8080", "[::1]", "evil.example.com", "１.２.３.４"}) {
            Map<String, Object> variables = request(EVENING_UTC, UTC, malformed);
            assertThat(runtime.passes(whitelist, variables)).as("whitelist(%s)", malformed).isFalse();
            assertThat(runtime.passes(blacklist, variables)).as("blacklist(%s)", malformed).isFalse();
        }
    }

    @Test
    @DisplayName("无请求上下文（clientIp 缺失）：IP 条件黑白名单都不通过")
    void absentClientIpFailsClosed() {
        CompiledCelCondition whitelist = runtime.compile("cidrMatch(request.ip, ['0.0.0.0/0'])");
        CompiledCelCondition blacklist = runtime.compile("!cidrMatch(request.ip, ['10.0.0.0/8'])");
        Map<String, Object> variables = request(EVENING_UTC, UTC, null);
        assertThat(runtime.passes(whitelist, variables)).isFalse();
        assertThat(runtime.passes(blacklist, variables)).isFalse();
    }

    @Test
    @DisplayName("名单含非法网段：整条 IP 条件不通过（合法项在前也不得短路遮蔽）")
    void invalidCidrEntryFailsWholeCondition() {
        CompiledCelCondition whitelist = runtime.compile("cidrMatch(request.ip, ['10.0.0.0/8', '192.168.0.0/-1'])");
        CompiledCelCondition blacklist = runtime.compile("!cidrMatch(request.ip, ['172.16.0.0/12', '192.168.0.0/33'])");
        assertThat(runtime.passes(whitelist, request(EVENING_UTC, UTC, "10.1.2.3"))).isFalse();
        assertThat(runtime.passes(blacklist, request(EVENING_UTC, UTC, "10.1.2.3"))).isFalse();
    }

    @Test
    @DisplayName("subject.* 与 resource.*：按绑定的主体/资源取值；attrs 缺键不通过，in 可做存在性判断")
    void subjectAndResourceVariables() {
        Map<String, Object> variables = CelConditionVariables.builder()
            .request(EVENING_UTC, UTC, "10.1.2.3")
            .subject(1001L, "LOCAL_USER", "u1001", Map.of("dept", "hr", "level", 3))
            .resource("REPORT", "HR-2026", Map.of("amount", 5000L, "region", "CN"))
            .build();
        assertThat(runtime.passes(runtime.compile("subject.userId == 1001 && subject.typeCode == 'LOCAL_USER' && subject.externalId == 'u1001'"), variables)).isTrue();
        assertThat(runtime.passes(runtime.compile("subject.attrs.dept == 'hr' && subject.attrs['level'] == 3"), variables)).isTrue();
        assertThat(runtime.passes(runtime.compile("subject.attrs.dept == 'finance'"), variables)).isFalse();
        // 缺键：取值报错 → 不通过；存在性判断为 false
        assertThat(runtime.passes(runtime.compile("subject.attrs.title == 'x'"), variables)).isFalse();
        assertThat(runtime.passes(runtime.compile("'title' in subject.attrs"), variables)).isFalse();
        assertThat(runtime.passes(runtime.compile("'dept' in subject.attrs"), variables)).isTrue();
        assertThat(runtime.passes(runtime.compile("resource.typeCode == 'REPORT' && resource.code.startsWith('HR-')"), variables)).isTrue();
        assertThat(runtime.passes(runtime.compile("resource.attrs.amount > 1000 && resource.attrs['region'] == 'CN'"), variables)).isTrue();
        assertThat(runtime.passes(runtime.compile("resource.code == 'ORD-1'"), variables)).isFalse();
    }

    @Test
    @DisplayName("has()：属性存在为 true、缺键为 false，可表达「属性缺失也放行」；未绑定的变量上不通过")    void hasMacroPresenceTest() {
        Map<String, Object> withAttrs = CelConditionVariables.builder()
            .request(EVENING_UTC, UTC, "10.1.2.3")
            .subject(1001L, "LOCAL_USER", "u1001", Map.of("dept", "hr", "level", 3))
            .resource("REPORT", "HR-2026", Map.of("department", "finance"))
            .build();
        Map<String, Object> withoutAttrs = CelConditionVariables.builder()
            .request(EVENING_UTC, UTC, "10.1.2.3")
            .subject(1001L, "LOCAL_USER", "u1001", null)
            .resource("REPORT", "HR-2026", null)
            .build();
        CompiledCelCondition hasDept = runtime.compile("has(subject.attrs.dept)");
        assertThat(runtime.passes(hasDept, withAttrs)).isTrue();
        assertThat(runtime.passes(hasDept, withoutAttrs)).isFalse();

        // 「不属于财务部才放行」：带 has 时属性缺失也放行
        CompiledCelCondition notFinance = runtime.compile(
            "!has(resource.attrs.department) || resource.attrs.department != 'finance'");
        assertThat(runtime.passes(notFinance, withAttrs)).isFalse(); // department = finance
        assertThat(runtime.passes(notFinance, withoutAttrs)).isTrue(); // 没有 department 属性
        // 对照：不带 has 的写法在属性缺失时取值报错，按不通过处理
        assertThat(runtime.passes(runtime.compile("resource.attrs.department != 'finance'"), withoutAttrs)).isFalse();

        // fail-closed 不因 has 改写：未绑定的变量上 has 不通过（只带请求上下文时 subject.* 未绑定）
        assertThat(runtime.passes(runtime.compile("has(subject.attrs.dept)"), request(EVENING_UTC, UTC, "10.1.2.3"))).isFalse();
    }

    @Test
    @DisplayName("未绑定主体或资源：引用 subject.* / resource.* 的条件不通过")
    void unboundSubjectOrResourceFailsClosed() {
        Map<String, Object> requestOnly = request(EVENING_UTC, UTC, "10.1.2.3");
        assertThat(runtime.passes(runtime.compile("subject.userId == 1001"), requestOnly)).isFalse();
        assertThat(runtime.passes(runtime.compile("resource.code == 'HR-2026'"), requestOnly)).isFalse();
        assertThat(runtime.passes(runtime.compile("'dept' in subject.attrs"), requestOnly)).isFalse();
    }

    @Test
    @DisplayName("未引用的变量缺失不影响求值；短路分支内的缺失变量或畸形输入同样不触发")
    void absentUnreferencedVariablesDoNotMatter() {
        Map<String, Object> variables = request(EVENING_UTC, UTC, null);
        assertThat(runtime.passes(runtime.compile("request.hour == 16"), variables)).isTrue();
        // && 左侧为 false 时不求右侧；|| 左侧为 true 时不求右侧
        assertThat(runtime.passes(runtime.compile("request.hour < 0 && cidrMatch(request.ip, ['10.0.0.0/8'])"), variables)).isFalse();
        assertThat(runtime.passes(runtime.compile("request.hour >= 0 || subject.userId == 1"), variables)).isTrue();
    }

    @Test
    @DisplayName("求值异常（除零等）与非法参数类型一律不通过，并给出可读的失败原因")
    void evaluationErrorsFailClosed() {
        Map<String, Object> variables = request(EVENING_UTC, UTC, "10.1.2.3");
        CompiledCelCondition divideByZero = runtime.compile("1 / (request.hour - 16) == 1");
        CelEvaluationOutcome outcome = runtime.evaluate(divideByZero, variables);
        assertThat(outcome.passed()).isFalse();
        assertThat(outcome.error()).isPresent();

        CelEvaluationOutcome malformed = runtime.evaluate(
            runtime.compile("cidrMatch(request.ip, ['10.0.0.0/8'])"), request(EVENING_UTC, UTC, "unknown"));
        assertThat(malformed.passed()).isFalse();
        assertThat(malformed.error()).isPresent();

        CelEvaluationOutcome missing = runtime.evaluate(runtime.compile("request.hour == 1"), Map.of());
        assertThat(missing.passed()).isFalse();
        assertThat(missing.error()).isPresent();

        CelEvaluationOutcome ok = runtime.evaluate(runtime.compile("request.hour == 16"), variables);
        assertThat(ok.passed()).isTrue();
        assertThat(ok.error()).isEmpty();

        // 求值结果不是布尔（按构造不可达，防御）：不通过
        Map<String, Object> wrongType = new HashMap<>(variables);
        wrongType.put("request.hour", "16");
        assertThat(runtime.passes(runtime.compile("request.hour == 16"), wrongType)).isFalse();
    }

    @Test
    @DisplayName("运行期护栏：整数溢出（errorOnIntWrap）与超限正则程序（maxRegexProgramSize）均 fail-closed")
    void runtimeSafetyGuardsFailClosed() {
        Map<String, Object> variables = request(EVENING_UTC, UTC, "10.1.2.3");
        // 64 位整数溢出：celRuntime 绑定 errorOnIntWrap(true) 后返回求值失败，不静默回绕为负数
        CelEvaluationOutcome overflow = runtime.evaluate(
            runtime.compile("9223372036854775807 + request.hour < 0"), variables);
        assertThat(overflow.passed()).isFalse();
        assertThat(overflow.error()).isPresent();

        // 正则程序指令数超过上限（500）：常量正则在编译/规划期即拒绝，动态正则在求值期 fail-closed
        org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> runtime.compile("request.ip.matches('(foo|bar|baz|qux){150}')"))
            .isInstanceOf(CelConditionException.class)
            .hasMessageContaining("Regex pattern exceeds allowed program size");

        Map<String, Object> dynamicVars = CelConditionVariables.builder()
            .request(EVENING_UTC, UTC, "10.1.2.3")
            .resource("REPORT", "R-1", Map.of("pattern", "(foo|bar|baz|qux){150}"))
            .build();
        CelEvaluationOutcome hugeDynamicRegex = runtime.evaluate(
            runtime.compile("request.ip.matches(string(resource.attrs.pattern))"), dynamicVars);
        assertThat(hugeDynamicRegex.passed()).isFalse();
        assertThat(hugeDynamicRegex.error()).isPresent();
    }

    @Test
    @DisplayName("同一编译结果并发求值互不干扰")
    void concurrentEvaluationIsSafe() throws Exception {
        CompiledCelCondition compiled = runtime.compile(
            "request.hour >= 9 && request.hour < 18 && cidrMatch(request.ip, ['10.0.0.0/8'])");
        Map<String, Object> pass = request(EVENING_UTC, UTC, "10.1.2.3");
        Map<String, Object> deny = request(EVENING_UTC, UTC, "172.16.0.1");
        Thread[] threads = new Thread[8];
        final int[] mismatches = {0};
        for (int index = 0; index < threads.length; index++) {
            boolean expectPass = index % 2 == 0;
            threads[index] = new Thread(() -> {
                Map<String, Object> variables = expectPass ? pass : deny;
                for (int round = 0; round < 2_000; round++) {
                    if (runtime.passes(compiled, variables) != expectPass) {
                        mismatches[0]++;
                    }
                }
            });
        }
        for (Thread thread : threads) thread.start();
        for (Thread thread : threads) thread.join();
        assertThat(mismatches[0]).isZero();
    }

    @Test
    @DisplayName("字符串字面量在映射键/值位置都能逐一对位重新转义：规范化文本求值与原表达式一致")
    void stringConstantsInMapLiteralPositions() {
        CompiledCelCondition compiled = runtime.compile(
            "{'k\"1': 'v\\\\2', 'k\"3': 'x\\n', 'p\\\\q': 'r\"s'}['k\"1'] == 'v\\\\2'"
                + " && {'a': 'b\\\\c'}['a'] == 'b\\\\c'");
        assertThat(runtime.compile(compiled.normalizedExpression()).hash()).isEqualTo(compiled.hash());
        assertThat(runtime.passes(compiled, Map.of())).isTrue();
    }

    @Test
    @DisplayName("编译结果与规范化文本对不上（哈希不一致）：拒绝求值，不通过")
    void inconsistentCompiledConditionRejected() {
        CompiledCelCondition forged = new CompiledCelCondition(
            "request.hour == 16", "0".repeat(64), true, Set.of("request.hour"));
        CelEvaluationOutcome outcome = runtime.evaluate(forged, request(EVENING_UTC, UTC, "10.1.2.3"));
        assertThat(outcome.passed()).isFalse();
        assertThat(outcome.error()).isPresent();
    }
}
