package cn.ac.fage.accessmesh.access;

import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.security.oauth2.server.authorization.autoconfigure.servlet.OAuth2AuthorizationServerJwtAutoConfiguration;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * access-service 统一启动入口
 * <p>
 * 归并 admin-service 与 permission-center（两个旧部署单元已退役）后的唯一 Spring Boot 主启动类。
 * 扫描能力包及 sync、engine、projection、bootstrap、infrastructure 子包。
 * </p>
 */
// T-ACCESS-183：Spring Security 随授权服务器 starter 进入依赖树，排除两项自动配置——
// (1) 默认用户：本服务的用户体系是 Sa-Token，不需要 Boot 生成的内存账号与随机密码；
// (2) 授权服务器的 JWT 自动配置：签名密钥由 access.oauth2.server.signing 提供，不由 Boot 生成一次性 RSA 密钥，
//     也不需要它顺带注册的「仅验签」JwtDecoder Bean（协议面的解码器在 TenantAuthorizationServerConfiguration
//     内组装，验签之外还核对租户归属与当前状态）。
@SpringBootApplication(exclude = {UserDetailsServiceAutoConfiguration.class,
    OAuth2AuthorizationServerJwtAutoConfiguration.class})
@EnableScheduling
@MapperScan({
    "cn.ac.fage.accessmesh.access.auth.mapper",
    "cn.ac.fage.accessmesh.access.tenant.mapper",
    "cn.ac.fage.accessmesh.access.bootstrap.mapper",
    "cn.ac.fage.accessmesh.access.user.mapper",
    "cn.ac.fage.accessmesh.access.org.mapper",
    "cn.ac.fage.accessmesh.access.menu.mapper",
    "cn.ac.fage.accessmesh.access.role.mapper",
    "cn.ac.fage.accessmesh.access.grant.mapper",
    "cn.ac.fage.accessmesh.access.resource.mapper",
    "cn.ac.fage.accessmesh.access.type.mapper",
    "cn.ac.fage.accessmesh.access.domain.mapper",
    "cn.ac.fage.accessmesh.access.rule.mapper",
    "cn.ac.fage.accessmesh.access.audit.mapper",
    "cn.ac.fage.accessmesh.access.sync.mapper",
    "cn.ac.fage.accessmesh.access.infrastructure.mapper",
    "cn.ac.fage.accessmesh.access.infrastructure.credential.mapper"
})
public class AccessServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(AccessServiceApplication.class, args);
    }
}
