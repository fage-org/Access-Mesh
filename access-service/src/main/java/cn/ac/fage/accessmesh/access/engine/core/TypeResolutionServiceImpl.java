package cn.ac.fage.accessmesh.access.engine.core;

import cn.ac.fage.accessmesh.access.projection.PermConstants;
import cn.ac.fage.accessmesh.access.resource.dto.req.ResourceResolveKey;
import cn.ac.fage.accessmesh.access.resource.dto.req.ResourceResolveRequest;
import cn.ac.fage.accessmesh.access.role.entity.AbstractRole;
import cn.ac.fage.accessmesh.access.user.entity.AbstractUser;
import cn.ac.fage.accessmesh.access.domain.entity.BizDomain;
import cn.ac.fage.accessmesh.access.type.entity.OperationPermission;
import cn.ac.fage.accessmesh.access.resource.entity.ResourceEntity;
import cn.ac.fage.accessmesh.access.type.entity.TypeDefinition;
import cn.ac.fage.accessmesh.access.role.mapper.AbstractRoleMapper;
import cn.ac.fage.accessmesh.access.user.mapper.AbstractUserMapper;
import cn.ac.fage.accessmesh.access.domain.mapper.BizDomainMapper;
import cn.ac.fage.accessmesh.access.type.mapper.OperationPermissionMapper;
import cn.ac.fage.accessmesh.access.resource.mapper.ResourceEntityMapper;
import cn.ac.fage.accessmesh.access.type.mapper.TypeDefinitionMapper;
import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.common.cache.CacheReadToken;
import cn.ac.fage.accessmesh.common.cache.CacheService;
import cn.ac.fage.accessmesh.access.infrastructure.cache.AccessCacheCatalog;
import cn.ac.fage.accessmesh.perm.common.util.BusinessKeyUtil;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.HashMap;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 类型解析服务实现类
 * <p>
 * 将外部稳定的业务键解析为内部数据库ID。
 * 通过统一 CacheService 管理缓存以提升解析性能。
 * </p>
 */
@Service
public class TypeResolutionServiceImpl implements TypeResolutionService {

    private final TypeDefinitionMapper typeDefinitionMapper;
    private final AbstractUserMapper abstractUserMapper;
    private final ResourceEntityMapper resourceEntityMapper;
    private final BizDomainMapper bizDomainMapper;
    private final AbstractRoleMapper abstractRoleMapper;
    private final OperationPermissionMapper operationPermissionMapper;
    private final CacheService cacheService;

    public TypeResolutionServiceImpl(TypeDefinitionMapper typeDefinitionMapper,
                                     AbstractUserMapper abstractUserMapper,
                                     ResourceEntityMapper resourceEntityMapper,
                                     BizDomainMapper bizDomainMapper,
                                     AbstractRoleMapper abstractRoleMapper,
                                     OperationPermissionMapper operationPermissionMapper,
                                     CacheService cacheService) {
        this.typeDefinitionMapper = typeDefinitionMapper;
        this.abstractUserMapper = abstractUserMapper;
        this.resourceEntityMapper = resourceEntityMapper;
        this.bizDomainMapper = bizDomainMapper;
        this.abstractRoleMapper = abstractRoleMapper;
        this.operationPermissionMapper = operationPermissionMapper;
        this.cacheService = cacheService;
    }

    /**
     * 解析类型编码到内部类型值
     * <p>
     * 将外部稳定的业务编码转换为内部数据库type_value。
     * 通过 CacheService 缓存提升解析性能，null值不缓存。
     * </p>
     *
     * @param tenantId 租户ID
     * @param typeKey  类型键（如 resource_type、role_type）
     * @param typeCode 类型编码
     * @return 类型值，不存在返回null
     */
    @Override
    public Integer resolveTypeValue(Long tenantId, String typeKey, String typeCode) {
        String cacheKey = BusinessKeyUtil.typeValueCacheKey(typeKey, typeCode);

        // ① 查缓存
        Map<String, Integer> cached = cacheService.get(AccessCacheCatalog.TYPE_VALUE, tenantId, cacheKey);
        if (cached != null && cached.containsKey(typeCode)) {
            return cached.get(typeCode);
        }

        // ② miss 后查数据库（T-ACCESS-008：SQL 前记录读取起点，回填只写剩余 TTL）
        CacheReadToken<Map<String, Integer>> readToken = cacheService.beginRead(AccessCacheCatalog.TYPE_VALUE);
        Integer result = resolveTypeValueFromDatabase(tenantId, typeKey, typeCode);

        // ③ 回填缓存（只缓存非 null 值）
        if (result != null) {
            Map<String, Integer> toCache = new HashMap<>();
            toCache.put(typeCode, result);
            cacheService.put(readToken, tenantId, cacheKey, toCache);
        }

        return result;
    }

