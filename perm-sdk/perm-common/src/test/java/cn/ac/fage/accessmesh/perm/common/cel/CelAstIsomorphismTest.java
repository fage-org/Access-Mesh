package cn.ac.fage.accessmesh.perm.common.cel;

import com.google.common.collect.ImmutableList;
import com.google.common.primitives.UnsignedLong;
import com.google.protobuf.ByteString;
import com.google.protobuf.Duration;
import com.google.protobuf.Timestamp;
import dev.cel.common.CelAbstractSyntaxTree;
import dev.cel.common.CelSource;
import dev.cel.common.Operator;
import dev.cel.common.ast.CelConstant;
import dev.cel.common.ast.CelExpr;
import dev.cel.common.ast.CelReference;
import dev.cel.common.types.SimpleType;
import dev.cel.compiler.CelCompiler;
import dev.cel.compiler.CelCompilerFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * CEL 语法树直接递归同构比较回归锁（T-ACCESS-179）：只对「节点编号」和「同运算符 {@code &&} / {@code ||}
 * 链的结合方式」不敏感，其余每个字段与节点对应的引用表都参与比较，无法比较的形态一律返回 {@code false}。
 */
class CelAstIsomorphismTest {

    private static final String AND = Operator.LOGICAL_AND.getFunction();
    private static final String OR = Operator.LOGICAL_OR.getFunction();

    private static final CelExpr A = CelExpr.ofIdent(1, "a");
    private static final CelExpr B = CelExpr.ofIdent(2, "b");
    private static final CelExpr C = CelExpr.ofIdent(3, "c");
    private static final CelExpr D = CelExpr.ofIdent(4, "d");
    private static final CelExpr TRUE = CelExpr.ofConstant(5, CelConstant.ofValue(true));

    private static CelExpr call(long id, Optional<CelExpr> target, String function, CelExpr... args) {
        return CelExpr.ofCall(id, target, function, ImmutableList.copyOf(args));
    }

    private static CelExpr global(long id, String function, CelExpr... args) {
        return call(id, Optional.empty(), function, args);
    }

    private static CelExpr and(CelExpr left, CelExpr right) {
        return global(100, AND, left, right);
    }

    private static CelExpr or(CelExpr left, CelExpr right) {
        return global(101, OR, left, right);
    }

    private static CelExpr constant(long id, CelConstant value) {
        return CelExpr.ofConstant(id, value);
    }

    private static CelAbstractSyntaxTree checked(String expression) throws Exception {
        CelCompiler compiler = CelCompilerFactory.standardCelCompilerBuilder()
            .addVar("a", SimpleType.BOOL)
            .addVar("b", SimpleType.BOOL)
            .addVar("c", SimpleType.BOOL)
            .setResultType(SimpleType.BOOL)
            .build();
        return compiler.compile(expression).getAst();
    }

    private static CelReference reference(String name, String... overloadIds) {
        return CelReference.newBuilder().setName(name).addOverloadIds(overloadIds).build();
    }

    private static CelReference valued(CelConstant value) {
        return CelReference.newBuilder().setName("x").setValue(value).build();
    }

    @Test
    @DisplayName("节点编号不参与比较：结构相同、编号不同的两棵树同构")
    void nodeIdsAreIgnored() {
        CelExpr left = CelExpr.ofSelect(11,
            global(12, "_==_", A, constant(13, CelConstant.ofValue(1L))), "f", true);
        CelExpr right = CelExpr.ofSelect(911,
            global(912, "_==_", CelExpr.ofIdent(701, "a"), constant(913, CelConstant.ofValue(1L))), "f", true);
        assertThat(CelAstIsomorphism.sameStructure(left, right)).isTrue();
        assertThat(CelAstIsomorphism.sameStructure(CelExpr.ofIdent(1, "a"), CelExpr.ofIdent(77, "a"))).isTrue();
        assertThat(CelAstIsomorphism.sameStructure(CelExpr.ofIdent(1, "a"), CelExpr.ofIdent(1, "b"))).isFalse();
    }

