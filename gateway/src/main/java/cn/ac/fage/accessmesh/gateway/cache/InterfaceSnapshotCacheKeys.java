package cn.ac.fage.accessmesh.gateway.cache;

/**
 * Gateway 准入两层缓存的键工具（T-PERM-006 / T-ACCESS-008 / T-ACCESS-181）。
 * <p>
 * 缓存键维度：路由表为 {@code (tenantId, serviceCode)}，候选为
 * {@code (tenantId, subjectTypeCode, userId, serviceCode)}。迁移统一 CacheService 后 tenantId 由
 * CacheService 键前缀承载，identifier 不含租户；失效标记与在途回源去重不经过 CacheService，
 * 用带租户与层的 {@link MarkerKey}（直接复用不带租户的 identifier 会跨租户、跨层串扰）。
 * 本工具的构造与解析供 PermissionFilter 读写与失效器枚举保持同源。
 * </p>
 */
public final class InterfaceSnapshotCacheKeys {

    private InterfaceSnapshotCacheKeys() {
    }

    /**
     * 失效标记 / 在途回源去重的键：租户 × 层 × identifier。
     *
     * @param tenantId   租户 ID
     * @param layer      缓存层
     * @param identifier CacheService identifier（路由表 = serviceCode；候选 = {@link #build} 的结果）
     */
    public record MarkerKey(long tenantId, AdmissionLayer layer, String identifier) {
        public MarkerKey {
            if (identifier == null || identifier.isBlank()) {
                throw new IllegalArgumentException("identifier must not be blank");
            }
        }
    }

    /** 路由表的键：与主体无关，一个服务一份。 */
    public static MarkerKey routesKey(Long tenantId, String serviceCode) {
        return new MarkerKey(tenantId, AdmissionLayer.ROUTES, serviceCode);
    }

    /** 候选的键。 */
    public static MarkerKey candidatesKey(Long tenantId, String subjectTypeCode, Long userId, String serviceCode) {
        return new MarkerKey(tenantId, AdmissionLayer.CANDIDATES, build(subjectTypeCode, userId, serviceCode));
    }

    /**
     * 构建候选缓存 identifier。
     *
     * @param subjectTypeCode 主体类型编码
     * @param userId          用户ID
     * @param serviceCode     服务编码
     * @return identifier = subjectTypeCode:userId:serviceCode
     */
    public static String build(String subjectTypeCode, Long userId, String serviceCode) {
        return subjectTypeCode + ":" + userId + ":" + serviceCode;
    }

    /**
     * 解析候选 identifier。
     *
     * @param identifier 候选缓存 identifier
     * @return 解析结果；格式非法返回 null
     */
    static ParsedKey parse(String identifier) {
        if (identifier == null) {
            return null;
        }
        String[] parts = identifier.split(":", 3);
        if (parts.length != 3) {
            return null;
        }
        Long userId = parseLong(parts[1]);
        String subjectTypeCode = parts[0];
        String serviceCode = parts[2];
        if (userId == null || subjectTypeCode.isBlank() || serviceCode == null || serviceCode.isBlank()) {
            return null;
        }
        return new ParsedKey(subjectTypeCode, userId, serviceCode);
    }

    private static Long parseLong(String value) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    record ParsedKey(String subjectTypeCode, Long userId, String serviceCode) {
    }
}
