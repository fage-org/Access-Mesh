package cn.ac.fage.accessmesh.access.sync;

import cn.ac.fage.accessmesh.access.it.SharedPgItBase;
import cn.ac.fage.accessmesh.access.sync.mapper.SyncMetadataMapper;
import cn.ac.fage.accessmesh.access.sync.metadata.SyncMetadataDomainService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code SyncMetadataMapper} 两条批量作废 UPDATE（{@code UPDATE ... FROM (VALUES ...)} 连接形态）的 PG 回归锁。
 * <p>
 * 锁住语义：按租户、实体类型、来源服务与 scope 过滤；输入含重复值或未命中的值时每条匹配行只更新一次，
 * 返回值为匹配行数；已软删行、其他租户、其他实体类型/scope/来源的行不受影响。
 * {@code invalidateResourceTargets} 额外清空发布戳与增量哈希，{@code markResourcesDeleted} 只改状态、保留哈希。
 * </p>
 */
class SyncMetadataMapperPgIT extends SharedPgItBase {

    private static final String SERVICE = "t170-mapper-src";
    private static final String OTHER_SERVICE = "t170-mapper-other";
    private static final String SCOPE_HASH = SyncKeyCodecUtil.sha256Hex("t170-mapper-scope");
    private static final String OTHER_SCOPE_HASH = SyncKeyCodecUtil.sha256Hex("t170-mapper-other-scope");
    private static final String PUBLICATION_HASH = "a".repeat(64);
    private static final String INCREMENTAL_HASH = "b".repeat(64);

    @Autowired private JdbcTemplate jdbc;
    @Autowired private SyncMetadataMapper mapper;
    @Autowired private SyncMetadataDomainService syncMetadataDomainService;

    @BeforeEach
    void clearOwnRows() {
        jdbc.update("DELETE FROM sync_metadata WHERE source_service IN (?, ?)", SERVICE, OTHER_SERVICE);
    }

    @Test
    void invalidateResourceTargetsShouldMarkEachMatchedRowOnceAndClearHashes() {
        long matched = insert(1L, "RESOURCE_ENTITY", SERVICE, SCOPE_HASH, "biz-a", 9101L);
        long matchedOnceDespiteDuplicateInput = insert(1L, "RESOURCE_ENTITY", SERVICE, SCOPE_HASH, "biz-b", 9102L);
        long sameTargetOtherTenant = insert(2L, "RESOURCE_ENTITY", SERVICE, SCOPE_HASH, "biz-a", 9101L);
        // target_id 在入参中，但实体类型不是 RESOURCE_ENTITY：不得被作废
        long otherEntityKind = insert(1L, "ABSTRACT_USER", SERVICE, SCOPE_HASH, "biz-c", 9103L);
        long softDeleted = insert(1L, "RESOURCE_ENTITY", SERVICE, SCOPE_HASH, "biz-d", 9104L);
        jdbc.update("UPDATE sync_metadata SET delete_flag = id, deleted_at = now() WHERE id = ?", softDeleted);
        long targetNotRequested = insert(1L, "RESOURCE_ENTITY", SERVICE, SCOPE_HASH, "biz-e", 9105L);

        int affected = mapper.invalidateResourceTargets(1L, List.of(9101L, 9102L, 9102L, 9103L));

        assertThat(affected).isEqualTo(2);
        for (long id : new long[]{matched, matchedOnceDespiteDuplicateInput}) {
            assertThat(targetStatus(id)).isEqualTo("DELETED");
            // 作废同时清空发布戳与增量哈希
            assertThat(column(id, "last_publication_hash")).isNull();
            assertThat(column(id, "last_incremental_hash")).isNull();
        }
        for (long id : new long[]{sameTargetOtherTenant, otherEntityKind, softDeleted, targetNotRequested}) {
            assertThat(targetStatus(id)).isEqualTo("ACTIVE");
            assertThat(column(id, "last_publication_hash")).isEqualTo(PUBLICATION_HASH);
            assertThat(column(id, "last_incremental_hash")).isEqualTo(INCREMENTAL_HASH);
        }
    }

