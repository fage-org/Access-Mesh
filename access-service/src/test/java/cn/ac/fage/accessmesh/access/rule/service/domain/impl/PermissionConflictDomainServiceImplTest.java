package cn.ac.fage.accessmesh.access.rule.service.domain.impl;

import tools.jackson.databind.json.JsonMapper;

import cn.ac.fage.accessmesh.common.cache.CacheService;
import cn.ac.fage.accessmesh.access.infrastructure.cache.AccessCacheCatalog;
import cn.ac.fage.accessmesh.access.rule.entity.PermissionConflictRule;
import cn.ac.fage.accessmesh.access.rule.enums.ConflictType;
import cn.ac.fage.accessmesh.access.type.service.domain.OperationPermissionDomainService;
import cn.ac.fage.accessmesh.access.rule.mapper.PermissionConflictRuleMapper;
import cn.ac.fage.accessmesh.access.rule.service.domain.PermissionConflictDomainService;
import cn.ac.fage.accessmesh.access.engine.core.SubjectDomainService;
import cn.ac.fage.accessmesh.access.support.FailingAppender;
import cn.ac.fage.accessmesh.access.support.LogCapture;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link PermissionConflictDomainServiceImpl} 互斥域测试。
 * <p>
 * PERM_MUTEX 剔除语义（两端同场双丢/I01 空规则短路/真实 triggeredRuleIds）由
 * {@code BatchPermMutexEvaluatorTest} 经批量评估器路径锁定——单条通知支线
 * filterPermMutex/computePermMutex 已随 T-PERM-092 裁剪删除。
 * 本类锁：T-PERM-063 filterRoleMutex 双删 + CONFLICT_DETECTED 日志去重限流
 * （旧实现双删静默无痕，日志断言在旧实现下必红）、授予前冲突检测（DB 直查）、
 * 存量双持查询（有效角色集收敛）。
 * </p>
 */
@ExtendWith(MockitoExtension.class)
class PermissionConflictDomainServiceImplTest {

    private static final Long TENANT = 1L;

    @Mock private PermissionConflictRuleMapper conflictRuleMapper;
    @Mock private CacheService cacheService;
    @Mock private OperationPermissionDomainService operationPermissionMapper;
    @Mock private SubjectDomainService subjectDomainService;