    @Override
    public Integer resolveTypeValueFromDatabase(Long tenantId, String typeKey, String typeCode) {
        TypeDefinition type = typeDefinitionMapper.selectByTypeKeyAndCode(tenantId, typeKey, typeCode);
        return type == null ? null : type.getTypeValue();
    }

    /**
     * 批量解析type_codes到type_values
     */
    @Override
    public Map<String, Integer> batchResolveTypeValues(Long tenantId, String typeKey, Set<String> codes) {
        if (codes == null || codes.isEmpty()) {
            return Collections.emptyMap();
        }
        return typeDefinitionMapper.selectByTypeKeyAndCodes(tenantId, typeKey, codes)
            .stream().collect(Collectors.toMap(
                TypeDefinition::getTypeCode,
                TypeDefinition::getTypeValue,
                (a, b) -> a
            ));
    }

    /**
     * 解析内部type_value回稳定的type_code
     */
    @Override
    public String resolveTypeCode(Long tenantId, String typeKey, Integer typeValue) {
        if (typeValue == null) {
            return null;
        }

        String cacheKey = BusinessKeyUtil.typeCodeCacheKey(typeKey, typeValue);

        // ① 查缓存
        String cached = cacheService.get(AccessCacheCatalog.TYPE_CODE, tenantId, cacheKey);
        if (cached != null) {
            return cached;
        }

        // ② miss 后查数据库（T-ACCESS-008：SQL 前记录读取起点，回填只写剩余 TTL）
        CacheReadToken<String> readToken = cacheService.beginRead(AccessCacheCatalog.TYPE_CODE);
        TypeDefinition td = typeDefinitionMapper.selectByTypeKeyAndValue(tenantId, typeKey, typeValue);
        String result = td != null ? td.getTypeCode() : null;

        // ③ 回填缓存（只缓存非 null 值）
        if (result != null) {
            cacheService.put(readToken, tenantId, cacheKey, result);
        }

        return result;
    }

    /**
     * 批量解析type_values回type_codes
     */
    @Override
    public Map<Integer, String> batchResolveTypeCodes(Long tenantId, String typeKey, Set<Integer> values) {
        if (values == null || values.isEmpty()) {
            return Collections.emptyMap();
        }
        return typeDefinitionMapper.selectByTypeKeyAndValues(tenantId, typeKey, values)
            .stream().collect(Collectors.toMap(
                TypeDefinition::getTypeValue,
                TypeDefinition::getTypeCode,
                (a, b) -> a
            ));
    }