    @Test
    @DisplayName("同运算符逻辑链只看操作数序列：左结合、右结合与多层嵌套同构")
    void sameOperatorLogicalChainsCompareByOperandSequence() {
        CelExpr leftAssociated = and(and(A, B), C);
        assertThat(CelAstIsomorphism.sameStructure(and(A, and(B, C)), leftAssociated)).isTrue();
        assertThat(CelAstIsomorphism.sameStructure(
            and(and(and(A, B), C), D), and(A, and(B, and(C, D))))).isTrue();
        assertThat(CelAstIsomorphism.sameStructure(
            and(and(and(A, B), C), D), and(and(A, B), and(C, D)))).isTrue();
        assertThat(CelAstIsomorphism.sameStructure(or(or(A, B), C), or(A, or(B, C)))).isTrue();
        assertThat(CelAstIsomorphism.sameStructure(or(or(A, B), C), leftAssociated)).isFalse();
        assertThat(CelAstIsomorphism.sameStructure(
            global(9, "!_", and(A, and(B, C))), global(9, "!_", and(and(A, B), C)))).isTrue();
        assertThat(CelAstIsomorphism.sameStructure(and(A, B), and(B, A))).isFalse();
        assertThat(CelAstIsomorphism.sameStructure(and(A, and(B, C)), and(A, and(C, B)))).isFalse();
        assertThat(CelAstIsomorphism.sameStructure(and(A, B), and(A, TRUE))).isFalse();
    }

    @Test
    @DisplayName("不同运算符不摊平，带接收者或非二元的逻辑调用按普通调用比较")
    void differentOperatorsAndNonBinaryLogicalCallsAreNotFlattened() {
        assertThat(CelAstIsomorphism.sameStructure(and(A, or(B, C)), or(and(A, B), C))).isFalse();
        assertThat(CelAstIsomorphism.sameStructure(and(A, or(B, C)), and(A, or(B, C)))).isTrue();
        assertThat(CelAstIsomorphism.sameStructure(
            global(9, "_==_", global(9, "_==_", A, B), C),
            global(9, "_==_", A, global(9, "_==_", B, C)))).isFalse();

        CelExpr withTarget = call(20, Optional.of(A), AND, B, C);
        assertThat(CelAstIsomorphism.sameStructure(withTarget, global(20, AND, B, C))).isFalse();
        assertThat(CelAstIsomorphism.sameStructure(global(20, AND, and(A, B)), and(A, B))).isFalse();
        assertThat(CelAstIsomorphism.sameStructure(global(20, AND, A, B, C), and(and(A, B), C))).isFalse();
    }

