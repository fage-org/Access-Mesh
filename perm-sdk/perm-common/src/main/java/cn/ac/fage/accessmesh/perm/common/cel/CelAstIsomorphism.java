package cn.ac.fage.accessmesh.perm.common.cel;

import dev.cel.common.CelAbstractSyntaxTree;
import dev.cel.common.Operator;
import dev.cel.common.ast.CelConstant;
import dev.cel.common.ast.CelExpr;
import dev.cel.common.ast.CelReference;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * CEL 语法树直接递归同构比较（规范化同构校验用，T-ACCESS-179）：直接在内存中递归比较两棵语法树与
 * 对应节点的引用表，不看节点编号；两棵树在结构与每个节点的类型检查引用都一致时视为同构。
 * <p>
 * 同运算符的 {@code &&}、{@code ||} 二元链只看操作数序列——两者满足结合律，操作数求值没有副作用，
 * {@code a && (b && c)}、{@code (a && b) && c}、{@code a && b && c} 同形；其余节点的每个字段都直接
 * 逐项比较。其他运算符不摊平：结合方式可能影响结果（整数加法在溢出即失败的选项下），或运算本身不满足结合律
 * （相等比较）。
 * </p>
 * <p>
 * 节点与常量种类按 {@code dev.cel} 0.15.0 显式列举；升级该库时须对照新旧节点定义补齐新增的字段与种类
 * （新增种类落到 {@code default} 按不同构拒绝，新增字段则会漏比）。遇到无法比较的节点种类或常量种类
 * （未设置、bytes 或未来新增种类）一律返回 {@code false}，不得放宽为通过。
 * </p>
 */
final class CelAstIsomorphism {

    private final Map<Long, CelReference> leftRefs;
    private final Map<Long, CelReference> rightRefs;
    private int visitedLeftRefs;
    private int visitedRightRefs;

    private CelAstIsomorphism(CelAbstractSyntaxTree left, CelAbstractSyntaxTree right) {
        this.leftRefs = left.getReferenceMap();
        this.rightRefs = right.getReferenceMap();
    }

    /**
     * 两棵带引用表的语法树是否同构：表达式结构一致、每个节点上的引用一致，且引用表没有悬空未比对的条目；
     * 任一侧含无法比较的节点或常量时返回 {@code false}。
     */
    static boolean isomorphic(CelAbstractSyntaxTree left, CelAbstractSyntaxTree right) {
        if (left == null || right == null) {
            return false;
        }
        CelAstIsomorphism comparator = new CelAstIsomorphism(left, right);
        return comparator.sameExpression(left.getExpr(), right.getExpr())
            && comparator.visitedLeftRefs == comparator.leftRefs.size()
            && comparator.visitedRightRefs == comparator.rightRefs.size();
    }

    /** 仅比较表达式树结构（不检查引用表），供单测逐字段锁定节点比较逻辑。 */
    static boolean sameStructure(CelExpr left, CelExpr right) {
        if (left == null || right == null) {
            return false;
        }
        return new CelAstIsomorphism(Map.of(), Map.of()).sameExpression(left, right);
    }

    private CelAstIsomorphism(Map<Long, CelReference> leftRefs, Map<Long, CelReference> rightRefs) {
        this.leftRefs = leftRefs;
        this.rightRefs = rightRefs;
    }

