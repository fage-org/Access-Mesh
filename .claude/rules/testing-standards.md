---
name: testing-standards
description: >-
  测试标准规范。
  Rule type: ALWAYS — applies to all testing code changes.
  Covers: TDD workflow, coverage thresholds, test independence, mocking, naming,
  edge cases, behavior testing, library testing, test data factories,
  AccessMesh project track ownership (unit / testcontainers via ItInfra / e2e module)
  and deterministic timing patterns (no bare-sleep margins).
origin: project
metadata:
  project: AccessMesh
  version: "1.0.0"
---

# 测试标准规范

## 1. TDD 工作流

**MUST** 遵循 RED-GREEN-REFACTOR 循环：

1. **RED**: 先写失败的测试
2. **GREEN**: 用最少的代码让测试通过
3. **REFACTOR**: 重构代码，保持测试通过

既有测试的等价精简无需制造与行为无关的失败；先运行原证据，再核对重构后的案例与断言。补缺口或替代安全边界、真实事务等高风险证据时，以目标错误变体证明断言有效，编译错误、环境故障与未发现测试不算 RED。真实数据库约束按 §10 的 PG 轨验证，不由单元 Mock 替代。

```java
// ✅ 正确 — TDD 流程
// Step 1 (RED): 先写测试（getRole 未命中返回 null——与 list 空分页同口径，T-PERM-022；ROLE_NOT_FOUND 仅用于写路径）
@Test
void shouldReturnNullWhenRoleNotFound() {
    assertNull(roleService.getRole(1L, "GHOST", "ext-1"));
}

// Step 2 (GREEN): 实现最小代码
public RoleResp getRole(Long tenantId, String roleTypeCode, String roleExternalId) {
    Integer roleType = typeResolutionService.resolveTypeValue(tenantId, "role_type", roleTypeCode);
    if (roleType == null) {
        return null;
    }
    AbstractRole role = abstractRoleMapper.selectOneByQuery(/* tenantId + roleType + externalId */);
    return role != null ? toRoleResp(role) : null;
}

// Step 3 (REFACTOR): 提取私有加载方法，主流程收敛
public RoleResp getRole(Long tenantId, String roleTypeCode, String roleExternalId) {
    return toNullableResp(loadRole(tenantId, roleTypeCode, roleExternalId));
}

// ❌ 禁止 — 先写实现后补测试
public RoleResp getRole(Long tenantId, Long roleId) {
    // 已有实现...
}
// 之后才写测试（往往只覆盖 happy path）
@Test
void shouldReturnRole() {
    // 只测试正常情况
}
```

```typescript
// ✅ 正确 — Vue 组件 TDD
// Step 1 (RED): 先写测试
it("should show error when name is empty", async () => {
  const wrapper = mount(UserForm);
  await wrapper.find('input[name="name"]').setValue("");
  await wrapper.find("form").trigger("submit");
  expect(wrapper.find(".error-message").text()).toContain("名称不能为空");
});

// Step 2 (GREEN): 实现验证逻辑
const validateName = (name: string) => {
  if (!name.trim()) {
    errors.name = "名称不能为空";
    return false;
  }
  return true;
};
```

## 2. 测试覆盖率

**SHOULD** 保持业务逻辑代码 80%+ 测试覆盖率。

下表和排除示例仅指无自定义行为的纯样板，不豁免 DTO 校验/序列化 wire shape、配置绑定/装配及安全门禁。适用性覆盖遵守 `docs/design/project-rules.md`，不为每层复制同一矩阵，也不以精简降低已有门槛。

```yaml
# ✅ 正确 — 覆盖率配置示例 (JaCoCo)
coverage:
  target: 80%
  exclude:
    - "**/controller/**"      # Controller 层可选
    - "**/dto/**"             # DTO 纯数据类无需测试
    - "**/config/**"          # 配置类无需测试
    - "**/Application.java"   # 启动类无需测试

# ✅ 正确 — 覆盖率配置示例 (pytest-cov)
[tool.coverage.run]
source = ["src"]
omit = ["*/tests/*", "*/__init__.py"]

[tool.coverage.report]
fail_under = 80
```

