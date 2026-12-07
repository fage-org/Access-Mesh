package cn.ac.fage.accessmesh.access.type.service.domain;

import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.resource.entity.ServiceConfig;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceEntityDomainService;
import cn.ac.fage.accessmesh.access.resource.service.domain.ServiceConfigDomainService;
import cn.ac.fage.accessmesh.access.sync.guard.LocalProjectionOwner;
import cn.ac.fage.accessmesh.access.type.entity.TypeDefinition;
import cn.ac.fage.accessmesh.access.type.enums.ResourceTypeCode;
import cn.ac.fage.accessmesh.access.type.mapper.TypeDefinitionMapper;
import cn.ac.fage.accessmesh.access.type.service.domain.ResourceAssociationDeclaration.Mode;
import cn.ac.fage.accessmesh.common.exception.BizException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 资源类型级所有权与关联声明守卫（T-ACCESS-169：全面切换至 {@code type_definition} 结构化列与
 * {@code resource_type_relation} 逻辑关系表，禁止再向 {@code type_definition.extra} 写入旧安全键）。
 */
@Component
public class ResourceTypeOwnershipGuard {

    private static final Logger log = LoggerFactory.getLogger(ResourceTypeOwnershipGuard.class);

    public static final String TYPE_KEY_RESOURCE = "resource_type";
    public static final String MODE_MANAGED = "MANAGED";
    public static final String MODE_SYNC = "SYNC";
    public static final Set<String> LEGACY_SECURITY_EXTRA_KEYS = Set.of(
        "managedMode",
        "syncSourceService",
        "associationMode",
        "associationParentTypeCodes",
        "grantOriginRole"
    );

    private static final int SOURCE_SERVICE_MAX_LENGTH = 128;
    private static final int MAX_TYPE_RELATIONS = 200;
    private static final Pattern TYPE_CODE_PATTERN = Pattern.compile("^[A-Z][A-Z0-9_]{0,63}$");

    private final TypeDefinitionMapper typeDefinitionMapper;
    private final ServiceConfigDomainService serviceConfigDomainService;
    private final ResourceEntityDomainService resourceEntityDomainService;
    private final ObjectMapper objectMapper;

    public ResourceTypeOwnershipGuard(TypeDefinitionMapper typeDefinitionMapper,
                                      ServiceConfigDomainService serviceConfigDomainService,
                                      ResourceEntityDomainService resourceEntityDomainService,
                                      ObjectMapper objectMapper) {
        this.typeDefinitionMapper = typeDefinitionMapper;
        this.serviceConfigDomainService = serviceConfigDomainService;
        this.resourceEntityDomainService = resourceEntityDomainService;
        this.objectMapper = objectMapper;
    }

    /**
     * 类型的有效所有权声明。缺省 = MANAGED。
     */
    public record Ownership(String managedMode, String syncSourceService) {

        public static final Ownership MANAGED = new Ownership(MODE_MANAGED, null);

        public boolean syncOwnedBy(String sourceService) {
            return MODE_SYNC.equals(managedMode)
                && syncSourceService != null && syncSourceService.equals(sourceService);
        }

        public String describe() {
            return MODE_SYNC.equals(managedMode) && syncSourceService != null
                ? "业务服务维护（" + syncSourceService + "）"
                : "IAM 管理员维护";
        }
    }

    /**
     * 经过写边界完整校验的类型所有权与关联主类型声明。
     */
    public record ValidatedDeclaration(
        Ownership ownership,
        Mode associationMode,
        List<TypeDefinition> associationParents
    ) {
        public ResourceAssociationDeclaration toAssociationDeclaration() {
            Set<String> codes = associationParents.stream()
                .map(TypeDefinition::getTypeCode)
                .filter(Objects::nonNull)
                .map(c -> c.toUpperCase(Locale.ROOT))
                .collect(Collectors.toCollection(LinkedHashSet::new));
            return new ResourceAssociationDeclaration(associationMode, codes);
        }
    }

    /**
     * 从结构化表列读取类型的有效所有权声明。
     */
    public Ownership ownershipOf(TypeDefinition type) {
        if (type == null || type.getManagedMode() == null || type.getManagedMode().isBlank()) {
            return Ownership.MANAGED;
        }
        String mode = type.getManagedMode().trim().toUpperCase(Locale.ROOT);
        if (MODE_SYNC.equals(mode) && type.getSyncSourceService() != null && !type.getSyncSourceService().isBlank()) {
            return new Ownership(MODE_SYNC, type.getSyncSourceService());
        }
        return Ownership.MANAGED;
    }

