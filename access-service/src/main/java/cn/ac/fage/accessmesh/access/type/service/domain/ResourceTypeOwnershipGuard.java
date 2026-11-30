package cn.ac.fage.accessmesh.access.type.service.domain;

import cn.ac.fage.accessmesh.access.sync.guard.LocalProjectionOwner;
import cn.ac.fage.accessmesh.access.resource.entity.ServiceConfig;
import cn.ac.fage.accessmesh.access.type.entity.TypeDefinition;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.type.enums.ResourceTypeCode;
import cn.ac.fage.accessmesh.access.resource.service.domain.ServiceConfigDomainService;
import cn.ac.fage.accessmesh.access.type.mapper.TypeDefinitionMapper;
import cn.ac.fage.accessmesh.common.exception.BizException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceEntityDomainService;

/**
 * 资源类型级所有权守卫（T-PERM-052 定案 2026-09-05：类型级所有权取代行级判定）。
 * <p>
 * 每个 resource_type 类型声明唯一所有权模式，约定键位于 {@code type_definition.extra}：
 * {@code managedMode}（MANAGED=管理面维护，缺省值 / SYNC=外部同步维护）与
 * {@code syncSourceService}（mode=SYNC 时必填，声明来源服务）。判定规则：
 * </p>
 * <ul>
 *   <li>外部 {@code resource-entity/sync|full-sync}：类型必须声明 SYNC 且来源==调用服务身份；</li>
 *   <li>管理面 {@code resource-entity/create|batch-create|update|move|remove}（含级联删除的
 *       后代全集）：目标类型声明 SYNC 时一律拒绝（20055）；</li>
 *   <li>声明变更：系统预置类型（is_system=true）所有权声明一律不可变更（20056，
 *       codex 二轮复评 P1-1 定案——事实链路类型翻转后事实写入方照旧写即双 writer）；
 *       自定义类型在类型下存在有效资源行时有效值不得变更（20056，含删除键隐式切回
 *       MANAGED）。</li>
 *   <li>内部来源声明（2026-09-05 补充定案；T-ADMIN-025 增 ADMIN_FILE、T-PERM-051 增
 *       TYPE_DEFINITION、T-PERM-048 增 CONDITION）：事实链路类型
 *       （USER/ORG/MENU/ROLE/ADMIN_FILE/TYPE_DEFINITION/CONDITION）
 *       由种子声明 SYNC + syncSourceService=access-service——外部同步一律拒绝（来源不匹配）、
 *       管理面资源 CRUD 一律 20055（行由用户/组织/菜单/角色管理、文件夹预置/惰性登记、
 *       类型定义管理、条件管理（MANAGED 条件投影，T-PERM-048）自动维护），收编原类型保留
 *       清单与行级 owner=access-service 投影防线两套旧机制。API 类型同款种子声明（T-PERM-069，
 *       2026-09-18「仅 API 收紧」定案）：唯一事实入口=service-config/sync-v2 接口声明通道
 *       （领域直写不经本守卫管理面门禁）+bootstrap 固定图种子，管理面 20055 enforcement
 *       堵手工 MANUAL 行口径外通道；SERVICE 维持 MANAGED（新行唯一通道=管理面手工建行，
 *       做按服务实例级授权目标行——收紧即零 writer）。</li>
 * </ul>
 * <p>
 * 保存边界（type-definition create/update）由 {@link #validateExtraDeclaration} 校验结构，
 * 防止合法 JSON 但错误结构（已知键非法值/缺来源/显式 null）静默落库后在运行时表现为
 * MANAGED——对齐 SyncTypeGuard.validateSyncTypesExtra 先例。extra 是开放扩展位：未知键
 * 不视为声明（拼错键=无声明，按缺省 MANAGED，与合法扩展键不可区分故不拒绝）。extra 损坏时
 * 读取侧按 MANAGED 处理：对外部同步 fail-closed（拒绝）、对管理面 fail-open（可写=可恢复
 * 方向，管理员可清理损坏声明后重新声明，WARN 日志定位）。
 * </p>
 * <p>
 * 结构规则只有一份实现：保存边界与读取侧共用 {@link #parseDeclaration}，各自决定不合法时的处理
 * （保存侧拒绝，调用方转为 20044；读取侧回退 MANAGED）。两侧曾各写一份，读取侧漏掉「来源不超过
 * 128 字符」后把超长来源读成合法 SYNC，类型变得无人可写（T-PERM-126）。
 * </p>
 */
