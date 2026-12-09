package cn.ac.fage.accessmesh.access.architecture;

import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 能力包数据边界架构测试（T-ACCESS-033 按 capability-structure §8.4 重建，能力口径）。
 * <p>
 * 断言面 = mapper 包：能力包类不得依赖<b>其他能力包</b>的 mapper 包（能力包全组合，
 * <b>零容忍无白名单</b>——Q-009 收敛完成后终态，T-ACCESS-043~046 四批将 2026-09-13 冻结的
 * 19 类 30 边全量收敛为零；冻结期历史基线见 capability-structure §8.4 豁免 6 表）。
 * 跨能力实体/Service/DTO import 为既有普遍形态、不在断言面（§8.4 规则 1 口径）。
 * engine / projection / bootstrap / sync 非能力包，其豁免面见 §8.4 豁免 1-4，不在本规则对象内。
 * </p>
 * <p>
 * 另承载：① {@code *QueryMapper} 按类名匹配的只读前缀规则（§8.4 规则 3，
 * 整包规则随 application.query 解散而退役）；② 落位兜底断言——主源码全部类必须落在
 * 登记的顶层包、根包唯一例外为启动类（§8.4 规则 4，外评补充）。
 * </p>
 */
class QueryBoundaryArchitectureTest {

    private static final String BASE = "cn.ac.fage.accessmesh.access";

    /** 能力包（§8.1；sync/engine/projection/bootstrap/infrastructure 非能力包不在此列；platform 随 system_config 剥离清空） */
    static final List<String> CAPABILITY_PACKAGES = List.of(
        "auth", "user", "org", "menu", "role", "grant",
        "resource", "type", "domain", "rule", "audit", "tenant");

    /** 登记的顶层包（落位兜底断言的允许集合；§8.1） */
    static final List<String> TOP_LEVEL_PACKAGES = List.of(
        "auth", "user", "org", "menu", "role", "grant",
        "resource", "type", "domain", "rule", "audit", "tenant",
        "sync", "engine", "projection", "bootstrap", "infrastructure");

    private static JavaClasses classes;

