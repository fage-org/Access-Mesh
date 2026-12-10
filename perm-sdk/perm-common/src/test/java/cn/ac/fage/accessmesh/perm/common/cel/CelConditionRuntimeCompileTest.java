package cn.ac.fage.accessmesh.perm.common.cel;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * CEL 条件编译回归锁（T-ACCESS-175，重构方案 §7.1）：长度与 AST 节点上限、返回类型 bool、
 * 未声明变量拒绝、引用变量静态分析（可下发判定）、表达式规范化（语义不变的规范形态）与 SHA-256 哈希；
 * 标准宏只开放 has()，bytes 字面量不在开放面内，均按无效表达式明确拒绝。
 */
class CelConditionRuntimeCompileTest {

    private final CelConditionRuntime runtime = CelConditionRuntime.create(CelRuntimeOptions.defaults());

    private static String sha256(String text) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
            .digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    @DisplayName("空白表达式拒绝：BLANK")
    void blankExpressionRejected() {
        for (String blank : new String[] {null, "", "   ", "\n\t "}) {
            assertThatThrownBy(() -> runtime.compile(blank)).as("compile(%s)", blank)
                .isInstanceOfSatisfying(CelConditionException.class,
                    error -> assertThat(error.getReason()).isEqualTo(CelConditionException.Reason.BLANK));
        }
    }

    @Test
    @DisplayName("长度上限按码点计：4096 接受、4097 拒绝（TOO_LONG）；多字节字符每个计 1")
    void lengthLimitCountedByCodePoints() {
        String head = "request.hour == 1";
        String atLimit = head + " ".repeat(CelRuntimeOptions.defaults().maxExpressionLength() - head.length());
        assertThat(runtime.compile(atLimit).normalizedExpression()).isEqualTo(head);

        assertThatThrownBy(() -> runtime.compile(atLimit + " "))
            .isInstanceOfSatisfying(CelConditionException.class,
                error -> assertThat(error.getReason()).isEqualTo(CelConditionException.Reason.TOO_LONG));

        // 多字节字符按码点每个计 1：汉字占满其余码点，连同前后缀共 4096 码点恰在上限内
        String multibyte = "request.ip == '" + "中".repeat(4096 - "request.ip == '".length() - 1) + "'";
        assertThat(multibyte.codePointCount(0, multibyte.length())).isEqualTo(4096);
        // 编译通过即说明长度按码点计（按 UTF-8 字节计会超限）；规范化只统一引号
        assertThat(runtime.compile(multibyte).normalizedExpression())
            .isEqualTo(multibyte.replace("'", "\""));

        // 原始字符串内含大量反斜杠：原文在 4096 码点内，规范化转义膨胀后超出 4096 必须返回 TOO_LONG，不得泄漏未捕获异常
        String rawExpanding = "request.ip == r'" + "\\".repeat(3000) + "'";
        assertThat(rawExpanding.codePointCount(0, rawExpanding.length())).isLessThanOrEqualTo(4096);
        assertThatThrownBy(() -> runtime.compile(rawExpanding))
            .isInstanceOfSatisfying(CelConditionException.class,
                error -> assertThat(error.getReason()).isEqualTo(CelConditionException.Reason.TOO_LONG));
    }

    @Test
    @DisplayName("语法错误、未声明变量与非 bool 返回类型拒绝：INVALID，消息含 CEL 定位")
    void invalidExpressionsRejected() {
        assertThatThrownBy(() -> runtime.compile("request.hour >= "))
            .isInstanceOfSatisfying(CelConditionException.class, error -> {
                assertThat(error.getReason()).isEqualTo(CelConditionException.Reason.INVALID);
                assertThat(error.getMessage()).contains("request.hour >=");
            });
        assertThatThrownBy(() -> runtime.compile("request.foo == 'x'"))
            .isInstanceOfSatisfying(CelConditionException.class, error -> {
                assertThat(error.getReason()).isEqualTo(CelConditionException.Reason.INVALID);
                assertThat(error.getMessage()).contains("undeclared reference");
            });
        assertThatThrownBy(() -> runtime.compile("request.ip"))
            .isInstanceOfSatisfying(CelConditionException.class, error ->
                assertThat(error.getMessage()).contains("expected type 'bool'"));
        assertThatThrownBy(() -> runtime.compile("'a string'"))
            .isInstanceOfSatisfying(CelConditionException.class, error ->
                assertThat(error.getMessage()).contains("expected type 'bool'"));
    }

