package cn.ac.fage.accessmesh.access.engine.kernel;

import cn.ac.fage.accessmesh.access.engine.executor.AdmissionCandidatesRequest;
import cn.ac.fage.accessmesh.access.engine.executor.AdmissionCandidatesResult;
import cn.ac.fage.accessmesh.access.engine.executor.AdmissionCheckResult;
import cn.ac.fage.accessmesh.access.engine.executor.DecisionBatchResult;
import cn.ac.fage.accessmesh.access.engine.executor.DecisionOutcome;
import cn.ac.fage.accessmesh.access.engine.executor.DecisionRequest;
import cn.ac.fage.accessmesh.access.engine.executor.DecisionTarget;
import cn.ac.fage.accessmesh.access.engine.executor.RawFactsResult;
import cn.ac.fage.accessmesh.access.engine.executor.ResourceListResult;
import cn.ac.fage.accessmesh.access.engine.executor.ScopeResult;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 契约模型层契约单测（T-PERM-082 C07/C08＋防御性复制＋结果不互冒充＋调用方上下文的 JSON 值域）。
 * <p>
 * 「用途 × 评估口径 × 输出」的受控工厂随混批壳退役，改为每种用途一个强类型请求；
 * 相关形状断言在执行器单测与请求结构校验单测（{@code ExecutorRequestValidationTest}）。
 * </p>
 */
class QueryContractModelsTest {

    private static final TypeOperation REPORT_VIEW = new TypeOperation("REPORT", "VIEW");

    @Nested
    class DefensiveCopy {

        @Test
        void should_keepNestedContextUnchanged_whenSourceMapsMutatedAfterConstruction() {
            List<Object> nestedList = new ArrayList<>();
            nestedList.add("a");
            Map<String, Object> nestedMap = new LinkedHashMap<>();
            nestedMap.put("dept", "dev");
            Map<String, Object> source = new LinkedHashMap<>();
            source.put("list", nestedList);
            source.put("map", nestedMap);

            CallerContext context = new CallerContext("10.0.0.1", source);

            nestedList.add("b");
            nestedMap.put("extra", "x");
            source.put("list", List.of("replaced"));

            assertThat((List<Object>) context.attributes().get("list")).containsExactly("a");
            assertThat((Map<String, Object>) context.attributes().get("map")).containsOnlyKeys("dept");
            assertThatThrownBy(() -> context.attributes().put("new", "value"))
                .isInstanceOf(UnsupportedOperationException.class);
        }

        @Test
        void should_copyRoleAndParentCollections_whenConstructed() {
            HashSet<Long> roleSource = new HashSet<>(Set.of(1L, 2L));
            Roles roles = new Roles(roleSource);
            HashSet<String> operationCodes = new HashSet<>(Set.of("VIEW"));
            ParentRequirement parent = new ParentRequirement("FOLDER", new ByCode("F1", null, null), operationCodes);

            roleSource.add(99L);
            operationCodes.add("UPDATE");

            assertThat(roles.roleIds()).containsExactlyInAnyOrder(1L, 2L);
            assertThat(parent.operationCodes()).containsExactly("VIEW");
            assertThatThrownBy(() -> parent.operationCodes().clear())
                .isInstanceOf(UnsupportedOperationException.class);
        }

        @Test
        void should_keepRequestCollectionsUnchanged_whenSourceMutatedAfterConstruction() {
            List<DecisionTarget> targets = new ArrayList<>();
            targets.add(DecisionTarget.typeLevel("k1", List.of(REPORT_VIEW)));
            DecisionRequest request = new DecisionRequest(1L, new Roles(Set.of()), CallerContext.of(null), targets);
            targets.clear();
            targets.add(DecisionTarget.typeLevel("other", List.of(REPORT_VIEW)));

            assertThat(request.targets()).hasSize(1);
            assertThat(request.targets().getFirst().key()).isEqualTo("k1");
            assertThatThrownBy(() -> request.targets().add(targets.getFirst()))
                .isInstanceOf(UnsupportedOperationException.class);

            Set<TypeOperation> requirements = new java.util.LinkedHashSet<>(List.of(REPORT_VIEW));
            AdmissionCandidatesRequest admission = new AdmissionCandidatesRequest(1L, new Roles(Set.of(20L)), requirements);
            requirements.clear();

            assertThat(admission.requirements()).containsExactly(REPORT_VIEW);
            assertThatThrownBy(() -> admission.requirements().add(REPORT_VIEW))
                .isInstanceOf(UnsupportedOperationException.class);
        }

        @Test
        void should_normalizeNullCollectionsToEmpty_whenConstructedWithNull() {
            assertThat(new DecisionRequest(1L, new Roles(Set.of()), CallerContext.of(null), null).targets()).isEmpty();
            assertThat(new CallerContext(null, null).attributes()).isEmpty();
        }

