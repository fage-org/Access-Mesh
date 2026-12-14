package cn.ac.fage.accessmesh.perm.client.feign;

import cn.ac.fage.accessmesh.common.model.R;
import cn.ac.fage.accessmesh.perm.common.dto.req.*;
import cn.ac.fage.accessmesh.perm.common.dto.resp.AuthCheckResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.BatchAuthCheckResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionRoutesResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.QueryResourcesResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.QueryScopesResp;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import cn.ac.fage.accessmesh.perm.common.feign.PermFeignClientsConfiguration;

/**
 * 权限服务 Feign 客户端接口——服务凭证通道客户端
 * <p>
 * 用于从其他服务调用 access-service 的远程接口（T-ACCESS-010：目标由 permission-center 切换为
 * access-service，服务发现名与部署单元统一，HTTP 契约不变）。
 * 所有接口路径遵循 {@code /api/access/*} 契约（T-ACCESS-042 单命名空间，外部=服务路径），使用 POST + JSON Body 方式调用。
 * </p>
 * <p>
 * 接口只承载凭证通道方法：资源同步、运行时查询与接口准入，全部走服务凭证认证——
 * 单 DTO 方法由 {@code FeignCredentialInterceptor} 注入配置凭证，运行时查询与资源同步
 * 另有显式凭证头重载（按本次参数发头）。管理面端点不在 SDK 支持范围，本接口不声明管理方法：
 * 拦截器不向白名单外路径注入凭证，经 SDK 调用管理端点被服务端拒绝；管理操作经管理台完成，
 * 程序化调用须自行经 Gateway 携带用户身份（T-PERM-116/122，见
 * docs/design/service-authentication.md §3.6）。
 * </p>
 */
@FeignClient(name = "access-service", configuration = PermFeignClientsConfiguration.class)
public interface PermissionFeignClient {

    // ========== 资源同步 ==========

    @PostMapping("/api/access/resource-entity/sync")
    R<cn.ac.fage.accessmesh.perm.common.dto.resp.SyncResultResp> syncResource(@RequestBody ResourceEntitySyncReq req);

    @PostMapping("/api/access/resource-entity/sync")
    R<cn.ac.fage.accessmesh.perm.common.dto.resp.SyncResultResp> syncResource(@RequestBody ResourceEntitySyncReq req,
        @RequestHeader("X-Credential-Id") String credentialId, @RequestHeader("X-Credential-Secret") String credentialSecret);

    @PostMapping("/api/access/resource-entity/full-sync")
    R<cn.ac.fage.accessmesh.perm.common.dto.resp.SyncResultResp> fullSyncResources(@RequestBody ResourceEntityFullSyncReq req);

    @PostMapping("/api/access/resource-entity/full-sync")
    R<cn.ac.fage.accessmesh.perm.common.dto.resp.SyncResultResp> fullSyncResources(@RequestBody ResourceEntityFullSyncReq req,
        @RequestHeader("X-Credential-Id") String credentialId, @RequestHeader("X-Credential-Secret") String credentialSecret);

    // ========== 权限校验（新API，使用稳定业务键） ==========

    /**
     * 单条权限校验（使用稳定业务键）
     * <p>
     * 使用主体类型码、主体外部ID、资源类型码、资源码、操作码进行权限校验。
     * </p>
     *
     * @param req 权限校验请求
     * @return 权限校验结果，包含是否允许和拒绝原因
     */
    @PostMapping("/api/access/auth/check")
    R<AuthCheckResp> checkAuth(@RequestBody AuthCheckReq req);

    /** 按请求显式携带服务凭证，用于共享实例的多租户调用；不修改全局拦截器。 */
    @PostMapping("/api/access/auth/check")
    R<AuthCheckResp> checkAuth(@RequestBody AuthCheckReq req,
        @RequestHeader("X-Credential-Id") String credentialId,
        @RequestHeader("X-Credential-Secret") String credentialSecret);

    /**
     * 批量权限校验（使用稳定业务键）
     * <p>
     * 在单次调用中校验多个资源/操作的权限。
     * </p>
     *
     * @param req 批量权限校验请求
     * @return 批量校验结果，包含每个项目的权限状态
     */
    @PostMapping("/api/access/auth/batch-check")
    R<BatchAuthCheckResp> batchCheckAuth(@RequestBody BatchAuthCheckReq req);

    /** 按请求显式携带服务凭证，用于共享实例的多租户调用；不修改全局拦截器。 */
    @PostMapping("/api/access/auth/batch-check")
    R<BatchAuthCheckResp> batchCheckAuth(@RequestBody BatchAuthCheckReq req,
        @RequestHeader("X-Credential-Id") String credentialId,
        @RequestHeader("X-Credential-Secret") String credentialSecret);

