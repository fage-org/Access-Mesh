package cn.ac.fage.accessmesh.access.type.service;

import cn.ac.fage.accessmesh.access.type.dto.req.OperationImplicationReq;
import cn.ac.fage.accessmesh.access.type.dto.req.OperationKeyReq;
import cn.ac.fage.accessmesh.access.type.dto.req.OperationUpdateReq;
import cn.ac.fage.accessmesh.access.type.dto.resp.OperationImplicationResp;
import cn.ac.fage.accessmesh.access.type.dto.resp.OperationPermissionResp;

import java.util.List;

/**
 * 操作权限管理服务接口
 * <p>
 * 提供操作权限的CRUD操作与操作蕴含边的增删查（T-ACCESS-172）。
 * 操作权限定义了系统支持的各种操作类型，如查看、编辑、删除、管理等；
 * 操作之间的覆盖关系由蕴含边表达。
 * </p>
 */
public interface OperationAppService {

    /**
     * 创建操作权限（新建操作默认无出边，覆盖关系经蕴含边接口配置）
     *
     * @param tenantId         租户ID
     * @param resourceTypeCode 资源类型编码
     * @param code             操作权限编码
     * @param name             操作权限名称
     * @param operatorId       操作者ID
     * @return 创建的操作权限详情
     */
    OperationPermissionResp createOperation(Long tenantId, String resourceTypeCode, String code, String name, Long operatorId);

    /**
     * 获取操作权限详情
     * <p>
     * 以业务键 (resourceTypeCode, code) 查询操作权限详情（T-PERM-028；
     * 全局操作概念已退役，resourceTypeCode 必填）。
     * 类型级 OPERATION:VIEW 门禁；业务键查不到抛 20005。
     * </p>
     *
     * @param tenantId 租户ID
     * @param key      操作权限业务键
     * @return 操作权限详情
     */
    OperationPermissionResp getOperation(Long tenantId, OperationKeyReq key);

    /**
     * 查询操作权限列表
     *
     * @param tenantId         租户ID
     * @param resourceTypeCode 资源类型编码，可选；指定但类型不存在时返回空列表
     * @return 操作权限列表
     */
    List<OperationPermissionResp> listOperations(Long tenantId, String resourceTypeCode);

    /**
     * 更新操作权限（仅名称可更新；覆盖关系经蕴含边接口维护）
     * <p>
     * 以业务键 (resourceTypeCode, code) 定位后更新名称。
     * 业务键字段不可更新（T-PERM-028）。
     * </p>
     *
     * @param tenantId   租户ID
     * @param req        操作更新请求（业务键 + 可编辑字段）
     * @param operatorId 操作者ID
     * @return 更新后的操作权限详情
     */
    OperationPermissionResp updateOperation(Long tenantId, OperationUpdateReq req, Long operatorId);

    /**
     * 批量删除操作权限
     * <p>
     * 以业务键批量定位后批量软删除（T-PERM-028）。任一操作仍被授权行、接口映射、蕴含边、
     * 互斥规则、依赖声明或编译图引用时整批拒绝。
     * </p>
     *
     * @param tenantId   租户ID
     * @param keys       操作权限业务键列表
     * @param operatorId 操作者ID
     */
    void deleteOperations(Long tenantId, List<OperationKeyReq> keys, Long operatorId);

    /**
     * 新增操作蕴含边（OPERATION:MANAGE；RESOURCE_ENTITY 树写锁内串行，成环即拒绝）
     *
     * @param tenantId   租户ID
     * @param req        蕴含边请求（两端操作业务键）
     * @param operatorId 操作者ID
     * @return 落库后的蕴含边
     */
    OperationImplicationResp addImplication(Long tenantId, OperationImplicationReq req, Long operatorId);

    /**
     * 移除操作蕴含边（OPERATION:MANAGE；边不存在时静默跳过，不触发重算与失效）
     *
     * @param tenantId   租户ID
     * @param req        蕴含边请求（两端操作业务键）
     * @param operatorId 操作者ID
     */
    void removeImplication(Long tenantId, OperationImplicationReq req, Long operatorId);

    /**
     * 查询操作蕴含边列表（OPERATION:VIEW）
     *
     * @param tenantId         租户ID
     * @param resourceTypeCode 资源类型编码，可选；指定但类型不存在时返回空列表
     * @return 蕴含边列表
     */
    List<OperationImplicationResp> listImplications(Long tenantId, String resourceTypeCode);
}