    /**
     * 批量解析type_codes到type_values，读写 TYPE_VALUE 缓存（查询侧口径）
     * <p>
     * 先批量读缓存；未命中的编码回源数据库，并按读取起点的剩余 TTL 回填（T-ACCESS-008）。
     * 未找到的编码不缓存。
     * </p>
     */
    @Override
    public Map<String, Integer> batchResolveTypeValuesCached(Long tenantId, String typeKey, Set<String> codes) {
        if (codes == null || codes.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, String> cacheKeys = new LinkedHashMap<>();
        codes.stream().filter(Objects::nonNull).forEach(code ->
            cacheKeys.put(code, BusinessKeyUtil.typeValueCacheKey(typeKey, code)));
        Map<String, Integer> result = new HashMap<>();
        Set<String> missing = new LinkedHashSet<>();
        Map<String, Map<String, Integer>> cached = cacheService.getBatch(
            AccessCacheCatalog.TYPE_VALUE, tenantId, new LinkedHashSet<>(cacheKeys.values()));
        cacheKeys.forEach((code, cacheKey) -> {
            Map<String, Integer> entry = cached.get(cacheKey);
            if (entry != null && entry.containsKey(code)) {
                result.put(code, entry.get(code));
            } else {
                missing.add(code);
            }
        });
        if (missing.isEmpty()) {
            return result;
        }
        // miss 后查数据库（T-ACCESS-008：SQL 前记录读取起点，回填只写剩余 TTL）
        CacheReadToken<Map<String, Integer>> readToken = cacheService.beginRead(AccessCacheCatalog.TYPE_VALUE);
        Map<String, Integer> loaded = batchResolveTypeValues(tenantId, typeKey, missing);
        Map<String, Map<String, Integer>> refill = new LinkedHashMap<>();
        loaded.forEach((code, value) -> refill.put(cacheKeys.get(code), Map.of(code, value)));
        cacheService.putBatch(readToken, tenantId, refill);
        result.putAll(loaded);
        return result;
    }

    /**
     * 批量解析type_values回type_codes，读写 TYPE_CODE 缓存（查询侧口径）
     */
    @Override
    public Map<Integer, String> batchResolveTypeCodesCached(Long tenantId, String typeKey, Set<Integer> values) {
        if (values == null || values.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<Integer, String> cacheKeys = new LinkedHashMap<>();
        values.stream().filter(Objects::nonNull).forEach(value ->
            cacheKeys.put(value, BusinessKeyUtil.typeCodeCacheKey(typeKey, value)));
        Map<Integer, String> result = new HashMap<>();
        Set<Integer> missing = new LinkedHashSet<>();
        Map<String, String> cached = cacheService.getBatch(
            AccessCacheCatalog.TYPE_CODE, tenantId, new LinkedHashSet<>(cacheKeys.values()));
        cacheKeys.forEach((value, cacheKey) -> {
            String entry = cached.get(cacheKey);
            if (entry != null) {
                result.put(value, entry);
            } else {
                missing.add(value);
            }
        });
        if (missing.isEmpty()) {
            return result;
        }
        CacheReadToken<String> readToken = cacheService.beginRead(AccessCacheCatalog.TYPE_CODE);
        Map<Integer, String> loaded = batchResolveTypeCodes(tenantId, typeKey, missing);
        Map<String, String> refill = new LinkedHashMap<>();
        loaded.forEach((value, code) -> refill.put(cacheKeys.get(value), code));
        cacheService.putBatch(readToken, tenantId, refill);
        result.putAll(loaded);
        return result;
    }

    /**
     * 解析用户外部ID到内部用户ID
     */
    @Override
    public Long resolveUserId(Long tenantId, String subjectTypeCode, String subjectExternalId) {
        Integer userType = resolveTypeValue(tenantId, "user_type", subjectTypeCode);
        if (userType == null) return null;

        AbstractUser user = abstractUserMapper.selectByTypeAndExternalId(tenantId, userType, subjectExternalId);
        return user != null ? user.getId() : null;
    }

    /**
     * 解析资源编码到内部资源ID
     */
    @Override
    public Long resolveResourceId(Long tenantId, String resourceTypeCode, String resourceCode,
                                  String codeType, String domainCode) {
        Integer resourceType = resolveTypeValue(tenantId, "resource_type", resourceTypeCode);
        if (resourceType == null) return null;

        // T-PERM-100：寻址侧归一（空白→default、trim）——与写入侧同口径；授权 INSTANCE 解析、
        // 依赖声明、同步父解析与管理面父解析共用本入口，带空白入参同样命中归一后行
        String effectiveCodeType = (codeType != null && !codeType.isBlank())
                ? codeType.trim() : PermConstants.CodeType.DEFAULT;

        if (domainCode != null && !domainCode.isBlank()) {
            Long domainId = resolveDomainId(tenantId, domainCode);
            if (domainId == null) {
                return null;
            }
            // bizDomainId已从resource_entity移除，不再按BIZ_DOMAIN_ID过滤
        }

        ResourceEntity resource = resourceEntityMapper.selectByTypeCodeAndCodeType(tenantId, resourceType, resourceCode, effectiveCodeType);
        return resource != null ? resource.getId() : null;
    }

    /**
     * 解析操作编码到内部操作ID
     * <p>
     * 操作空间按类型完全隔离（全局操作概念已退役，2026-08-30 设计定案）：
     * 仅解析目标类型的专属操作，查不到返回 null（调用方 fail-closed）。
     * </p>
     */
    @Override
    public Long resolveOperationId(Long tenantId, String operationCode, String resourceTypeCode) {
        // 无类型上下文无从解析（不降级跨类型任取）
        if (resourceTypeCode == null || resourceTypeCode.isBlank()) {
            return null;
        }
        Integer resourceType = resolveTypeValue(tenantId, "resource_type", resourceTypeCode);
        if (resourceType == null) return null;
        OperationPermission op = operationPermissionMapper.selectByResourceTypeAndCode(tenantId, resourceType, operationCode);
        return op != null ? op.getId() : null;
    }

    /**
     * 解析域编码到内部域ID
     */
    @Override
    public Long resolveDomainId(Long tenantId, String domainCode) {
        if (domainCode == null || domainCode.isBlank()) return null;

        BizDomain domain = bizDomainMapper.selectByCode(tenantId, domainCode);
        return domain != null ? domain.getId() : null;
    }

    /**
     * 解析角色外部ID到内部角色ID
     */
    @Override
    public Long resolveRoleId(Long tenantId, String roleTypeCode, String roleExternalId, String domainCode) {
        Integer roleType = resolveTypeValue(tenantId, "role_type", roleTypeCode);
        if (roleType == null) return null;

        if (domainCode != null && !domainCode.isBlank()) {
            Long domainId = resolveDomainId(tenantId, domainCode);
            if (domainId == null) {
                return null;
            }
            // bizDomainId已从abstract_role移除，不再按BIZ_DOMAIN_ID过滤
        }

        AbstractRole role = abstractRoleMapper.selectByTypeAndExternalId(tenantId, roleType, roleExternalId);
        return role != null ? role.getId() : null;
    }

    // ===== 批量解析实现 =====

    /**
     * 批量解析域编码到域ID（内部使用）
     */
    private Map<String, Long> batchResolveDomainIds(Long tenantId, Set<String> domainCodes) {
        if (domainCodes == null || domainCodes.isEmpty()) {
            return Collections.emptyMap();
        }
        // 过滤空值编码
        Set<String> validCodes = domainCodes.stream()
            .filter(code -> code != null && !code.isBlank())
            .collect(Collectors.toSet());
        if (validCodes.isEmpty()) {
            return Collections.emptyMap();
        }
        return bizDomainMapper.selectByCodes(tenantId, validCodes)
            .stream().collect(Collectors.toMap(
                BizDomain::getCode,
                BizDomain::getId,
                (a, b) -> a
            ));
    }

    /**
     * 批量解析操作编码到操作ID
     */
    @Override
    public Map<String, Long> batchResolveOperationIds(Long tenantId, String resourceTypeCode, Set<String> operationCodes) {
        if (operationCodes == null || operationCodes.isEmpty()) {
            return Collections.emptyMap();
        }
        // 过滤空值编码
        Set<String> validCodes = operationCodes.stream()
            .filter(code -> code != null && !code.isBlank())
            .collect(Collectors.toSet());
        if (validCodes.isEmpty()) {
            return Collections.emptyMap();
        }
        // 无类型上下文无从解析（全局操作已退役，不降级跨类型任取）
        if (resourceTypeCode == null || resourceTypeCode.isBlank()) {
            return Collections.emptyMap();
        }
        Integer resourceType = resolveTypeValue(tenantId, "resource_type", resourceTypeCode);
        if (resourceType == null) return Collections.emptyMap();
        Map<String, Long> result = new HashMap<>();
        for (OperationPermission op : operationPermissionMapper.selectByResourceTypeAndCodes(tenantId, resourceType, validCodes)) {
            result.put(op.getCode(), op.getId());
        }
        return result;
    }

    /**
     * 批量解析资源业务键到资源ID
     * <p>
     * 先批量解析类型和域，再按资源类型分组查询，避免N+1问题
     * </p>
     */
    @Override
    public Map<ResourceResolveKey, Long> batchResolveResourceIds(Long tenantId, List<ResourceResolveRequest> requests) {
        if (requests == null || requests.isEmpty()) {
            return Collections.emptyMap();
        }
        // 批量解析所有唯一的资源类型编码
        Set<String> resourceTypeCodes = requests.stream()
            .map(ResourceResolveRequest::resourceTypeCode)
            .filter(code -> code != null && !code.isBlank())
            .collect(Collectors.toSet());
        Map<String, Integer> resourceTypeByCode = batchResolveTypeValues(tenantId, "resource_type", resourceTypeCodes);

        // 批量解析所有唯一的域编码
        Set<String> domainCodes = requests.stream()
            .map(ResourceResolveRequest::domainCode)
            .filter(code -> code != null && !code.isBlank())
            .collect(Collectors.toSet());
        Map<String, Long> domainIdByCode = batchResolveDomainIds(tenantId, domainCodes);

        Map<ResourceResolveKey, Long> result = new HashMap<>();

        // 按资源类型分组进行批量查询
        Map<Integer, List<ResourceResolveRequest>> byResourceType = requests.stream()
            .filter(r -> r.resourceTypeCode() != null && r.resourceCode() != null)
            .filter(r -> resourceTypeByCode.get(r.resourceTypeCode()) != null)
            .collect(Collectors.groupingBy(r -> resourceTypeByCode.get(r.resourceTypeCode())));

        for (Map.Entry<Integer, List<ResourceResolveRequest>> entry : byResourceType.entrySet()) {
            Integer resourceType = entry.getKey();
            List<ResourceResolveRequest> typeRequests = entry.getValue();

            // 收集该资源类型的所有编码
            Set<String> codes = typeRequests.stream()
                .map(ResourceResolveRequest::resourceCode)
                .filter(code -> code != null && !code.isBlank())
                .collect(Collectors.toSet());

            if (codes.isEmpty()) continue;

            // 查询该资源类型的所有匹配资源
            List<ResourceEntity> resources = resourceEntityMapper.selectByTypeAndCodes(tenantId, resourceType, codes);

            // 构建查找映射：code+codeType -> resource（bizDomainId已从resource_entity移除）。
            // 结构化元组键（T-PERM-096）：code/codeType 为自由文本可含分隔符，拼接串无法区分
            // ("sys:user","default") 与 ("sys","user:default") 这类碰撞对（DB 完整元组唯一性不拦）
            Map<ResourceCodeTypeKey, ResourceEntity> resourceLookup = new HashMap<>();
            for (ResourceEntity res : resources) {
                String codeType = res.getCodeType() != null ? res.getCodeType() : PermConstants.CodeType.DEFAULT;
                resourceLookup.put(new ResourceCodeTypeKey(res.getCode(), codeType), res);
            }

            // 匹配请求到资源（T-PERM-100：查找键归一 trim；结果键保持调用方原参形态——
            // 原参与归一入参的调用方各自与请求键自洽配对）
            for (ResourceResolveRequest req : typeRequests) {
                String codeType = req.codeType() != null && !req.codeType().isBlank()
                        ? req.codeType().trim() : PermConstants.CodeType.DEFAULT;
                ResourceEntity res = resourceLookup.get(new ResourceCodeTypeKey(req.resourceCode(), codeType));
                if (res != null) {
                    result.put(req.toKey(), res.getId());
                }
            }
        }

        return result;
    }

    /**
     * 批量解析用户外部ID到用户ID
     */
    @Override
    public Map<String, Long> batchResolveUserIds(Long tenantId, String subjectTypeCode, Set<String> externalIds) {
        if (externalIds == null || externalIds.isEmpty() || subjectTypeCode == null || subjectTypeCode.isBlank()) {
            return Collections.emptyMap();
        }
        Integer userType = resolveTypeValue(tenantId, "user_type", subjectTypeCode);
        if (userType == null) {
            return Collections.emptyMap();
        }
        // 过滤空值外部ID
        Set<String> validIds = externalIds.stream()
            .filter(id -> id != null && !id.isBlank())
            .collect(Collectors.toSet());
        if (validIds.isEmpty()) {
            return Collections.emptyMap();
        }
        return abstractUserMapper.selectByTypeAndExternalIds(tenantId, userType, validIds)
            .stream().collect(Collectors.toMap(
                AbstractUser::getExternalId,
                AbstractUser::getId,
                (a, b) -> a
            ));
    }

    /**
     * 批量解析角色外部ID到角色ID
     */
    @Override
    public Map<String, Long> batchResolveRoleIds(Long tenantId, String roleTypeCode, Set<String> externalIds, String domainCode) {
        if (externalIds == null || externalIds.isEmpty() || roleTypeCode == null || roleTypeCode.isBlank()) {
            return Collections.emptyMap();
        }
        Integer roleType = resolveTypeValue(tenantId, "role_type", roleTypeCode);
        if (roleType == null) {
            return Collections.emptyMap();
        }
        // 过滤空值外部ID
        Set<String> validIds = externalIds.stream()
            .filter(id -> id != null && !id.isBlank())
            .collect(Collectors.toSet());
        if (validIds.isEmpty()) {
            return Collections.emptyMap();
        }
        if (domainCode != null && !domainCode.isBlank()) {
            Long domainId = resolveDomainId(tenantId, domainCode);
            if (domainId == null) {
                return Collections.emptyMap();
            }
            // bizDomainId已从abstract_role移除，不再按BIZ_DOMAIN_ID过滤
        }

        return abstractRoleMapper.selectByTypeAndExternalIds(tenantId, roleType, validIds)
            .stream().collect(Collectors.toMap(
                AbstractRole::getExternalId,
                AbstractRole::getId,
                (a, b) -> a
            ));
    }

    /**
     * 资源两段内存索引键（T-PERM-096）：code+codeType 的结构化元组。
     * <p>code/codeType 为自由文本可含分隔符（如 {@code ":"}），拼接串无法区分
     * {@code ("sys:user","default")} 与 {@code ("sys","user:default")} 这类碰撞对；
     * 元组相等由 record 逐字段判定，无歧义。构造两侧须先做 null→DEFAULT 归一。</p>
     */
    private record ResourceCodeTypeKey(String code, String codeType) {
    }
}
