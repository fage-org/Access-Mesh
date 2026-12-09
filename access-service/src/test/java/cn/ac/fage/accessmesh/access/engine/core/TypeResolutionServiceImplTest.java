package cn.ac.fage.accessmesh.access.engine.core;

import cn.ac.fage.accessmesh.access.user.entity.AbstractUser;
import cn.ac.fage.accessmesh.access.type.entity.TypeDefinition;
import cn.ac.fage.accessmesh.access.role.mapper.AbstractRoleMapper;
import cn.ac.fage.accessmesh.access.user.mapper.AbstractUserMapper;
import cn.ac.fage.accessmesh.access.domain.mapper.BizDomainMapper;
import cn.ac.fage.accessmesh.access.type.mapper.OperationPermissionMapper;
import cn.ac.fage.accessmesh.access.resource.dto.req.ResourceResolveKey;
import cn.ac.fage.accessmesh.access.resource.dto.req.ResourceResolveRequest;
import cn.ac.fage.accessmesh.access.resource.entity.ResourceEntity;
import cn.ac.fage.accessmesh.access.resource.mapper.ResourceEntityMapper;
import cn.ac.fage.accessmesh.access.type.mapper.TypeDefinitionMapper;
import cn.ac.fage.accessmesh.common.cache.CacheService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 类型解析服务单元测试（T-ACCESS-017 特征测试·链路 2：sys_user.id → abstract_user.id 映射）。
 * <p>
 * 固化 {@code TypeResolutionServiceImpl.resolveUserId} 的当前正确行为：
 * LOCAL_USER 类型经 type_definition 解析 user_type 值后，
 * 按 {@code abstract_user.external_id = sys_user.id.toString()} 定位投影主体；
 * 类型未定义或投影缺失时返回 null（调用方 fail-closed），且 null 不回填缓存。
 * 真实 SQL 语义（uk_abstract_user 部分唯一索引、软删过滤）由
 * {@code cn.ac.fage.accessmesh.access.characterization.PermissionCharacterizationPgIT} 验证。
 * </p>
 */
@ExtendWith(MockitoExtension.class)
class TypeResolutionServiceImplTest {

    /** type_definition 种子：user_type / LOCAL_USER = 3（db/migration/V1__init_schema.sql） */
    private static final Integer LOCAL_USER_TYPE_VALUE = 3;

    @Mock private TypeDefinitionMapper typeDefinitionMapper;
    @Mock private AbstractUserMapper abstractUserMapper;
    @Mock private ResourceEntityMapper resourceEntityMapper;
    @Mock private BizDomainMapper bizDomainMapper;
    @Mock private AbstractRoleMapper abstractRoleMapper;
    @Mock private OperationPermissionMapper operationPermissionMapper;
    @Mock private CacheService cacheService;