    @Test
    void markResourcesDeletedShouldMatchByBusinessKeyHashWithinScopeAndKeepHashes() {
        long matched = insert(1L, "RESOURCE_ENTITY", SERVICE, SCOPE_HASH, "biz-a", 9201L);
        long matchedOnceDespiteDuplicateInput = insert(1L, "RESOURCE_ENTITY", SERVICE, SCOPE_HASH, "biz-b", 9202L);
        long sameKeyOtherScope = insert(1L, "RESOURCE_ENTITY", SERVICE, OTHER_SCOPE_HASH, "biz-a", 9203L);
        long sameKeyOtherService = insert(1L, "RESOURCE_ENTITY", OTHER_SERVICE, SCOPE_HASH, "biz-a", 9204L);
        long sameKeyOtherTenant = insert(2L, "RESOURCE_ENTITY", SERVICE, SCOPE_HASH, "biz-a", 9205L);
        long softDeleted = insert(1L, "RESOURCE_ENTITY", SERVICE, SCOPE_HASH, "biz-c", 9206L);
        jdbc.update("UPDATE sync_metadata SET delete_flag = id, deleted_at = now() WHERE id = ?", softDeleted);
        long keyNotRequested = insert(1L, "RESOURCE_ENTITY", SERVICE, SCOPE_HASH, "biz-d", 9207L);

        int affected = mapper.markResourcesDeleted(1L, SERVICE, SCOPE_HASH, List.of(
            SyncKeyCodecUtil.sha256Hex("biz-a"), SyncKeyCodecUtil.sha256Hex("biz-b"),
            SyncKeyCodecUtil.sha256Hex("biz-a"), SyncKeyCodecUtil.sha256Hex("biz-missing")));

        assertThat(affected).isEqualTo(2);
        for (long id : new long[]{matched, matchedOnceDespiteDuplicateInput}) {
            assertThat(targetStatus(id)).isEqualTo("DELETED");
            // 只改状态：发布戳与增量哈希保留
            assertThat(column(id, "last_publication_hash")).isEqualTo(PUBLICATION_HASH);
            assertThat(column(id, "last_incremental_hash")).isEqualTo(INCREMENTAL_HASH);
        }
        for (long id : new long[]{sameKeyOtherScope, sameKeyOtherService, sameKeyOtherTenant, softDeleted, keyNotRequested}) {
            assertThat(targetStatus(id)).isEqualTo("ACTIVE");
        }
    }

    @Test
    void invalidateShouldBeNoOp_whenTargetIdSetIsEmpty() {
        // 空 VALUES 列表不是合法 SQL：领域入口对空集合零次下推（SqlBatches），调用方不必自行判空
        long existing = insert(1L, "RESOURCE_ENTITY", SERVICE, SCOPE_HASH, "biz-a", 9301L);

        syncMetadataDomainService.invalidateResourceTargets(1L, Set.of());

        assertThat(targetStatus(existing)).isEqualTo("ACTIVE");
    }

    private long insert(long tenantId, String entityKind, String service, String scopeHash,
                        String businessKey, long targetId) {
        String syncKey = service + ":" + entityKind + ":" + businessKey;
        return jdbc.queryForObject(
            "INSERT INTO sync_metadata (tenant_id, entity_kind, source_service, scope_key, scope_key_hash, "
                + "business_key, business_key_hash, sync_key, sync_key_hash, target_id, target_status, "
                + "last_sync_occurred_at, last_sync_sequence_no, last_publication_hash, last_incremental_hash) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'ACTIVE', now(), 1, ?, ?) RETURNING id",
            Long.class, tenantId, entityKind, service, "scope-of-" + businessKey, scopeHash, businessKey,
            SyncKeyCodecUtil.sha256Hex(businessKey), syncKey, SyncKeyCodecUtil.sha256Hex(syncKey), targetId,
            PUBLICATION_HASH, INCREMENTAL_HASH);
    }

    private String targetStatus(long id) {
        return column(id, "target_status");
    }

    private String column(long id, String name) {
        return jdbc.queryForObject("SELECT " + name + " FROM sync_metadata WHERE id = ?", String.class, id);
    }
}
