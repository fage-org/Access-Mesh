package cn.ac.fage.accessmesh.access.engine.core;

import cn.ac.fage.accessmesh.access.user.entity.AbstractUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;
import java.util.Optional;

/**
 * {@link SubjectProfileSource} 实现：读 IAM 用户表（{@code abstract_user}）的类型、外部标识与扩展属性。
 * <p>
 * 用户行不存在、已删除或已禁用时不给画像；{@code extra} 不是 JSON 对象时按空属性处理并告警
 * （引用属性的 conditions 取不到值，按不通过处理）。
 * </p>
 */
@Service
public class SubjectProfileSourceImpl implements SubjectProfileSource {

    private static final Logger log = LoggerFactory.getLogger(SubjectProfileSourceImpl.class);

    private static final String TYPE_KEY_USER = "user_type";

    private final SubjectDomainService subjects;
    private final TypeResolutionService types;
    private final ObjectMapper objectMapper;

    public SubjectProfileSourceImpl(SubjectDomainService subjects, TypeResolutionService types,
                                    ObjectMapper objectMapper) {
        this.subjects = subjects;
        this.types = types;
        this.objectMapper = objectMapper;
    }

    @Override
    public Optional<Profile> load(Long tenantId, Long userId) {
        AbstractUser user = subjects.selectValidUserById(tenantId, userId);
        if (user == null || !Boolean.TRUE.equals(user.getEnabled())) {
            return Optional.empty();
        }
        String typeCode = user.getUserType() == null
            ? null : types.resolveTypeCode(tenantId, TYPE_KEY_USER, user.getUserType());
        return Optional.of(new Profile(typeCode, user.getExternalId(), parseAttrs(tenantId, userId, user.getExtra())));
    }

    private Map<String, Object> parseAttrs(Long tenantId, Long userId, String extra) {
        if (extra == null || extra.isBlank()) {
            return Map.of();
        }
        try {
            Map<String, Object> attrs = objectMapper.readValue(extra, new TypeReference<Map<String, Object>>() {});
            return attrs == null ? Map.of() : attrs;
        } catch (Exception e) {
            log.warn("abstract_user.extra 不是 JSON 对象，主体属性按空处理 (tenantId={}, userId={})",
                tenantId, userId);
            return Map.of();
        }
    }
}