    @Test
    @DisplayName("普通调用、字段选择、列表、映射、结构体与循环节点逐字段敏感")
    void allNodeKindsCompareEveryField() {
        // CALL
        CelExpr callBase = global(30, "_+_", A, B);
        assertThat(CelAstIsomorphism.sameStructure(callBase, global(90, "_+_", A, B))).isTrue();
        assertThat(CelAstIsomorphism.sameStructure(callBase, global(30, "_-_", A, B))).isFalse();
        assertThat(CelAstIsomorphism.sameStructure(callBase, global(30, "_+_", B, A))).isFalse();
        assertThat(CelAstIsomorphism.sameStructure(callBase, global(30, "_+_", A))).isFalse();
        assertThat(CelAstIsomorphism.sameStructure(callBase, call(30, Optional.of(A), "_+_", B))).isFalse();

        // SELECT
        CelExpr selectBase = CelExpr.ofSelect(40, A, "f", false);
        assertThat(CelAstIsomorphism.sameStructure(selectBase,
            CelExpr.ofSelect(41, CelExpr.ofIdent(701, "a"), "f", false))).isTrue();
        assertThat(CelAstIsomorphism.sameStructure(selectBase, CelExpr.ofSelect(40, A, "g", false))).isFalse();
        assertThat(CelAstIsomorphism.sameStructure(selectBase, CelExpr.ofSelect(40, A, "f", true))).isFalse();
        assertThat(CelAstIsomorphism.sameStructure(selectBase, CelExpr.ofSelect(40, B, "f", false))).isFalse();

        // LIST
        CelExpr listBase = CelExpr.ofList(50, ImmutableList.of(A, B), ImmutableList.of());
        assertThat(CelAstIsomorphism.sameStructure(listBase,
            CelExpr.ofList(51, ImmutableList.of(CelExpr.ofIdent(701, "a"), CelExpr.ofIdent(702, "b")), ImmutableList.of()))).isTrue();
        assertThat(CelAstIsomorphism.sameStructure(listBase,
            CelExpr.ofList(50, ImmutableList.of(B, A), ImmutableList.of()))).isFalse();
        assertThat(CelAstIsomorphism.sameStructure(listBase,
            CelExpr.ofList(50, ImmutableList.of(A, B), ImmutableList.of(1)))).isFalse();

        // MAP
        CelExpr mapBase = CelExpr.ofMap(60, ImmutableList.of(CelExpr.ofMapEntry(61, A, B, false)));
        assertThat(CelAstIsomorphism.sameStructure(mapBase,
            CelExpr.ofMap(600, ImmutableList.of(CelExpr.ofMapEntry(610, CelExpr.ofIdent(701, "a"), CelExpr.ofIdent(702, "b"), false))))).isTrue();
        assertThat(CelAstIsomorphism.sameStructure(mapBase,
            CelExpr.ofMap(60, ImmutableList.of(CelExpr.ofMapEntry(61, C, B, false))))).isFalse();
        assertThat(CelAstIsomorphism.sameStructure(mapBase,
            CelExpr.ofMap(60, ImmutableList.of(CelExpr.ofMapEntry(61, A, C, false))))).isFalse();
        assertThat(CelAstIsomorphism.sameStructure(mapBase,
            CelExpr.ofMap(60, ImmutableList.of(CelExpr.ofMapEntry(61, A, B, true))))).isFalse();

        // STRUCT
        CelExpr structBase = CelExpr.ofStruct(70, "Msg", ImmutableList.of(CelExpr.ofStructEntry(71, "k", A, false)));
        assertThat(CelAstIsomorphism.sameStructure(structBase,
            CelExpr.ofStruct(700, "Msg", ImmutableList.of(CelExpr.ofStructEntry(710, "k", CelExpr.ofIdent(701, "a"), false))))).isTrue();
        assertThat(CelAstIsomorphism.sameStructure(structBase,
            CelExpr.ofStruct(70, "Other", ImmutableList.of(CelExpr.ofStructEntry(71, "k", A, false))))).isFalse();
        assertThat(CelAstIsomorphism.sameStructure(structBase,
            CelExpr.ofStruct(70, "Msg", ImmutableList.of(CelExpr.ofStructEntry(71, "j", A, false))))).isFalse();
        assertThat(CelAstIsomorphism.sameStructure(structBase,
            CelExpr.ofStruct(70, "Msg", ImmutableList.of(CelExpr.ofStructEntry(71, "k", B, false))))).isFalse();
        assertThat(CelAstIsomorphism.sameStructure(structBase,
            CelExpr.ofStruct(70, "Msg", ImmutableList.of(CelExpr.ofStructEntry(71, "k", A, true))))).isFalse();

        // COMPREHENSION
        CelExpr compBase = CelExpr.ofComprehension(80, "x", "", A, "__result__", TRUE, B, C, D);
        assertThat(CelAstIsomorphism.sameStructure(compBase, CelExpr.ofComprehension(800, "x", "",
            CelExpr.ofIdent(701, "a"), "__result__", CelExpr.ofConstant(5, CelConstant.ofValue(true)),
            CelExpr.ofIdent(702, "b"), CelExpr.ofIdent(703, "c"), CelExpr.ofIdent(704, "d")))).isTrue();
        assertThat(CelAstIsomorphism.sameStructure(compBase,
            CelExpr.ofComprehension(80, "y", "", A, "__result__", TRUE, B, C, D))).isFalse();
        assertThat(CelAstIsomorphism.sameStructure(compBase,
            CelExpr.ofComprehension(80, "x", "y", A, "__result__", TRUE, B, C, D))).isFalse();
        assertThat(CelAstIsomorphism.sameStructure(compBase,
            CelExpr.ofComprehension(80, "x", "", B, "__result__", TRUE, B, C, D))).isFalse();
        assertThat(CelAstIsomorphism.sameStructure(compBase,
            CelExpr.ofComprehension(80, "x", "", A, "__accu__", TRUE, B, C, D))).isFalse();
        assertThat(CelAstIsomorphism.sameStructure(compBase,
            CelExpr.ofComprehension(80, "x", "", A, "__result__", B, B, C, D))).isFalse();
        assertThat(CelAstIsomorphism.sameStructure(compBase,
            CelExpr.ofComprehension(80, "x", "", A, "__result__", TRUE, C, C, D))).isFalse();
        assertThat(CelAstIsomorphism.sameStructure(compBase,
            CelExpr.ofComprehension(80, "x", "", A, "__result__", TRUE, B, D, D))).isFalse();
        assertThat(CelAstIsomorphism.sameStructure(compBase,
            CelExpr.ofComprehension(80, "x", "", A, "__result__", TRUE, B, C, A))).isFalse();
    }