    private boolean sameExpression(CelExpr left, CelExpr right) {
        if (left.getKind() != right.getKind()) {
            return false;
        }
        if (left.getKind() == CelExpr.ExprKind.Kind.CALL) {
            CelExpr.CelCall leftCall = left.call();
            CelExpr.CelCall rightCall = right.call();
            if (isLogicalOperator(leftCall) || isLogicalOperator(rightCall)) {
                return isLogicalOperator(leftCall) && isLogicalOperator(rightCall)
                    && sameLogicalChain(left, right);
            }
        }
        if (!sameNodeReference(left.id(), right.id())) {
            return false;
        }
        return switch (left.getKind()) {
            case CONSTANT -> sameConstant(left.constant(), right.constant());
            case IDENT -> left.ident().name().equals(right.ident().name());
            case SELECT -> {
                CelExpr.CelSelect ls = left.select();
                CelExpr.CelSelect rs = right.select();
                yield ls.testOnly() == rs.testOnly()
                    && ls.field().equals(rs.field())
                    && sameExpression(ls.operand(), rs.operand());
            }
            case CALL -> {
                CelExpr.CelCall lc = left.call();
                CelExpr.CelCall rc = right.call();
                if (!lc.function().equals(rc.function())
                    || lc.target().isPresent() != rc.target().isPresent()
                    || lc.args().size() != rc.args().size()) {
                    yield false;
                }
                if (lc.target().isPresent() && !sameExpression(lc.target().get(), rc.target().get())) {
                    yield false;
                }
                for (int i = 0; i < lc.args().size(); i++) {
                    if (!sameExpression(lc.args().get(i), rc.args().get(i))) {
                        yield false;
                    }
                }
                yield true;
            }
            case LIST -> {
                CelExpr.CelList ll = left.list();
                CelExpr.CelList rl = right.list();
                if (!ll.optionalIndices().equals(rl.optionalIndices())
                    || ll.elements().size() != rl.elements().size()) {
                    yield false;
                }
                for (int i = 0; i < ll.elements().size(); i++) {
                    if (!sameExpression(ll.elements().get(i), rl.elements().get(i))) {
                        yield false;
                    }
                }
                yield true;
            }
            case MAP -> {
                List<CelExpr.CelMap.Entry> lm = left.map().entries();
                List<CelExpr.CelMap.Entry> rm = right.map().entries();
                if (lm.size() != rm.size()) {
                    yield false;
                }
                for (int i = 0; i < lm.size(); i++) {
                    CelExpr.CelMap.Entry le = lm.get(i);
                    CelExpr.CelMap.Entry re = rm.get(i);
                    if (le.optionalEntry() != re.optionalEntry()
                        || !sameExpression(le.key(), re.key())
                        || !sameExpression(le.value(), re.value())) {
                        yield false;
                    }
                }
                yield true;
            }
            case STRUCT -> {
                CelExpr.CelStruct ls = left.struct();
                CelExpr.CelStruct rs = right.struct();
                if (!ls.messageName().equals(rs.messageName())
                    || ls.entries().size() != rs.entries().size()) {
                    yield false;
                }
                for (int i = 0; i < ls.entries().size(); i++) {
                    CelExpr.CelStruct.Entry le = ls.entries().get(i);
                    CelExpr.CelStruct.Entry re = rs.entries().get(i);
                    if (le.optionalEntry() != re.optionalEntry()
                        || !le.fieldKey().equals(re.fieldKey())
                        || !sameExpression(le.value(), re.value())) {
                        yield false;
                    }
                }
                yield true;
            }
            case COMPREHENSION -> {
                CelExpr.CelComprehension lp = left.comprehension();
                CelExpr.CelComprehension rp = right.comprehension();
                yield lp.iterVar().equals(rp.iterVar())
                    && lp.iterVar2().equals(rp.iterVar2())
                    && lp.accuVar().equals(rp.accuVar())
                    && sameExpression(lp.iterRange(), rp.iterRange())
                    && sameExpression(lp.accuInit(), rp.accuInit())
                    && sameExpression(lp.loopCondition(), rp.loopCondition())
                    && sameExpression(lp.loopStep(), rp.loopStep())
                    && sameExpression(lp.result(), rp.result());
            }
            // NOT_SET 与库未来新增的节点种类：无法确认同构
            default -> false;
        };
    }