@Component
public class ResourceTypeOwnershipGuard {

    private static final Logger log = LoggerFactory.getLogger(ResourceTypeOwnershipGuard.class);

    public static final String TYPE_KEY_RESOURCE = "resource_type";
    public static final String EXTRA_KEY_MANAGED_MODE = "managedMode";
    public static final String EXTRA_KEY_SYNC_SOURCE_SERVICE = "syncSourceService";
    public static final String MODE_MANAGED = "MANAGED";
    public static final String MODE_SYNC = "SYNC";
    /** 来源编码上限（对齐 service_config.service_code / sync_metadata.source_service 的 128 列宽，
     * 保存校验与读取回退共用——codex 五轮复评 P1：读取侧漏判超长来源会重现零 writer 锁死） */
    private static final int SOURCE_SERVICE_MAX_LENGTH = 128;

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
     * 类型的有效所有权声明。缺省（无键/无 extra）= MANAGED。
     */
    public record Ownership(String managedMode, String syncSourceService) {

        public static final Ownership MANAGED = new Ownership(MODE_MANAGED, null);

        /** 本类型是否声明为由 {@code sourceService} 同步维护（mode=SYNC 且来源匹配）。 */
        public boolean syncOwnedBy(String sourceService) {
            return MODE_SYNC.equals(managedMode)
                    && syncSourceService != null && syncSourceService.equals(sourceService);
        }

        /** 提示文本用的可读描述：MANAGED=IAM 管理员维护，SYNC=业务服务维护（来源）。 */
        public String describe() {
            return MODE_SYNC.equals(managedMode) && syncSourceService != null
                    ? "业务服务维护（" + syncSourceService + "）"
                    : "IAM 管理员维护";
        }
    }

    /**
     * 解析 extra 中的所有权声明。键缺失/extra 为空 = MANAGED；结构不合法（{@link #parseDeclaration}
     * 列出的各条）一律 WARN 后按 MANAGED 处理，WARN 带不合法原因。回退而不是拒绝的原因（codex 四/五轮
     * 复评 P1/P2）：只校验 JSON 合法性与 mode 文本性时，{@code SYNC+非文本来源}或超长来源会解析成
     * 无人可满足的 SYNC：外部同步被拒、管理面 20055，而 20056 行数守卫又阻止修复，存量类型被锁成
     * 零 writer。回退 MANAGED = fail-closed + 可恢复方向，与类注释/契约承诺一致。
     */
    public Ownership parseOwnership(String extraJson) {
        if (extraJson == null || extraJson.isBlank()) {
            return Ownership.MANAGED;
        }
        ParsedDeclaration parsed;
        try {
            parsed = parseDeclaration(objectMapper.readTree(extraJson));
        } catch (Exception e) {
            log.warn("resource type ownership: invalid extra json, fallback MANAGED: {}", extraJson, e);
            return Ownership.MANAGED;
        }
        if (!parsed.isValid()) {
            log.warn("resource type ownership: {}, fallback MANAGED: {}", parsed.invalidReason(), extraJson);
            return Ownership.MANAGED;
        }
        return parsed.ownership();
    }

    /**
     * 所有权声明的结构解析结果，三态之一：未出现声明键、合法、不合法。
     *
     * @param declared      extra 是否出现声明键
     * @param ownership     合法时的声明值（未声明为缺省 MANAGED）；不合法时为 {@code null}
     * @param invalidReason 不合法原因；合法时为 {@code null}
     * @param explicitNull  不合法原因是否为「已知键显式 null」。保存侧把它排在类型种类限定之前报出、
     *                      其余结构原因排在其后，报出顺序才与两段规则合并前一致
     */
    private record ParsedDeclaration(boolean declared, Ownership ownership, String invalidReason, boolean explicitNull) {

        private static final ParsedDeclaration UNDECLARED =
                new ParsedDeclaration(false, Ownership.MANAGED, null, false);

