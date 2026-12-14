package cn.ac.fage.accessmesh.perm.common.dto.req;

import jakarta.validation.constraints.NotBlank;

/**
 * 操作准入路由表请求体（T-ACCESS-181，契约总册 §25.2）。
 * <p>
 * 按服务拉取路由表快照（网关本地判定用）。路由表与主体无关，同服务所有用户共享一份；租户取 Header／可信链。
 * </p>
 *
 * @param serviceCode 服务编码，必填
 */
public record InterfaceAdmissionRoutesReq(
    @NotBlank String serviceCode
) {}