| 代码类型               | 是否需要测试 | 说明                    |
| ---------------------- | ------------ | ----------------------- |
| AppService 业务逻辑    | ✅ 必须      | 核心业务逻辑            |
| DomainService 领域规则 | ✅ 必须      | 领域规则验证            |
| Controller 参数适配    | ⚠️ 可选      | 可通过集成测试覆盖      |
| DTO / VO / Request     | ❌ 不需要    | 纯数据类                |
| Configuration          | ❌ 不需要    | 配置类                  |
| Mapper 接口            | ⚠️ 可选      | MyBatis-Flex 生成的接口 |

## 3. 测试独立性

**MUST** 确保测试可按任意顺序独立运行，**禁止**测试间共享可变状态。

明确有序的业务旅程（如 bootstrap 初始化→登录→冲突）以整条旅程为隔离单元，须显式声明顺序并独占数据/清理；不能将这一边界扩展为任意单测共享状态。容器与静态状态隔离继续遵守 §10。

```java
// ✅ 正确 — 每个测试独立准备数据
@Test
void shouldCreateRole() {
    RoleCreateReq req = new RoleCreateReq(null, "role-custom", "ext-admin", "管理员角色", null, null);
    roleService.createRole(TENANT_ID, req, OPERATOR_ID);
}

@Test
void shouldDeleteRole() {
    Long roleId = createTestRole("temp");
    roleService.deleteRole(TENANT_ID, roleId);
}

// ❌ 禁止 — 共享可变状态
private static Long sharedRoleId;  // WRONG

@BeforeAll
static void setup() {
    sharedRoleId = createTestRole("shared");
}

@Test
void test1() {
    roleService.deleteRole(TENANT_ID, sharedRoleId);  // 修改共享状态
}

@Test
void test2() {
    roleService.getRole(TENANT_ID, "role-custom", "shared-ext");  // 依赖 test1 执行顺序
}
```

```typescript
// ✅ 正确 — Vue 组件测试独立
beforeEach(() => {
  wrapper = mount(UserForm, { props: { user: { name: "test" } } });
});

afterEach(() => {
  wrapper.unmount();
});
```

## 4. Mock 外部依赖

单元测试 **MUST** Mock 被测边界外的依赖，**禁止** Mock 被测单元本身。真实 SQL、事务、约束或框架接线就是被测对象时，应使用对应集成轨；本节示例与 Mock 表不要求将 PG/Redis 集成测试改为 Mock。

```java
// ✅ 正确 — Mock 外部依赖
@ExtendWith(MockitoExtension.class)
class RoleManageAppServiceTest {
    @Mock
    private AbstractRoleMapper abstractRoleMapper;

    @Mock
    private QueryGate queryGate;  // 判定面门面（T-PERM-089 起唯一入口，内部经判定执行器 `DecisionExecutor`）

    @InjectMocks
    private RoleManageAppServiceImpl roleManageAppService;  // 被测单元（不 Mock）

    @Test
    void shouldCreateRole() {
        when(queryGate.hasPermissionByCode(any(), any(), any(), any(), any()))
            .thenReturn(true);

        RoleResp result = roleManageAppService.createRole(TENANT_ID, req, OPERATOR_ID);

        assertThat(result.id()).isEqualTo(1L);
    }
}

// ❌ 禁止 — Mock 被测单元
RoleManageAppService service = mock(RoleManageAppService.class);  // WRONG
when(service.createRole(any())).thenReturn(response);  // 测试的不是真实代码
```

| 类型          | 是否 Mock  | 说明                     |
| ------------- | ---------- | ------------------------ |
| 数据库        | ✅ Mock    | 使用 @Mock 或内存数据库  |
| 外部 API/服务 | ✅ Mock    | Mock WebClient, Feign 等 |
| 文件系统      | ✅ Mock    | Mock File, Path 操作     |
| 被测单元本身  | ❌ 不 Mock | 使用真实实例             |
| 值对象/DTO    | ❌ 不 Mock | 使用真实实例             |

