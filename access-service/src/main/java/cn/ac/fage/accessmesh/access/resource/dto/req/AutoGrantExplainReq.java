package cn.ac.fage.accessmesh.access.resource.dto.req;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/**
 * 角色自动授权来源解释请求（T-PERM-073，契约 §12.3.1）。
 *
 * <p>角色使用业务键；target 可选（缺省=全集视图）；maxDepth/maxNodes/maxEdges 只限制输出，
 * 不影响完整推导。target 的条件身份二选一：conditionId（公共条件）与 inlineConditionHash
 * （内联条件规范化哈希，取自 explain 输出的 conditionRef）；两者皆缺省表示无条件变体。</p>
 */
public record AutoGrantExplainReq(
    String domainCode,
    @NotBlank String roleTypeCode,
    @NotBlank String roleExternalId,
    @Valid Target target,
    @Min(1) @Max(50) Integer maxDepth,
    @Min(1) @Max(2000) Integer maxNodes,
    @Min(1) @Max(10000) Integer maxEdges
) {

    public int resolvedMaxDepth() {
        return maxDepth == null ? 20 : maxDepth;
    }

    public int resolvedMaxNodes() {
        return maxNodes == null ? 500 : maxNodes;
    }

    public int resolvedMaxEdges() {
        return maxEdges == null ? 1000 : maxEdges;
    }

    /**
     * 目标事实（资源业务键 + 操作码 + 条件身份）。
     * <p>inlineConditionHash 只校验形态、不校验是否被授权行引用：未知哈希的反向闭包只有目标
     * 自身（与「目标可能不在授权行或依赖图中」同口径）。</p>
     */
    public record Target(
        @NotBlank
        @Pattern(regexp = "^[A-Z][A-Z0-9_]*$", message = "资源类型编码必须以大写字母开头，仅含大写字母/数字/下划线")
        String resourceTypeCode,
        @NotBlank String resourceCode,
        String codeType,
        @NotBlank
        @Pattern(regexp = "^[A-Z][A-Z0-9_]*$", message = "操作编码必须以大写字母开头，仅含大写字母/数字/下划线")
        String operationCode,
        Long conditionId,
        @Pattern(regexp = "^[0-9a-f]{64}$", message = "内联条件哈希须为 64 位小写十六进制")
        String inlineConditionHash
    ) {}
}