    /**
     * 查询主体可访问资源集合（T-API-002 补齐，core-flows §15 SDK 四件套之一）
     * <p>
     * 返回指定资源类型和操作下用户可访问/可管理的资源业务键集合
     * （scopeMode=INSTANCE 列实例，ALL 表示全量范围）。
     * </p>
     *
     * @param req 资源查询请求
     * @return 资源条目列表与缓存有效期
     */
    @PostMapping("/api/access/auth/query-resources")
    R<QueryResourcesResp> queryResources(@RequestBody QueryResourcesReq req);

    /** 按请求显式携带服务凭证，用于共享实例的多租户调用；不修改全局拦截器。 */
    @PostMapping("/api/access/auth/query-resources")
    R<QueryResourcesResp> queryResources(@RequestBody QueryResourcesReq req,
        @RequestHeader("X-Credential-Id") String credentialId,
        @RequestHeader("X-Credential-Secret") String credentialSecret);

    /**
     * 查询主资源上下文内的范围权限四态（T-API-002 补齐，core-flows §15 SDK 四件套之一）
     * <p>
     * 按 {@code (resourceTypeCode, operationCode)} 分格返回 DENIED/INSTANCE/ALL/EMPTY，
     * 数据权限运行时消费端（DIRECT ∪ DEPENDENT 并集）。
     * </p>
     *
     * @param req 范围查询请求
     * @return 范围分组与缓存有效期
     */
    @PostMapping("/api/access/auth/query-scopes")
    R<QueryScopesResp> queryScopes(@RequestBody QueryScopesReq req);

    /** 按请求显式携带服务凭证，用于共享实例的多租户调用；不修改全局拦截器。 */
    @PostMapping("/api/access/auth/query-scopes")
    R<QueryScopesResp> queryScopes(@RequestBody QueryScopesReq req,
        @RequestHeader("X-Credential-Id") String credentialId,
        @RequestHeader("X-Credential-Secret") String credentialSecret);

    // ========== 操作准入（T-ACCESS-059 / T-ACCESS-181，M2M：per-service 凭证或平台内部密钥形态） ==========

    /**
     * 在线操作准入判定（T-ACCESS-059，契约总册 §25.2）。
     * <p>
     * M2M 端点：路由匹配取该服务完整启用路由集，同要求去重后经引擎评估；
     * MAY_ENTER 仅表示存在候选资格（恒 finalCheckRequired=true），业务服务必须以
     * 实际目标做完整实例鉴权，不得以准入替代最终检查。凭证调用受
     * 「serviceCode=凭证所属服务」约束（sync-v2 先例）。
     * </p>
     *
     * @param req 准入判定请求（主体由可信调用方断言）
     * @return 准入判定结果（配置故障经错误信封返回，data=null）
     */
    @PostMapping("/api/access/auth/interface-admission")
    R<InterfaceAdmissionResp> interfaceAdmission(@RequestBody InterfaceAdmissionReq req);

    /**
     * 拉取操作准入路由表快照（T-ACCESS-181，契约总册 §25.2）。
     * <p>
     * 两层快照之一，与主体无关：该服务完整启用路由与各自准入要求＋配置代次。
     * 全部服务统一操作准入（T-ACCESS-062 后无模式字段）。
     * </p>
     *
     * @param req 路由表请求
     * @return 路由表快照（服务未登记/停用返回空路由表——按无注册匹配拒绝；
     *         启用映射引用损坏等配置故障按 20071 错误信封返回）
     */
    @PostMapping("/api/access/auth/interface-admission-routes")
    R<InterfaceAdmissionRoutesResp> interfaceAdmissionRoutes(@RequestBody InterfaceAdmissionRoutesReq req);

    /**
     * 拉取操作准入候选快照（T-ACCESS-181，契约总册 §25.2）。
     * <p>
     * 两层快照之一：该主体在该服务的候选分支投影（按「类型-操作＋条件身份＋候选类别」归并），
     * 与路由表快照同协议版本；MAY_ENTER 仅表示存在候选资格，业务服务必须以实际目标做完整实例鉴权。
     * </p>
     *
     * @param req 候选请求
     * @return 候选快照（主体未知或服务未登记/停用返回空候选；配置故障按 20071 错误信封返回）
     */
    @PostMapping("/api/access/auth/interface-admission-candidates")
    R<InterfaceAdmissionCandidatesResp> interfaceAdmissionCandidates(@RequestBody InterfaceAdmissionCandidatesReq req);
}
