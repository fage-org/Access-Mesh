package cn.ac.fage.accessmesh.example.controller;

import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.ac.fage.accessmesh.common.model.R;
import cn.ac.fage.accessmesh.example.dto.DemoHelloReq;
import cn.ac.fage.accessmesh.example.dto.DemoHelloResp;
import cn.ac.fage.accessmesh.example.enums.ExampleErrorCode;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 演示控制器
 * <p>
 * AccessMesh 权限中心接入示例：本接口自身不做任何鉴权，网关操作准入由 Gateway 承担
 * （规范 §2.4 服务内不重复鉴权）——Gateway 路由 /api/example/**（serviceCode=example-service）
 * 命中 resource_api_mapping 后按路由绑定的业务操作要求做准入判定（无准入候选 403，有候选放行；
 * 有实际数据目标的接口还须业务层最终检查，见 ReportController 参考实现）。
 * 注册方式：经 service-config/sync-v2 声明接口（serviceCode=example-service、
 * pathPattern=/api/example/demo/hello——T-ACCESS-042 起外部路径=服务路径，
 * 每条接口必填业务操作要求如 DEMO:VIEW），再向角色授予对应业务资源权限
 * （API 类型仅用于接口登记，不单独授权，T-ACCESS-062）。
 * </p>
 * <p>
 * 身份信任链：Gateway HeaderCleanFilter 清除客户端自带身份头后注入 X-User-Id/X-Tenant-Id，
 * 并用私钥签发内部身份凭证；{@code GatewaySignatureFilter}（SDK starter 自动装配，T-API-007 收编至 perm-client）
 * 持 Gateway 公钥验签，确认身份头确为 Gateway 注入且未被改动（凭证缺失、过期或与本请求不符拒绝 30003）；
 * 本接口再要求身份头存在（30002）。信任边界的根本保障是网络隔离
 * （业务服务仅 Gateway 可达），签名校验是纵深防御示例而非替代。
 * </p>
 */
@RestController
@RequestMapping("/api/example/demo")
public class DemoController {

    /**
     * 问候接口（身份回显）
     * <p>
     * 返回问候语并回显 Gateway 注入的 X-User-Id / X-Tenant-Id 身份请求头（签名已由
     * {@code GatewaySignatureFilter} 前置校验），证明请求经 Gateway 鉴权后真实到达业务服务。
     * </p>
     *
     * @param req       请求体（name 非空白）
     * @param userId    Gateway 注入的用户 ID 请求头
     * @param tenantId  Gateway 注入的租户 ID 请求头
     * @return 问候语与身份回显
     */
    @PostMapping("/hello")
    public R<DemoHelloResp> hello(@RequestBody DemoHelloReq req,
                                           @RequestHeader(name = "X-User-Id", required = false) String userId,
                                           @RequestHeader(name = "X-Tenant-Id", required = false) String tenantId) {
        if (req == null || req.name() == null || req.name().isBlank()) {
            throw new BizException(ExampleErrorCode.DEMO_PARAM_INVALID.getCode(),
                ExampleErrorCode.DEMO_PARAM_INVALID.getMessage());
        }
        if (userId == null || tenantId == null) {
            throw new BizException(ExampleErrorCode.DEMO_IDENTITY_HEADER_MISSING.getCode(),
                ExampleErrorCode.DEMO_IDENTITY_HEADER_MISSING.getMessage());
        }
        return R.ok(new DemoHelloResp("hello, " + req.name(), userId, tenantId));
    }
}
