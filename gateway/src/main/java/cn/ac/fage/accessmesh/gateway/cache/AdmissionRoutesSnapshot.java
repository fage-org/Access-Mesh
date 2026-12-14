package cn.ac.fage.accessmesh.gateway.cache;

import cn.ac.fage.accessmesh.perm.common.admission.AdmissionRouteTable;
import cn.ac.fage.accessmesh.perm.common.dto.resp.AdmissionRequirement;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionRoutesResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionRoutesResp.RouteEntry;

import java.util.List;

/**
 * 服务路由表缓存值（T-ACCESS-181）：线格式快照 + 预编译路由表。
 * <p>
 * 路由表在回源写入缓存时编译一次（精确路径 {@code HashMap} + 预编译 {@code PathPattern} 列表），
 * 缓存命中后直接用编译结果匹配，不逐请求重新编译。本地缓存按引用存取，实例构造后只读、可并发共享。
 * </p>
 */
public record AdmissionRoutesSnapshot(InterfaceAdmissionRoutesResp source,
                                       AdmissionRouteTable<AdmissionRequirement> table) {

    /**
     * 编译路由表快照。任一路由的方法、路径模式或要求不合规即抛出运行时异常，由调用方按配置故障处理：
     * 这里与 access-service 的路由表构建用的是同一份校验（服务端正常情况下不会下发这样的快照）。
     */
    public static AdmissionRoutesSnapshot compile(InterfaceAdmissionRoutesResp source) {
        List<RouteEntry> routes = source.routes() == null ? List.of() : source.routes();
        return new AdmissionRoutesSnapshot(source, AdmissionRouteTable.of(routes));
    }
}