    private TypeResolutionServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new TypeResolutionServiceImpl(
            typeDefinitionMapper,
            abstractUserMapper,
            resourceEntityMapper,
            bizDomainMapper,
            abstractRoleMapper,
            operationPermissionMapper,
            cacheService
        );
        // beginRead 委托真实实现——mock 默认返回 null 令牌会导致 put(token) 断言失真
        org.mockito.Mockito.lenient().when(cacheService.beginRead(any(
                cn.ac.fage.accessmesh.common.cache.CacheCatalogEntry.class)))
            .thenAnswer(inv -> new cn.ac.fage.accessmesh.common.cache.DefaultCacheService(
                null, null, new cn.ac.fage.accessmesh.common.cache.CacheProperties())
                .beginRead(inv.getArgument(0)));
    }

    @Test
    @DisplayName("resolveUserId：LOCAL_USER 外部ID（sys_user.id 字符串）解析为 abstract_user.id")
    void resolveUserIdShouldMapAdminUserExternalIdToSubjectId() {
        TypeDefinition td = new TypeDefinition();
        td.setTypeKey("user_type");
        td.setTypeCode("LOCAL_USER");
        td.setTypeValue(LOCAL_USER_TYPE_VALUE);

        AbstractUser projection = new AbstractUser();
        projection.setId(501L);

        when(typeDefinitionMapper.selectByTypeKeyAndCode(1L, "user_type", "LOCAL_USER")).thenReturn(td);
        when(abstractUserMapper.selectByTypeAndExternalId(1L, LOCAL_USER_TYPE_VALUE, "9")).thenReturn(projection);

        Long subjectId = service.resolveUserId(1L, "LOCAL_USER", "9");

        assertEquals(501L, subjectId);
    }

    @Test
    @DisplayName("resolveUserId：主体类型未注册时返回 null 且不回填缓存（fail-closed 前置）")
    void resolveUserIdShouldReturnNullWhenSubjectTypeUndefined() {
        when(typeDefinitionMapper.selectByTypeKeyAndCode(1L, "user_type", "UNKNOWN_TYPE")).thenReturn(null);

        assertNull(service.resolveUserId(1L, "UNKNOWN_TYPE", "9"));

        verify(abstractUserMapper, never()).selectByTypeAndExternalId(anyLong(), any(), any());
        // null 解析结果不缓存：真实写入走 put(CacheReadToken, ...) 重载，
        // 两个 put 重载都不得调用（下一次同键解析仍需回源，负缓存不存在）
        verify(cacheService, never()).put(any(cn.ac.fage.accessmesh.common.cache.CacheReadToken.class), anyLong(), any(), any());
        verify(cacheService, never()).put(any(cn.ac.fage.accessmesh.common.cache.CacheCatalogEntry.class), anyLong(), any(), any());
    }

    @Test
    @DisplayName("resolveUserId：投影中不存在该外部ID时返回 null")
    void resolveUserIdShouldReturnNullWhenProjectionMissing() {
        TypeDefinition td = new TypeDefinition();
        td.setTypeValue(LOCAL_USER_TYPE_VALUE);

        when(typeDefinitionMapper.selectByTypeKeyAndCode(1L, "user_type", "LOCAL_USER")).thenReturn(td);
        when(abstractUserMapper.selectByTypeAndExternalId(1L, LOCAL_USER_TYPE_VALUE, "404")).thenReturn(null);

        assertNull(service.resolveUserId(1L, "LOCAL_USER", "404"));
    }

    @Test
    @DisplayName("resolveUserId：user_type 解析值经类型缓存目录回填（TYPE_VALUE）")
    void resolveUserIdShouldBackfillTypeValueCacheOnMiss() {
        TypeDefinition td = new TypeDefinition();
        td.setTypeValue(LOCAL_USER_TYPE_VALUE);

        when(typeDefinitionMapper.selectByTypeKeyAndCode(1L, "user_type", "LOCAL_USER")).thenReturn(td);
        when(abstractUserMapper.selectByTypeAndExternalId(eq(1L), eq(LOCAL_USER_TYPE_VALUE), any()))
            .thenReturn(null);

        service.resolveUserId(1L, "LOCAL_USER", "9");

        var tokenCaptor = org.mockito.ArgumentCaptor.forClass(
            cn.ac.fage.accessmesh.common.cache.CacheReadToken.class);
        verify(cacheService).put(tokenCaptor.capture(), eq(1L), eq("user_type:LOCAL_USER"), any());
        assertEquals(cn.ac.fage.accessmesh.access.infrastructure.cache.AccessCacheCatalog.TYPE_VALUE,
            tokenCaptor.getValue().catalog());
    }

    /**
     * T-PERM-096 回归锁：分隔符碰撞对各归各。
     * <p>
     * ("sys:user","default") 与 ("sys","user:default") 是两个合法并存的资源行（DB 完整元组
     * 唯一索引按列精确匹配，不拦此形态），旧拼接串键 {@code code + ":" + codeType} 下同键
     * （"sys:user:default"）——resourceLookup 后写覆盖先写，两请求解析到同一实体、另一实体
     * 静默丢失。元组键下两个 ResourceResolveKey 各取各的 id（旧实现下本用例必红）。
     * </p>
     */
    @Test
    @DisplayName("batchResolveResourceIds：code/codeType 分隔符碰撞对各归各（元组键）")
    void batchResolveResourceIdsShouldDistinguishSeparatorCollisionPairs() {
        TypeDefinition td = new TypeDefinition();
        td.setTypeKey("resource_type");
        td.setTypeCode("MANAGED");
        td.setTypeValue(9);
        when(typeDefinitionMapper.selectByTypeKeyAndCodes(1L, "resource_type", Set.of("MANAGED")))
            .thenReturn(List.of(td));

        ResourceEntity resA = resourceRow(100L, "sys:user", "default");
        ResourceEntity resB = resourceRow(200L, "sys", "user:default");
        when(resourceEntityMapper.selectByTypeAndCodes(1L, 9, Set.of("sys:user", "sys")))
            .thenReturn(List.of(resA, resB));

        Map<ResourceResolveKey, Long> result = service.batchResolveResourceIds(1L, List.of(
            new ResourceResolveRequest("MANAGED", "sys:user", "default", null),
            new ResourceResolveRequest("MANAGED", "sys", "user:default", null)));

        assertEquals(100L, result.get(new ResourceResolveKey("MANAGED", "sys:user", "default", null)));
        assertEquals(200L, result.get(new ResourceResolveKey("MANAGED", "sys", "user:default", null)));
    }

    /** 碰撞对子项的 null→DEFAULT 归一分支：实体行 codeType 缺省与请求显式 default 是同一元组 */
    @Test
    @DisplayName("batchResolveResourceIds：实体 codeType null 与请求显式 default 归一后命中同一元组")
    void batchResolveResourceIdsShouldNormalizeNullCodeTypeToDefault() {
        TypeDefinition td = new TypeDefinition();
        td.setTypeKey("resource_type");
        td.setTypeCode("MANAGED");
        td.setTypeValue(9);
        when(typeDefinitionMapper.selectByTypeKeyAndCodes(1L, "resource_type", Set.of("MANAGED")))
            .thenReturn(List.of(td));

        ResourceEntity resA = resourceRow(100L, "sys:user", null);
        when(resourceEntityMapper.selectByTypeAndCodes(1L, 9, Set.of("sys:user")))
            .thenReturn(List.of(resA));

        Map<ResourceResolveKey, Long> result = service.batchResolveResourceIds(1L, List.of(
            new ResourceResolveRequest("MANAGED", "sys:user", "default", null)));

        assertEquals(100L, result.get(new ResourceResolveKey("MANAGED", "sys:user", "default", null)));
    }

    /** T-PERM-100：寻址侧归一——请求 codeType 带首尾空白按 trim 后元组命中库内归一行；结果键保持调用方原参形态 */
    @Test
    @DisplayName("batchResolveResourceIds：codeType 带空白 trim 后命中归一行，结果键保持原参")
    void batchResolveResourceIdsShouldTrimWhitespaceCodeType() {
        TypeDefinition td = new TypeDefinition();
        td.setTypeKey("resource_type");
        td.setTypeCode("MANAGED");
        td.setTypeValue(9);
        when(typeDefinitionMapper.selectByTypeKeyAndCodes(1L, "resource_type", Set.of("MANAGED")))
            .thenReturn(List.of(td));

        when(resourceEntityMapper.selectByTypeAndCodes(1L, 9, Set.of("sys:user")))
            .thenReturn(List.of(resourceRow(100L, "sys:user", "BIZ")));

        Map<ResourceResolveKey, Long> result = service.batchResolveResourceIds(1L, List.of(
            new ResourceResolveRequest("MANAGED", "sys:user", " BIZ ", null)));

        assertEquals(100L, result.get(new ResourceResolveKey("MANAGED", "sys:user", " BIZ ", null)));
    }

    /** T-PERM-100：单条寻址同款 trim——授权 INSTANCE 解析、依赖声明与同步父解析共用本入口 */
    @Test
    @DisplayName("resolveResourceId：codeType 带空白 trim 后寻址命中")
    void resolveResourceIdShouldTrimWhitespaceCodeType() {
        TypeDefinition td = new TypeDefinition();
        td.setTypeKey("resource_type");
        td.setTypeCode("MANAGED");
        td.setTypeValue(9);
        // 单条 resolveTypeValue 走单数版 mapper（与批量版不同入口）
        when(typeDefinitionMapper.selectByTypeKeyAndCode(1L, "resource_type", "MANAGED"))
            .thenReturn(td);

        when(resourceEntityMapper.selectByTypeCodeAndCodeType(1L, 9, "sys:user", "BIZ"))
            .thenReturn(resourceRow(100L, "sys:user", "BIZ"));

        assertEquals(100L, service.resolveResourceId(1L, "MANAGED", "sys:user", " BIZ ", null));
    }

    @Test
    @DisplayName("batchResolveTypeValuesCached：缓存全命中时零 DB 查询、零回填、不取读取令牌")
    void batchResolveTypeValuesCachedShouldSkipDbWhenAllCached() {
        when(cacheService.getBatch(
            cn.ac.fage.accessmesh.access.infrastructure.cache.AccessCacheCatalog.TYPE_VALUE,
            1L, Set.of("resource_type:REPORT", "resource_type:USER")))
            .thenReturn(Map.of(
                "resource_type:REPORT", Map.of("REPORT", 1),
                "resource_type:USER", Map.of("USER", 2)));

        Map<String, Integer> result = service.batchResolveTypeValuesCached(1L, "resource_type", Set.of("REPORT", "USER"));

        assertEquals(Map.of("REPORT", 1, "USER", 2), result);
        verify(typeDefinitionMapper, never()).selectByTypeKeyAndCodes(anyLong(), any(), any());
        verify(cacheService, never()).beginRead(any());
        verify(cacheService, never()).putBatch(any(cn.ac.fage.accessmesh.common.cache.CacheReadToken.class), anyLong(), any());
    }

    @Test
    @DisplayName("batchResolveTypeValuesCached：部分 miss 仅回源缺失码，按读取令牌回填且不缓存未知码")
    void batchResolveTypeValuesCachedShouldBackfillOnlyMissingFoundCodesWithReadToken() {
        when(cacheService.getBatch(
            cn.ac.fage.accessmesh.access.infrastructure.cache.AccessCacheCatalog.TYPE_VALUE,
            1L, Set.of("resource_type:REPORT", "resource_type:USER", "resource_type:GHOST")))
            .thenReturn(Map.of("resource_type:REPORT", Map.of("REPORT", 1)));
        TypeDefinition userDef = new TypeDefinition();
        userDef.setTypeKey("resource_type");
        userDef.setTypeCode("USER");
        userDef.setTypeValue(2);
        when(typeDefinitionMapper.selectByTypeKeyAndCodes(1L, "resource_type", Set.of("USER", "GHOST")))
            .thenReturn(List.of(userDef));

        Map<String, Integer> result = service.batchResolveTypeValuesCached(
            1L, "resource_type", Set.of("REPORT", "USER", "GHOST"));

        assertEquals(Map.of("REPORT", 1, "USER", 2), result);
        var tokenCaptor = org.mockito.ArgumentCaptor.forClass(
            cn.ac.fage.accessmesh.common.cache.CacheReadToken.class);
        verify(cacheService).putBatch(tokenCaptor.capture(), eq(1L),
            eq(Map.of("resource_type:USER", Map.of("USER", 2))));
        assertEquals(cn.ac.fage.accessmesh.access.infrastructure.cache.AccessCacheCatalog.TYPE_VALUE,
            tokenCaptor.getValue().catalog());
    }

    @Test
    @DisplayName("batchResolveTypeCodesCached：部分 miss 仅回源缺失值，按读取令牌回填且不缓存未知值")
    void batchResolveTypeCodesCachedShouldBackfillOnlyMissingFoundValuesWithReadToken() {
        when(cacheService.getBatch(
            cn.ac.fage.accessmesh.access.infrastructure.cache.AccessCacheCatalog.TYPE_CODE,
            1L, Set.of("resource_type:1", "resource_type:2", "resource_type:99")))
            .thenReturn(Map.of("resource_type:1", "REPORT"));
        TypeDefinition userDef = new TypeDefinition();
        userDef.setTypeKey("resource_type");
        userDef.setTypeCode("USER");
        userDef.setTypeValue(2);
        when(typeDefinitionMapper.selectByTypeKeyAndValues(1L, "resource_type", Set.of(2, 99)))
            .thenReturn(List.of(userDef));

        Map<Integer, String> result = service.batchResolveTypeCodesCached(1L, "resource_type", Set.of(1, 2, 99));

        assertEquals(Map.of(1, "REPORT", 2, "USER"), result);
        var tokenCaptor = org.mockito.ArgumentCaptor.forClass(
            cn.ac.fage.accessmesh.common.cache.CacheReadToken.class);
        verify(cacheService).putBatch(tokenCaptor.capture(), eq(1L), eq(Map.of("resource_type:2", "USER")));
        assertEquals(cn.ac.fage.accessmesh.access.infrastructure.cache.AccessCacheCatalog.TYPE_CODE,
            tokenCaptor.getValue().catalog());
    }

    @Test
    @DisplayName("batchResolveTypeValuesCached / batchResolveTypeCodesCached：空集零缓存零 DB")
    void batchResolveCachedShouldReturnEmptyOnNullOrEmptyInput() {
        assertEquals(Map.of(), service.batchResolveTypeValuesCached(1L, "resource_type", null));
        assertEquals(Map.of(), service.batchResolveTypeValuesCached(1L, "resource_type", Set.of()));
        assertEquals(Map.of(), service.batchResolveTypeCodesCached(1L, "resource_type", null));
        assertEquals(Map.of(), service.batchResolveTypeCodesCached(1L, "resource_type", Set.of()));
        verify(cacheService, never()).getBatch(any(), anyLong(), any());
        verify(typeDefinitionMapper, never()).selectByTypeKeyAndCodes(anyLong(), any(), any());
        verify(typeDefinitionMapper, never()).selectByTypeKeyAndValues(anyLong(), any(), any());
    }

    private ResourceEntity resourceRow(Long id, String code, String codeType) {
        ResourceEntity entity = new ResourceEntity();
        entity.setId(id);
        entity.setTenantId(1L);
        entity.setResourceType(9);
        entity.setCode(code);
        entity.setCodeType(codeType);
        return entity;
    }
}
