package cn.ac.fage.accessmesh.perm.common.cel;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * CEL 条件变量（T-ACCESS-175，重构方案 §7.1）：三个维度的取值来源不同——
 * <ul>
 *   <li>{@code request.*}（客户端/系统维度）：{@code ip} 取请求的客户端地址；{@code date}/{@code time}/
 *       {@code hour}/{@code dayOfWeek} 取评估时刻，按部署级条件时区 {@code access.condition.timezone}
 *       换算，不读进程本地时区。</li>
 *   <li>{@code subject.*}（主体维度）：用户、类型、外部标识取 IAM 用户；{@code attrs} 取用户扩展属性。</li>
 *   <li>{@code resource.*}（业务维度）：{@code typeCode}/{@code code} 取被访问的资源；{@code attrs} 取
 *       业务服务随检查请求给出的资源属性。</li>
 * </ul>
 * 变量声明集由 access-service 与 gateway 共用：表达式引用声明集之外的名字在编译期拒绝；求值时未给出的
 * 变量不绑定，表达式引用它即求值失败（按不通过处理）。
 */
public final class CelConditionVariables {

    public static final String REQUEST_IP = "request.ip";
    public static final String REQUEST_DATE = "request.date";
    public static final String REQUEST_TIME = "request.time";
    public static final String REQUEST_HOUR = "request.hour";
    public static final String REQUEST_DAY_OF_WEEK = "request.dayOfWeek";
    public static final String SUBJECT_USER_ID = "subject.userId";
    public static final String SUBJECT_TYPE_CODE = "subject.typeCode";
    public static final String SUBJECT_EXTERNAL_ID = "subject.externalId";
    public static final String SUBJECT_ATTRS = "subject.attrs";
    public static final String RESOURCE_TYPE_CODE = "resource.typeCode";
    public static final String RESOURCE_CODE = "resource.code";
    public static final String RESOURCE_ATTRS = "resource.attrs";

    private static final Set<String> DECLARED = Set.of(
        REQUEST_IP, REQUEST_DATE, REQUEST_TIME, REQUEST_HOUR, REQUEST_DAY_OF_WEEK,
        SUBJECT_USER_ID, SUBJECT_TYPE_CODE, SUBJECT_EXTERNAL_ID, SUBJECT_ATTRS,
        RESOURCE_TYPE_CODE, RESOURCE_CODE, RESOURCE_ATTRS);

    /** {@code request.time} 的 {@code HH:mm} 形态。 */
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm");

    private CelConditionVariables() {
    }

    /** 全部已声明的条件变量名（十二个，点号全名）。 */
    public static Set<String> declared() {
        return DECLARED;
    }

    /** 部署级条件时区解析：未配置或空白取 UTC；非法时区名抛 {@link IllegalArgumentException}（启动期失败）。 */
    public static ZoneId resolveZone(String configuredZone) {
        if (configuredZone == null || configuredZone.isBlank()) {
            return ZoneId.of("UTC");
        }
        try {
            return ZoneId.of(configuredZone.strip());
        } catch (DateTimeException e) {
            throw new IllegalArgumentException("非法的条件时区: " + configuredZone, e);
        }
    }

    public static Builder builder() {
        return new Builder();
    }

    /** 条件变量绑定的构造器：只绑定给出且非空的变量，attrs 统一为不可变 JSON 值映射。 */
    public static final class Builder {

        private final Map<String, Object> variables = new LinkedHashMap<>();

        private Builder() {
        }

        /** 绑定评估时刻的四个时间变量与客户端地址（地址为空时不绑定 {@code request.ip}）。 */
        public Builder request(Instant evaluatedAt, ZoneId zone, String clientIp) {
            requestTime(evaluatedAt, zone);
            clientIp(clientIp);
            return this;
        }

        /** 仅绑定评估时刻的四个时间变量（没有客户端地址的调用形态）。 */
        public Builder requestTime(Instant evaluatedAt, ZoneId zone) {
            if (evaluatedAt == null || zone == null) {
                throw new IllegalArgumentException("评估时刻与条件时区为必填");
            }
            var local = evaluatedAt.atZone(zone);
            variables.put(REQUEST_DATE, local.toLocalDate().toString());
            variables.put(REQUEST_TIME, local.toLocalTime().format(TIME_FORMAT));
            variables.put(REQUEST_HOUR, (long) local.getHour());
            variables.put(REQUEST_DAY_OF_WEEK, (long) local.getDayOfWeek().getValue());
            return this;
        }

        /** 绑定客户端地址：null 或空白视为没有请求上下文，不绑定；非空原样绑定（畸形由 cidrMatch 求值期拒绝）。 */
        public Builder clientIp(String clientIp) {
            if (clientIp != null && !clientIp.isBlank()) {
                variables.put(REQUEST_IP, clientIp);
            }
            return this;
        }

        /** 绑定主体变量：空字段不绑定；attrs 为 null 时绑定空映射。 */
        public Builder subject(Long userId, String typeCode, String externalId, Map<String, Object> attrs) {
            if (userId != null) {
                variables.put(SUBJECT_USER_ID, userId);
            }
            if (typeCode != null && !typeCode.isBlank()) {
                variables.put(SUBJECT_TYPE_CODE, typeCode);
            }
            if (externalId != null && !externalId.isBlank()) {
                variables.put(SUBJECT_EXTERNAL_ID, externalId);
            }
            variables.put(SUBJECT_ATTRS, normalizeAttrs(attrs));
            return this;
        }

        /** 绑定资源变量：没有资源编码时（类型级目标）只绑定 typeCode；attrs 为 null 时绑定空映射。 */
        public Builder resource(String typeCode, String code, Map<String, Object> attrs) {
            if (typeCode != null && !typeCode.isBlank()) {
                variables.put(RESOURCE_TYPE_CODE, typeCode);
            }
            if (code != null && !code.isBlank()) {
                variables.put(RESOURCE_CODE, code);
            }
            variables.put(RESOURCE_ATTRS, normalizeAttrs(attrs));
            return this;
        }

        /** 生成本次求值的变量映射：不可变，键限定在 {@link #declared()} 内。 */
        public Map<String, Object> build() {
            return Collections.unmodifiableMap(new LinkedHashMap<>(variables));
        }
    }

    private static Map<String, Object> normalizeAttrs(Map<String, Object> attrs) {
        if (attrs == null || attrs.isEmpty()) {
            return Map.of();
        }
        return (Map<String, Object>) normalizeValue(attrs);
    }

    /**
     * JSON 值归一：整数（byte/short/int）统一成 CEL int（long）；映射与列表复制为不可变副本，与源数据隔离；
     * 映射里值为 null 的条目丢弃；其余标量原样。
     */
    private static Object normalizeValue(Object value) {
        if (value instanceof Integer || value instanceof Short || value instanceof Byte) {
            return ((Number) value).longValue();
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!(entry.getKey() instanceof String key)) {
                    throw new IllegalArgumentException("属性键必须为字符串: " + entry.getKey());
                }
                if (entry.getValue() != null) {
                    copy.put(key, normalizeValue(entry.getValue()));
                }
            }
            return Collections.unmodifiableMap(copy);
        }
        if (value instanceof List<?> list) {
            List<Object> copy = new ArrayList<>(list.size());
            for (Object item : list) {
                copy.add(normalizeValue(item));
            }
            return Collections.unmodifiableList(copy);
        }
        return value;
    }
}
