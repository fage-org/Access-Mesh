package cn.ac.fage.accessmesh.perm.common.cel;

import java.util.Optional;

/**
 * CEL 条件的一次求值结果：未通过时 {@code error} 给出原因（变量缺失、畸形输入、求值异常等），
 * 通过时为空。求值失败一律按未通过处理（fail-closed），不向上抛异常。
 *
 * @param passed 条件是否满足
 * @param error  未通过且源于求值失败时的原因
 */
public record CelEvaluationOutcome(boolean passed, Optional<String> error) {

    /** 正常求值的结果：满足为通过，不满足为未通过（没有失败原因）。 */
    static CelEvaluationOutcome of(boolean passed) {
        return new CelEvaluationOutcome(passed, Optional.empty());
    }

    static CelEvaluationOutcome failed(String error) {
        return new CelEvaluationOutcome(false,
            Optional.of(error == null || error.isBlank() ? "求值失败" : error));
    }
}