        private static ParsedDeclaration valid(Ownership value) {
            return new ParsedDeclaration(true, value, null, false);
        }

        private static ParsedDeclaration invalid(String reason) {
            return new ParsedDeclaration(true, null, reason, false);
        }

        private static ParsedDeclaration invalidExplicitNull() {
            return new ParsedDeclaration(true, null, EXTRA_KEY_MANAGED_MODE + "/" + EXTRA_KEY_SYNC_SOURCE_SERVICE
                    + " 不接受显式 null（清除声明请删除键）", true);
        }

        private boolean isValid() {
            return invalidReason == null;
        }
    }

    /**
     * 所有权声明的结构解析，保存边界与读取侧共用。规则按保存侧既有报出顺序排列：已知键显式 null →
     * 维护方须为字符串且取值 {MANAGED, SYNC} → 来源须为字符串、非空白、不含首尾空白、不超过 128 字符 →
     * 来源仅随 SYNC 声明 → SYNC 必须携带来源。「声明键仅适用于 type_key=resource_type」需要类型种类，
     * 由保存侧在显式 null 之后、其余结构原因之前校验（{@link #validateExtraDeclaration}）。
     */
    private ParsedDeclaration parseDeclaration(JsonNode root) {
        JsonNode mode = root.get(EXTRA_KEY_MANAGED_MODE);
        JsonNode source = root.get(EXTRA_KEY_SYNC_SOURCE_SERVICE);
        if (mode == null && source == null) {
            return ParsedDeclaration.UNDECLARED;
        }
        // 已知键显式 null 与「清除声明=删除键」语义歧义（落库后运行时按缺省 MANAGED 判定）：
        // 保存边界 fail-closed 拒绝（codex 二轮复评定案 2026-09-05），读取侧记 WARN 回退
        if ((mode != null && mode.isNull()) || (source != null && source.isNull())) {
            return ParsedDeclaration.invalidExplicitNull();
        }
        String modeText = null;
        if (mode != null) {
            if (!mode.isTextual()) {
                return ParsedDeclaration.invalid("extra." + EXTRA_KEY_MANAGED_MODE + " 必须为字符串");
            }
            modeText = mode.asText();
            if (!MODE_MANAGED.equals(modeText) && !MODE_SYNC.equals(modeText)) {
                return ParsedDeclaration.invalid("extra." + EXTRA_KEY_MANAGED_MODE
                        + " 仅允许 " + MODE_MANAGED + "/" + MODE_SYNC + ": " + modeText);
            }
        }
        String sourceText = null;
        if (source != null) {
            if (!source.isTextual()) {
                return ParsedDeclaration.invalid("extra." + EXTRA_KEY_SYNC_SOURCE_SERVICE + " 必须为字符串");
            }
            String raw = source.asText();
            sourceText = raw.trim();
            if (sourceText.isEmpty()) {
                return ParsedDeclaration.invalid(EXTRA_KEY_SYNC_SOURCE_SERVICE + " 不能为空白");
            }
            if (!sourceText.equals(raw)) {
                return ParsedDeclaration.invalid(EXTRA_KEY_SYNC_SOURCE_SERVICE
                        + " 不能含首尾空白（校验按 trim 值、运行时按原值精确匹配，会造出无人可同步的类型）");
            }
            // 长度对齐 service_config.service_code / sync_metadata.source_service 的 128 列宽：
            // 65~128 字符的合法注册服务不应被拒绝（codex 复评 P2）；超长来源不可能匹配任何注册服务，
            // 读取侧若当成有效 SYNC 会重现「同步拒+管理面 20055+20056 阻修复」零 writer 锁死（codex 五轮复评 P1）
            if (sourceText.length() > SOURCE_SERVICE_MAX_LENGTH) {
                return ParsedDeclaration.invalid("extra." + EXTRA_KEY_SYNC_SOURCE_SERVICE
                        + " 长度超过 " + SOURCE_SERVICE_MAX_LENGTH);
            }
        }
        if (sourceText != null && !MODE_SYNC.equals(modeText)) {
            return ParsedDeclaration.invalid(EXTRA_KEY_SYNC_SOURCE_SERVICE
                    + " 仅在 " + EXTRA_KEY_MANAGED_MODE + "=" + MODE_SYNC + " 时允许携带");
        }
        if (MODE_SYNC.equals(modeText)) {
            if (sourceText == null) {
                return ParsedDeclaration.invalid(EXTRA_KEY_MANAGED_MODE + "=" + MODE_SYNC
                        + " 必须携带 " + EXTRA_KEY_SYNC_SOURCE_SERVICE);
            }
            return ParsedDeclaration.valid(new Ownership(modeText, sourceText));
        }
        return ParsedDeclaration.valid(Ownership.MANAGED);
    }

