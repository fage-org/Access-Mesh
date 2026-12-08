package cn.ac.fage.accessmesh.perm.common.dto.resp;

import java.util.List;

/**
 * 角色权限条目列表响应体
 * <p>
 * 返回角色权限配置的条目列表与该角色当前的授权版本。
 * 用于角色权限配置查询接口与授权计划保存接口的响应。
 * </p>
 *
 * @param items 角色权限条目列表
 * @param grantVersion 角色当前授权版本（T-ACCESS-171 乐观并发控制）：提交 apply-grant-plan 时原样回传
 *                     expectedGrantVersion；尚未发生过授权变更的角色为 0
 */
public record RolePermissionItemsResp(
    List<RolePermissionItemResp> items,
    long grantVersion
) {}