    /**
     * 拒绝客户端在 {@code type_definition.extra} 中写入已晋升为结构化列或关系表的旧安全键。
     */
    public void rejectLegacySecurityKeysInExtra(String extraJson) {
        if (extraJson == null || extraJson.isBlank()) {
            return;
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(extraJson);
        } catch (Exception e) {
            throw new IllegalArgumentException("extra 不是合法 JSON", e);
        }
        if (root != null && root.isObject()) {
            List<String> forbidden = new ArrayList<>();
            for (String key : LEGACY_SECURITY_EXTRA_KEYS) {
                if (root.has(key)) {
                    forbidden.add(key);
                }
            }
            if (!forbidden.isEmpty()) {
                throw new IllegalArgumentException(
                    "extra 禁止携带已结构化的安全配置键: " + String.join(", ", forbidden)
                        + "（请使用请求体顶层强类型字段）");
            }
        }
    }

    /**
     * 读取类型（tenant + resource_type + typeCode，仅有效行）的所有权声明。
     */
    public Ownership resolveTypeOwnership(Long tenantId, String resourceTypeCode) {
        if (resourceTypeCode == null || resourceTypeCode.isBlank()) {
            return null;
        }
        TypeDefinition td = typeDefinitionMapper.selectByTypeKeyAndCode(
            tenantId, TYPE_KEY_RESOURCE, resourceTypeCode);
        return td == null ? null : ownershipOf(td);
    }

    /**
     * sync/full-sync 入口门禁：类型须声明 SYNC 且 syncSourceService==调用服务身份，且调用服务已注册并启用。
     */
    public boolean isSyncEntranceAllowed(Long tenantId, String resourceTypeCode, String sourceService) {
        Ownership ownership = resolveTypeOwnership(tenantId, resourceTypeCode);
        if (ownership == null) {
            log.warn("resource type ownership gate: type not found, tenantId={}, typeCode={}",
                tenantId, resourceTypeCode);
            return false;
        }
        if (!ownership.syncOwnedBy(sourceService)) {
            log.warn("resource type ownership gate: source not type owner, tenantId={}, typeCode={}, "
                    + "declaredSource={}, caller={}", tenantId, resourceTypeCode,
                ownership.syncSourceService(), sourceService);
            return false;
        }
        ServiceConfig config = serviceConfigDomainService.selectByTenantAndServiceCode(tenantId, sourceService);
        if (!ServiceConfigDomainService.isRegisteredAndEnabled(config)) {
            log.warn("resource type ownership gate: source service not registered or disabled, "
                + "tenantId={}, serviceCode={}", tenantId, sourceService);
            return false;
        }
        return true;
    }

    /**
     * 写边界强类型声明校验（createType / updateType 共用）。
     *
     * @throws IllegalArgumentException 参数或声明不变量不合法（调用方转为 BizException 20044）
     */
    public ValidatedDeclaration validateAndResolveDeclaration(Long tenantId,
                                                              String typeKey,
                                                              String typeCode,
                                                              boolean isSystemType,
                                                              String managedModeInput,
                                                              String syncSourceServiceInput,
                                                              String associationModeInput,
                                                              List<String> associationParentTypeCodes) {
        return validateAndResolveDeclaration(tenantId, typeKey, typeCode, isSystemType,
            managedModeInput, syncSourceServiceInput, associationModeInput, associationParentTypeCodes, true);
    }

