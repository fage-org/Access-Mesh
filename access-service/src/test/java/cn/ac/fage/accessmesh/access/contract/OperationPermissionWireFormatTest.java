package cn.ac.fage.accessmesh.access.contract;

import tools.jackson.databind.json.JsonMapper;

import cn.ac.fage.accessmesh.access.type.dto.req.OperationCreateReq;
import cn.ac.fage.accessmesh.access.type.dto.req.OperationImplicationReq;
import cn.ac.fage.accessmesh.access.type.dto.req.OperationUpdateReq;
import cn.ac.fage.accessmesh.access.type.dto.resp.OperationImplicationResp;
import cn.ac.fage.accessmesh.access.type.dto.resp.OperationPermissionResp;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.RecordComponent;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * T-ACCESS-172：operation-permission 线格式契约测试（去位掩码）。
 * <p>
 * 操作不再占位：响应携带 id / code / name 与直接覆盖的 impliedOperationIds；
 * binaryBit / inheritMask 两个位字段（T-PERM-028 的 63 位大数字符串首例）随概念退役，
 * update 请求只剩业务键定位字段与名称。
 * </p>
 */
class OperationPermissionWireFormatTest {

    private static final LocalDateTime AT = LocalDateTime.of(2026, 12, 1, 0, 0);

    private final ObjectMapper objectMapper = JsonMapper.builder().configureForJackson2().findAndAddModules().build();

    @Test
    @DisplayName("响应：位字段不再出现；impliedOperationIds 为直接覆盖的操作 ID 数组（无出边 = 空数组）")
    void shouldSerializeImpliedOperationIdsWithoutBitFields() throws Exception {
        OperationPermissionResp covering = new OperationPermissionResp(
            1L, 1L, "ROLE", "角色", "MANAGE", "管理", List.of(2L, 3L), AT, AT);
        OperationPermissionResp leaf = new OperationPermissionResp(
            2L, 1L, "ROLE", "角色", "VIEW", "查看", List.of(), AT, AT);

        List<JsonNode> serialized = List.of(
            objectMapper.readTree(objectMapper.writeValueAsString(covering)),
            objectMapper.readTree(objectMapper.writeValueAsString(leaf)));

        assertEquals("[2,3]", serialized.get(0).get("impliedOperationIds").toString());
        assertEquals("[]", serialized.get(1).get("impliedOperationIds").toString());
        for (JsonNode node : serialized) {
            assertEquals("ROLE", node.get("resourceTypeCode").asText());
            assertFalse(node.has("binaryBit"), "binaryBit 随 T-ACCESS-172 退役");
            assertFalse(node.has("inheritMask"), "inheritMask 随 T-ACCESS-172 退役");
        }
    }

    @Test
    @DisplayName("update 请求：业务键定位字段 + 名称；退役位字段不再是请求组件")
    void shouldDeserializeUpdateRequestWithoutBits() throws Exception {
        String json = """
            {"resourceTypeCode":"ROLE","code":"MANAGE","name":"管理"}
            """;

        OperationUpdateReq req = objectMapper.readValue(json, OperationUpdateReq.class);

        assertEquals(new OperationUpdateReq("ROLE", "MANAGE", "管理"), req);
        assertEquals(List.of("resourceTypeCode", "code", "name"),
            Arrays.stream(OperationUpdateReq.class.getRecordComponents()).map(RecordComponent::getName).toList());
    }

    @Test
    @DisplayName("退役位字段：仍携带 binaryBit / inheritMask 的创建与更新请求在反序列化层被拒")
    void shouldRejectRequestsCarryingRetiredBitFields() {
        // 本 mapper 与全局 ObjectMapper（common CacheAutoConfiguration#cacheObjectMapper）同为
        // configureForJackson2() 严格默认：未知属性即抛，不静默丢弃后继续写入
        assertThrows(JacksonException.class, () -> objectMapper.readValue(
            "{\"resourceTypeCode\":\"ROLE\",\"code\":\"EXPORT\",\"name\":\"导出\",\"binaryBit\":\"16\"}",
            OperationCreateReq.class));
        assertThrows(JacksonException.class, () -> objectMapper.readValue(
            "{\"resourceTypeCode\":\"ROLE\",\"code\":\"EXPORT\",\"name\":\"导出\",\"inheritMask\":0}",
            OperationCreateReq.class));
        assertThrows(JacksonException.class, () -> objectMapper.readValue(
            "{\"resourceTypeCode\":\"ROLE\",\"code\":\"MANAGE\",\"name\":\"管理\",\"inheritMask\":2}",
            OperationUpdateReq.class));
    }

    @Test
    @DisplayName("蕴含边响应/请求线格式：一条边 = 覆盖方与被覆盖方各自的业务键编码 + 操作 ID")
    void shouldRoundTripImplicationDtos() throws Exception {
        OperationImplicationResp resp = new OperationImplicationResp(500L, "REPORT", 12L, "UPDATE", 11L, "VIEW", AT);

        OperationImplicationResp back = objectMapper.readValue(
            objectMapper.writeValueAsString(resp), OperationImplicationResp.class);
        OperationImplicationReq req = objectMapper.readValue(
            "{\"resourceTypeCode\":\"REPORT\",\"parentOperationCode\":\"UPDATE\",\"impliedOperationCode\":\"VIEW\"}",
            OperationImplicationReq.class);

        assertEquals(resp, back);
        assertEquals(new OperationImplicationReq("REPORT", "UPDATE", "VIEW"), req);
    }
}