## 5. 测试命名规范

**MUST** 使用描述性测试名称，清晰表达测试意图和预期结果。

命名模式：`should_[expected_behavior]_when_[condition]`

```java
// ✅ 正确 — 描述性命名
@Test
void shouldThrowException_whenViewPermissionDenied() {
    // 安全拒绝（VIEW 门禁不过）断言 SecurityException；getRole 未命中返回 null 是
    // 另一分支（T-PERM-022 同口径），须拆独立用例（授权通过 + 查询为空 → assertNull）
    when(queryGate.hasPermissionByCode(any(), any(), eq(ROLE), any(), eq(VIEW)))
        .thenReturn(false);

    assertThatThrownBy(() -> roleService.getRole(TENANT_ID, "role-custom", "ext-1"))
        .isInstanceOf(SecurityException.class);
}

@Test
void shouldReturnRole_whenUserHasViewPermission() {
    when(queryGate.hasPermissionByCode(any(), any(), eq(ROLE), eq(String.valueOf(roleId)), eq(VIEW)))
        .thenReturn(true);

    RoleResp result = roleService.getRole(TENANT_ID, "role-custom", "ext-1");

    assertThat(result).isNotNull();
}

// ❌ 禁止 — 无意义命名
@Test
void testCreate() { }  // 测试什么？

@Test
void test1() { }  // 完全无意义
```

```typescript
// ✅ 正确 — Vue 组件测试命名
describe("UserForm", () => {
  it("should emit save event when form is valid", () => {});
  it("should show error when name is empty", () => {});
  it("should disable submit button while submitting", () => {});
});
```

## 6. 边界条件测试

**MUST** 测试边界条件和异常场景，**禁止**只测试 happy path。

对公开业务接口，**SHOULD** 断言公开异常语义：业务拒绝优先断言 `BizException`，安全拒绝断言 `SecurityException`，技术故障断言 `SystemException`。仅在私有 helper、enum/factory、框架适配层的编程契约校验中断言 `IllegalArgumentException` / `IllegalStateException`。

```java
// ✅ 正确 — 完整测试边界条件
@Nested
class CreateRole {

    @Test
    void shouldCreateRole_whenValidInput() {
        // Happy path
    }

    @Test
    void shouldThrowException_whenNameIsNull() {
        RoleCreateReq req = new RoleCreateReq(null, "role-custom", "ext-1", null, null, null);
        assertThatThrownBy(() -> roleService.createRole(TENANT_ID, req, OPERATOR_ID))
            .isInstanceOf(BizException.class);
    }

    @Test
    void shouldThrowException_whenNameIsEmpty() {
        RoleCreateReq req = new RoleCreateReq(null, "role-custom", "ext-1", "", null, null);
        assertThatThrownBy(() -> roleService.createRole(TENANT_ID, req, OPERATOR_ID))
            .isInstanceOf(BizException.class);
    }

    @Test
    void shouldThrowException_whenNameTooLong() {
        String longName = "a".repeat(256);
        RoleCreateReq req = new RoleCreateReq(null, "role-custom", "ext-1", longName, null, null);
        assertThatThrownBy(() -> roleService.createRole(TENANT_ID, req, OPERATOR_ID))
            .isInstanceOf(BizException.class);
    }

    @Test
    void shouldThrowException_whenDuplicateName() {
        createTestRole("admin");
        RoleCreateReq req = new RoleCreateReq(null, "role-custom", "ext-2", "admin", null, null);
        assertThatThrownBy(() -> roleService.createRole(TENANT_ID, req, OPERATOR_ID))
            .isInstanceOf(BizException.class);
    }
}
```

| 类型       | 示例                     |
| ---------- | ------------------------ |
| 空值       | null, Optional.empty()   |
| 空集合     | List.of(), Set.of()      |
| 边界值     | Integer.MAX_VALUE, 0, -1 |
| 字符串边界 | "", " ", 超长字符串      |
| 重复值     | 主键冲突，唯一索引冲突   |
| 状态冲突   | 已删除，已禁用           |
| 权限边界   | 无权限，部分权限         |