    @Test
    @DisplayName("常量按种类与取值精确比较，无法比较的节点与常量（NOT_SET、bytes）一律返回 false")
    void constantsAndUncomparableShapes() {
        CelExpr one = constant(5, CelConstant.ofValue(1L));
        assertThat(CelAstIsomorphism.sameStructure(one, constant(9, CelConstant.ofValue(1L)))).isTrue();
        assertThat(CelAstIsomorphism.sameStructure(one, constant(5, CelConstant.ofValue(2L)))).isFalse();
        assertThat(CelAstIsomorphism.sameStructure(one, constant(5, CelConstant.ofValue(UnsignedLong.valueOf(1))))).isFalse();
        assertThat(CelAstIsomorphism.sameStructure(one, constant(5, CelConstant.ofValue(1.0d)))).isFalse();
        assertThat(CelAstIsomorphism.sameStructure(one, constant(5, CelConstant.ofValue("1")))).isFalse();
        assertThat(CelAstIsomorphism.sameStructure(
            constant(5, CelConstant.ofValue(0.0d)), constant(5, CelConstant.ofValue(-0.0d)))).isFalse();
        assertThat(CelAstIsomorphism.sameStructure(
            constant(5, CelConstant.ofValue(Timestamp.newBuilder().setSeconds(5).build())),
            constant(9, CelConstant.ofValue(Timestamp.newBuilder().setSeconds(5).build())))).isTrue();
        assertThat(CelAstIsomorphism.sameStructure(
            constant(5, CelConstant.ofValue(Timestamp.newBuilder().setSeconds(5).build())),
            constant(9, CelConstant.ofValue(Timestamp.newBuilder().setSeconds(6).build())))).isFalse();
        assertThat(CelAstIsomorphism.sameStructure(
            constant(5, CelConstant.ofValue(Duration.newBuilder().setSeconds(3600).build())),
            constant(9, CelConstant.ofValue(Duration.newBuilder().setSeconds(3600).build())))).isTrue();
        assertThat(CelAstIsomorphism.sameStructure(
            constant(5, CelConstant.ofValue(Duration.newBuilder().setSeconds(3600).build())),
            constant(9, CelConstant.ofValue(Duration.newBuilder().setSeconds(3601).build())))).isFalse();

        // 无法比较的形态：即使两侧相同也按不同构拒绝
        assertThat(CelAstIsomorphism.sameStructure(CelExpr.ofNotSet(1), CelExpr.ofNotSet(1))).isFalse();
        assertThat(CelAstIsomorphism.sameStructure(constant(1, CelConstant.ofNotSet()), constant(1, CelConstant.ofNotSet()))).isFalse();
        assertThat(CelAstIsomorphism.sameStructure(
            constant(1, CelConstant.ofValue(ByteString.copyFromUtf8("x"))),
            constant(1, CelConstant.ofValue(ByteString.copyFromUtf8("x"))))).isFalse();
        assertThat(CelAstIsomorphism.sameStructure(
            and(A, and(B, CelExpr.ofNotSet(3))), and(and(A, B), CelExpr.ofNotSet(3)))).isFalse();
    }