    /**
     * 读取类型（tenant + resource_type + typeCode，仅有效行）的所有权声明。
     *
     * @return 声明；类型不存在返回 {@code null}
     */
    public Ownership resolveTypeOwnership(Long tenantId, String resourceTypeCode) {
        TypeDefinition td = typeDefinitionMapper.selectByTypeKeyAndCode(
                tenantId, TYPE_KEY_RESOURCE, resourceTypeCode);
        return td == null ? null : parseOwnership(td.getExtra());
    }

    /**
     * sync/full-sync 入口门禁（评审 P1 补强，2026-09-05）：类型须声明 SYNC 且
     * syncSourceService==调用服务身份，且调用服务在 service_config 注册、未软删、
     * status=1 启用——对齐主体/角色/user_role 通道白名单语义（服务停用/注销即四通道
     * 一起断）。内部来源 access-service 天然不可达（rejectInternalSourceService 先拒
     * 外部冒充，类型声明 SYNC+access-service 对任何外部来源均不匹配），无需豁免分支。
     * 真实拒绝原因仅记内部日志（不向调用方泄露判定明细，SyncTypeGuard 先例）。
     *
     * @return true=放行；false=拒绝（统一 RESOURCE_TYPE_OWNERSHIP_DENIED）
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
     * 保存边界校验（type-definition create/update 写入口）：
     * managedMode/syncSourceService 仅允许出现在 {@code type_key=resource_type} 的 extra 上；
     * mode 值域 {MANAGED, SYNC}；SYNC 必须携带非空白来源（禁止首尾空白——校验 trim 后与落库
     * 原值不一致会造出无人可同步的锁死类型）且来源须为已注册、未软删、status=1 的服务——与
     * 运行时入口 {@link #isSyncEntranceAllowed} 同规则；保留内部来源（access-service 之外，
     * 如 admin-service）拒绝。唯一豁免：{@code syncSourceService=access-service}（内部来源
     * 声明，收编事实链路类型，仅 is_system=true 的系统预置类型可声明，防止自定义类型锁死成
     * 无人写入的孤岛）；API 类型仅可携带种子同款声明（SYNC+access-service 等值回写放行——
     * 语义对齐 USER 系统类型「同声明重复提交放行」先例，有效变更仍由 20056 钉死；携带其他
     * 来源的 SYNC 声明一律在保存边界拒绝，防止绕过种子口径造出第二声明——T-PERM-069 外评
     * 处置 2026-09-18）。已知键显式 null 拒绝（清除声明=删除键）。
     * 结构规则与读取侧 {@link #parseOwnership} 共用 {@link #parseDeclaration}；本方法先做关联声明
     * 校验，再按解析结果追加类型种类限定与来源引用校验。
     *
     * @param typeCode     目标类型编码（API 类型拒绝非种子来源的 SYNC 声明用）
     * @param isSystemType 目标类型是否系统预置（create 恒 false——is_system 不可由 API 创建）
     * @throws IllegalArgumentException 结构不合法（调用方转为 BizException 20044 返回，
     *                                  对齐 SyncTypeGuard.validateSyncTypesExtra 先例）
     */
    public void validateExtraDeclaration(Long tenantId, String typeKey, String typeCode,
                                         String extraJson, boolean isSystemType) {
        if (extraJson == null || extraJson.isBlank()) {
            return;
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(extraJson);
        } catch (Exception e) {
            throw new IllegalArgumentException("extra 不是合法 JSON", e);
        }
        validateAssociationDeclaration(tenantId, typeKey, typeCode, extraJson, root, isSystemType);
        ParsedDeclaration parsed = parseDeclaration(root);
        if (!parsed.declared()) {
            return;
        }
        // 报出顺序与两段规则合并前一致：显式 null 先于类型种类限定，其余结构原因后于类型种类限定
        if (parsed.explicitNull()) {
            throw new IllegalArgumentException(parsed.invalidReason());
        }
        if (!TYPE_KEY_RESOURCE.equals(typeKey)) {
            throw new IllegalArgumentException(
                    EXTRA_KEY_MANAGED_MODE + "/" + EXTRA_KEY_SYNC_SOURCE_SERVICE
                            + " 仅适用于 type_key=resource_type 的类型");
        }
        if (!parsed.isValid()) {
            throw new IllegalArgumentException(parsed.invalidReason());
        }
        Ownership ownership = parsed.ownership();
        if (MODE_SYNC.equals(ownership.managedMode())) {
            String sourceText = ownership.syncSourceService();
            // T-PERM-069 外评处置（2026-09-18，grok P3）：API 硬拒收窄为「非种子同款来源」——
            // 种子等值回写（SYNC+access-service）落入下方内部来源豁免（对齐 USER 系统类型
            // 同声明回写放行先例，有效变更由 rejectIfDeclarationChangeBlocked 20056 钉死），
            // 否则 get-then-update 原样回传种子 extra 会误报 20044 参数错
            if (ResourceTypeCode.API.equals(typeCode) && !LocalProjectionOwner.SERVICE_CODE.equals(sourceText)) {
                throw new IllegalArgumentException("API 类型所有权由系统种子钉死（SYNC+access-service，"
                        + "唯一事实入口 service-config 接口声明通道），禁止经类型定义接口声明其他来源: "
                        + sourceText);
            }
            // 内部来源豁免：access-service 不是 service_config 注册行（rejectInternalSourceService
            // 同时禁止外部 sync 冒充），仅系统预置类型可声明——事实链路类型（含 T-ADMIN-025 增的 ADMIN_FILE）
            if (LocalProjectionOwner.SERVICE_CODE.equals(sourceText)) {
                if (!isSystemType) {
                    throw new IllegalArgumentException("内部来源 " + LocalProjectionOwner.SERVICE_CODE
                            + " 仅系统预置类型可声明");
                }
                return;
            }
            // codex 二轮复评 P2：保留内部来源（admin-service 等退役内部同步身份）一律拒绝——
            // 运行时 rejectInternalSourceService 拒绝其冒充，声明它=保存出无人可写的锁死类型
            if (LocalProjectionOwner.isInternalSourceService(sourceText)) {
                throw new IllegalArgumentException("保留内部来源不可声明为同步来源: " + sourceText);
            }
            // codex 二轮复评 P2：保存侧与运行时入口（isSyncEntranceAllowed）同规则——
            // 已注册且 status=1 启用（软删经查询谓词排除，判定单源见
            // ServiceConfigDomainService.isRegisteredAndEnabled）；仅查注册非空会保存出
            // 「管理面 20055、同步入口 status 拒绝」的无人可写类型
            ServiceConfig sourceService = serviceConfigDomainService.selectByTenantAndServiceCode(tenantId, sourceText);
            if (!ServiceConfigDomainService.isRegisteredAndEnabled(sourceService)) {
                throw new IllegalArgumentException("来源服务未注册或未启用: " + sourceText);
            }
        }
    }