## 7. 测试行为而非实现

**MUST** 优先测试公开行为（输入/输出），**禁止**仅为锁住偶然私有实现细节而测试。稳定架构边界、禁止副作用、调用阻断与契约要求的锁序是有效证据，应在能可靠发现违规的层验证；不能因它们涉及调用或结构而机械删除。

```java
// ✅ 正确 — 测试行为（公开 API）
@Test
void shouldReturnUserRoleCount_whenQueryPermissions() {
    Long userId = createTestUser("user1");
    Long roleId = createTestRole("admin");
    assignRole(userId, roleId);

    Map<Long, Set<SubjectDomainService.RawHolding>> holdings = subjectDomainService.batchResolveRawHoldings(
        TENANT_ID, Set.of(userId)
    );

    assertThat(holdings.get(userId)).extracting(SubjectDomainService.RawHolding::roleId).contains(roleId);
}

// ❌ 禁止 — 测试私有实现细节
@Test
void shouldCallCacheWhenQueryRoles() {
    subjectDomainService.resolveEffectiveRoles(TENANT_ID, userId);  // 仅作反例；生产代码仅限 engine.kernel 调用
    verify(cacheService).get(any());  // 内部缓存实现可能改变
}

// ❌ 禁止 — 测试私有方法
@Test
void testPrivateMethod() throws Exception {
    Method method = SubjectDomainServiceImpl.class.getDeclaredMethod("buildCacheKey", Long.class);
    method.setAccessible(true);  // 反射测试私有方法是脆弱的
}
```

```typescript
// ✅ 正确 — Vue 组件测试行为
it("should emit save event when form is submitted", async () => {
  const wrapper = mount(UserForm, { props: { user: testUser } });
  await wrapper.find("form").trigger("submit");

  expect(wrapper.emitted("save")).toBeTruthy();
});

// ❌ 禁止 — 测试组件内部状态
it("should set internalLoading to true", async () => {
  expect(wrapper.vm.internalLoading).toBe(true); // 组件可能重构
});
```

## 8. 不测试第三方代码

**MUST NOT** 测试第三方库/框架的功能。**SHOULD** 测试你对它们的集成和使用方式。

```java
// ❌ 禁止 — 测试库功能
@Test
void testArrayListAdd() {
    List<String> list = new ArrayList<>();
    list.add("test");
    assertThat(list).hasSize(1);  // JDK 已测试，浪费时间
}

@Test
void testMyBatisFlexQuery() {
    QueryWrapper qw = QueryWrapper.create().where(Tables.ABSTRACT_ROLE.ID.eq(1L));
    assertThat(qw).isNotNull();  // 无意义
}

// ✅ 正确 — 测试你的集成代码
@Test
void shouldMapRoleEntityToResponse() {
    AbstractRole role = new AbstractRole();
    role.setId(1L);
    role.setName("admin");

    RoleResp response = RoleMapper.toResponse(role);  // 你的转换逻辑

    assertThat(response.id()).isEqualTo(1L);
}
```

| 类型                             | 是否需要测试 |
| -------------------------------- | ------------ |
| JDK/标准库                       | ❌ 不需要    |
| 框架核心 (Spring, Vue)           | ❌ 不需要    |
| 工具库 (Guava, @pureadmin/utils) | ❌ 不需要    |
| 你的业务逻辑                     | ✅ 必须      |
| 你的组件                         | ✅ 必须      |
| 你的集成代码                     | ✅ 必须      |

## 9. 测试数据工厂

**SHOULD** 优先使用工厂方法或 record 直接构造创建测试数据；当 DTO 已提供 `@Builder` 且直接构造会明显降低可读性时，可以使用 Builder，**避免**在每个测试中手动构造对象。