    /**
     * 写边界强类型声明校验（createType / updateType 共用）。
     *
     * @param requireEnabledSourceService 是否校验 SYNC 来源服务已注册且启用（新建或所有权变更时为 true；
     *                                    仅编辑名称/描述/所有者等非所有权字段且来源未变时为 false）
     * @throws IllegalArgumentException 参数或声明不变量不合法（调用方转为 BizException 20044）
     */
    public ValidatedDeclaration validateAndResolveDeclaration(Long tenantId,
                                                              String typeKey,
                                                              String typeCode,
                                                              boolean isSystemType,
                                                              String managedModeInput,
                                                              String syncSourceServiceInput,
                                                              String associationModeInput,
                                                              List<String> associationParentTypeCodes,
                                                              boolean requireEnabledSourceService) {
        String normalizedMode = managedModeInput == null || managedModeInput.isBlank()
            ? MODE_MANAGED
            : managedModeInput.trim().toUpperCase(Locale.ROOT);
        if (!MODE_MANAGED.equals(normalizedMode) && !MODE_SYNC.equals(normalizedMode)) {
            throw new IllegalArgumentException("managedMode 仅允许 MANAGED/SYNC: " + managedModeInput);
        }

        String normalizedSource = null;
        if (syncSourceServiceInput != null) {
            String trimmed = syncSourceServiceInput.trim();
            if (trimmed.isEmpty()) {
                throw new IllegalArgumentException("syncSourceService 不能为空白");
            }
            if (!trimmed.equals(syncSourceServiceInput)) {
                throw new IllegalArgumentException("syncSourceService 不能含首尾空白");
            }
            if (trimmed.length() > SOURCE_SERVICE_MAX_LENGTH) {
                throw new IllegalArgumentException("syncSourceService 长度超过 " + SOURCE_SERVICE_MAX_LENGTH);
            }
            normalizedSource = trimmed;
        }

        Mode assocMode = Mode.parseColumn(associationModeInput);
        boolean hasParentInput = associationParentTypeCodes != null && !associationParentTypeCodes.isEmpty();

        if (!TYPE_KEY_RESOURCE.equals(typeKey)) {
            if (!MODE_MANAGED.equals(normalizedMode) || normalizedSource != null) {
                throw new IllegalArgumentException("managedMode/syncSourceService 仅适用于 type_key=resource_type 的类型");
            }
            if (assocMode != Mode.NONE || hasParentInput) {
                throw new IllegalArgumentException("只有自定义资源类型可声明资源关系");
            }
            return new ValidatedDeclaration(Ownership.MANAGED, Mode.NONE, List.of());
        }

        if (normalizedSource != null && !MODE_SYNC.equals(normalizedMode)) {
            throw new IllegalArgumentException("syncSourceService 仅在 managedMode=SYNC 时允许携带");
        }
        if (MODE_SYNC.equals(normalizedMode) && normalizedSource == null) {
            throw new IllegalArgumentException("managedMode=SYNC 必须携带 syncSourceService");
        }

        Ownership ownership = MODE_SYNC.equals(normalizedMode)
            ? new Ownership(MODE_SYNC, normalizedSource)
            : Ownership.MANAGED;

        if (MODE_SYNC.equals(ownership.managedMode())) {
            String sourceText = ownership.syncSourceService();
            if (ResourceTypeCode.API.equals(typeCode) && !LocalProjectionOwner.SERVICE_CODE.equals(sourceText)) {
                throw new IllegalArgumentException("API 类型所有权由系统种子钉死（SYNC+access-service），禁止声明其他来源: " + sourceText);
            }
            if (LocalProjectionOwner.SERVICE_CODE.equals(sourceText)) {
                if (!isSystemType) {
                    throw new IllegalArgumentException("内部来源 " + LocalProjectionOwner.SERVICE_CODE + " 仅系统预置类型可声明");
                }
            } else {
                if (LocalProjectionOwner.isInternalSourceService(sourceText)) {
                    throw new IllegalArgumentException("保留内部来源不可声明为同步来源: " + sourceText);
                }
                if (requireEnabledSourceService) {
                    ServiceConfig sourceService = serviceConfigDomainService.selectByTenantAndServiceCode(tenantId, sourceText);
                    if (!ServiceConfigDomainService.isRegisteredAndEnabled(sourceService)) {
                        throw new IllegalArgumentException("来源服务未注册或未启用: " + sourceText);
                    }
                }
            }
        }

        if (assocMode == Mode.NONE) {
            if (hasParentInput) {
                throw new IllegalArgumentException("associationMode=NONE 不允许声明 associationParentTypeCodes");
            }
            return new ValidatedDeclaration(ownership, Mode.NONE, List.of());
        }

        if (isSystemType) {
            throw new IllegalArgumentException("只有自定义资源类型可声明资源关系");
        }
        if (assocMode == Mode.EXCLUSIVE && !MODE_SYNC.equals(ownership.managedMode())
            || assocMode == Mode.SHARED && !MODE_MANAGED.equals(ownership.managedMode())) {
            throw new IllegalArgumentException("专属类型必须由 SYNC 维护，通用类型必须由 MANAGED 维护");
        }

        Set<String> normalizedParents = normalizeResourceTypeCodes(associationParentTypeCodes, "associationParentTypeCodes");
        if (normalizedParents.isEmpty()) {
            throw new IllegalArgumentException("associationParentTypeCodes 必须为非空数组，最多 " + MAX_TYPE_RELATIONS + " 项");
        }
        String normalizedSelfCode = typeCode == null ? null : typeCode.toUpperCase(Locale.ROOT);
        if (normalizedSelfCode != null && normalizedParents.contains(normalizedSelfCode)) {
            throw new IllegalArgumentException("资源关系不允许自身归属或递归引用");
        }
        List<TypeDefinition> parents = typeDefinitionMapper.selectByTypeKeyAndCodes(
            tenantId, TYPE_KEY_RESOURCE, normalizedParents);
        if (parents.size() != normalizedParents.size()) {
            throw new IllegalArgumentException("允许主资源类型不存在");
        }
        for (TypeDefinition parent : parents) {
            Ownership parentOwnership = ownershipOf(parent);
            Mode parentAssocMode = Mode.parseColumn(parent.getAssociationMode());
            if (Boolean.TRUE.equals(parent.getIsSystem())
                || parentAssocMode != Mode.NONE
                || !MODE_SYNC.equals(parentOwnership.managedMode())
                || LocalProjectionOwner.isInternalSourceService(parentOwnership.syncSourceService())) {
                throw new IllegalArgumentException("主资源必须为自定义业务服务维护类型且不得为关联类型");
            }
            if (assocMode == Mode.EXCLUSIVE
                && !Objects.equals(ownership.syncSourceService(), parentOwnership.syncSourceService())) {
                throw new IllegalArgumentException("专属类型与主类型必须由同一业务服务维护");
            }
        }
        return new ValidatedDeclaration(ownership, assocMode, parents);
    }