    private void validateAssociationDeclaration(Long tenantId, String typeKey, String typeCode,
                                                String extra, JsonNode root, boolean systemType) {
        if (root.get("associationMode") == null && root.get("associationParentTypeCodes") == null) return;
        if (!TYPE_KEY_RESOURCE.equals(typeKey) || systemType) {
            throw new IllegalArgumentException("只有自定义资源类型可声明资源关系");
        }
        ResourceAssociationDeclaration declaration = ResourceAssociationDeclaration.from(root);
        if (declaration.mode() == ResourceAssociationDeclaration.Mode.NONE) return;
        Ownership ownership = parseOwnership(extra);
        if (declaration.mode() == ResourceAssociationDeclaration.Mode.EXCLUSIVE && !MODE_SYNC.equals(ownership.managedMode())
            || declaration.mode() == ResourceAssociationDeclaration.Mode.SHARED && !MODE_MANAGED.equals(ownership.managedMode())) {
            throw new IllegalArgumentException("专属类型必须由 SYNC 维护，通用类型必须由 MANAGED 维护");
        }
        if (declaration.parentTypeCodes().contains(typeCode)) {
            throw new IllegalArgumentException("资源关系不允许自身归属或递归引用");
        }
        List<TypeDefinition> parents = typeDefinitionMapper.selectByTypeKeyAndCodes(
            tenantId, TYPE_KEY_RESOURCE, declaration.parentTypeCodes());
        if (parents.size() != declaration.parentTypeCodes().size()) {
            throw new IllegalArgumentException("允许主资源类型不存在");
        }
        for (TypeDefinition parent : parents) {
            Ownership parentOwnership = parseOwnership(parent.getExtra());
            if (ResourceAssociationDeclaration.parse(objectMapper, parent.getExtra()).mode() != ResourceAssociationDeclaration.Mode.NONE
                || !MODE_SYNC.equals(parentOwnership.managedMode())
                || LocalProjectionOwner.isInternalSourceService(parentOwnership.syncSourceService())) {
                throw new IllegalArgumentException("主资源必须由业务服务维护且不得为关联类型");
            }
            if (declaration.mode() == ResourceAssociationDeclaration.Mode.EXCLUSIVE
                && !Objects.equals(ownership.syncSourceService(), parentOwnership.syncSourceService())) {
                throw new IllegalArgumentException("专属类型与主类型必须由同一业务服务维护");
            }
        }
    }