```java
// ✅ 正确 — 使用工厂方法
@Test
void shouldAssignRoleToUser() {
    Long userId = TestUserFactory.create("user1");
    Long roleId = TestRoleFactory.create("admin", permissions);

    userRoleService.assignRole(TENANT_ID, userId, roleId);

    assertThat(userRoleService.getUserRoles(TENANT_ID, userId)).contains(roleId);
}

// ✅ 正确 — 优先直接构造 record/不可变 DTO（RoleCreateReq 为六组件 record：parentId, roleTypeCode, externalId, name, sortOrder, extra）
@Test
void shouldCreateRoleWithCustomSettings() {
    RoleCreateReq req = new RoleCreateReq(null, "role-custom", "EXT-001", "admin", 0, null);

    roleService.createRole(TENANT_ID, req, OPERATOR_ID);
}

// ⚠️ Builder 仅适用于确已提供 @Builder 的 DTO/实体类型；RoleCreateReq 等 record DTO 无 builder——
// 下面的写法对 record DTO 不存在，照抄会编译失败：
// RoleCreateReq req = RoleCreateReq.builder().name("admin").build();  // ❌ RoleCreateReq 无 builder

// ❌ 禁止 — 每个测试手动构造对象
@Test
void test1() {
    AbstractRole role = new AbstractRole();
    role.setId(1L);
    role.setTenantId(TENANT_ID);
    role.setName("admin");
    // ... 很多字段重复设置
}

// ✅ 正确 — 测试数据工厂类
public class TestRoleFactory {
    public static Long create(String name) {
        return create(name, null);
    }

    public static Long create(String name, Long parentId) {
        RoleCreateReq req = new RoleCreateReq(parentId, "role-custom", null, name, null, null);

        RoleResp role = roleAppService.createRole(DEFAULT_TENANT_ID, req, DEFAULT_OPERATOR_ID);
        return role.id();
    }

    public static Long createWithDefaults() {
        return create("test-role-" + UUID.randomUUID().toString().substring(0, 8));
    }
}
```

```typescript
// ✅ 正确 — Vue 组件测试数据工厂
export function createTestUser(overrides: Partial<User> = {}): User {
  return {
    id: 1,
    name: "test-user",
    email: "test@example.com",
    roles: ["user"],
    ...overrides,
  };
}

// 使用
const user = createTestUser({ name: "admin", roles: ["admin"] });
```

<a id="test-tracks"></a>

## 10. 仓库测试基建与轨道归属（AccessMesh 项目级硬约束）

> 本节为测试轨道与编写约束的当前权威；运行命令见 AGENTS.md。历史选择依据保存于 `docs/archive/2026-09-26/` 两册快照，不能据历史抖动记录免查新回归。

### 10.1 轨道归属三选一

| 测试形态 | 归属 | 标识 |
|---|---|---|
| 单元/上下文测试（无真实容器） | 所在服务模块默认 execution | 无 |
| access-service 容器测试（真实 PG/Redis） | access-service 容器组 execution | `@Tag("testcontainers")` |
| example-service 容器测试（真实 PG） | example-service 容器组 execution | `@Tag("testcontainers")` |
| 跨服务 E2E（子进程拓扑：gateway/access/example 子进程 + 自起容器） | **仅 `e2e` 模块** | 模块整轨，`-DskipE2E` 开关 |

**禁止**把跨服务 E2E 类放进任何服务模块：服务模块为 E2E 声明跨服务 test 依赖会形成 reactor 依赖边，使 `mvn -T` 模块并行对重模块完全失效（T-ACCESS-031 实测：未拆分时 -T 525s ≈ 串行 522s，拆分后日常 269s）。

