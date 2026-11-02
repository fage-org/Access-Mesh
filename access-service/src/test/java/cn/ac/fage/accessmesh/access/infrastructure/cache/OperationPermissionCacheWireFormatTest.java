package cn.ac.fage.accessmesh.access.infrastructure.cache;

import tools.jackson.databind.json.JsonMapper;

import cn.ac.fage.accessmesh.access.type.entity.OperationPermission;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * OperationPermission 实体 wire format 锁定（计算型 getter 的序列化排除）。
 * <p>
 * getEffectiveBits() 是计算型 getter，无 @JsonIgnore 时 Jackson 会把 effectiveBits 写进任何
 * 以本实体为载荷的序列化面，读回时按未知属性抛 UnrecognizedPropertyException（原触发目录
 * OPERATION_PERMISSIONS_BY_TYPE 已随 T-PERM-113 退役，防御与回归锁保留——防将来以本实体
 * 为载荷的序列化面复发同型缺陷）。缓存序列化用独立 ObjectMapper（非 Spring 容器实例），
 * FAIL_ON_UNKNOWN_PROPERTIES 保持默认开启，与本用例一致。
 */
class OperationPermissionCacheWireFormatTest {

    @Test
    void effectiveBitsExcludedFromWireFormatAndRoundTripSucceeds() throws Exception {
        OperationPermission op = new OperationPermission();
        op.setId(7L);
        op.setTenantId(1L);
        op.setResourceType(2);
        op.setCode("VIEW");
        op.setName("查看");
        op.setBinaryBit(1L);
        op.setInheritMask(4L);

        ObjectMapper mapper = JsonMapper.builder().configureForJackson2().build();
        String json = mapper.writeValueAsString(op);

        assertThat(json).doesNotContain("effectiveBits");

        OperationPermission back = mapper.readValue(json, OperationPermission.class);
        assertThat(back.getCode()).isEqualTo("VIEW");
        assertThat(back.getBinaryBit()).isEqualTo(1L);
        assertThat(back.getInheritMask()).isEqualTo(4L);
        assertThat(back.getEffectiveBits()).isEqualTo(5L);
    }
}