    @Test
    @DisplayName("标准宏只开放 has()：has 可用并保持原形态；exists / all / map / filter 仍是未声明引用")
    void onlyHasMacroIsEnabled() {
        CompiledCelCondition presence = runtime.compile("has(subject.attrs.level)");
        assertThat(presence.normalizedExpression()).isEqualTo("has(subject.attrs.level)");
        assertThat(presence.referencedVariables()).containsExactly("subject.attrs");
        assertThat(presence.gatewayEvaluable()).isFalse();
        // has 只接受「变量.字段」且用于 attrs 的键：顶层变量（request.ip、resource.code）不是字段选择，按无效表达式拒绝
        for (String invalid : new String[] {"has(request.ip)", "has(resource.code)"}) {
            assertThatThrownBy(() -> runtime.compile(invalid)).as("compile(%s)", invalid)
                .isInstanceOfSatisfying(CelConditionException.class, error -> {
                    assertThat(error.getReason()).isEqualTo(CelConditionException.Reason.INVALID);
                    assertThat(error.getMessage()).contains("does not select a field");
                });
        }
        for (String macro : new String[] {
            "[1, 2].exists(x, request.hour == x)", "[1, 2].all(x, x > 0)",
            "[1, 2].map(x, x + 1) == [2, 3]", "[1, 2].filter(x, x > 1) == [2]"}) {
            assertThatThrownBy(() -> runtime.compile(macro)).as("compile(%s)", macro)
                .isInstanceOfSatisfying(CelConditionException.class, error ->
                    assertThat(error.getMessage()).contains("undeclared reference"));
        }
    }

    @Test
    @DisplayName("bytes 字面量明确按 INVALID 拒绝（不落到「无法规范化」）；嵌套在列表、映射与函数实参里同样拒绝")
    void bytesLiteralsRejectedExplicitly() {
        for (String expression : new String[] {
            "b\"abc\" == b\"abd\"", "string(b\"\\x41\") == \"A\"", "bytes(\"abc\") == b\"abc\"",
            "{'k': b'v'}['k'] == b'v'", "[b'a'][0] == b'a'"}) {
            assertThatThrownBy(() -> runtime.compile(expression)).as("compile(%s)", expression)
                .isInstanceOfSatisfying(CelConditionException.class, error -> {
                    assertThat(error.getReason()).isEqualTo(CelConditionException.Reason.INVALID);
                    assertThat(error.getMessage()).contains("bytes");
                });
        }
    }

    @Test
    @DisplayName("AST 节点数上限：超限拒绝 TOO_COMPLEX；长度上限内的千元素列表已超默认上限")
    void astNodeLimitEnforced() {
        String[] entries = new String[1500];
        java.util.Arrays.fill(entries, "1");
        String hugeList = "request.hour in [" + String.join(",", entries) + "]";
        assertThat(hugeList.codePointCount(0, hugeList.length())).isLessThanOrEqualTo(4096);
        assertThatThrownBy(() -> runtime.compile(hugeList))
            .isInstanceOfSatisfying(CelConditionException.class,
                error -> assertThat(error.getReason()).isEqualTo(CelConditionException.Reason.TOO_COMPLEX));

        CelConditionRuntime tiny = CelConditionRuntime.create(new CelRuntimeOptions(4096, 4, 64));
        assertThatThrownBy(() -> tiny.compile("request.hour >= 9 && request.hour < 18"))
            .isInstanceOfSatisfying(CelConditionException.class,
                error -> assertThat(error.getReason()).isEqualTo(CelConditionException.Reason.TOO_COMPLEX));
        assertThat(tiny.compile("request.hour >= 9").normalizedExpression()).isEqualTo("request.hour >= 9");
    }

    @Test
    @DisplayName("规范化：去首尾与多余空白、去冗余括号、统一引号与数值字面量形态")
    void normalizationIsCanonical() {
        assertThat(runtime.compile("  request.hour  >=  9  ").normalizedExpression())
            .isEqualTo("request.hour >= 9");
        assertThat(runtime.compile("request.hour >= 9\n            && request.hour < 18").normalizedExpression())
            .isEqualTo("request.hour >= 9 && request.hour < 18");
        assertThat(runtime.compile("(request.hour >= 9) && (request.hour < 18)").normalizedExpression())
            .isEqualTo("request.hour >= 9 && request.hour < 18");
        assertThat(runtime.compile("request.ip == '10.0.0.1'").normalizedExpression())
            .isEqualTo("request.ip == \"10.0.0.1\"");
        assertThat(runtime.compile("request.hour == 0x10").normalizedExpression())
            .isEqualTo("request.hour == 16");
        assertThat(runtime.compile("request.hour == 09").normalizedExpression())
            .isEqualTo("request.hour == 9");
        assertThat(runtime.compile("request.hour == '\\x41'".replace("request.hour", "request.ip")).normalizedExpression())
            .isEqualTo("request.ip == \"A\"");
    }

