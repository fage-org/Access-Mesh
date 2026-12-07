package cn.ac.fage.accessmesh.access.type.service.domain;

import cn.ac.fage.accessmesh.access.type.entity.TypeDefinition;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 类型关系声明值对象（由 {@code type_definition.association_mode} 列与
 * {@code resource_type_relation(ASSOCIATION_PARENT)} 构造，不再从 extra JSON 解析）。
 */
public record ResourceAssociationDeclaration(Mode mode, Set<String> parentTypeCodes) {

    public enum Mode {
        NONE,
        EXCLUSIVE,
        SHARED;

        public static Mode parseColumn(String raw) {
            if (raw == null || raw.isBlank()) {
                return NONE;
            }
            String normalized = raw.trim().toUpperCase(Locale.ROOT);
            try {
                return Mode.valueOf(normalized);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("associationMode 必须是 NONE/EXCLUSIVE/SHARED: " + raw);
            }
        }
    }

    public static final ResourceAssociationDeclaration NONE = new ResourceAssociationDeclaration(Mode.NONE, Set.of());

    public ResourceAssociationDeclaration {
        parentTypeCodes = parentTypeCodes == null ? Set.of() : Set.copyOf(parentTypeCodes);
    }

    public static ResourceAssociationDeclaration from(TypeDefinition type, Collection<String> parentTypeCodes) {
        if (type == null) {
            return NONE;
        }
        Mode mode = Mode.parseColumn(type.getAssociationMode());
        if (mode == Mode.NONE) {
            return NONE;
        }
        Set<String> normalized = new LinkedHashSet<>();
        if (parentTypeCodes != null) {
            for (String code : parentTypeCodes) {
                if (code != null && !code.isBlank()) {
                    normalized.add(code.trim().toUpperCase(Locale.ROOT));
                }
            }
        }
        return new ResourceAssociationDeclaration(mode, normalized);
    }
}
