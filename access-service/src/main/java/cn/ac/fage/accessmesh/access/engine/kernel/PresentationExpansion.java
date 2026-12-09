package cn.ac.fage.accessmesh.access.engine.kernel;

/** 只控制评估后的展示方向，与判定面继承（{@code DecisionTarget.inheritAncestors}）独立。 */
public enum PresentationExpansion {
    NONE, PARENTS, CHILDREN, BOTH;

    public boolean parents() { return this == PARENTS || this == BOTH; }
    public boolean children() { return this == CHILDREN || this == BOTH; }
}