    @Test
    @DisplayName("规范化不改变语义：字符串里的引号、反斜杠、换行、制表符重新转义后与原 AST 结构一致")
    void normalizationPreservesStringLiterals() {
        assertThat(runtime.compile("request.ip == 'it\"s'").normalizedExpression())
            .isEqualTo("request.ip == \"it\\\"s\"");
        // 值 a\b（反斜杠）：反解析器原始输出 "a\b" 会被再解析成退格符，必须重转义
        assertThat(runtime.compile("request.ip == \"a\\\\b\"").normalizedExpression())
            .isEqualTo("request.ip == \"a\\\\b\"");
        assertThat(runtime.compile("request.ip == \"line1\\nline2\"").normalizedExpression())
            .isEqualTo("request.ip == \"line1\\nline2\"");
        assertThat(runtime.compile("request.ip == \"a\\tb\"").normalizedExpression())
            .isEqualTo("request.ip == \"a\\tb\"");
        assertThat(runtime.compile("request.ip.matches(r'^\\d{1,3}\\.\\d{1,3}$')").normalizedExpression())
            .isEqualTo("request.ip.matches(\"^\\\\d{1,3}\\\\.\\\\d{1,3}$\")");
        assertThat(runtime.compile("request.ip == '''tri\"ple'''").normalizedExpression())
            .isEqualTo("request.ip == \"tri\\\"ple\"");
        assertThat(runtime.compile("request.ip == '中文😀'").normalizedExpression())
            .isEqualTo("request.ip == \"中文😀\"");
    }

    @Test
    @DisplayName("规范化是幂等的：对规范化文本再次编译得到同一文本与同一哈希")
    void normalizationIsIdempotent() throws Exception {
        String[] corpus = {
            "request.hour >= 9 && request.hour < 18",
            "  (request.hour>=9)&&(request.hour<18)  ",
            "cidrMatch(request.ip, ['10.0.0.0/8', '192.168.1.0/24'])",
            "!cidrMatch(request.ip, ['10.0.0.0/8'])",
            "request.ip == \"a\\\\b\" && request.ip == \"c\\\"d\"",
            "request.ip.matches(r'^10\\..*')",
            "subject.attrs.dept == 'hr' && resource.code.startsWith('HR-')",
            "request.dayOfWeek in [1, 2, 3, 4, 5] && !(request.hour in [12, 13])",
            "request.ip == '''x\"y''' || request.ip == \"a\\nb\"",
            "resource.attrs['amount'] > 1000 && request.hour == 0x10",
            "has(subject.attrs.level) && subject.attrs.level == 'gold'",
            "!has(resource.attrs.department) || resource.attrs.department != 'finance'"};
        for (String expression : corpus) {
            CompiledCelCondition first = runtime.compile(expression);
            CompiledCelCondition second = runtime.compile(first.normalizedExpression());
            assertThat(second.normalizedExpression()).as("idempotent(%s)", expression)
                .isEqualTo(first.normalizedExpression());
            assertThat(second.hash()).isEqualTo(first.hash());
        }
    }

    @Test
    @DisplayName("哈希 = 规范化文本 UTF-8 的 SHA-256（64 位小写十六进制）；语义文本相同则哈希相同")
    void hashIsSha256OfNormalizedText() throws Exception {
        CompiledCelCondition compiled = runtime.compile(" request.hour>=9 ");
        assertThat(compiled.hash()).hasSize(64).matches("[0-9a-f]{64}");
        assertThat(compiled.hash()).isEqualTo(sha256("request.hour >= 9"));
        assertThat(runtime.compile("request.hour >= 9").hash()).isEqualTo(compiled.hash());
        assertThat(runtime.compile("request.hour >= 10").hash()).isNotEqualTo(compiled.hash());
        // 字面量形态不同但值相同 → 规范化后同一文本、同一哈希
        assertThat(runtime.compile("request.hour == 0x10").hash())
            .isEqualTo(runtime.compile("request.hour == 16").hash());
    }

