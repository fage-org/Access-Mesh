# T-ACCESS-151 审计饱和与事务连接占用验证证据

- **日期**：2026-11-04
- **基线**：工作树基于 `cc32aa46e`（任务卡登记基线 `44e5b03e2` 之后，验证对象生产代码零改动——`git diff` 主源码为空）
- **载体**：
  - 容器轨新增 `access-service/src/test/java/cn/ac/fage/accessmesh/access/audit/AuditSaturationPgIT.java`（四场景 + DataSource 记录包装）
  - 单测补充 `QueryAuditAndTraceTest.should_resubmitRolePairEvidence_withinDedupWindow_afterFailureRolledBackMark`（去重标记失败回滚，红跑实证）
- **运行命令与结果**：
  - `mvn test -pl access-service -Dtest=AuditSaturationPgIT -DskipE2E=true -DskipHeavyIT=true`（2026-11-04）：**Tests run: 4, Failures: 0, Errors: 0, Skipped: 0**（29.71s，真实 PG/Redis via ItInfra；外评处置后复跑，本文数据取自该次转储）
  - `mvn test -pl access-service -Dtest=QueryAuditAndTraceTest -DskipTestcontainers=true`（2026-11-04）：**Tests run: 23, Failures: 0**（含新用例；外评处置与产物新鲜度修正后复跑）
  - 红跑实证：临时移除 `QueryAuditCollector` 失败分支 `rolePairNotified.invalidate(dedupKey)` 后定向运行新用例 **1 Failure**（断言有效），随后恢复（temp 备份恢复，`git diff` 主源码为空核实；恢复踩坑：copy 带回旧 mtime 致增量编译沿用变异 class，源码级核对不暴露——touch 源文件强制重编并 javap 核对字节码 invalidate 回位后复跑绿）
  - codex sol 外评处置（2026-11-04，报告按定规不入库）：P2×3 直修——C 场景阻塞判据加严（要求外层连接已持有时的第二次获取，区分首次借连接防假绿）、日志收集器改并发安全容器（异步 worker 写/断言线程读）、场景收尾补 worker 闸门完成等待与探针执行器 awaitTermination（防串扰下一场景）；P3×1 直修——量化口径订正（本文 B/C 行已区分获取等待/持有重叠/释放后即时获得）；过度设计裁剪——移除常驻 StackWalker 栈捕获与阶段标记输出；Awaitility 替换轮询建议**撤回**（全仓无该依赖与先例，引新依赖违背避免过度设计）。处置后上列两命令复跑全绿。

## 验证环境（测试参数特化）

| 项 | 值 | 说明 |
|---|---|---|
| Hikari maximum-pool-size | 2 | 外层事务 1 + 第二连接 1 即饱和 |
| Hikari connection-timeout | 2000ms | D 场景超时实测值（LoginSessionPgIT 先例为 500ms，本类放宽给 C 场景释放窗口留余量） |
| 异步审计池（accessAsyncExecutor） | core=1 / max=1 / queue=0 | 第二个提交即触发拒绝→CallerRuns |
| 观测手段 | 测试侧 BeanPostProcessor 包装 DataSource | 记录线程×连接获取/释放时序（2026-11-04 用户确认） |
| 证据行断言 | ItInfra 直连 JDBC | 不占被测 Hikari 池 |

**事务语义前提（javap 实证 mybatis-flex-spring 1.11.8）**：`FlexTransactionManager` 直接继承 `AbstractPlatformTransactionManager`，`doBegin` 仅登记 ThreadLocal 事务 xid（`TransactionalManager.startTransactional`），连接由 mapper 语句惰性获取并在事务期持有；**JdbcTemplate 写入不参与 flex 事务**（自动提交独立落库）——业务标记行经 `OperationLogMapper`（生产同型路径）写入。初版测试用 JdbcTemplate 落业务标记行导致四场景全败（标记行自动提交不占事务连接），该事实已写入测试类 Javadoc 防复发。

## 验收①：外层事务资源保留 + 实际提交线程（场景 A/B）

| 场景 | 实测时序（事件转储） | 结论 |
|---|---|---|
| A 异步正常路径 | main +0ms 取连接A（业务标记 mapper 写）；access-async-1 +3ms 取连接B（REQUIRES_NEW 证据提交，等待 0ms）**期间 main 连接A未释放**（+30ms 外层回滚后才释放）；外层回滚后标记行消失、证据行仍在 | 外层资源保留成立；提交线程=access-async-*（池线程）；REQUIRES_NEW 独立短事务提交，不随外层回滚丢失 |
| B CallerRuns 事务内降级 | main +1ms 连接A；+22ms 同线程第二连接 ACQUIRE_START → +36ms ACQUIRED（获取等待 14ms=池扩第二物理连接耗时），**overlap=true（同线程双连接）**；+43ms 内层提交释放B；+44ms 外层提交释放A；WARN「降级为同步执行」捕获 | 降级路径实测成立：同一业务线程在持有外层事务连接期间再取第二连接——第二连接**获取等待 14ms**＋**双连接持有重叠 ≈7ms**（+36ms 取得→+43ms 释放）；鉴权线程被同步落库阻塞全程 ≈22ms（+22ms 进入→+44ms 外层提交，随池状况可增长） |