    private PermissionConflictDomainServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new PermissionConflictDomainServiceImpl(conflictRuleMapper, cacheService,
            JsonMapper.builder().configureForJackson2().build(), operationPermissionMapper,
            subjectDomainService);
    }

    /** T-PERM-075 窗口构造 helper（ISO-8601 字符串形态，null=无限端）。 */
    private cn.ac.fage.accessmesh.access.engine.core.SubjectDomainService.RawHolding holding(Long roleId, String from, String to) {
        return new cn.ac.fage.accessmesh.access.engine.core.SubjectDomainService.RawHolding(roleId,
            from == null ? null : java.time.LocalDateTime.parse(from),
            to == null ? null : java.time.LocalDateTime.parse(to));
    }

    /** 双删日志行（去掉固定尾注；尾注文案不在被锁范围）。 */
    private static List<String> dropped(LogCapture logs) {
        return logs.linesStartingWith("CONFLICT_DETECTED").stream()
            .map(line -> line.substring(0, line.indexOf(" (both roles"))).toList();
    }

    private static String droppedLine(long userId, String roles) {
        return "CONFLICT_DETECTED Role mutex dropped: tenantId=" + TENANT + ", userId=" + userId + ", roles=" + roles;
    }

    @Nested
    class RoleMutexFilterAndLogging {

        /** 双删命中记日志且去重：同用户同规则对窗口内重复快照不重复记（旧实现无日志，必红） */
        @Test
        void shouldDropBothRolesAndLogOncePerUserRuleWithinDedupWindow() {
            when(cacheService.get(AccessCacheCatalog.ROLE_MUTEX_RULE, TENANT, "all"))
                .thenReturn("[{\"first\":100,\"second\":200}]");

            try (var logs = LogCapture.warn(PermissionConflictDomainServiceImpl.class)) {
                Set<Long> first = service.filterRoleMutex(TENANT, 20L, Set.of(100L, 200L, 300L));
                assertEquals(Set.of(300L), first);

                Set<Long> second = service.filterRoleMutex(TENANT, 20L, Set.of(100L, 200L, 300L));
                assertEquals(Set.of(300L), second);

                assertEquals(List.of(droppedLine(20L, "100 vs 200")), dropped(logs));
            }
        }

        /** 不同用户/不同规则对各自记日志 */
        @Test
        void shouldLogAgainForDifferentUserOrPair() {
            when(cacheService.get(AccessCacheCatalog.ROLE_MUTEX_RULE, TENANT, "all"))
                .thenReturn("[{\"first\":100,\"second\":200},{\"first\":300,\"second\":400}]");

            try (var logs = LogCapture.warn(PermissionConflictDomainServiceImpl.class)) {
                service.filterRoleMutex(TENANT, 20L, Set.of(100L, 200L));
                service.filterRoleMutex(TENANT, 21L, Set.of(100L, 200L));
                service.filterRoleMutex(TENANT, 20L, Set.of(300L, 400L));

                assertEquals(List.of(droppedLine(20L, "100 vs 200"), droppedLine(21L, "100 vs 200"),
                    droppedLine(20L, "300 vs 400")), dropped(logs));
            }
        }

        /** 单侧在场不构成互斥：保留且不记日志 */
        @Test
        void shouldNotLogWhenNoPairBothPresent() {
            when(cacheService.get(AccessCacheCatalog.ROLE_MUTEX_RULE, TENANT, "all"))
                .thenReturn("[{\"first\":100,\"second\":200}]");

            try (var logs = LogCapture.warn(PermissionConflictDomainServiceImpl.class)) {
                Set<Long> result = service.filterRoleMutex(TENANT, 20L, Set.of(100L, 300L));

                assertEquals(Set.of(100L, 300L), result);
                assertEquals(List.of(), dropped(logs));
            }
        }

        /** 日志后端抛异常：判定结果不变、异常不外抛，且去重标记回滚（窗口内再次命中重新输出） */
        @Test
        void shouldKeepDecisionAndRollBackDedupMark_whenLogOutputFails() {
            when(cacheService.get(AccessCacheCatalog.ROLE_MUTEX_RULE, TENANT, "all"))
                .thenReturn("[{\"first\":100,\"second\":200}]");
            var logger = (org.apache.logging.log4j.core.Logger) org.apache.logging.log4j.LogManager
                .getLogger(PermissionConflictDomainServiceImpl.class);
            var failing = new FailingAppender(1);
            failing.start();
            logger.addAppender(failing);
            logger.setLevel(org.apache.logging.log4j.Level.WARN);
            try {
                // 首次命中的日志输出抛异常：双删结果照常返回
                assertEquals(Set.of(300L), service.filterRoleMutex(TENANT, 20L, Set.of(100L, 200L, 300L)));
            } finally {
                logger.removeAppender(failing);
                logger.setLevel(null);
                failing.stop();
            }
            try (var logs = LogCapture.warn(PermissionConflictDomainServiceImpl.class)) {
                // 去重标记已随输出失败回滚：同一用户同一角色对在窗口内重新输出
                service.filterRoleMutex(TENANT, 20L, Set.of(100L, 200L, 300L));

                assertEquals(List.of(droppedLine(20L, "100 vs 200")), dropped(logs));
            }
        }
    }

    @Nested
    class AssignMutexConflictDetection {

        /** 写路径校验走 DB 直查（不经缓存），两互斥角色的持有窗口重叠命中；
         *  真正不相交的未来窗口放行（T-PERM-075 区间交语义，旧集合语义实现误拒不相交窗口必红） */
        @Test
        void shouldFindAssignConflictsFromFreshDbRules() {
            PermissionConflictRule roleRule = new PermissionConflictRule();
            roleRule.setId(9L);
            roleRule.setConflictType(ConflictType.ROLE_MUTEX.getValue());
            roleRule.setFirstAbstractRoleId(100L);
            roleRule.setSecondAbstractRoleId(200L);
            when(conflictRuleMapper.selectByConflictType(TENANT, ConflictType.ROLE_MUTEX.getValue()))
                .thenReturn(List.of(roleRule));

            // 20：无限期双持（重叠）；21：单端；22：无关角色；
            // 23：双端但窗口不相交（A[-3d,-1d] vs B[+1d,+2d]）——不命中
            List<PermissionConflictDomainService.RoleMutexAssignConflict> conflicts =
                service.findAssignMutexConflicts(TENANT, Map.of(
                    20L, Set.of(holding(100L, null, null), holding(200L, null, null)),
                    21L, Set.of(holding(100L, null, null)),
                    22L, Set.of(holding(500L, null, null)),
                    23L, Set.of(holding(100L, "2026-01-01T00:00", "2026-01-03T00:00"),
                        holding(200L, "2026-01-05T00:00", "2026-01-06T00:00"))));

            assertEquals(1, conflicts.size());
            assertEquals(20L, conflicts.get(0).userId());
            assertEquals(9L, conflicts.get(0).ruleId());
            verify(cacheService, never()).get(any(), any(), any());
        }

        /** 倒置窗口（valid_from > valid_to）运行时谓词恒假=空窗，不参与重叠判定
         *  （claude 外评 P3-2；旧实现把它当普通闭区间与无限期对端判重叠误拒，本用例必红） */
        @Test
        void shouldTreatInvertedWindowAsNeverEffective() {
            PermissionConflictRule roleRule = new PermissionConflictRule();
            roleRule.setId(9L);
            roleRule.setConflictType(ConflictType.ROLE_MUTEX.getValue());
            roleRule.setFirstAbstractRoleId(100L);
            roleRule.setSecondAbstractRoleId(200L);
            when(conflictRuleMapper.selectByConflictType(TENANT, ConflictType.ROLE_MUTEX.getValue()))
                .thenReturn(List.of(roleRule));

            // 用户持 100 无限期 + 历史垃圾行 200 倒置窗口 [7月,6月]（永不生效）——放行
            List<PermissionConflictDomainService.RoleMutexAssignConflict> conflicts =
                service.findAssignMutexConflicts(TENANT, Map.of(
                    20L, Set.of(holding(100L, null, null),
                        holding(200L, "2030-07-01T00:00", "2030-06-01T00:00"))));

            assertEquals(List.of(), conflicts);
        }

        /** 首尾相接（A.to == B.from）闭区间口径下当天同刻有效算重叠——拒绝形态 */
        @Test
        void shouldTreatAdjacentWindowsAsOverlap() {
            PermissionConflictRule roleRule = new PermissionConflictRule();
            roleRule.setId(9L);
            roleRule.setConflictType(ConflictType.ROLE_MUTEX.getValue());
            roleRule.setFirstAbstractRoleId(100L);
            roleRule.setSecondAbstractRoleId(200L);
            when(conflictRuleMapper.selectByConflictType(TENANT, ConflictType.ROLE_MUTEX.getValue()))
                .thenReturn(List.of(roleRule));

            List<PermissionConflictDomainService.RoleMutexAssignConflict> conflicts =
                service.findAssignMutexConflicts(TENANT, Map.of(
                    20L, Set.of(holding(100L, null, "2026-01-03T00:00"),
                        holding(200L, "2026-01-03T00:00", null))));

            assertEquals(1, conflicts.size());
        }

        /** 空入参/无规则零成本短路 */
        @Test
        void shouldShortCircuitWhenNoInputOrNoRules() {
            assertEquals(List.of(), service.findAssignMutexConflicts(TENANT, Map.of()));
            when(conflictRuleMapper.selectByConflictType(TENANT, ConflictType.ROLE_MUTEX.getValue()))
                .thenReturn(List.of());
            assertEquals(List.of(), service.findAssignMutexConflicts(TENANT,
                Map.of(20L, Set.of(holding(100L, null, null), holding(200L, null, null)))));
        }
    }

    @Nested
    class UsersHoldingBothRoles {

        /**
         * T-PERM-075 口径扩展：收敛到原始持有候选——禁用端持有同样计入存量双持
         * （与全部用户-角色写守卫同口径，消除「绑定时拒、立规时放」双通道不一致；
         * 旧「有效角色集收敛、禁用不计」实现在带禁用持有的输入下漏判，必红）。
         */
        @Test
        void shouldFindHoldersByRawHoldingsIncludingDisabled() {
            when(subjectDomainService.findUserIdsByEffectiveRoles(TENANT, Set.of(100L, 200L)))
                .thenReturn(Set.of(20L, 21L, 22L));
            // 20 双持（含）；21 仅一端（不含）；22 双持但一端禁用（原始候选口径下计入）
            when(subjectDomainService.batchResolveRawHoldings(TENANT, Set.of(20L, 21L, 22L)))
                .thenReturn(Map.of(
                    20L, Set.of(holding(100L, null, null), holding(200L, null, null)),
                    21L, Set.of(holding(100L, null, null)),
                    22L, Set.of(holding(100L, null, null), holding(200L, null, null))));

            List<Long> holders = service.findUsersHoldingBothRoles(TENANT, 100L, 200L);

            // 候选集为 Set（无序遍历），断言无序形态
            assertEquals(2, holders.size());
            assertTrue(holders.contains(20L) && holders.contains(22L) && !holders.contains(21L));
        }

        /** 候选为空：短路不触原始持有解析 */
        @Test
        void shouldReturnEmptyWhenNoCandidates() {
            when(subjectDomainService.findUserIdsByEffectiveRoles(TENANT, Set.of(100L, 200L)))
                .thenReturn(Set.of());

            assertEquals(List.of(), service.findUsersHoldingBothRoles(TENANT, 100L, 200L));
            verify(subjectDomainService, never()).batchResolveRawHoldings(anyLong(), any());
        }
    }

    @Nested
    class JudgementEntryResolution {

        /** T-PERM-075 共同判定入口：有效角色 + 互斥双删一次完成；空有效角色短路不读规则缓存 */
        @Test
        void shouldComposeEffectiveRolesWithMutexFilter() {
            when(subjectDomainService.resolveEffectiveRoles(TENANT, 10L)).thenReturn(Set.of(100L, 200L, 300L));
            when(cacheService.get(AccessCacheCatalog.ROLE_MUTEX_RULE, TENANT, "all"))
                .thenReturn("[{\"first\":100,\"second\":200}]");

            assertEquals(Set.of(300L), service.resolveJudgementRoleIds(TENANT, 10L));
            verify(cacheService).get(AccessCacheCatalog.ROLE_MUTEX_RULE, TENANT, "all");
        }

        /** 空有效角色短路：不触规则缓存读取（NO_ROLE 判定零额外开销） */
        @Test
        void shouldShortCircuitWhenNoEffectiveRoles() {
            when(subjectDomainService.resolveEffectiveRoles(TENANT, 10L)).thenReturn(Set.of());

            assertEquals(Set.of(), service.resolveJudgementRoleIds(TENANT, 10L));
            verify(cacheService, never()).get(any(), anyLong(), any());
        }

        /** 空规则集也写缓存（防穿透）：互斥过滤统一进全部判定入口后，
         *  空规则租户不缓存会使每次判定打 DB（旧「非空才回填」实现在此必红） */
        @Test
        void shouldCacheEmptyRuleSetToPreventPenetration() {
            when(cacheService.get(AccessCacheCatalog.ROLE_MUTEX_RULE, TENANT, "all")).thenReturn(null);
            when(conflictRuleMapper.selectByConflictType(TENANT, ConflictType.ROLE_MUTEX.getValue()))
                .thenReturn(List.of());
            when(subjectDomainService.resolveEffectiveRoles(TENANT, 10L)).thenReturn(Set.of(100L, 200L));

            assertEquals(Set.of(100L, 200L), service.resolveJudgementRoleIds(TENANT, 10L));
            // 空集 JSON "[]" 也回填（剩余 TTL 由 CacheReadToken 约束；显式类型见证消 put 重载歧义）
            verify(cacheService).put(
                org.mockito.ArgumentMatchers.<cn.ac.fage.accessmesh.common.cache.CacheReadToken<String>>isNull(),
                eq(TENANT), eq("all"), eq("[]"));
        }
    }

    @Nested
    class ShdRoleMutex {

        /** S/H-D 链式全命中一次删净（T-PERM-083）：{A,B,C,D}+规则 A-B/B-C → 仅 D——
         *  旧顺序遍历边删边判保留一端（{C,D}），本用例必红 */
        @Test
        void shouldDeleteAllHitEndpointsFromOriginalSetUnderChainedRules() {
            when(cacheService.get(AccessCacheCatalog.ROLE_MUTEX_RULE, TENANT, "all"))
                .thenReturn("[{\"first\":100,\"second\":200},{\"first\":200,\"second\":300}]");

            Set<Long> kept = service.filterRoleMutex(TENANT, 20L, Set.of(100L, 200L, 300L, 400L));

            assertEquals(Set.of(400L), kept);
        }

        /** 规则顺序倒置同果（顺序无关性，真实倒置序用例）：[B-C, A-B] → 仍仅 D——
         *  旧实现倒序处理结果 {A,D}，本用例必红 */
        @Test
        void shouldProduceSameResultUnderReversedRuleOrder() {
            when(cacheService.get(AccessCacheCatalog.ROLE_MUTEX_RULE, TENANT, "all"))
                .thenReturn("[{\"first\":200,\"second\":300},{\"first\":100,\"second\":200}]");

            Set<Long> kept = service.filterRoleMutex(TENANT, 20L, Set.of(100L, 200L, 300L, 400L));

            assertEquals(Set.of(400L), kept);
        }

        /** 无图连通传递删除（R02 单测锚）：只持 {A,C,D} 无 B → 规则均不触发全保留
         *  （旧实现同结果——正确语义锚，修复前后不变） */
        @Test
        void shouldNotDeleteByConnectivityWhenOnlyOneEndHeld() {
            when(cacheService.get(AccessCacheCatalog.ROLE_MUTEX_RULE, TENANT, "all"))
                .thenReturn("[{\"first\":100,\"second\":200},{\"first\":200,\"second\":300}]");

            Set<Long> kept = service.filterRoleMutex(TENANT, 20L, Set.of(100L, 300L, 400L));

            assertEquals(Set.of(100L, 300L, 400L), kept);
        }

        /** 链式命中对各通知一条：S/H-D 对原始集算 H，(A,B)(B,C) 都命中——
         *  旧实现边删边判第二对不再两端在场只通知一条，本用例必红 */
        @Test
        void shouldNotifyEachHitPairComputedFromOriginalSet() {
            when(cacheService.get(AccessCacheCatalog.ROLE_MUTEX_RULE, TENANT, "all"))
                .thenReturn("[{\"first\":100,\"second\":200},{\"first\":200,\"second\":300}]");

            try (var logs = LogCapture.warn(PermissionConflictDomainServiceImpl.class)) {
                service.filterRoleMutex(TENANT, 20L, Set.of(100L, 200L, 300L));

                assertEquals(List.of(droppedLine(20L, "100 vs 200"), droppedLine(20L, "200 vs 300")), dropped(logs));
            }
        }

        /** 纯计算不通知 + 命中对证据直返（T-PERM-083 设计 §5.1）：computeRoleMutex
         *  无 userId/通知参数——新核心消费面不立即通知的契约由本用例锁证 */
        @Test
        void computeRoleMutexShouldReturnHitsWithoutNotifying() {
            when(cacheService.get(AccessCacheCatalog.ROLE_MUTEX_RULE, TENANT, "all"))
                .thenReturn("[{\"first\":100,\"second\":200},{\"first\":200,\"second\":300}]");

            try (var logs = LogCapture.warn(PermissionConflictDomainServiceImpl.class)) {
                var computation = service.computeRoleMutex(TENANT, Set.of(100L, 200L, 300L, 400L));

                assertEquals(Set.of(400L), computation.keptRoleIds());
                assertEquals(List.of(
                    new PermissionConflictDomainService.RolePairRef(100L, 200L),
                    new PermissionConflictDomainService.RolePairRef(200L, 300L)), computation.hits());
                assertEquals(List.of(), dropped(logs), "纯计算不输出冲突日志");
            }
        }

        /** 返回集合不可变行为锁（claude 外评 2026-09-26 处置补）：写入抛 UnsupportedOperationException */
        @Test
        void keptRoleIdsShouldBeImmutable() {
            when(cacheService.get(AccessCacheCatalog.ROLE_MUTEX_RULE, TENANT, "all"))
                .thenReturn("[{\"first\":100,\"second\":200}]");

            var computation = service.computeRoleMutex(TENANT, Set.of(100L, 200L, 300L));

            assertThrows(UnsupportedOperationException.class,
                () -> computation.keptRoleIds().add(400L));
        }
    }
}