    @Test
    @DisplayName("同构判定保留节点与引用表的绑定关系，且拒绝悬空引用与无法比较的常量引用")
    void isomorphicChecksNodeBoundReferencesAndRejectsOrphans() throws Exception {
        assertThat(CelAstIsomorphism.isomorphic(checked("a && (b && c)"), checked("a && b && c"))).isTrue();
        assertThat(CelAstIsomorphism.isomorphic(checked("a && b"), checked("a || b"))).isFalse();
        assertThat(CelAstIsomorphism.isomorphic(checked("a && b"), checked("a && c"))).isFalse();

        // 节点绑定校验：相同引用集合互换绑定到不同节点时必须判为不同构
        CelExpr pair = global(10, "f", CelExpr.ofIdent(1, "x"), CelExpr.ofIdent(2, "x"));
        CelAbstractSyntaxTree left = CelAbstractSyntaxTree.newCheckedAst(pair, CelSource.newBuilder().build(),
            Map.of(1L, reference("a"), 2L, reference("b")), Map.of());
        CelAbstractSyntaxTree swapped = CelAbstractSyntaxTree.newCheckedAst(pair, CelSource.newBuilder().build(),
            Map.of(1L, reference("b"), 2L, reference("a")), Map.of());
        assertThat(CelAstIsomorphism.isomorphic(left, swapped)).isFalse();

        // 悬空引用（ID 不在语法树中）：拒绝
        CelAbstractSyntaxTree withOrphan = CelAbstractSyntaxTree.newCheckedAst(A, CelSource.newBuilder().build(),
            Map.of(1L, reference("a"), 999L, reference("orphan")), Map.of());
        CelAbstractSyntaxTree clean = CelAbstractSyntaxTree.newCheckedAst(A, CelSource.newBuilder().build(),
            Map.of(1L, reference("a")), Map.of());
        assertThat(CelAstIsomorphism.isomorphic(clean, withOrphan)).isFalse();

        // 重载候选顺序与取值敏感，bytes 常量引用拒绝
        CelAbstractSyntaxTree ov1 = CelAbstractSyntaxTree.newCheckedAst(A, CelSource.newBuilder().build(),
            Map.of(1L, reference("x", "o1", "o2")), Map.of());
        CelAbstractSyntaxTree ov2 = CelAbstractSyntaxTree.newCheckedAst(A, CelSource.newBuilder().build(),
            Map.of(1L, reference("x", "o2", "o1")), Map.of());
        assertThat(CelAstIsomorphism.isomorphic(ov1, ov2)).isFalse();

        CelAbstractSyntaxTree bytesRef = CelAbstractSyntaxTree.newCheckedAst(A, CelSource.newBuilder().build(),
            Map.of(1L, valued(CelConstant.ofValue(ByteString.copyFromUtf8("x")))), Map.of());
        assertThat(CelAstIsomorphism.isomorphic(bytesRef, bytesRef)).isFalse();
    }
}