## 验收③：第二连接等待与恢复结果（场景 C/D）

| 场景 | 实测时序 | 结论 |
|---|---|---|
| C 有界等待→恢复 | 闸门占唯一 worker；main +0ms 预占池连接（可释放闸门）；probe +1ms 外层连接；probe +6ms 第二次获取 ACQUIRE_START（确定性阻塞判据：外层连接已持有时的第二次获取进入未返回，区分首次借连接）；main +33ms 释放闸门；probe +33ms ACQUIRED（**获取等待共 27ms，全程在释放前阻塞；释放与获得同毫秒**，overlap=true）；+37ms 外层提交释放 | 池饱和时第二连接有界等待（等待全部发生在占用期），连接释放后即时获得并提交；外层事务不受影响正常提交；阻塞判据不依赖裸 sleep |
| D 全饱和超时（异步路径） | main +0ms 预占；probe +2ms 外层连接（持有至 +4235ms）；access-async-1 +5ms ACQUIRE_START → **+2016ms ACQUIRE_FAILED（等待 2011ms，SQLTransientConnectionException）**；ERROR「异步方法 asyncRecordLog 执行失败」捕获；证据行不落库；标记行正常提交 | 实测故障形态：全饱和下证据提交失败=尽力而为丢失（不宣称持久必达），AsyncUncaughtExceptionHandler ERROR 告警，业务事务完全隔离 |

### 实测新发现：饱和失败的异常翻译路径再取一条连接（进程级首次）

D 场景转储捕获第二次 worker 获取尝试（+2190ms ACQUIRE_START → +4200ms ACQUIRE_FAILED，再等 2010ms），调用栈：

```text
FlexDataSource.getConnection <- DataSourceUtils.fetchConnection <- DataSourceUtils.doGetConnection
<- DataSourceUtils.getConnection <- JdbcUtils.extractDatabaseMetaData <- SQLErrorCodesFactory.resolveErrorCodes
```

- **机制**：首个饱和失败经 mybatis-spring `MyBatisExceptionTranslator` 翻译时，`SQLErrorCodesFactory` 首次解析需读 `DatabaseMetaData` → 再次从同一饱和池取连接 → 再等满一个 connection-timeout。SQLErrorCodesFactory 按 DataSource 实例缓存错误码，**该额外等待为进程级一次性**（后续失败走缓存）。
- **生产参数推算**：仓库内 Hikari 无显式配置（Spring Boot 默认 max=10 / connection-timeout=30s，test profile 为 4）→ 生产首个饱和失败总时延可达 **~60s**（30s 插入超时 + 30s 翻译取元数据超时）；线程占用同样拉长（异步 worker 被占 60s）。后续失败不再叠加。
- **定性**：原报告未覆盖；不改变尽力而为语义（最终仍失败+告警），但显著放大首个饱和失败的时延与线程占用。是否纳入 T-ACCESS-152 修复范围待用户决定。

## 验收②：失败告警、去重标记、请求关联与异常隔离

| 项 | 证据 | 形态 |
|---|---|---|
| 失败告警（降级） | B 场景 WARN「异步任务线程池已满…降级为同步执行」（AsyncConfig 拒绝处理器） | 容器轨实测捕获 |
| 失败告警（异步失败） | D 场景 ERROR「异步方法 asyncRecordLog 执行失败」（AsyncUncaughtExceptionHandler） | 容器轨实测捕获 |
| 去重标记 | `QueryAuditAndTraceTest` 新用例：角色对证据首次提交失败 → invalidate 回滚 → 同 1h 窗口第二次执行重新提交成功；红跑实证（移除 invalidate 后用例红） | 单测回归锁（此前零覆盖） |
| 请求关联 | A 场景断言 operation_log.request_id = 提交时显式传入值（引擎链路为 OperatorContext.getRequestId() 于提交线程求值后传参，已有单测锁）；request_id 为 NOT NULL 且落库兜底合成 UUID（AuditDomainServiceImpl.resolveRequestId） | 容器轨+单测 |
| 异常隔离 | D 场景：证据提交超时失败后业务事务正常提交（标记行在）；单测 `should_swallowSubmissionFailure...`（既有）锁引擎侧提交失败不覆盖主结果/主异常 | 容器轨+单测 |
| 证据持久必达 | D 场景证据行不落库——**明确不宣称必达**（尽力而为语义与设计一致） | 容器轨 |