    @BeforeAll
    static void importClasses() {
        classes = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_JARS)
            .importPackages(BASE);
    }

    /**
     * 能力包 Mapper 数据边界（§8.4 规则 1，能力包全组合，零容忍无白名单）。
     * <p>
     * 实现=字节码级依赖遍历（{@code getDirectDependenciesFromSelf} 覆盖 import 行与内联 FQCN
     * 全形态）：消费方能力包 → 他能力包 {@code {cap}.mapper} 的任何依赖即违规
     * （Q-009 收敛完成，冻结白名单退役为零容忍——无任何可注入豁免通道）。
     * 供 {@link AccessServiceArchitectureTest} 以同一规则文本复检（§8.4「同断言两处引用同一规则文本」）。
     * </p>
     */
    static void checkCapabilityMapperBoundary(JavaClasses imported) {
        Set<String> violations = new java.util.TreeSet<>();
        for (JavaClass clazz : imported) {
            String consumerCap = capabilityOf(clazz.getPackageName());
            if (consumerCap == null) {
                continue;
            }
            for (com.tngtech.archunit.core.domain.Dependency dep : clazz.getDirectDependenciesFromSelf()) {
                JavaClass target = dep.getTargetClass();
                String targetCap = mapperCapabilityOf(target.getPackageName());
                if (targetCap == null || targetCap.equals(consumerCap)) {
                    continue;
                }
                violations.add(outerClassName(clazz.getFullName()) + " -> " + outerClassName(target.getFullName())
                    + "（" + consumerCap + " 直读 " + targetCap + " mapper）");
            }
        }
        assertThat(violations).as("能力包互读他包 mapper（Q-009 收敛完成，零容忍无白名单）").isEmpty();
    }

    /** FQCN 包 → 所属能力包（能力包之一，否则 null） */
    private static String capabilityOf(String pkg) {
        String first = firstSegment(pkg);
        return first != null && CAPABILITY_PACKAGES.contains(first) ? first : null;
    }

    /** FQCN 包 → 其所属能力包（仅当包形如 {@code {cap}.mapper} 精确一层；否则 null） */
    private static String mapperCapabilityOf(String pkg) {
        String prefix = BASE + ".";
        if (!pkg.startsWith(prefix)) {
            return null;
        }
        String rest = pkg.substring(prefix.length());
        int firstDot = rest.indexOf('.');
        if (firstDot < 0 || !"mapper".equals(rest.substring(firstDot + 1))) {
            return null;
        }
        String first = rest.substring(0, firstDot);
        return CAPABILITY_PACKAGES.contains(first) ? first : null;
    }

    /** 嵌套类 FQCN（Outer$Inner）归一为外部类（无 $ 则原样） */
    private static String outerClassName(String fullName) {
        int dollar = fullName.indexOf('$');
        return dollar < 0 ? fullName : fullName.substring(0, dollar);
    }

    private static String firstSegment(String pkg) {
        String prefix = BASE + ".";
        if (!pkg.startsWith(prefix)) {
            return null;
        }
        String rest = pkg.substring(prefix.length());
        int firstDot = rest.indexOf('.');
        return firstDot < 0 ? rest : rest.substring(0, firstDot);
    }

    @Test
    @DisplayName("能力包不得直读其他能力包 mapper（全组合零容忍，Q-009 白名单已退役）")
    void capabilityPackagesMustNotReadOtherCapabilityMappers() {
        checkCapabilityMapperBoundary(classes);
    }

    @Test
    @DisplayName("*QueryMapper 接口方法只读前缀（按类名匹配，非整包——§8.4 规则 3）")
    void queryMapperMethodsAreReadOnly() {
        methods()
            .that().areDeclaredInClassesThat()
            .haveSimpleNameEndingWith("QueryMapper")
            .should().haveNameStartingWith("select")
            .orShould().haveNameStartingWith("count")
            .orShould().haveNameStartingWith("list")
            .because("专用 QueryMapper 只包含 SELECT，禁止写 SQL（写禁令的 XML 静态断言见 QueryMapperXmlContractTest；"
                + "按类名匹配避免误杀同包写 Mapper——§8.4 规则 3）")
            .check(classes);
    }

    @Test
    @DisplayName("落位兜底：主源码全部类落在 登记的顶层包（§8.4 规则 4，防漏行类静默残留旧包）")
    void allClassesMustResideInTopLevelPackages() {
        String[] allowed = TOP_LEVEL_PACKAGES.stream()
            .map(p -> "..access." + p + "..").toArray(String[]::new);
        classes()
            .that().resideInAPackage("..access..")
            .and().doNotHaveFullyQualifiedName(BASE + ".AccessServiceApplication")
            .should().resideInAnyPackage(allowed)
            .because("T-ACCESS-033 搬包后主源码只允许 登记的顶层包（§8.1），"
                + "残留旧包（admin/permission/application）即漏迁")
            .check(classes);
    }

    @Test
    @DisplayName("落位兜底（反向锁）：根包仅允许启动类存在")
    void rootPackageContainsOnlyApplicationClass() {
        classes()
            .that().resideInAPackage(BASE)
            .should().haveFullyQualifiedName(BASE + ".AccessServiceApplication")
            .because("根包唯一例外=启动类（architecture §2 锚点，e2e 以 FQCN 字符串引用）；"
                + "任何其他类落在根包即漏迁")
            .check(classes);
    }

    /**
     * QueryGate 薄门面约束（T-PERM-089，引擎实现 §3.1/§3.9）：getDenied 等四方法可留作薄门面，
     * 但门面仅依赖判定执行器与引擎共享词汇——禁止注入权限 Mapper、解析角色或调用条件/互斥服务
     * （依赖蔓延即门面退化为第二执行体，违反唯一执行主体）。
     */
    @Test
    @DisplayName("QueryGate 薄门面约束：仅依赖执行器与引擎共享词汇及基础设施工具，禁止 Mapper/DomainService 依赖")
    void queryGateMustRemainThinFacadeOverDecisionExecutor() {
        JavaClass gate = classes.stream()
            .filter(clazz -> clazz.getFullName().equals(BASE + ".engine.query.QueryGate"))
            .findFirst().orElseThrow(() -> new AssertionError("engine.query.QueryGate 未在主源码中找到"));
        Set<String> violations = new java.util.TreeSet<>();
        for (Dependency dep : gate.getDirectDependenciesFromSelf()) {
            String target = dep.getTargetClass().getFullName();
            if (target.startsWith("java.") || target.startsWith("org.springframework.")
                || target.startsWith(BASE + ".engine.query.")
                || target.startsWith(BASE + ".engine.kernel.")
                || target.startsWith(BASE + ".engine.executor.")
                || target.startsWith(BASE + ".infrastructure.")) {
                continue;
            }
            violations.add(target);
        }
        assertThat(violations)
            .as("QueryGate 允许依赖面=engine.query/kernel/executor 包 + JDK/Spring 基础设施；越界依赖（Mapper/DomainService/其他能力包）即门面增重（引擎实现 §3.1）")
            .isEmpty();
    }

    /** 混批协议壳的退役 FQCN（T-ACCESS-173 删除；engine.query 只保留 QueryGate）。 */
    static final Set<String> RETIRED_MIXED_BATCH_SHELL = Set.of(
        BASE + ".engine.query.QueryExecutionEngine",
        BASE + ".engine.query.QueryEngineConfiguration",
        BASE + ".engine.query.QueryRequest",
        BASE + ".engine.query.QueryRequestValidator",
        BASE + ".engine.query.QueryItem",
        BASE + ".engine.query.QueryResult",
        BASE + ".engine.query.QueryReadSupport",
        BASE + ".engine.query.QueryProjector",
        BASE + ".engine.query.RunState",
        BASE + ".engine.query.CandidateEvaluator",
        BASE + ".engine.query.Selection",
        BASE + ".engine.query.TargetSet",
        BASE + ".engine.query.TypeLevel",
        BASE + ".engine.query.GrantList",
        BASE + ".engine.query.OperationAdmission",
        BASE + ".engine.query.TypeFallback",
        BASE + ".engine.query.Inheritance",
        BASE + ".engine.query.Evaluation",
        BASE + ".engine.query.ConditionMode",
        BASE + ".engine.query.MutexMode",
        BASE + ".engine.query.OutputSpec",
        BASE + ".engine.query.FactDetail",
        BASE + ".engine.query.ReadOptions",
        BASE + ".engine.query.ListGrantRead",
        BASE + ".engine.query.ResultForm",
        BASE + ".engine.query.ItemResult",
        BASE + ".engine.query.DecisionResult",
        BASE + ".engine.query.GrantSetResult",
        BASE + ".engine.query.AdmissionResult",
        BASE + ".engine.query.EvaluationCoverage",
        BASE + ".engine.query.ResultDetails",
        BASE + ".engine.query.ScopeCoverageProjector");

    /**
     * 查询侧缓存消费入口（T-ACCESS-173）：有效角色、角色互斥、条件规则、权限互斥规则与
     * 类型码缓存的读取全部经下列领域入口；它们只能由共享内核 {@code engine.kernel} 调用，
     * 入口自身的声明与实现类除外。
     */
    static final Set<String> QUERY_CACHE_ENTRY_METHODS = Set.of(
        "resolveEffectiveRoles", "computeRoleMutex", "openBatchEvaluator", "openBatchMutexEvaluator",
        "batchResolveTypeValuesCached", "batchResolveTypeCodesCached");

    static final Set<String> QUERY_CACHE_ENTRY_OWNERS = Set.of(
        BASE + ".engine.core.SubjectDomainService",
        BASE + ".engine.core.SubjectDomainServiceImpl",
        BASE + ".engine.core.TypeResolutionService",
        BASE + ".engine.core.TypeResolutionServiceImpl",
        BASE + ".rule.service.domain.PermissionConflictDomainService",
        BASE + ".rule.service.domain.impl.PermissionConflictDomainServiceImpl",
        BASE + ".rule.service.domain.PermissionConditionDomainService",
        BASE + ".rule.service.domain.impl.PermissionConditionDomainServiceImpl");

    /**
     * 允许在 {@code engine.kernel} 之外访问 {@code AccessCacheCatalog.ROLE_PERM_SNAPSHOT} 的类：
     * 仅目录定义本身、提交后失效切面与启动期边界校验器——查询侧读取只允许 {@code engine.kernel}。
     */
    static final String ACCESS_CACHE_CATALOG = BASE + ".infrastructure.cache.AccessCacheCatalog";
    static final String ROLE_PERM_SNAPSHOT_FIELD = "ROLE_PERM_SNAPSHOT";
    static final Set<String> ROLE_PERM_SNAPSHOT_NON_KERNEL_OWNERS = Set.of(
        ACCESS_CACHE_CATALOG,
        BASE + ".infrastructure.PermissionChangeAspect",
        BASE + ".infrastructure.cache.PermCacheBoundaryValidator");

    /**
     * 旧执行体退役锁（T-PERM-092，引擎实现 §3.9 X04）：旧执行体与四旧 DTO 自主源码退出后
     * 不得回潮——任何形态的复活（含改名同形）都意味着第二执行主体或绕过引擎判定面。
     * 混批协议壳（T-ACCESS-173）同锁：其复活意味着第二套点查/清单/准入口径绕过共享内核的缓存与去重。
     * 供负向自证（夹具占用退役 FQCN）与主扫描面复用同一规则。
     */
    static void checkRetiredClassesAbsent(JavaClasses imported) {
        Set<String> retired = Set.of(
            BASE + ".engine.core.PermQueryEngine",
            BASE + ".engine.core.ResolveContext",
            BASE + ".engine.dto.PermQuery",
            BASE + ".engine.dto.PermResult",
            BASE + ".engine.dto.PermBatchQuery",
            BASE + ".engine.dto.PermBatchResult",
            BASE + ".grant.enums.TargetMode");
        Set<String> present = imported.stream()
            .map(JavaClass::getFullName)
            .filter(name -> retired.contains(name) || RETIRED_MIXED_BATCH_SHELL.contains(name))
            .collect(java.util.stream.Collectors.toCollection(java.util.TreeSet::new));
        assertThat(present)
            .as("旧执行体/四旧 DTO 已于 T-PERM-092 删除、混批协议壳已于 T-ACCESS-173 删除，主源码再现即退役回潮（引擎实现 §3.9）")
            .isEmpty();
    }

    /**
     * 查询侧缓存消费入口锁：{@link #QUERY_CACHE_ENTRY_METHODS} 只能从 {@code engine.kernel}
     * 调用（入口自身的声明与实现类除外）——在内核之外直接调用等于绕开内核另起一条读取路径
     * （缓存读写与请求内去重不再集中）。
     */
    static void checkQueryCacheEntriesConsumedFromKernel(JavaClasses imported, Set<String> kernelPackages) {
        Set<String> violations = new java.util.TreeSet<>();
        for (JavaClass clazz : imported) {
            String outer = outerClassName(clazz.getFullName());
            if (kernelPackages.contains(clazz.getPackageName()) || QUERY_CACHE_ENTRY_OWNERS.contains(outer)) {
                continue;
            }
            for (JavaMethodCall call : clazz.getMethodCallsFromSelf()) {
                String owner = call.getTargetOwner().getFullName();
                if (QUERY_CACHE_ENTRY_OWNERS.contains(owner) && QUERY_CACHE_ENTRY_METHODS.contains(call.getTarget().getName())) {
                    violations.add(outer + " -> " + owner + "." + call.getTarget().getName());
                }
            }
        }
        assertThat(violations)
            .as("查询侧缓存消费入口只允许 engine.kernel 调用（T-ACCESS-173）；内核之外直接调用即绕开共享内核")
            .isEmpty();
    }

    /**
     * 缓存入口锁的反向核对：每个被锁方法至少在一个 owner 类上真实声明。方法改名或删除后
     * {@link #QUERY_CACHE_ENTRY_METHODS} 留下死条目不会让正向扫描报错，只会让锁的覆盖面静默缩小。
     */
    static void checkCacheEntryMethodsDeclared(JavaClasses imported, Set<String> owners, Set<String> methods) {
        Set<String> declared = imported.stream()
            .filter(clazz -> owners.contains(clazz.getFullName()))
            .flatMap(clazz -> clazz.getMethods().stream())
            .map(JavaMethod::getName)
            .collect(java.util.stream.Collectors.toSet());
        assertThat(methods.stream().filter(method -> !declared.contains(method)).toList())
            .as("查询侧缓存消费入口白名单中的方法没有在任一 owner 类上声明（方法改名或删除后锁会静默缩小）")
            .isEmpty();
    }

    /**
     * 角色权限快照缓存目录锁：{@code AccessCacheCatalog.ROLE_PERM_SNAPSHOT} 在查询侧只能由
     * {@code engine.kernel} 消费（写侧失效切面与启动期边界校验器除外），防止内核之外直接经
     * {@code CacheService.get/getBatch} 读取角色快照。
     */
    static void checkRolePermSnapshotConsumedFromKernel(JavaClasses imported, Set<String> kernelPackages) {
        Set<String> violations = new java.util.TreeSet<>();
        for (JavaClass clazz : imported) {
            String outer = outerClassName(clazz.getFullName());
            if (kernelPackages.contains(clazz.getPackageName()) || ROLE_PERM_SNAPSHOT_NON_KERNEL_OWNERS.contains(outer)) {
                continue;
            }
            for (var access : clazz.getFieldAccessesFromSelf()) {
                if (ACCESS_CACHE_CATALOG.equals(access.getTargetOwner().getFullName())
                    && ROLE_PERM_SNAPSHOT_FIELD.equals(access.getTarget().getName())) {
                    violations.add(outer + " -> " + ACCESS_CACHE_CATALOG + "." + ROLE_PERM_SNAPSHOT_FIELD);
                }
            }
        }
        assertThat(violations)
            .as("ROLE_PERM_SNAPSHOT 查询侧只允许 engine.kernel 访问（除写侧失效与启动校验外禁止直接消费）")
            .isEmpty();
    }

    @Test
    @DisplayName("旧执行体退役锁：PermQueryEngine/四旧 DTO/TargetMode/ResolveContext 与混批协议壳不得存在于主源码（X04 双向锁）")
    void retiredLegacyEngineClassesMustNotBeReintroduced() {
        checkRetiredClassesAbsent(classes);
    }

    @Test
    @DisplayName("查询侧缓存消费入口锁：缓存读取入口与 ROLE_PERM_SNAPSHOT 只能由 engine.kernel 调用")
    void queryCacheEntriesMustBeConsumedFromKernelOnly() {
        checkQueryCacheEntriesConsumedFromKernel(classes, Set.of(BASE + ".engine.kernel"));
        checkRolePermSnapshotConsumedFromKernel(classes, Set.of(BASE + ".engine.kernel"));
    }

    // ------------------------------------------------------------------
    // 负向样例自证（§8.4：每条重建规则以负向样例证明仍能拒绝违规）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("负向自证：夹具违规边必被拒绝（规则有牙；白名单退役后零容忍）")
    void mapperBoundaryRuleRejectsUnwhitelistedEdge() {
        // 白名单退役后无真实存量边可裁剪——以测试源集夹具（menu.fixture.BoundaryViolationFixture，
        // 故意 import role.mapper.UserRoleMapper）经专用 ClassFileImporter 单独导入自证：
        // 零容忍规则必须拒绝该违规边（DO_NOT_INCLUDE_TESTS 使其永不进入主扫描面，双重不干扰）。
        JavaClasses fixture = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_JARS)
            .importPackages(BASE + ".menu.fixture");
        assertThat(fixture.size()).as("夹具类必须被导入").isGreaterThan(0);
        assertThatThrownBy(() -> checkCapabilityMapperBoundary(fixture))
            .isInstanceOf(AssertionError.class)
            .hasMessageContaining("UserRoleMapper");
    }

    @Test
    @DisplayName("负向自证：写方法前缀必被只读前缀规则拒绝")
    void readOnlyPrefixRuleRejectsWriteMethods() {
        // 用已知含写方法的 AbstractRoleMapper（insert/update 等）套用同一前缀规则形态，
        // 规则必须拒绝——证明前缀检测对写方法有牙。
        assertThatThrownBy(() -> methods()
            .that().areDeclaredInClassesThat()
            .haveFullyQualifiedName(BASE + ".role.mapper.AbstractRoleMapper")
            .should().haveNameStartingWith("select")
            .orShould().haveNameStartingWith("count")
            .orShould().haveNameStartingWith("list")
            .check(classes))
            .isInstanceOf(AssertionError.class);
    }

    @Test
    @DisplayName("负向自证：占用退役 FQCN 的夹具类必被退役锁拒绝（X04 锁有牙）")
    void retiredClassLockRejectsFixtureOccupyingRetiredFqcn() {
        // 测试源集夹具（engine.dto.PermResult，故意占用已退役 FQCN）经专用
        // ClassFileImporter 单独导入——退役锁必须拒绝（DO_NOT_INCLUDE_TESTS 使其
        // 永不进入主扫描面，双重不干扰；BoundaryViolationFixture 同款形态）。
        JavaClasses fixture = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_JARS)
            .importPackages(BASE + ".engine.dto");
        assertThat(fixture.size()).as("夹具包必须被导入").isGreaterThan(0);
        assertThatThrownBy(() -> checkRetiredClassesAbsent(fixture))
            .isInstanceOf(AssertionError.class)
            .hasMessageContaining("PermResult");
    }

    @Test
    @DisplayName("负向自证：占用混批协议壳退役 FQCN 的夹具类必被退役锁拒绝")
    void retiredClassLockRejectsFixtureOccupyingRetiredShellFqcn() {
        // 测试源集夹具（engine.query.QueryRequest，故意占用已退役的混批协议壳 FQCN）——
        // 退役锁必须按混批壳清单拒绝；同时证明 QueryGate 所在的 engine.query 包本身不被误杀。
        JavaClasses fixture = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_JARS)
            .importPackages(BASE + ".engine.query");
        assertThat(fixture.size()).as("夹具包必须被导入").isGreaterThan(0);
        assertThatThrownBy(() -> checkRetiredClassesAbsent(fixture))
            .isInstanceOf(AssertionError.class)
            .hasMessageContaining("engine.query.QueryRequest");
    }

    @Test
    @DisplayName("负向自证：缓存消费入口锁对内核之外的调用有牙，且入口白名单无陈旧条目")
    void queryCacheEntryLockRejectsCallsOutsideKernel() {
        // 测试源集夹具（architecture.fixture.CacheEntryBypassFixture，故意在内核之外调用
        // SubjectDomainService.resolveEffectiveRoles）经专用 ClassFileImporter 单独导入——
        // 入口锁必须按「内核之外调用」拒绝（DO_NOT_INCLUDE_TESTS 使其永不进入主扫描面）。
        JavaClasses fixture = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_JARS)
            .importPackages(BASE + ".architecture.fixture");
        assertThat(fixture.size()).as("夹具包必须被导入").isGreaterThan(0);
        assertThatThrownBy(() -> checkQueryCacheEntriesConsumedFromKernel(fixture, java.util.Set.of(BASE + ".engine.kernel")))
            .isInstanceOf(AssertionError.class)
            .hasMessageContaining("CacheEntryBypassFixture -> " + BASE + ".engine.core.SubjectDomainService.resolveEffectiveRoles");
        assertThatThrownBy(() -> checkRolePermSnapshotConsumedFromKernel(fixture, java.util.Set.of(BASE + ".engine.kernel")))
            .isInstanceOf(AssertionError.class)
            .hasMessageContaining("CacheEntryBypassFixture -> " + ACCESS_CACHE_CATALOG + "." + ROLE_PERM_SNAPSHOT_FIELD);
        // 双向锁：白名单里的每个入口类与快照字段都必须真实存在，每个被锁方法都必须真实声明——防止改名或删除后
        // 白名单留下死条目使锁静默缩小（claude 外评 P3）
        Set<String> present = classes.stream().map(JavaClass::getFullName).collect(java.util.stream.Collectors.toSet());
        assertThat(QUERY_CACHE_ENTRY_OWNERS.stream().filter(owner -> !present.contains(owner)).toList())
            .as("查询侧缓存消费入口白名单存在主源码中不存在的类")
            .isEmpty();
        assertThat(ROLE_PERM_SNAPSHOT_NON_KERNEL_OWNERS.stream().filter(owner -> !present.contains(owner)).toList())
            .as("ROLE_PERM_SNAPSHOT 白名单存在主源码中不存在的类")
            .isEmpty();
        assertThat(classes.get(ACCESS_CACHE_CATALOG).tryGetField(ROLE_PERM_SNAPSHOT_FIELD))
            .as("ROLE_PERM_SNAPSHOT 字段必须真实存在")
            .isPresent();
        checkCacheEntryMethodsDeclared(classes, QUERY_CACHE_ENTRY_OWNERS, QUERY_CACHE_ENTRY_METHODS);
        // 反向锁有牙：方法名不在任一 owner 类上声明（改名/删除后的死条目）必须被拒绝
        assertThatThrownBy(() -> checkCacheEntryMethodsDeclared(classes, QUERY_CACHE_ENTRY_OWNERS,
            java.util.Set.of("resolveEffectiveRoles", "renamedCacheEntry")))
            .isInstanceOf(AssertionError.class)
            .hasMessageContaining("renamedCacheEntry");
    }

    @Test
    @DisplayName("负向自证：不在允许集合的包必被落位断言拒绝")
    void residencyRuleRejectsClassesOutsideAllowedPackages() {
        // 把允许集合收窄为单包 user——其余 16 包全部类必被拒绝，证明兜底断言有牙。
        assertThatThrownBy(() -> classes()
            .that().resideInAPackage("..access..")
            .and().doNotHaveFullyQualifiedName(BASE + ".AccessServiceApplication")
            .should().resideInAnyPackage("..access.user..")
            .check(classes))
            .isInstanceOf(AssertionError.class);
    }

}
