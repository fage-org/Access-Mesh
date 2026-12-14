---
doc_type: design
title: DTO 字段对账覆盖
status: adopted
domain: cross-service
last_reviewed: 2026-12-13（T-ACCESS-181：核对无新增登记——准入快照拆为 `InterfaceAdmissionRoutesResp` / `InterfaceAdmissionCandidatesResp` 两层，合并快照 `InterfaceAdmissionSnapshotResp` 删除；两层 DTO 前端均不消费，不进本表）；此前 2026-12-10（T-ACCESS-176：核对无新增登记——准入快照 `InterfaceAdmissionSnapshotResp` 的条件身份与时区字段（conditionKind / conditionExpression / conditionTimeZone）不进本表：前端不消费该 DTO，字段集与线格式由服务端测试锁定；条件与授权 DTO 字段集不变）；此前 2026-12-10（T-ACCESS-175：条件切 CEL——ConditionResp 以 expression 取代 conditionRules/source、条件写请求去客户端 gatewayEvaluable；登记表达式实时校验 ConditionCheckReq/ConditionCheckResp；RolePermissionItemResp 登记授权行内联条件 inlineCondition）；此前 2026-12-09（T-ACCESS-174：登记 GrantPlanPreviewRequest/GrantPlanPreviewResp（预览请求解耦 + 生效集合段）与 OperationImplicationResp——前端操作覆盖配置消费）；此前 2026-12-08（T-ACCESS-172：RolePermissionItemResp 以 operationPermissionId 取代 grantedBits；OperationPermissionResp 去位字段并登记 impliedOperationIds）；此前 2026-12-07（T-ACCESS-171：登记 RolePermissionItemsResp 与 ApplyGrantPlanReq——授权版本随条目信封返回、提交时回传）；此前 2026-12-06（T-ACCESS-169：TypeDefinition/BizDomain 强类型结构化字段同步，淘汰 DomainConfigResp/DomainConfigReq）；此前 2026-12-06（T-ACCESS-168：SystemConfigResp/SystemConfigReq 随零消费 system_config 移除）；此前 2026-12-05
---

# DTO 字段对账覆盖

`pnpm -C frontend contracts:check` 对比下面的公开字段集合、服务端 Java record、前端 TypeScript 导出及存在的 SDK 副本。注册入口为 `tools/contracts/dto-fields.json`，新增或删除字段须同步调用方与本表；CI 不自动改写任何一方。Java 只取 record 组件，TypeScript 经编译器解析别名/交集，不按同名自动猜配。该检查锁定字段名称，不代替类型、可空性、嵌套形状和序列化行为测试。

RolePermissionItemResp 与其列表信封 RolePermissionItemsResp（条目 + 授权版本 grantVersion）已由 perm-common 单源供服务端和 SDK 使用；授权提交请求 ApplyGrantPlanReq 的 expectedGrantVersion 与该信封成对登记（T-ACCESS-171，契约 §11.2/§11.4）；AuthCheckResp/BatchAuthCheckResp 保留双副本，另由 CheckFamilyWireShapeTest 检查包括子项在内的形状。共用 perm-common 的请求与分页信封无需再造 Java 副本。

资源关系页面消费已登记的 ResourceTreeNode、ResourceAssociationOwnerResp、ResourceAssociationDetailResp；候选分页沿现有 ResourceResp。T-FE-080 同步现有子权限拒绝原因 `ASSOCIATION_NOT_AVAILABLE`，未另建同构响应或未登记的字段副本。

已锁家族见下表。未进入本表的用户/组织/登录菜单树、嵌套授权预览、依赖诊断等前端模型仍由各自行为测试或人工契约核对覆盖，不宣称全仓镜像均受字段对账保护；新增镜像时优先登记本检查。HTTP 路径及请求/响应类型由 HttpApiPathSnapshotTest 管理。