        @Test
        void should_failFastWithNpe_whenNullCollectionPassedToValueRecord() {
            assertThatThrownBy(() -> new Roles(null))
                .as("主体角色的 null 集合=编程错误（构造期 NPE），与空集合=无角色分界")
                .isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new Roles(new HashSet<>(java.util.Arrays.asList(1L, null))))
                .as("null 元素同样在构造期 NPE")
                .isInstanceOf(NullPointerException.class);
        }
    }

    @Nested
    class ReservedKeysAndJsonValueDomain {

        @Test
        void should_rejectConstruction_whenAttributesForgeReservedKeys() {
            for (String reserved : List.of("clientIp", "evaluatedAt", "timestamp")) {
                Map<String, Object> source = new LinkedHashMap<>();
                source.put(reserved, "forged");
                assertThatThrownBy(() -> new CallerContext("10.0.0.1", source))
                    .as("保留键 %s 不可经 attributes 覆盖正式环境（C08）", reserved)
                    .isInstanceOf(QueryValidationException.class)
                    .hasMessageContaining(reserved);
            }
        }

        @Test
        void should_acceptNestedReservedKeyName_whenNotAtTopLevel() {
            Map<String, Object> nested = new LinkedHashMap<>();
            nested.put("evaluatedAt", "caller-namespace-value");
            CallerContext context = new CallerContext(null, Map.of("custom", nested));

            assertThat((Map<String, Object>) context.attributes().get("custom")).containsKey("evaluatedAt");
        }

        @Test
        void should_rejectConstruction_whenNestedMapKeyNotString() {
            Map<String, Object> nested = new LinkedHashMap<>();
            nested.put(null, "v");
            assertThatThrownBy(() -> new CallerContext(null, Map.of("custom", nested)))
                .as("顶层 null 键静默过滤；嵌套非 String 键（含 null）拒绝——两套边界各安其位")
                .isInstanceOf(QueryValidationException.class)
                .hasMessageContaining("String");
        }

        @Test
        void should_rejectConstruction_whenAttributesContainNonJsonValue() {
            Map<String, Object> withObject = Map.of("bad", new Object());
            assertThatThrownBy(() -> new CallerContext(null, withObject))
                .isInstanceOf(QueryValidationException.class)
                .hasMessageContaining("JSON");

            Map<String, Object> withDate = Map.of("bad", LocalDateTime.of(2026, 9, 25, 0, 0));
            assertThatThrownBy(() -> new CallerContext(null, withDate))
                .isInstanceOf(QueryValidationException.class);

            Map<String, Object> withEnum = Map.of("bad", ReadMode.FRESH_DB);
            assertThatThrownBy(() -> new CallerContext(null, withEnum))
                .isInstanceOf(QueryValidationException.class);

            Map<String, Object> withNan = Map.of("bad", Double.NaN);
            assertThatThrownBy(() -> new CallerContext(null, withNan))
                .isInstanceOf(QueryValidationException.class)
                .hasMessageContaining("有限值");

            Map<String, Object> withInfinity = Map.of("bad", Double.POSITIVE_INFINITY);
            assertThatThrownBy(() -> new CallerContext(null, withInfinity))
                .isInstanceOf(QueryValidationException.class);

            Map<String, Object> withMutableNumber = Map.of("bad", new java.util.concurrent.atomic.AtomicInteger(1));
            assertThatThrownBy(() -> new CallerContext(null, withMutableNumber))
                .as("可变 Number 实现不是 JSON 值——白名单外拒绝（防御性复制不放大可变对象）")
                .isInstanceOf(QueryValidationException.class)
                .hasMessageContaining("JSON");

            Map<String, Object> withCustomNumber = Map.of("bad", new java.util.concurrent.atomic.AtomicLong(1));
            assertThatThrownBy(() -> new CallerContext(null, withCustomNumber))
                .isInstanceOf(QueryValidationException.class);
        }

        @Test
        void should_acceptJsonValueShapes_whenWellFormed() {
            Map<String, Object> nestedMap = Map.of("level", 2, "flag", true);
            Map<String, Object> source = Map.of(
                "str", "v", "int", 1, "long", 2L, "bool", false,
                "short", (short) 3, "bigInt", java.math.BigInteger.TWO,
                "bigDec", new java.math.BigDecimal("1.5"),
                "list", List.of("a", 3, false, List.of("deep")),
                "map", nestedMap);

            CallerContext context = new CallerContext(null, source);

            assertThat(context.attributes()).containsKeys("str", "int", "long", "bool", "short", "bigInt", "bigDec", "list", "map");
            assertThat((List<Object>) context.attributes().get("list")).hasSize(4);
        }

        @Test
        void should_rejectConstruction_whenAttributesContainMutableNumberSubclass() {
            assertThatThrownBy(() -> new CallerContext(null, Map.of("bad", new MutableBigDecimal("1.5"))))
                .as("BigDecimal 可变子类经 instanceof 白名单混入并保留原引用——须精确类型拒绝")
                .isInstanceOf(QueryValidationException.class)
                .hasMessageContaining("JSON");
            assertThatThrownBy(() -> new CallerContext(null, Map.of("bad", new MutableBigInteger("2"))))
                .isInstanceOf(QueryValidationException.class)
                .hasMessageContaining("JSON");
            assertThatThrownBy(() -> new CallerContext(null,
                Map.of("nested", Map.of("bad", new MutableBigDecimal("1.5")))))
                .as("嵌套 Map 内同白名单")
                .isInstanceOf(QueryValidationException.class);
            assertThatThrownBy(() -> new CallerContext(null,
                Map.of("list", List.of(new MutableBigInteger("2")))))
                .as("嵌套 List 内同白名单")
                .isInstanceOf(QueryValidationException.class);
        }

        @Test
        void should_rejectConstruction_whenAttributesContainCycles() {
            List<Object> selfList = new ArrayList<>();
            selfList.add(selfList);
            assertThatThrownBy(() -> new CallerContext(null, Map.of("list", selfList)))
                .isInstanceOf(QueryValidationException.class)
                .hasMessageContaining("循环");

            Map<String, Object> selfMap = new LinkedHashMap<>();
            selfMap.put("self", selfMap);
            assertThatThrownBy(() -> new CallerContext(null, selfMap))
                .isInstanceOf(QueryValidationException.class)
                .hasMessageContaining("循环");

            Map<String, Object> outer = new LinkedHashMap<>();
            List<Object> inner = new ArrayList<>();
            outer.put("inner", inner);
            inner.add(outer);
            assertThatThrownBy(() -> new CallerContext(null, outer))
                .isInstanceOf(QueryValidationException.class)
                .hasMessageContaining("循环");
        }

        @Test
        void should_filterNullKeysAndValues_whenCopyingAttributes() {
            Map<String, Object> source = new LinkedHashMap<>();
            source.put("valid", "v");
            source.put("nullValue", null);
            source.put(null, "nullKey");
            source.put("nullElements", new ArrayList<>(java.util.Arrays.asList("a", null, "b")));

            CallerContext context = new CallerContext(null, source);

            assertThat(context.attributes()).containsOnlyKeys("valid", "nullElements");
            assertThat((List<Object>) context.attributes().get("nullElements")).containsExactly("a", "b");
        }
    }

    @Nested
    class ResultContracts {

        @Test
        void should_notExposeAuthorizationBoolean_whenResultIsNotFinalDecision() {
            // 清单/范围/原始行/候选收集都不是对具体业务请求的最终许可；在线准入只回答「可否进入操作」
            for (Class<?> type : List.of(ResourceListResult.class, RawFactsResult.class, ScopeResult.class,
                AdmissionCandidatesResult.class, AdmissionCheckResult.class)) {
                List<String> methodNames = java.util.Arrays.stream(type.getMethods())
                    .map(java.lang.reflect.Method::getName).toList();
                assertThat(methodNames).as(type.getSimpleName()).doesNotContain("allowed", "isAllowed");
            }
        }

        @Test
        void should_enforceReasonPresenceContract_whenBuildingOutcomes() {
            LocalDateTime at = LocalDateTime.of(2026, 12, 9, 10, 0);
            assertThat(new DecisionOutcome("k1", true, null, List.of(), List.of(), false, null).reason()).isNull();
            assertThatThrownBy(() -> new DecisionOutcome("k1", true, DenyReason.NO_PERMISSION, List.of(), List.of(), false, null))
                .as("允许结果不携带拒绝原因").isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new DecisionOutcome("k1", false, null, List.of(), List.of(), false, null))
                .as("拒绝结果必须携带原因").isInstanceOf(IllegalArgumentException.class);
            assertThat(new AdmissionCheckResult("e", at, true, null).mayEnter()).isTrue();
            assertThatThrownBy(() -> new AdmissionCheckResult("e", at, true, AdmissionCheckResult.Reason.NO_CANDIDATE))
                .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new AdmissionCheckResult("e", at, false, null))
                .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void should_keepResultMapsInRequestOrderAndImmutable() {
            DecisionOutcome first = new DecisionOutcome("k1", true, null, List.of(), List.of(), false, null);
            DecisionOutcome second = new DecisionOutcome("k2", false, DenyReason.NO_PERMISSION, List.of(), List.of(), false, null);
            DecisionBatchResult batch = new DecisionBatchResult("e", LocalDateTime.of(2026, 12, 9, 10, 0),
                new LinkedHashMap<>(Map.of("k1", first, "k2", second)));
            assertThat(batch.outcomes().keySet()).containsExactlyInAnyOrder("k1", "k2");
            assertThat(batch.outcome("k2")).isEqualTo(second);
            assertThatThrownBy(() -> batch.outcomes().put("k3", first))
                .isInstanceOf(UnsupportedOperationException.class);
        }
    }

    /** BigDecimal/BigInteger 非 final——持可变字段的子类用于锁「白名单精确类型判断」边界。 */
    private static final class MutableBigDecimal extends java.math.BigDecimal {
        MutableBigDecimal(String val) {
            super(val);
        }
    }

    private static final class MutableBigInteger extends java.math.BigInteger {
        MutableBigInteger(String val) {
            super(val);
        }
    }
}
