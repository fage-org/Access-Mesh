package cn.ac.fage.accessmesh.access.infrastructure;

import cn.ac.fage.accessmesh.common.lock.RedisTransactionLocks;
import org.redisson.api.RedissonClient;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 树结构写路径分布式锁（T-PERM-044：四棵树 move 并发成环窗口收口）。
 * <p>
 * 角色/组织/菜单/资源实体四棵树的「查子孙 → 校验不成环 → 改 parent」为 check-then-act，
 * 两个写请求同瞬交叉移动同一子树时双双通过校验、双双落库形成 parent 环。环落库后
 * 子孙/祖先递归 CTE 与内存祖先链遍历不收敛（连接挂死 / JVM 死循环），本锁消除窗口本身：
 * 同一 (树, 租户) 的 parent 写路径在同一把锁上串行，后进锁者校验时能看到先进锁者已提交的
 * parent 关系，环无法落库。
 * </p>
 * <p>
 * 实现选型（2026-09-04 定案变更：原 advisory lock 方案改为 Redisson）：Redisson 有界等待获取，
 * 租约传 -1（不设固定 leaseTime），由 watchdog 自动续期（默认 30s、每 10s 续），防持锁进程崩溃后死锁；
 * <b>释放挂 {@code TransactionSynchronization.afterCompletion}</b>——事务 commit/rollback 后
 * 同线程回调 unlock，堵死「解锁先于提交」缝隙（unlock 若写在事务方法体内，与 AOP 代理的
 * 实际提交之间存在空隙，后进锁者校验读不到未提交数据，窗口复现）。unlock 失败仅告警，
 * 由 watchdog 停止后的 lease TTL 兜底释放。
 * </p>
 * <p>
 * 等待有界（T-ACCESS-166，阶段一评审加固）：同一事务内所有树写锁与主体锁共享一份总等待预算
 * {@code accessmesh.lock.wait-timeout}（默认 8s），串行取多把锁不再放大为 N 倍；预算耗尽抛
 * {@link cn.ac.fage.accessmesh.common.lock.LockBusyException}，事务回滚并由
 * {@link LockBusyExceptionHandler} 映射为 HTTP 409 + 并发繁忙码——持锁事务滞留时并发请求
 * 不再无限排队耗尽 Servlet 线程与数据库连接。取锁与持锁耗时经
 * {@link LockObserveSupport} 记录（同事务同锁只记一次）。
 * </p>
 * <p>
 * 已知边界（定案接受）：①watchdog 依赖与 Redis 的连接——网络分区/JVM 长暂停超 30s 无续期
 * 时锁被逐出而事务仍在跑，窗口复现；②Redis 不可用时取锁失败即写入口失败
 * （fail-closed；跳锁等于窗口大开，不可选）。正确性依赖 READ_COMMITTED（PG 语句级快照，
 * 拿到锁后的校验查询可见他人已提交数据）；若改 REPEATABLE_READ 需把锁提到事务外层。
 * </p>
 * <p>
 * 锁 key：{@code accessmesh:tree-write-lock:{treeKey}:{tenantId}}（Redisson 可重入锁，
 * 同一事务可能嵌套调用（如 sync 编排层与共同保存入口 {@code saveAll} 各调一次，T-ACCESS-058 起）；
 * 每次调用各自注册独立的
 * afterCompletion 释放（N 次加锁 N 次解锁，天然配平），但语义上锁保护窗口以首次调用起、
 * 事务结束止，勿在嵌套调用中依赖重入叠加保护范围。
 * </p>
 */
@Component
public class TreeWriteLockSupport {

    private static final String LOCK_KEY_PREFIX = "accessmesh:tree-write-lock:";

    /** 树标识（锁 key 分段；显式编号，枚举顺序调整不改变 key） */
    public enum TreeLockTarget {
        ABSTRACT_ROLE(1),
        SYS_ORG(2),
        SYS_MENU(3),
        RESOURCE_ENTITY(4);

        final int key;

        TreeLockTarget(int key) {
            this.key = key;
        }

        /** 锁 key 的树段（供锁行为探测/诊断复用同一 key 空间） */
        public int key() {
            return key;
        }
    }

    private final RedissonClient redissonClient;
    private final LockProperties lockProperties;
    private final LockObserveSupport lockObservation;

    public TreeWriteLockSupport(RedissonClient redissonClient,
                                LockProperties lockProperties,
                                LockObserveSupport lockObservation) {
        this.redissonClient = redissonClient;
        this.lockProperties = lockProperties;
        this.lockObservation = lockObservation;
    }

    /**
     * 对指定树获取本租户的写锁（有界等待，watchdog 自动续期），须在持有该树 parent 写入的
     * 事务内、任何树结构校验查询之前调用；锁在事务 commit/rollback 后经 afterCompletion 释放。
     * 等待超过 {@code accessmesh.lock.wait-timeout} 仍未取得时抛
     * {@link cn.ac.fage.accessmesh.common.lock.LockBusyException}，调用方不得跳锁继续写入。
     * <p>
     * 必须在事务内调用：事务外调用时没有事务边界承载释放时机（本方法 fail-fast 拒绝），
     * 锁只能靠 lease TTL 兜底过期、保护范围与业务写入脱节。
     * </p>
     */
    public void lockTreeWrites(Long tenantId, TreeLockTarget target) {
        String key = lockKey(tenantId, target);
        Duration budget = lockObservation.remainingWaitBudget("tree:" + key, lockProperties.waitTimeout());
        Duration effectiveWait = budget != null ? budget : lockProperties.waitTimeout();
        long started = lockObservation.start();
        RedisTransactionLocks.lock(redissonClient, key, effectiveWait);
        lockObservation.acquired("tree:" + key, tenantId, started);
    }

    /**
     * 构造 (树, 租户) 的锁 key——探测/诊断与 {@link #lockTreeWrites} 共用同一 key 空间的
     * 唯一入口（前缀与分段格式只在此定义，测试不得裸拼）。
     */
    public static String lockKey(Long tenantId, TreeLockTarget target) {
        return LOCK_KEY_PREFIX + target.key + ":" + tenantId;
    }
}