    @Test
    @DisplayName("可下发判定：仅引用 request.* 为 true；引用任意 subject.* 或 resource.* 为 false")
    void gatewayEvaluableByReferencedVariables() {
        assertThat(runtime.compile("request.hour >= 9 && cidrMatch(request.ip, ['10.0.0.0/8'])").gatewayEvaluable()).isTrue();
        assertThat(runtime.compile("request.date == '2026-12-09' || request.time == '08:00'").gatewayEvaluable()).isTrue();
        assertThat(runtime.compile("true").gatewayEvaluable()).isTrue();
        assertThat(runtime.compile("subject.attrs.dept == 'hr'").gatewayEvaluable()).isFalse();
        assertThat(runtime.compile("resource.code.startsWith('HR-')").gatewayEvaluable()).isFalse();
        assertThat(runtime.compile("request.hour >= 9 && subject.userId == 1001").gatewayEvaluable()).isFalse();
        assertThat(runtime.compile("request.hour >= 9 || resource.typeCode == 'REPORT'").gatewayEvaluable()).isFalse();
    }

    @Test
    @DisplayName("引用变量集合：按完整点号变量名给出（map 取值不拆成新变量）")
    void referencedVariablesReported() {
        CompiledCelCondition compiled = runtime.compile(
            "request.hour >= 9 && subject.attrs.dept == 'hr' && resource.attrs['amount'] > 1000 && request.hour < 18");
        assertThat(compiled.referencedVariables())
            .containsExactlyInAnyOrder("request.hour", "subject.attrs", "resource.attrs");
        assertThat(runtime.compile("true").referencedVariables()).isEmpty();
        assertThat(runtime.compile("subject.attrs.dept == 'hr' && subject.userId == 1").referencedVariables())
            .containsExactlyInAnyOrder("subject.attrs", "subject.userId");
    }

    @Test
    @DisplayName("全部声明的变量：request.* / subject.* / resource.* 十二个，各自类型可用")
    void declaredVariables() {
        assertThat(CelConditionVariables.declared()).containsExactlyInAnyOrder(
            "request.ip", "request.date", "request.time", "request.hour", "request.dayOfWeek",
            "subject.userId", "subject.typeCode", "subject.externalId", "subject.attrs",
            "resource.typeCode", "resource.code", "resource.attrs");
        runtime.compile("request.ip == 'a' && request.date == 'b' && request.time == 'c' && request.hour == 1"
            + " && request.dayOfWeek == 2 && subject.userId == 3 && subject.typeCode == 'd'"
            + " && subject.externalId == 'e' && size(subject.attrs) == 0 && resource.typeCode == 'f'"
            + " && resource.code == 'g' && size(resource.attrs) == 0");
        // 类型不符：int 变量与字符串比较在编译期拒绝
        assertThatThrownBy(() -> runtime.compile("subject.userId == '1001'"))
            .isInstanceOf(CelConditionException.class);
        assertThatThrownBy(() -> runtime.compile("request.ip == 1"))
            .isInstanceOf(CelConditionException.class);
    }

    @Test
    @DisplayName("编译缓存：同一表达式返回同一实例；超过容量后最久未用的条目被淘汰")
    void compileCacheIsBounded() {
        CelConditionRuntime small = CelConditionRuntime.create(new CelRuntimeOptions(4096, 1000, 2));
        CompiledCelCondition first = small.compile("request.hour == 1");
        assertThat(small.compile(" request.hour == 1 ")).isSameAs(first);
        small.compile("request.hour == 2");
        small.compile("request.hour == 3");
        // 容量 2：第 1 条被淘汰后重新编译得到相等但非同一的实例
        CompiledCelCondition again = small.compile("request.hour == 1");
        assertThat(again).isNotSameAs(first);
        assertThat(again.normalizedExpression()).isEqualTo(first.normalizedExpression());
        assertThat(again.hash()).isEqualTo(first.hash());
    }

    @Test
    @DisplayName("参数校验：上限与容量必须为正数")
    void optionsValidated() {
        assertThatThrownBy(() -> new CelRuntimeOptions(0, 10, 10)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CelRuntimeOptions(10, 0, 10)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CelRuntimeOptions(10, 10, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThat(CelRuntimeOptions.defaults()).isEqualTo(new CelRuntimeOptions(4096, 1000, 4096));
    }

    @Test
    @DisplayName("引用变量集合不可变")
    void referencedVariablesImmutable() {
        Set<String> variables = runtime.compile("request.hour == 1").referencedVariables();
        assertThatThrownBy(variables::clear).isInstanceOf(UnsupportedOperationException.class);
    }
}
