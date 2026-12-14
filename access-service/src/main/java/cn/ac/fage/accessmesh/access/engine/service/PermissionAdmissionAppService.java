package cn.ac.fage.accessmesh.access.engine.service;

import cn.ac.fage.accessmesh.perm.common.dto.req.InterfaceAdmissionReq;
import cn.ac.fage.accessmesh.perm.common.dto.req.InterfaceAdmissionCandidatesReq;
import cn.ac.fage.accessmesh.perm.common.dto.req.InterfaceAdmissionRoutesReq;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionRoutesResp;

import java.time.Duration;

/**
 * 操作准入应用服务（T-ACCESS-059 / T-ACCESS-181，契约总册 §25.2）。
 * <p>
 * interface-admission 族三个 M2M 端点的服务面：在线判定（网关回源）与两层快照构建（网关本地判定）。
 * 候选一律经准入执行器的候选阶段（T-ACCESS-173）：在线=checkAdmission 按当前环境评估本行条件；
 * 快照=collectCandidates 不按当前环境评估、完整保留条件分支与候选类别。操作定义固定新鲜数据库目录
 * （§25.4；T-PERM-113 起普通判定同口径），绝不从清单评估结果推导。
 * </p>
 */
public interface PermissionAdmissionAppService {

    /**
     * 快照建议有效期（T-ACCESS-060 边界推导：快照有效期 = 构建时刻起 15s，网关侧
     * 按服务端 expiresAt 门禁命中，L1 TTL 15s 仅作丢失广播兜底）。
     * <p>
     * 最坏陈旧窗口方程（启动校验锁，{@code PermCacheBoundaryValidator}）：
     * 上游事实族 L2 ≤10s ＋ 构建耗时≤5s（网关回源截止约束——expiresAt 在构建完成后
     * 计算，构建期事实年龄继续增长）＋ 快照有效期 15s ＝ 30s 目标压线达标；操作定义/
     * 条件/路由/配置均为构建期新鲜库读（T-ACCESS-057/059 实核），不占预算。
     * </p>
     */
    Duration SNAPSHOT_TTL = Duration.ofSeconds(15);

    /**
     * 在线操作准入判定。
     * <p>
     * 路由匹配从该服务完整已启用路由集取全部命中（完整配置优先，不按用户权限挑较弱规则）：
     * 无注册匹配 DENY（API_NOT_REGISTERED）；多匹配异要求 20070 配置故障；同要求去重后
     * 经引擎准入评估（存在候选资格即 MAY_ENTER，恒要求业务最终检查）。
     * 服务未登记/停用按无注册路由拒绝；不回落已退役的旧协议。
     * </p>
     */
    InterfaceAdmissionResp interfaceAdmission(Long tenantId, InterfaceAdmissionReq req);

    /**
     * 构建服务路由表快照（准入快照两层之一，与主体无关）。
     * <p>
     * 服务未登记或停用时返回空路由表（该服务无参与授权的路由），引用损坏与不受支持的路径模式
     * 才是配置故障 20071。构建期自一致校验：事务内先读配置代次→构建路由→复读代次，变更即废弃重建
     * （有限重试，仍不一致按技术故障失败关闭）。routes 不按主体权限裁剪。
     * </p>
     */
    InterfaceAdmissionRoutesResp interfaceAdmissionRoutes(Long tenantId, InterfaceAdmissionRoutesReq req);

    /**
     * 构建用户准入候选快照（准入快照两层之一）。
     * <p>
     * 服务未登记或停用、主体未知时返回空候选（网关本地无通过分支）；构建口径同路由表：配置代次
     * 自一致校验，任一启用路由要求引用损坏即整份构建失败。operationCandidates 按 type-operation＋
     * 条件身份＋候选类别归并，每个候选以显式 {@code conditionKind} 携带条件身份；条件文本只在表达式
     * 只引用 {@code request.*} 时下发，网关据此本地求值，其余带条件候选由网关回源在线判定。
     * </p>
     */
    InterfaceAdmissionCandidatesResp interfaceAdmissionCandidates(Long tenantId, InterfaceAdmissionCandidatesReq req);
}