超大规模参数上限用例使用 `testcontainers-heavy` 标签。日常回归可 `-DskipHeavyIT=true`，任务收口必须跑 heavy 与 E2E；具体命令见 [AGENTS](../../AGENTS.md#常用命令开发阶段预估)。测试 Gateway 白名单中的普通用户自服务端点时，MockMvc 夹具模拟该路径的真实转发：密钥头与 Bearer 令牌，不额外注入用户/租户/签名头绕过会话解析。其他链路按自身真实转发契约构造，不能扩大本项头形态限制。[来源](../../docs/archive/2026-09-26/decision-registry-before.md)（原第 157 行）及[历史记录](../../docs/archive/2026-09-26/decision-registry-history.md)（原第 37 行）。

### 10.2 容器测试必须复用共享基建（禁按类自起容器）

PG 生命周期与 fork 槽位共用 `test-support` 测试源码，由服务模块的 test-source 引入，不发布测试支持模块或依赖其他服务 test-jar。access 门面仍为 `ItInfra`：IAM 模板库由与应用同款的 Flyway 迁移建成（含租户 1 基线夹具，`PgTestInfra` 自身不绑定迁移工具），并负责 Redis 分库；example 使用 `ExamplePgInfra`，仍原样加载 example DDL，不启动 Redis 或 IAM 模板。各模块维护自己的 schema 验收与独立 `testcontainers` execution，`skipTestcontainers` 对两者均适用。

使用 FlexTransactionManager 时，测试夹具的直接 JdbcTemplate 写入不能被当作 Mapper 事务的回滚证据；夹具应独立清理，或通过同一受管 Mapper 事务写入。回滚验收必须实际走生产 Mapper 并独立核对数据库结果，不能仅给测试方法加 `@Transactional` 就宣称 JDBC 夹具也回滚。

当前权威 schema 采用 PG-only 校验（T-ACCESS-072），access-service 的唯一 DDL 编辑源是 Flyway 迁移脚本 `access-service/src/main/resources/db/migration/`（T-ACCESS-163）：日常非容器轨不再执行 H2 适配 DDL。DDL 变更须按所属服务定向运行并确认实际执行、零 skip——access-service 跑 `AccessServiceSchemaPostgresTest`（Flyway 实跑结构验收）与 `FlywayEmptyDatabaseBootPgIT`（应用连空库启动迁移），example 跑 `ExampleSchemaPgIT`；Docker 不可用时不能宣称 DDL 已验证。新增 `V<n>` 迁移脚本时同步调整这两类的迁移计数断言（空库迁移执行数、`flyway_schema_history` 行集），不得留旧值。H2 上下文没有 Flyway 支持模块，须以 `spring.flyway.enabled=false` 关闭应用启动自动迁移；连接池钉死为 1 条的上下文同理（Flyway 启动校验同时占主连接与迁移连接两条，如 `LoginSessionPgIT`）。此处不移除其他 H2 上下文，也不改变双 execution 隔离。

```java
// ❌ 错误 — 自起容器对 + 类内自行执行迁移脚本（T-ACCESS-030 前旧形态，28 类 × 15-30s 冗余基建）
@Container
static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine") ...;
@BeforeAll
static void setupSchema() { /* 自行执行迁移脚本 */ }

// ✅ 正确 1（推荐，标准模板库且无 @MockitoBean/@MockitoSpyBean/特殊属性）— 共享 Spring 上下文基类：
// 同 fork 复用 1 个 Spring Boot 上下文，类间由 SharedPgItResetListener 执行 TRUNCATE + 重建租户 1 基线 + Redis FLUSHDB
class SomethingPgIT extends SharedPgItBase {
    // 禁止再声明 @SpringBootTest / @DirtiesContext / @DynamicPropertySource / @TestPropertySource
}

// ✅ 正确 2（含 @MockitoBean/@MockitoSpyBean、特殊属性或空库迁移的类）— 独立上下文 + 模板克隆库：
@Tag("testcontainers")
@Testcontainers(disabledWithoutDocker = true)
class SpecialSomethingPgIT {
    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        ItInfra.register(registry, SpecialSomethingPgIT.class);   // 标准通道：Flyway 建成的模板克隆库
        // 空库自建局部表的偏差类才用：ItInfra.register(registry, X.class, false)（同时关闭应用侧 Flyway）；
        // 验证「应用自身迁移空库」才用：ItInfra.registerEmptyDatabase(registry, X.class)
    }
}
```

- 标准无 Mock/无特殊属性的容器测试优先继承 `SharedPgItBase`（同 fork 复用 Spring 上下文，减少重复冷启动）；确需 `@MockitoBean`、`@MockitoSpyBean`、独立连接池/配置覆盖或空库启动的类保留独立 `@DynamicPropertySource`。
- 测试用 PG 容器启用 `fsync=off, synchronous_commit=off, full_page_writes=off`（仅测试容器），本地还可通过 `-Dtest.useLocalInfra=true`（配合 `tools/test-fast.ps1 -InfraAction up` 的 `55432`/`56379` 独立测试容器）跳过 Testcontainers 探测。
- 独立上下文类内裸 JDBC 用 `ItInfra.jdbcUrl(X.class)` / `username()` / `password()` / `redisPassword()` / `redisDatabase(X.class)` 访问器，禁自行拼接容器地址或硬编码静态密码常量。
- fork 并行（默认 `it.forkCount=2`，`useLocalInfra` 下可安全提至 `3..4`——槽位最多 4 个，模块并行下两个模块的容器组重叠、fork 总数超过槽位时，多出的 fork 有界等待其他模块释放槽位（`-Dit.slotWaitMillis`，默认 15 分钟，设 0 恢复立即失败）；`e2e` 默认 `e2e.forkCount=3`，CI 传 `-De2e.forkCount=1`）与库/索引隔离由 ItInfra + pom 承担，测试作者不需要也不得干预。
- 定向或全量跑容器组后核 `Skipped: 0` 并与 surefire XML 交叉：fork 并行下单个 fork 的 Docker 探测偶发失败（`Could not find a valid Docker environment`）时，该 fork 分到的 `@Testcontainers(disabledWithoutDocker = true)` 类整体 Skipped 且仍 BUILD SUCCESS（2026-11-30 T-PERM-126、2026-12-05 T-ACCESS-166 两次实证，配置齐全也会抖）。出现即以 `-Dit.forkCount=1` 串行复跑定性，该次结果不得记为通过。

进程隔离是约束：SaManager 的 JVM 静态状态使线程级测试类并行不可用，不改成 JUnit 线程并行。fork 槽位由 user.home 文件锁分配，Redis 按槽位独占逻辑库段；具体布局以 ItInfra 为准，不恢复共享/奇偶分段。默认 forkCount=2，必要时 `-Dit.forkCount=1` 串行。Docker 客户端 `api.version=1.44` 兼容配置沿 access-service/e2e pom 保留，缺失可能使 Docker 29+ 的容器轨被误判不可用而跳过；升级客户端时再复核。[来源](../../docs/archive/2026-09-26/decision-registry-before.md)（原第 51、52 行）。

### 10.3 时序/并发用例禁裸 sleep 余量

`-T 1C` 模块并行负载会击穿固定 sleep 余量（实证两例：租约接管 sleep 1200ms 对 1s 租约仅 200ms 余量、失效竞态 delayElement(150ms)+sleep(50)）——时序关系必须用确定性机制表达：

```java
// ❌ 错误 — 靠固定余量赌调度
TimeUnit.MILLISECONDS.sleep(1200);
Integer attempt = mapper.tryClaimExecution(...);
assertThat(attempt).isEqualTo(2);

// ✅ 正确 — 有界轮询（等条件成立，deadline 兜底）
long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
Integer attempt = null;
while (attempt == null && System.nanoTime() < deadline) {
    attempt = mapper.tryClaimExecution(...);
    if (attempt == null) TimeUnit.MILLISECONDS.sleep(200);
}
assertThat(attempt).as("5s 内应满足前置条件").isEqualTo(2);

// ✅ 正确 — CompletableFuture 提交闸门（被测窗口确定性命中：先发失效事件，再放行旧提交）
CompletableFuture<Void> gate = new CompletableFuture<>();
// 被测方持有: Mono.just(stale).delayUntil(v -> Mono.fromFuture(gate));
invalidator.evict(event);   // 先于旧提交发出（确定性）
gate.completeAsync(() -> null);  // 离当前线程放行，防内联自锁
```


---

**记住**: 测试即文档。好的测试清晰展示代码应该如何使用。保持测试简洁、可读、可维护。