    /**
     * 声明变更守卫（type-definition update）：resource_type 类型的所有权声明有效值变更
     * （含删除键隐式切回 MANAGED）时——系统预置类型（is_system）一律拒绝；自定义类型在
     * 类型下仍存在有效资源行时拒绝（20056）。声明未变时放行。
     */
    public void rejectIfDeclarationChangeBlocked(Long tenantId, TypeDefinition existingType, String newExtraJson) {
        if (!TYPE_KEY_RESOURCE.equals(existingType.getTypeKey())) {
            return;
        }
        Ownership oldDeclaration = parseOwnership(existingType.getExtra());
        Ownership newDeclaration = parseOwnership(newExtraJson);
        boolean associationChanged = !ResourceAssociationDeclaration.parse(objectMapper, existingType.getExtra())
            .equals(ResourceAssociationDeclaration.parse(objectMapper, newExtraJson));
        if (Objects.equals(oldDeclaration, newDeclaration) && !associationChanged) {
            return;
        }
        // codex 二轮复评 P1-1 定案（2026-09-05）：系统预置类型所有权声明钉死——事实链路类型
        // （事实链路类型=SYNC+access-service）即使零行翻转为 MANAGED/外部来源，事实链路
        // 照旧无条件投影写入即成双 writer（顺序性破坏，无需并发）；先例：is_system 类型禁止删除
        if (Boolean.TRUE.equals(existingType.getIsSystem())) {
            throw new BizException(AccessErrorCode.TYPE_OWNERSHIP_CHANGE_CONFLICT.getCode(),
                    "系统预置类型所有权声明不可变更: " + existingType.getTypeCode()
                            + "，" + oldDeclaration.describe() + "→ " + newDeclaration.describe());
        }
        if (resourceEntityDomainService.hasValidRowsOfType(tenantId, existingType.getTypeValue())) {
            if (associationChanged) throw new BizException(AccessErrorCode.RESOURCE_ASSOCIATION_CONFLICT.getCode(),
                "类型已有有效资源，不允许改变关系用途: " + existingType.getTypeCode());
            throw new BizException(AccessErrorCode.TYPE_OWNERSHIP_CHANGE_CONFLICT.getCode(),
                    "类型所有权声明不可变更（类型下存在有效资源行）: " + existingType.getTypeCode()
                            + "，" + oldDeclaration.describe() + "→ " + newDeclaration.describe());
        }
    }

