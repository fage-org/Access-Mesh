package cn.ac.fage.accessmesh.perm.common.admission;

import cn.ac.fage.accessmesh.perm.common.dto.resp.AdmissionRequirement;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionRoutesResp.RouteEntry;
import cn.ac.fage.accessmesh.perm.common.util.RequestPathUtil;
import org.springframework.http.server.PathContainer;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 操作准入路由表（T-ACCESS-181）：精确路径 {@code HashMap} 加预编译 {@link PathPattern} 列表。
 * <p>
 * Gateway 本地判定与 access-service 在线判定共用本类：两侧对同一个「方法＋规范化路径」取到同一组
 * 命中项，本地四态与在线结论才一致。匹配的输入必须是经 {@link RequestPathUtil#normalizedPath}
 * 规范化后的路径——矩阵参数、重复斜杠与尾斜杠在进入本类之前已经消除，精确路由不会被
 * {@code /reports/export;x=1} 这类写法绕开而落到较弱的通配路由上。
 * </p>
 * <p>
 * 路径模式只有两种形态（保存入口用 {@link #supports} 校验）：规范化精确路径，或规范化路径前缀加尾部
 * {@code /**}。{@code *}、{@code ?}、{@code {var}} 等写法不支持——准入路由表不需要这些在两种匹配
 * 引擎之间含义不完全相同的写法。
 * </p>
 * <p>
 * 匹配取<b>全部</b>命中（完整配置优先，不按用户权限挑较弱规则）：同一方法下精确命中与通配命中合并去重，
 * 由调用方裁决——无命中拒绝、多于一个要求按配置故障阻断。
 * </p>
 *
 * @param <V> 每条路由携带的值：准入要求（路由表快照），或路径模式自身（在线判定先选命中路由、再解析要求）
 * 实例线程安全：构造后只读。
 */
public final class AdmissionRouteTable<V> {

    private static final String WILDCARD_SUFFIX = "/**";
    private static final PathPatternParser PARSER = new PathPatternParser();
    /** 匹配选项：以 {@code /} 分段、不解码段内容——规范化路径已是规范形式，按原文逐段比较。 */
    private static final PathContainer.Options RAW_SEGMENTS = PathContainer.Options.create('/', false);

    /** 一条路由：方法、路径模式与携带的值。 */
    public record Route<V>(String httpMethod, String pathPattern, V value) {}

    /** 方法（大写）→ 精确路径 → 值集合。同一方法同一路径可被多条映射登记，值未必相同，不能在表内合并。 */
    private final Map<String, Map<String, Set<V>>> exact = new HashMap<>();
    /** 方法（大写）→ 预编译通配路由。 */
    private final Map<String, List<Wildcard<V>>> wildcards = new HashMap<>();
    private final int routeCount;

    private AdmissionRouteTable(Collection<Route<V>> routes) {
        int count = 0;
        for (Route<V> route : routes) {
            count++;
            String method = normalizeMethod(route.httpMethod());
            if (route.pathPattern().endsWith(WILDCARD_SUFFIX)) {
                wildcards.computeIfAbsent(method, ignored -> new ArrayList<>())
                    .add(new Wildcard<>(PARSER.parse(route.pathPattern()), route.value()));
            } else {
                exact.computeIfAbsent(method, ignored -> new HashMap<>())
                    .computeIfAbsent(route.pathPattern(), ignored -> new LinkedHashSet<>())
                    .add(route.value());
            }
        }
        this.routeCount = count;
    }

    /**
     * 编译路由表快照（值为准入要求）。
     *
     * @param routes 同一服务的启用路由（方法、路径模式、准入要求）
     * @return 只读路由表；空路由集得到一张恒无命中的表
     * @throws AdmissionRoutePatternException 路径模式不是受支持的两种形态之一
     * @throws NullPointerException 路由的方法、路径模式或要求缺失
     */
    public static AdmissionRouteTable<AdmissionRequirement> of(Collection<RouteEntry> routes) {
        return compile(routes.stream()
            .map(route -> new Route<>(route.httpMethod(), route.pathPattern(), route.requiredPermission()))
            .toList());
    }

    /**
     * 编译路由表。
     *
     * @param routes 同一服务的启用路由
     * @return 只读路由表；空路由集得到一张恒无命中的表
     * @throws AdmissionRoutePatternException 路径模式不是受支持的两种形态之一
     * @throws NullPointerException 路由的方法、路径模式或值缺失
     */
    public static <V> AdmissionRouteTable<V> compile(Collection<Route<V>> routes) {
        for (Route<V> route : routes) {
            if (route.httpMethod() == null || route.value() == null) {
                throw new NullPointerException("admission route method and value must not be null");
            }
            if (!supports(route.pathPattern())) {
                throw new AdmissionRoutePatternException(route.pathPattern());
            }
        }
        // 先全部校验再建表：任一条不受支持时不会留下半张表
        return new AdmissionRouteTable<>(routes);
    }

    /**
     * 路径模式是否为受支持的形态：规范化精确路径，或规范化路径前缀加尾部 {@code /**}（含单独的 {@code /**}）。
     * <p>
     * 「规范化」指与 {@link RequestPathUtil#normalizedPath} 对自身求值的结果相等——含 {@code *}、{@code ?}、
     * {@code {}}、{@code ;}、空格、重复斜杠、尾斜杠或小写十六进制转义的写法都不满足。这些写法要么永远不会
     * 命中规范化后的请求路径（死路由），要么在两种匹配引擎之间含义不同。
     * </p>
     * <p>
     * 通配写法的前缀另有两条约束：前缀非空时必须是规范化路径，且不能是根路径 {@code /}。根路径是唯一以
     * {@code /} 结尾的规范化路径，只看「前缀是否规范化」会把 {@code //**} 放进来——它剥掉尾部 {@code /**}
     * 后正好剩 {@code /}，可它不是任何请求路径的规范化前缀，编译后只命中根路径，是一条静默的死路由。
     * </p>
     */
    public static boolean supports(String pathPattern) {
        if (pathPattern == null || pathPattern.isEmpty()) {
            return false;
        }
        if (pathPattern.endsWith(WILDCARD_SUFFIX)) {
            String head = pathPattern.substring(0, pathPattern.length() - WILDCARD_SUFFIX.length());
            return head.isEmpty() || (!"/".equals(head) && isCanonical(head));
        }
        return isCanonical(pathPattern);
    }

    private static boolean isCanonical(String path) {
        if (!path.startsWith("/")) {
            return false;
        }
        try {
            return path.equals(RequestPathUtil.normalizedPath(path));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** HTTP 方法统一成大写（路由与查询两侧同构），空值原样返回。 */
    public static String normalizeMethod(String httpMethod) {
        return httpMethod == null ? null : httpMethod.toUpperCase(Locale.ROOT);
    }

    /**
     * 取一个请求的全部命中项。
     *
     * @param httpMethod     请求方法（大小写不敏感）
     * @param normalizedPath 已规范化的请求路径
     * @return 命中路由携带的值（已去重）；无命中返回空集，不返回 null
     */
    public Set<V> match(String httpMethod, String normalizedPath) {
        if (httpMethod == null || normalizedPath == null) {
            return Set.of();
        }
        String method = normalizeMethod(httpMethod);
        Set<V> matched = null;
        Map<String, Set<V>> byPath = exact.get(method);
        if (byPath != null) {
            Set<V> hit = byPath.get(normalizedPath);
            if (hit != null) {
                matched = new LinkedHashSet<>(hit);
            }
        }
        List<Wildcard<V>> patterns = wildcards.get(method);
        if (patterns != null) {
            PathContainer path = PathContainer.parsePath(normalizedPath, RAW_SEGMENTS);
            for (Wildcard<V> wildcard : patterns) {
                if (wildcard.pattern().matches(path)) {
                    if (matched == null) {
                        matched = new LinkedHashSet<>();
                    }
                    matched.add(wildcard.value());
                }
            }
        }
        return matched == null ? Set.of() : Set.copyOf(matched);
    }

    /** 登记的路由条数（含同一方法同一路径的多条映射）。 */
    public int size() {
        return routeCount;
    }

    private record Wildcard<T>(PathPattern pattern, T value) {
    }
}
