package cn.ac.fage.accessmesh.access.architecture;

import cn.ac.fage.accessmesh.access.architecture.fixture.FootprintRecycleBypassFixture;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.core.domain.JavaMethodReference;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 资源行足迹回收边界（T-ACCESS-178，重构方案 §4.1 与 §5.1）：指向资源行的 API 映射行软删
 * （{@code ResourceApiMappingDomainService.softDeleteWithResources}）与授权行及 {@code depend_on}
 * 子权限回收（{@code RoleResourcePermissionDomainService.recycleGrantsOnResources}）这两个入口的
 * 生产调用方只允许是统一资源删除入口里的共享方法
 * （{@code ResourceDeletionDomainServiceImpl#recycleResourceFootprint}）。
 * <p>
 * 基于 ArchUnit 字节码级调用图与方法引用扫描（同 {@link QueryBoundaryArchitectureTest} 先例）：
 * 精确匹配目标归属类型与方法名、锁定到具体调用方方法，既防止同类其他方法（如 {@code deleteResources}）
 * 绕过共享方法，也防止实现类内部无限定符自调漏网或无关类同名方法误报。
 * </p>
 */
class ResourceFootprintRecycleBoundaryTest {

    private static final String BASE = "cn.ac.fage.accessmesh.access";
    static final String ALLOWED_CALLER =
        BASE + ".resource.service.domain.impl.ResourceDeletionDomainServiceImpl#recycleResourceFootprint";

    /** 被守护回收入口：方法名 -> 其接口与实现类全限定名集合。 */
    static final Map<String, Set<String>> GUARDED_ENTRIES;

    static {
        Map<String, Set<String>> map = new LinkedHashMap<>();
        map.put("softDeleteWithResources", Set.of(
            BASE + ".resource.service.domain.ResourceApiMappingDomainService",
            BASE + ".resource.service.domain.impl.ResourceApiMappingDomainServiceImpl"));
        map.put("recycleGrantsOnResources", Set.of(
            BASE + ".grant.service.domain.RoleResourcePermissionDomainService",
            BASE + ".grant.service.domain.impl.RoleResourcePermissionDomainServiceImpl"));
        GUARDED_ENTRIES = Map.copyOf(map);
    }

    private static JavaClasses classes;

    @BeforeAll
    static void importClasses() {
        classes = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_JARS)
            .importPackages(BASE);
    }

    @Test
    @DisplayName("映射行随行软删与授权回收两个入口的生产调用点都只有共享方法本身（方法级双向锁）")
    void footprintRecycleEntryPointsAreOnlyCalledByTheSharedMethod() {
        checkGuardedMethodsDeclared(classes, GUARDED_ENTRIES);
        checkCallersMatchExactly(classes, GUARDED_ENTRIES, Set.of(ALLOWED_CALLER));
    }

    @Test
    @DisplayName("负向自证：绕过共享方法的直接调用、方法引用与同类其他方法必被拒绝，无关同名方法不误报（规则有牙）")
    void boundaryLockRejectsBypassCallsMethodReferencesAndWrongMethods() {
        JavaClasses fixture = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_JARS)
            .importClasses(
                FootprintRecycleBypassFixture.class,
                FootprintRecycleBypassFixture.UnrelatedSameNameTarget.class);

        Map<String, Set<String>> callers = collectCallersByMethod(fixture, GUARDED_ENTRIES);
        String fixturePrefix = FootprintRecycleBypassFixture.class.getName() + "#";
        assertThat(callers.get("softDeleteWithResources"))
            .as("直接调用必被识别；无关类上的同名方法不得进入调用集")
            .containsExactly(fixturePrefix + "directMappingBypass");
        assertThat(callers.get("recycleGrantsOnResources"))
            .as("直接调用与方法引用均必被识别")
            .containsExactlyInAnyOrder(
                fixturePrefix + "directGrantBypass",
                fixturePrefix + "methodRefBypass");

        // 方法级粒度有牙：允许调用点改指同类的 deleteResources 时，现行生产调用点（recycleResourceFootprint）必被拒
        String wrongMethodOnSameClass =
            BASE + ".resource.service.domain.impl.ResourceDeletionDomainServiceImpl#deleteResources";
        assertThatThrownBy(() -> checkCallersMatchExactly(classes, GUARDED_ENTRIES, Set.of(wrongMethodOnSameClass)))
            .isInstanceOf(AssertionError.class)
            .hasMessageContaining("recycleResourceFootprint");

        // 反向声明锁有牙：方法改名或删除导致白名单留死条目时必被拒
        Map<String, Set<String>> renamed = Map.of(
            "renamedRecycleMethod",
            GUARDED_ENTRIES.get("recycleGrantsOnResources"));
        assertThatThrownBy(() -> checkGuardedMethodsDeclared(classes, renamed))
            .isInstanceOf(AssertionError.class)
            .hasMessageContaining("renamedRecycleMethod");
    }

    static void checkGuardedMethodsDeclared(JavaClasses imported, Map<String, Set<String>> guardedEntries) {
        Map<String, JavaClass> byName = imported.stream()
            .collect(Collectors.toMap(JavaClass::getFullName, c -> c, (a, b) -> a));
        for (Map.Entry<String, Set<String>> entry : guardedEntries.entrySet()) {
            String methodName = entry.getKey();
            for (String owner : entry.getValue()) {
                JavaClass ownerClass = byName.get(owner);
                assertThat(ownerClass)
                    .as("被守护入口的归属类型必须存在于主源码：%s", owner)
                    .isNotNull();
                boolean declared = ownerClass.getMethods().stream()
                    .map(JavaMethod::getName)
                    .anyMatch(methodName::equals);
                assertThat(declared)
                    .as("被守护入口方法 %s.%s 必须真实声明（改名或删除后锁不得静默缩小）", owner, methodName)
                    .isTrue();
            }
        }
    }

    static void checkCallersMatchExactly(JavaClasses imported,
                                         Map<String, Set<String>> guardedEntries,
                                         Set<String> allowedCallers) {
        Map<String, Set<String>> callersByMethod = collectCallersByMethod(imported, guardedEntries);
        for (String method : guardedEntries.keySet()) {
            assertThat(callersByMethod.getOrDefault(method, Set.of()))
                .as("%s 的生产调用点：多出调用点=绕过共享方法各自编排回收序列；缺少共享方法=入口失去唯一承接方", method)
                .isEqualTo(allowedCallers);
        }
    }

    /** 扫描字节码中的直接方法调用与方法引用，返回「被守护方法名 -> 调用点（外部类FQCN#方法名）集合」。 */
    static Map<String, Set<String>> collectCallersByMethod(JavaClasses imported,
                                                           Map<String, Set<String>> guardedEntries) {
        Map<String, Set<String>> callersByMethod = new TreeMap<>();
        for (JavaClass clazz : imported) {
            for (JavaMethodCall call : clazz.getMethodCallsFromSelf()) {
                recordIfGuarded(call.getOrigin(), call.getTargetOwner().getFullName(),
                    call.getTarget().getName(), guardedEntries, callersByMethod);
            }
            for (JavaMethodReference ref : clazz.getMethodReferencesFromSelf()) {
                recordIfGuarded(ref.getOrigin(), ref.getTargetOwner().getFullName(),
                    ref.getTarget().getName(), guardedEntries, callersByMethod);
            }
        }
        return callersByMethod;
    }

    private static void recordIfGuarded(JavaCodeUnit origin,
                                        String targetOwner,
                                        String targetMethod,
                                        Map<String, Set<String>> guardedEntries,
                                        Map<String, Set<String>> callersByMethod) {
        Set<String> owners = guardedEntries.get(targetMethod);
        if (owners != null && owners.contains(targetOwner)) {
            String callerSite = outerClassName(origin.getOwner().getFullName()) + "#"
                + normalizeLambdaMethodName(origin.getName());
            callersByMethod.computeIfAbsent(targetMethod, key -> new TreeSet<>()).add(callerSite);
        }
    }

    /** 嵌套类 FQCN（Outer$Inner）归一为外部类；无 $ 原样返回。 */
    private static String outerClassName(String fullName) {
        int dollar = fullName.indexOf('$');
        return dollar < 0 ? fullName : fullName.substring(0, dollar);
    }

    /** 若调用点在方法内联 lambda 中（如 lambda$recycleResourceFootprint$0），归属回宿主方法名。 */
    private static String normalizeLambdaMethodName(String name) {
        if (name.startsWith("lambda$")) {
            int secondDollar = name.indexOf('$', "lambda$".length());
            if (secondDollar > "lambda$".length()) {
                return name.substring("lambda$".length(), secondDollar);
            }
        }
        return name;
    }
}