    /**
     * 校验并解析普通子权限白名单 {@code SUB_PERM_CHILD}（取消通配 {@code *}，全大写标准化，不可指向自身）。
     */
    public List<TypeDefinition> validateAndResolveSubPermChildren(Long tenantId,
                                                                  String typeKey,
                                                                  String selfTypeCode,
                                                                  List<String> subPermChildTypeCodes) {
        if (subPermChildTypeCodes == null) {
            return List.of();
        }
        if (!TYPE_KEY_RESOURCE.equals(typeKey)) {
            if (!subPermChildTypeCodes.isEmpty()) {
                throw new IllegalArgumentException("subPermChildTypeCodes 仅适用于 type_key=resource_type 的类型");
            }
            return List.of();
        }
        Set<String> normalizedChildren = normalizeResourceTypeCodes(subPermChildTypeCodes, "subPermChildTypeCodes");
        if (normalizedChildren.isEmpty()) {
            return List.of();
        }
        String normalizedSelfCode = selfTypeCode == null ? null : selfTypeCode.toUpperCase(Locale.ROOT);
        if (normalizedSelfCode != null && normalizedChildren.contains(normalizedSelfCode)) {
            throw new IllegalArgumentException("subPermChildTypeCodes 不允许包含自身类型: " + normalizedSelfCode);
        }
        List<TypeDefinition> children = typeDefinitionMapper.selectByTypeKeyAndCodes(
            tenantId, TYPE_KEY_RESOURCE, normalizedChildren);
        if (children.size() != normalizedChildren.size()) {
            Set<String> found = children.stream().map(TypeDefinition::getTypeCode).collect(Collectors.toSet());
            List<String> missing = normalizedChildren.stream().filter(c -> !found.contains(c)).toList();
            throw new IllegalArgumentException("子权限白名单包含不存在的资源类型: " + String.join(", ", missing));
        }
        return children;
    }

    /**
     * 声明变更守卫（type-definition update）：所有权声明或关联声明有效值变更时，系统预置类型一律拒绝，
     * 自定义类型存在有效资源行时拒绝。
     */
    public void rejectIfDeclarationChangeBlocked(Long tenantId,
                                                 TypeDefinition existingType,
                                                 Ownership newOwnership,
                                                 ResourceAssociationDeclaration oldAssociation,
                                                 ResourceAssociationDeclaration newAssociation) {
        if (!TYPE_KEY_RESOURCE.equals(existingType.getTypeKey())) {
            return;
        }
        Ownership oldOwnership = ownershipOf(existingType);
        boolean ownershipChanged = !Objects.equals(oldOwnership, newOwnership);
        boolean associationChanged = !Objects.equals(oldAssociation, newAssociation);
        if (!ownershipChanged && !associationChanged) {
            return;
        }
        if (Boolean.TRUE.equals(existingType.getIsSystem())) {
            throw new BizException(AccessErrorCode.TYPE_OWNERSHIP_CHANGE_CONFLICT.getCode(),
                "系统预置类型所有权声明不可变更: " + existingType.getTypeCode()
                    + "，" + oldOwnership.describe() + "→ " + newOwnership.describe());
        }
        if (resourceEntityDomainService.hasValidRowsOfType(tenantId, existingType.getTypeValue())) {
            if (associationChanged) {
                throw new BizException(AccessErrorCode.RESOURCE_ASSOCIATION_CONFLICT.getCode(),
                    "类型已有有效资源，不允许改变关系用途: " + existingType.getTypeCode());
            }
            throw new BizException(AccessErrorCode.TYPE_OWNERSHIP_CHANGE_CONFLICT.getCode(),
                "类型所有权声明不可变更（类型下存在有效资源行）: " + existingType.getTypeCode()
                    + "，" + oldOwnership.describe() + "→ " + newOwnership.describe());
        }
    }