## 同型提交路径盘点（定位其他同型提交路径）

汇入同一 `accessAsyncExecutor` + `asyncRecordLog`（@Async + REQUIRES_NEW）的路径共四条：

| 路径 | 调用时是否可能在外层事务内 | 饱和分析覆盖 |
|---|---|---|
| `QueryAuditCollector.submit`（查询证据） | **是**——业务方法事务内调 queryGate/engine，execute finally 提交期外层事务尚占连接（本验证主对象） | 直接实测（A–D） |
| `PermissionConflictDomainServiceImpl:196`（快照链冲突通知） | 取决于调用方上下文（自身无 @Transactional；快照装载多在引擎请求线程=可能事务内） | 共享同一池/落点，饱和行为同构 |
| `OperationLogAspect:202`（入口级操作日志） | **否**——切面定序 `@Order(LOWEST_PRECEDENCE - 1)` 先于事务拦截器，提交时外层事务已提交、连接已释放 | 无连接重叠；仅共享池容量 |
| `GatewayAuditAppServiceImpl:27`（网关拒绝审计入口） | 否（无事务入口） | 仅共享池容量 |

登录日志 `AuthAppServiceImpl.safeRecordLoginLog` 为事务结束后**同步**写 + 异常隔离（T-ACCESS-117），不经异步池，非同型。

## 可达风险与实测故障区分

| 分类 | 内容 |
|---|---|
| **可达风险（实测成立、无故障）** | ① 事务内触发证据提交时异步线程取第二连接（A：等待 0ms，池有空闲即成立且无害）；② CallerRuns 降级时鉴权线程同线程双连接（B：获取等待 14ms＋双连接持有重叠 ~7ms，鉴权线程被同步落库阻塞时长随池状况）；③ 短时饱和有界等待可恢复（C：等待 27ms 全程在释放前阻塞，释放后即时获得） |
| **实测故障（尽力而为语义内）** | 全饱和超时：证据丢失（2011ms 等待后 SQLTransientConnectionException）+ ERROR 告警 + 业务隔离成立（D） |
| **生产触达条件（推算，非实测）** | 生产 Hikari=Boot 默认 10 连接/30s 超时、异步池 4/16/队列1000：需 ≥10 并发业务事务占满连接池且其间发生冲突证据提交；CallerRuns 需 16 线程+1000 队列全满（现实序：连接池先耗尽，B 形态先于 CallerRuns 出现的概率极低，但 C/D 形态不受队列保护——@Async 提交本身立即返回，连接等待发生在 worker 线程） |
| **新发现（放大器）** | 首个饱和失败叠加异常翻译取连接（进程级一次性，生产 ~60s/首个失败） |

## 与 T-ACCESS-152 的衔接（方案差异，交用户）

T-ACCESS-152 已确认方向：查询证据改**专属小型有界异步通道**（饱和/关闭放弃本次提交并告警计失败，不在鉴权线程落库）；普通操作日志保留 CallerRuns。本验证对 152 的输入：

1. B 场景实证「共享池 CallerRuns 降级会把审计落库搬进鉴权线程并双连接占用」——支持专属通道方案的既有动机。
2. **C 场景新输入**：即便专属通道消除 CallerRuns，全饱和下 worker 线程的连接等待仍会发生（专属通道饱和放弃的是提交，但**提交成功后的连接获取等待**是否也要设界/放弃，152 的「饱和场景不再造成所选方案声明要消除的连接等待」验收句需明确覆盖哪一段）。
3. **异常翻译双段等待**：是否纳入 152 范围（候选处置：接受为已知边界并记录，或在 152 一并处理）。
4. 生产参数事实（Hikari 无显式配置=默认 10/30s）是否随 152 显式化（容量核对是 152 验收第一条的一部分）。

**用户拍板（2026-11-04）**：

- 验证证据与结论确认；T-ACCESS-151 回写收口（done），解锁 T-ACCESS-152。
- 上述第 2 项取**最小口径**：T-ACCESS-152 验收句「不再造成连接等待/响应阻塞」消除的是 CallerRuns 形态的鉴权线程同步落库与同线程双连接占用；专属通道 worker 线程的连接获取等待保留为尽力而为（等满 connection-timeout 后放弃＋告警计失败），不另设独立短超时。
- 上述第 3 项取**已知边界**：异常翻译双段等待登记于服务架构锚点（不纳入 T-ACCESS-152 修复范围）；第 4 项生产池形态事实一并记录，容量显式化随 152 容量核对执行。

拍板落点：[服务架构·判定证据专属提交目标](../../../../../../design/access-service-architecture.md#query-evidence-submission)（饱和验证结论段）。
