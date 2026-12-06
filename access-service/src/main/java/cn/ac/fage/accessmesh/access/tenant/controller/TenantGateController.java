package cn.ac.fage.accessmesh.access.tenant.controller;

import cn.ac.fage.accessmesh.access.tenant.service.TenantGateAppService;
import cn.ac.fage.accessmesh.common.model.R;
import cn.ac.fage.accessmesh.common.security.TenantGateProtocol;
import cn.ac.fage.accessmesh.common.security.TenantGateResolveReq;
import cn.ac.fage.accessmesh.common.security.TenantGateResolveResp;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 租户门禁回源端点（T-ACCESS-167）。只接受内部服务认证（ServiceAuthArbiter 校验 X-Internal-Secret），
 * 不在 /api/access 外部命名空间内：Gateway 路由谓词不覆盖，外部客户端无法经网关到达。
 */
@RestController
public class TenantGateController {
    private final TenantGateAppService service;

    public TenantGateController(TenantGateAppService service) {
        this.service = service;
    }

    @PostMapping(TenantGateProtocol.RESOLVE_PATH)
    public R<TenantGateResolveResp> resolve(@Valid @RequestBody TenantGateResolveReq req) {
        return R.ok(service.resolve(req.tenantId()));
    }
}
