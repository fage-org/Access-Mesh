package cn.ac.fage.accessmesh.perm.common.dto.resp;

import cn.ac.fage.accessmesh.perm.common.admission.AdmissionSnapshotSchema;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 操作准入路由表快照（T-ACCESS-181，契约总册 §25.2）。
 * <p>
 * 准入快照两层之一，与主体无关：同服务所有用户共享一份，按 {@code (tenantId, serviceCode)} 缓存。
 * {@code routes} 携带该服务完整启用路由与各自要求，不按用户权限裁剪；另一层是
 * {@link InterfaceAdmissionCandidatesResp}（用户命中的候选分支）。
 * </p>
 *
 * @param schemaVersion      协议版本（当前 4；未知版本消费方按配置故障处理）
 * @param tenantId           租户 ID
 * @param serviceCode        服务编码
 * @param generatedAt        构建时刻
 * @param expiresAt          失效时刻（过期快照不得继续本地判定）
 * @param configGeneration   配置代次（构建期自一致校验；接收侧不消费）
 * @param routes             完整启用路由与各自准入要求；服务未登记或停用时为空列表
 * @param authorizationStage 恒 OPERATION_ADMISSION
 */
public record InterfaceAdmissionRoutesResp(
    int schemaVersion,
    Long tenantId,
    String serviceCode,
    LocalDateTime generatedAt,
    LocalDateTime expiresAt,
    long configGeneration,
    List<RouteEntry> routes,
    String authorizationStage
) {

    /** 当前协议版本（两层快照消息同值）。 */
    public static final int CURRENT_SCHEMA_VERSION = AdmissionSnapshotSchema.CURRENT_SCHEMA_VERSION;

    /** 消费方能否识别该版本；其余按配置故障处理。 */
    public static boolean isKnownSchemaVersion(int schemaVersion) {
        return AdmissionSnapshotSchema.isKnown(schemaVersion);
    }

    /** 启用路由条目（方法、路径模式与准入要求）。 */
    public record RouteEntry(String httpMethod, String pathPattern, AdmissionRequirement requiredPermission) {}
}