    /**
     * 管理面写入口守卫（create/update/move 单类型）：类型声明 SYNC 时拒绝（20055）。
     * 类型不存在不在此拦截（由调用方存在性校验负责）。
     * <p>
     * codex 三轮复评 P1-2（写路径权威化）：门禁本身即库内直查 type_definition，通过时返回
     * 类型权威行供 create 直接消费 typeValue——写路径不再经 TYPE_VALUE 类型缓存（10s L2 且
     * 历史上删除类型无失效，陈旧缓存会产出引用已删类型值的孤儿资源行）。
     *
     * @return 类型权威行；类型不存在返回 {@code null}
     */
    public TypeDefinition rejectIfSyncManagedType(Long tenantId, String resourceTypeCode) {
        TypeDefinition td = typeDefinitionMapper.selectByTypeKeyAndCode(
                tenantId, TYPE_KEY_RESOURCE, resourceTypeCode);
        if (td != null) {
            rejectIfSyncOwned(parseOwnership(td.getExtra()), td.getTypeCode());
        }
        return td;
    }

    /**
     * 管理面写入口守卫（batch-create 按类型码集合一次批量查询，N+1 禁令）：
     * 任一类型声明 SYNC 时拒绝（20055）。返回码→类型权威行映射供批量创建直接消费
     * typeValue（同 {@link #rejectIfSyncManagedType} 写路径权威化口径）。
     */
    public Map<String, TypeDefinition> rejectIfAnySyncManagedByCodes(Long tenantId, Collection<String> resourceTypeCodes) {
        if (resourceTypeCodes == null || resourceTypeCodes.isEmpty()) {
            return Map.of();
        }
        List<TypeDefinition> types = typeDefinitionMapper.selectByTypeKeyAndCodes(
                tenantId, TYPE_KEY_RESOURCE, new LinkedHashSet<>(resourceTypeCodes));
        for (TypeDefinition td : types) {
            rejectIfSyncOwned(parseOwnership(td.getExtra()), td.getTypeCode());
        }
        return types.stream().collect(Collectors.toMap(TypeDefinition::getTypeCode, td -> td));
    }

    /**
     * 管理面级联删除守卫（remove 后代全集按类型值一次批量查询，N+1 禁令）：
     * 任一类型声明 SYNC 时拒绝（20055）。父边入口已收紧同类型（T-PERM-068），
     * DB 直写脏数据仍可能构成 MANAGED 根子树含 SYNC 类型后代的跨类型子树，删除前必须对全部待删 id 的类型判定。
     */
    public void rejectIfAnySyncManagedByValues(Long tenantId, Collection<Integer> resourceTypeValues) {
        if (resourceTypeValues == null || resourceTypeValues.isEmpty()) {
            return;
        }
        List<TypeDefinition> types = typeDefinitionMapper.selectByTypeKeyAndValues(
                tenantId, TYPE_KEY_RESOURCE, new LinkedHashSet<>(resourceTypeValues));
        for (TypeDefinition td : types) {
            rejectIfSyncOwned(parseOwnership(td.getExtra()), td.getTypeCode());
        }
    }

    private static void rejectIfSyncOwned(Ownership ownership, String resourceTypeCode) {
        if (ownership != null && MODE_SYNC.equals(ownership.managedMode())) {
            // 内部来源（事实链路类型：USER/ORG/MENU/ROLE、ADMIN_FILE 文件夹（T-ADMIN-025）、
            // TYPE_DEFINITION 类型定义实例投影（T-PERM-051）、CONDITION 管理页条件投影（T-PERM-048）
            // 及 API 接口资源（T-PERM-069——事实入口 service-config/sync-v2 与 bootstrap，领域直写））
            if (LocalProjectionOwner.SERVICE_CODE.equals(ownership.syncSourceService())) {
                throw new BizException(AccessErrorCode.RESOURCE_EXTERNALLY_MAINTAINED.getCode(),
                        "资源由系统事实链路维护（用户/组织/菜单/角色/类型定义/条件管理、文件上传/预置、"
                                + "服务接口同步 service-config/sync-v2），资源管理面只读: resourceTypeCode="
                                + resourceTypeCode);
            }
            throw new BizException(AccessErrorCode.RESOURCE_EXTERNALLY_MAINTAINED.getCode(),
                    "资源由外部来源维护，请到来源系统操作: resourceTypeCode=" + resourceTypeCode
                            + ", syncSourceService=" + ownership.syncSourceService());
        }
    }
}