    public TypeDefinition rejectIfSyncManagedType(Long tenantId, String resourceTypeCode) {
        TypeDefinition td = typeDefinitionMapper.selectByTypeKeyAndCode(
            tenantId, TYPE_KEY_RESOURCE, resourceTypeCode);
        if (td != null) {
            rejectIfSyncOwned(ownershipOf(td), td.getTypeCode());
        }
        return td;
    }

    public Map<String, TypeDefinition> rejectIfAnySyncManagedByCodes(Long tenantId, Collection<String> resourceTypeCodes) {
        if (resourceTypeCodes == null || resourceTypeCodes.isEmpty()) {
            return Map.of();
        }
        List<TypeDefinition> types = typeDefinitionMapper.selectByTypeKeyAndCodes(
            tenantId, TYPE_KEY_RESOURCE, new LinkedHashSet<>(resourceTypeCodes));
        for (TypeDefinition td : types) {
            rejectIfSyncOwned(ownershipOf(td), td.getTypeCode());
        }
        return types.stream().collect(Collectors.toMap(TypeDefinition::getTypeCode, td -> td));
    }

    public void rejectIfAnySyncManagedByValues(Long tenantId, Collection<Integer> resourceTypeValues) {
        if (resourceTypeValues == null || resourceTypeValues.isEmpty()) {
            return;
        }
        List<TypeDefinition> types = typeDefinitionMapper.selectByTypeKeyAndValues(
            tenantId, TYPE_KEY_RESOURCE, new LinkedHashSet<>(resourceTypeValues));
        for (TypeDefinition td : types) {
            rejectIfSyncOwned(ownershipOf(td), td.getTypeCode());
        }
    }

    /**
     * 标准化并校验资源类型编码列表（上限 200、禁止空白/通配符 {@code *}/非法字符/重复项，全大写归一）。
     */
    public static Set<String> normalizeResourceTypeCodes(List<String> rawCodes, String fieldName) {
        if (rawCodes == null || rawCodes.isEmpty()) {
            return Set.of();
        }
        if (rawCodes.size() > MAX_TYPE_RELATIONS) {
            throw new IllegalArgumentException(fieldName + " 最多允许 " + MAX_TYPE_RELATIONS + " 项");
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String item : rawCodes) {
            if (item == null || item.isBlank()) {
                throw new IllegalArgumentException(fieldName + " 不能包含空白项");
            }
            String upper = item.trim().toUpperCase(Locale.ROOT);
            if ("*".equals(upper)) {
                throw new IllegalArgumentException(fieldName + " 不支持通配符 *，必须显式列出类型编码");
            }
            if (!TYPE_CODE_PATTERN.matcher(upper).matches()) {
                throw new IllegalArgumentException(fieldName + " 含非法类型编码: " + item);
            }
            if (!normalized.add(upper)) {
                throw new IllegalArgumentException(fieldName + " 含重复类型编码: " + upper);
            }
        }
        return normalized;
    }

    private static void rejectIfSyncOwned(Ownership ownership, String resourceTypeCode) {
        if (ownership != null && MODE_SYNC.equals(ownership.managedMode())) {
            if (LocalProjectionOwner.SERVICE_CODE.equals(ownership.syncSourceService())) {
                throw new BizException(AccessErrorCode.RESOURCE_EXTERNALLY_MAINTAINED.getCode(),
                    "资源由系统事实链路维护（用户/组织/菜单/角色/类型定义/条件管理、"
                        + "服务接口同步 service-config/sync-v2），资源管理面只读: resourceTypeCode="
                        + resourceTypeCode);
            }
            throw new BizException(AccessErrorCode.RESOURCE_EXTERNALLY_MAINTAINED.getCode(),
                "资源由外部来源维护，请到来源系统操作: resourceTypeCode=" + resourceTypeCode
                    + ", syncSourceService=" + ownership.syncSourceService());
        }
    }
}
