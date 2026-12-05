package cn.ac.fage.accessmesh.access.contract;

import cn.ac.fage.accessmesh.access.audit.aop.OperationLog;
import cn.ac.fage.accessmesh.access.auth.service.impl.PlatformAccountAppServiceImpl;
import cn.ac.fage.accessmesh.access.auth.service.impl.PlatformAuthAppServiceImpl;
import cn.ac.fage.accessmesh.access.tenant.service.impl.TenantAppServiceImpl;
import cn.ac.fage.accessmesh.access.user.service.impl.UserWriteAppServiceImpl;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.expression.spel.standard.SpelExpressionParser;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 平台写入口审计标注守卫（T-ACCESS-164 后口径：{@link OperationLog} 只服务平台审计）。
 * <p>
 * 双向锁：
 * </p>
 * <ul>
 *   <li><b>平台写入口全覆盖</b>：三个平台写 AppService（租户开通/改名/启停/首管理员密码重置、
 *       平台账号管理、平台改密）声明的每个公开方法，要么登记在 {@link #NON_WRITE_METHODS}
 *       （登录/读/登出，不产生成功审计），要么标注 {@link OperationLog} 且动作、目标类型、
 *       目标 ID 合法——漏标注即失败尝试无审计（成功审计在业务事务内，失败补记只能靠切面）。</li>
 *   <li><b>租户侧零标注</b>：base 包内其他主代码类的方法都不得标注 {@link OperationLog}
 *       ——租户侧入口级操作日志已随租户旧审计移除，注解回潮即违规。</li>
 *   <li><b>登记无死条目</b>：{@link #NON_WRITE_METHODS} 每一项都必须对应现存方法，
 *       防止方法删除后登记滞留。</li>
 * </ul>
 */
class AppServiceOperationLogCoverageTest {

    private static final String BASE_PACKAGE = "cn.ac.fage.accessmesh.access";

    /** 平台写入口：成功审计（业务事务内 record）与失败/PENDING 补记（切面）的唯一承载类。 */
    private static final List<Class<?>> PLATFORM_WRITE_SERVICES = List.of(
        TenantAppServiceImpl.class,
        PlatformAccountAppServiceImpl.class,
        PlatformAuthAppServiceImpl.class
    );

    /** 平台入口的非写方法（不产生成功审计，不标注 {@link OperationLog}）。 */
    private static final Set<String> NON_WRITE_METHODS = Set.of(
        "TenantAppServiceImpl#page",
        "TenantAppServiceImpl#detail",
        "PlatformAccountAppServiceImpl#page",
        "PlatformAuthAppServiceImpl#captcha",
        "PlatformAuthAppServiceImpl#login",
        "PlatformAuthAppServiceImpl#logout",
        "PlatformAuthAppServiceImpl#me"
    );

    /** 平台审计的目标类型：平台账号与租户（sys_tenant 目标 ID 解析为目标租户）。 */
    private static final Set<String> PLATFORM_TARGET_TYPES = Set.of("sys_tenant", "platform_account");

    private final SpelExpressionParser parser = new SpelExpressionParser();

    @Test
    void shouldGuardPlatformWriteEntryAnnotations() {
        List<String> violations = new ArrayList<>();
        Set<String> seenNonWrite = new TreeSet<>();

        for (Class<?> service : PLATFORM_WRITE_SERVICES) {
            for (Method method : service.getDeclaredMethods()) {
                if (!Modifier.isPublic(method.getModifiers()) || method.isSynthetic() || method.isBridge()) {
                    continue;
                }
                String where = service.getSimpleName() + "#" + method.getName();
                OperationLog opLog = method.getAnnotation(OperationLog.class);
                if (opLog == null) {
                    if (NON_WRITE_METHODS.contains(where)) {
                        seenNonWrite.add(where);
                    } else {
                        violations.add(where + " 平台写入口未标注 @OperationLog（失败尝试将无审计）");
                    }
                    continue;
                }
                if (NON_WRITE_METHODS.contains(where)) {
                    violations.add(where + " 登记为非写方法却标注了 @OperationLog");
                }
                assertValidContract(where, opLog, violations);
            }
        }
        Set<String> stale = new TreeSet<>(NON_WRITE_METHODS);
        stale.removeAll(seenNonWrite);
        for (String entry : stale) {
            violations.add(entry + " 登记为非写方法但方法不存在（请从 NON_WRITE_METHODS 移除）");
        }

        assertEquals(List.of(), violations,
            () -> "平台审计标注违规: " + String.join("; ", violations));
    }

    @Test
    void shouldRejectOperationLogOutsidePlatformWriteServices() {
        List<Class<?>> classes = productionClasses();
        // 扫描面自证：租户写 AppService 在扫描面内（防排除条件把主代码一并排除），测试类不在
        //（切面单测的被测方法按设计带 @OperationLog）
        assertTrue(classes.contains(UserWriteAppServiceImpl.class), "base 包扫描应覆盖租户写 AppService");
        assertTrue(classes.stream().noneMatch(clazz -> clazz.getSimpleName().endsWith("Test")),
            "测试类不得进入扫描面");

        List<String> violations = new ArrayList<>();
        for (Class<?> clazz : classes) {
            for (Method method : clazz.getDeclaredMethods()) {
                if (method.getAnnotation(OperationLog.class) != null) {
                    violations.add(clazz.getName() + "#" + method.getName()
                        + " 租户业务方法不得标注 @OperationLog（注解只服务平台审计）");
                }
            }
        }

        assertEquals(List.of(), violations,
            () -> "租户侧 @OperationLog 回潮: " + String.join("; ", violations));
    }

    private void assertValidContract(String where, OperationLog opLog, List<String> violations) {
        if (!opLog.action().matches("[A-Z][A-Z0-9_]+")) {
            violations.add(where + " action='" + opLog.action() + "' 非大写事件码");
        }
        if (!PLATFORM_TARGET_TYPES.contains(opLog.targetType())) {
            violations.add(where + " targetType='" + opLog.targetType() + "' 非平台审计目标类型");
        }
        if (opLog.targetId() == null || opLog.targetId().isBlank()) {
            violations.add(where + " targetId 为空");
        } else {
            try {
                parser.parseExpression(opLog.targetId());
            } catch (RuntimeException e) {
                violations.add(where + " targetId 非法 SpEL: " + e.getMessage());
            }
        }
    }

    private static Class<?> load(String className) {
        try {
            return Class.forName(className, false, AppServiceOperationLogCoverageTest.class.getClassLoader());
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("无法加载扫描到的类: " + className, e);
        }
    }

    /**
     * base 包内的主代码类，不含三个平台写入口（由另一用例逐方法校验）。排除方式与
     * {@link HttpApiPathSnapshotTest#controllerClasses()} 同款：嵌套类与 test-classes 下的测试类。
     */
    private static List<Class<?>> productionClasses() {
        Set<String> allowed = new HashSet<>();
        for (Class<?> service : PLATFORM_WRITE_SERVICES) {
            allowed.add(service.getName());
        }
        ClassPathScanningCandidateComponentProvider scanner =
            new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter((metadataReader, metadataReaderFactory) -> true);
        Set<String> seenAllowed = new HashSet<>();
        List<Class<?>> classes = new ArrayList<>();
        for (BeanDefinition bd : scanner.findCandidateComponents(BASE_PACKAGE)) {
            String className = bd.getBeanClassName();
            if (allowed.contains(className)) {
                seenAllowed.add(className);
                continue;
            }
            if (className.contains("$")) {
                continue;
            }
            Class<?> clazz = load(className);
            java.net.URL location = clazz.getProtectionDomain().getCodeSource().getLocation();
            if (location != null && location.toString().contains("test-classes")) {
                continue;
            }
            classes.add(clazz);
        }
        assertTrue(seenAllowed.containsAll(allowed), "base 包扫描应覆盖三个平台写 AppService");
        return classes;
    }
}