| DTO | 字段集合 |
|---|---|
| `RolePermissionItemResp` | canGrant, childCount, codeType, conditionCode, createdAt, dependOn, grantSource, id, inlineCondition, operationCode, operationPermissionId, resourceCode, resourceName, resourceTypeCode, scopeMode |
| `RolePermissionItemsResp` | grantVersion, items |
| `ApplyGrantPlanReq` | domainCode, expectedGrantVersion, plan, roleExternalId, roleTypeCode |
| `PreviewGrantPlanReq` | effectiveResourceTypeCode, includeEffective, includeImpact, maxItems, request |
| `GrantPlanPreviewRequest` | domainCode, plan, roleExternalId, roleTypeCode |
| `GrantPlanPreviewResp` | added, addedTotal, advisory, driftDetected, effective, effectiveTotal, effectiveTruncated, removed, removedTotal, retained, retainedTotal, totalCount, truncated, viewedAt |
| `EffectiveElement` | operationCode, scopeAll, sources, target |
| `EffectiveSource` | canGrant, childCount, conditionRef, createdAt, grantSource, inheritedFrom, seed, viaOperationCode |
| `OperationImplicationReq` | impliedOperationCode, parentOperationCode, resourceTypeCode |
| `OperationImplicationResp` | createdAt, id, impliedOperationCode, impliedOperationId, parentOperationCode, parentOperationId, resourceTypeCode |
| `TypeDefinitionResp` | associationMode, associationParentTypeCodes, createdAt, description, extra, grantOriginRoleId, id, isSystem, managedMode, name, ownerRoleExternalId, ownerRoleTypeCode, sortOrder, subPermChildTypeCodes, syncSourceService, tenantId, typeCode, typeKey, typeValue |
| `RoleResp` | createdAt, externalId, extra, id, name, parentId, roleTypeCode, roleTypeName, sortOrder, status, tenantId, updatedAt |
| `ResourceResp` | code, codeType, createdAt, extra, id, name, parentId, path, resourceTypeCode, resourceTypeName, status, tenantId, updatedAt |
| `ResourceTreeNode` | associationMode, associationOwner, children, code, codeType, id, name, parentId, path, resourceTypeCode, status |
| `ResourceAssociationOwnerResp` | code, codeType, name, resourceTypeCode, status |
| `ResourceAssociationDetailResp` | associationMode, associationOwner, exclusiveResourceCount, referencedTypeCodes, referencingResourceCount, sourceService |
| `OperationPermissionResp` | code, createdAt, id, impliedOperationIds, name, resourceTypeCode, resourceTypeName, tenantId, updatedAt |
| `ConditionResp` | code, createdAt, description, enabled, expression, gatewayEvaluable, id, name, tenantId, updatedAt |
| `ConflictRuleResp` | conflictType, createdAt, description, firstAbstractRoleId, firstOperationPermissionId, id, resourceTypeValue, secondAbstractRoleId, secondOperationPermissionId, tenantId, updatedAt |
| `BizDomainResp` | classificationDeclared, code, createdAt, description, global, id, name, resourceTypeCodes, tenantId |
| `BizDomainCreateReq` | classificationDeclared, code, description, global, name, resourceTypeCodes |
| `BizDomainUpdateReq` | classificationDeclared, description, domainCode, name, resourceTypeCodes |
| `ServiceConfigResp` | basePath, createdAt, description, extra, id, name, serviceCode, status, tenantId, updatedAt |
| `TypeCreateReq` | associationMode, associationParentTypeCodes, description, extra, managedMode, name, ownerRoleExternalId, ownerRoleTypeCode, sortOrder, subPermChildTypeCodes, syncSourceService, typeCode, typeKey |
| `TypeUpdateReq` | associationMode, associationParentTypeCodes, description, descriptionClear, extra, extraClear, managedMode, name, ownerRoleExternalId, ownerRoleTypeCode, sortOrder, subPermChildTypeCodes, syncSourceService, typeId |
| `RoleCreateReq` | externalId, extra, name, parentId, roleTypeCode, sortOrder |
| `RoleUpdateReq` | extra, extraClear, name, roleId, sortOrder, status |
| `ResourceCreateReq` | code, codeType, extra, name, parentCodeType, parentDomainCode, parentId, parentResourceCode, parentResourceTypeCode, path, resourceTypeCode, status |
| `ResourceUpdateReq` | code, codeType, extra, extraClear, name, path, resourceTypeCode, status |
| `ConditionCreateReq` | code, description, enabled, expression, name |
| `ConditionUpdateReq` | code, description, descriptionClear, enabled, expression, name |
| `ConditionCheckReq` | expression |
| `ConditionCheckResp` | gatewayEvaluable, normalizedExpression, reason, valid |
| `AuthCheckResp` | allowed, conditionEvaluated, matchedPermissionIds, matchedRoleIds, reason |
| `BatchAuthCheckResp` | items |
| `AuthorizeReq` | clientId, codeChallenge, codeChallengeMethod, redirectUri, responseType, scope, state |
| `AuthorizationPreviewResp` | clientId, clientName, redirectUri, scopes, state |
| `ServiceCredentialResp` | createdAt, credentialId, expiresAt, id, rotatedAt, serviceCode, status |
| `ServiceCredentialCreateResp` | credentialId, expiresAt, id, secret, serviceCode, status |
| `ServiceCredentialCreateReq` | expiresAt, serviceCode |
| `ServiceCredentialUpdateReq` | expiresAt, id, status |
| `SyncStatusResp` | entityKind, lastFullGeneration, lastFullStatus, maxGeneration, scopeKey, sourceService, trackedItems, updatedAt |
| `SyncStatusListReq` | pageNum, pageSize, sourceService |
| `PlatformAccountResp` | createdAt, forceResetPwd, id, name, status, updatedAt, username |
| `PlatformBrowserLoginResp` | sessionId, account, expiresIn |
| `BrowserLoginResp` | sessionId, expiresIn, userId, username, tenantId, forceResetPwd |
| `TenantResp` | accessState, adminUserId, code, createdAt, id, name, status, updatedAt |
| `PlatformAuditResp` | action, createdAt, id, ipAddress, operatorId, operatorName, outcome, requestId, summary, targetId, targetTenantId, targetType |
| `TenantAdminPasswordResp` | password, userStatus, username |
| `IssuedPasswordResp` | password |
| `TenantCreatedResp` | adminUsername, initialPassword, tenant |
| `PlatformAccountCreatedResp` | account, initialPassword |
| `BatchDeleteResp` | deleted, denied, notFound |