    /**
     * 同运算符逻辑链比较：双方按出现顺序摊平操作数序列，逐操作数递归比较，
     * 并核对链内全部内部调用节点的引用一致。
     */
    private boolean sameLogicalChain(CelExpr left, CelExpr right) {
        String function = left.call().function();
        if (!function.equals(right.call().function())) {
            return false;
        }
        List<CelExpr> leftChainNodes = new ArrayList<>();
        List<CelExpr> leftOperands = new ArrayList<>();
        flattenLogicalOperands(left, function, leftChainNodes, leftOperands);

        List<CelExpr> rightChainNodes = new ArrayList<>();
        List<CelExpr> rightOperands = new ArrayList<>();
        flattenLogicalOperands(right, function, rightChainNodes, rightOperands);

        if (leftOperands.size() != rightOperands.size() || leftChainNodes.size() != rightChainNodes.size()) {
            return false;
        }
        CelReference expectedRef = leftRefs.get(leftChainNodes.get(0).id());
        for (int i = 0; i < leftChainNodes.size(); i++) {
            CelReference lRef = leftRefs.get(leftChainNodes.get(i).id());
            CelReference rRef = rightRefs.get(rightChainNodes.get(i).id());
            if (lRef != null) {
                visitedLeftRefs++;
            }
            if (rRef != null) {
                visitedRightRefs++;
            }
            if (!sameReference(lRef, expectedRef) || !sameReference(rRef, expectedRef)) {
                return false;
            }
        }
        for (int i = 0; i < leftOperands.size(); i++) {
            if (!sameExpression(leftOperands.get(i), rightOperands.get(i))) {
                return false;
            }
        }
        return true;
    }

    private static void flattenLogicalOperands(CelExpr node, String function,
                                               List<CelExpr> chainNodes, List<CelExpr> operands) {
        chainNodes.add(node);
        for (CelExpr operand : node.call().args()) {
            if (operand.getKind() == CelExpr.ExprKind.Kind.CALL
                && isLogicalOperator(operand.call())
                && function.equals(operand.call().function())) {
                flattenLogicalOperands(operand, function, chainNodes, operands);
            } else {
                operands.add(operand);
            }
        }
    }

    /** 无接收者的二元 {@code &&} / {@code ||} 调用。 */
    private static boolean isLogicalOperator(CelExpr.CelCall call) {
        return call.target().isEmpty() && call.args().size() == 2
            && (Operator.LOGICAL_AND.getFunction().equals(call.function())
            || Operator.LOGICAL_OR.getFunction().equals(call.function()));
    }

    private boolean sameNodeReference(long leftId, long rightId) {
        CelReference lRef = leftRefs.get(leftId);
        CelReference rRef = rightRefs.get(rightId);
        if (lRef != null) {
            visitedLeftRefs++;
        }
        if (rRef != null) {
            visitedRightRefs++;
        }
        return sameReference(lRef, rRef);
    }

    private static boolean sameReference(CelReference left, CelReference right) {
        if (left == null && right == null) {
            return true;
        }
        if (left == null || right == null) {
            return false;
        }
        if (!left.name().equals(right.name())
            || !left.overloadIds().equals(right.overloadIds())
            || left.value().isPresent() != right.value().isPresent()) {
            return false;
        }
        return left.value().isEmpty() || sameConstant(left.value().get(), right.value().get());
    }

    /**
     * 常量种类与取值直接比较；未设置、bytes 与库未来新增的种类无法比较，返回 {@code false}。
     */
    private static boolean sameConstant(CelConstant left, CelConstant right) {
        if (left.getKind() != right.getKind()) {
            return false;
        }
        return switch (left.getKind()) {
            case NULL_VALUE -> true;
            case BOOLEAN_VALUE -> left.booleanValue() == right.booleanValue();
            case INT64_VALUE -> left.int64Value() == right.int64Value();
            case UINT64_VALUE -> left.uint64Value().equals(right.uint64Value());
            case DOUBLE_VALUE -> Double.doubleToRawLongBits(left.doubleValue())
                == Double.doubleToRawLongBits(right.doubleValue());
            case STRING_VALUE -> left.stringValue().equals(right.stringValue());
            case TIMESTAMP_VALUE -> left.timestampValue().equals(right.timestampValue());
            case DURATION_VALUE -> left.durationValue().equals(right.durationValue());
            default -> false;
        };
    }
}
