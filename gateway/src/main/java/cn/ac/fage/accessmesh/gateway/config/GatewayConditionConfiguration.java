package cn.ac.fage.accessmesh.gateway.config;

import cn.ac.fage.accessmesh.perm.common.cel.CelConditionRuntime;
import cn.ac.fage.accessmesh.perm.common.cel.CelRuntimeOptions;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 网关本地 CEL 条件求值装配（T-ACCESS-176）。
 * <p>
 * 网关与 access-service 消费同一份 {@code perm-common} 共享 CEL 运行时，确保同一条
 * {@code request.*} 表达式在两侧求值语义一致（表达式长度/AST 节点数上限、编译缓存与
 * {@code cidrMatch} 都是同一实现）。部署级条件时区由 access-service 随准入快照单源下发
 * （{@code InterfaceAdmissionCandidatesResp.conditionTimeZone}），网关不另设重复配置。
 * </p>
 */
@Configuration
public class GatewayConditionConfiguration {

    /** 共享 CEL 条件运行时：表达式长度/AST 节点数上限与编译缓存取默认值（与 access-service 相同）。 */
    @Bean
    public CelConditionRuntime celConditionRuntime() {
        return CelConditionRuntime.create(CelRuntimeOptions.defaults());
    }
}
