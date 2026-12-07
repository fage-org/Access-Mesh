package cn.ac.fage.accessmesh.access.domain.enums;

import lombok.Getter;

/**
 * 业务域查询模式枚举（T-ACCESS-169：移除零调用的 DOMAIN_ONLY，保留 ALL 与 GLOBAL_PLUS）。
 */
@Getter
public enum DomainQueryMode {

    /**
     * 全部 — 不过滤，查看所有资源类型
     */
    ALL("ALL"),

    /**
     * 全局+指定域 — 查看指定域声明的资源类型 + 全局域实际范围
     */
    GLOBAL_PLUS("GLOBAL_PLUS");

    private final String value;

    DomainQueryMode(String value) {
        this.value = value;
    }
}
