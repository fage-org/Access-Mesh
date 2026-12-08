[CmdletBinding()]
param(
    [Parameter(Mandatory)][uri]$BaseUrl,
    [switch]$AllowInsecure,
    [ValidatePattern('^[A-Z][A-Z0-9_]*$')][string]$FieldType='DEMO_REPORT_FIELD',
    [ValidatePattern('^[A-Z][A-Z0-9_]*$')][string]$ScopeType='DEMO_DATA_SCOPE',
    [string]$ReportCode='sales-report'
)
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
if ($BaseUrl.Scheme -ne 'https' -and -not ($AllowInsecure -and $BaseUrl.Scheme -eq 'http')) {
    throw 'Use HTTPS, or explicitly select -AllowInsecure for an isolated trusted network.'
}
foreach ($key in @('ADMIN_TOKEN','EXAMPLE_CREDENTIAL_ID','EXAMPLE_CREDENTIAL_SECRET')) {
    if ([string]::IsNullOrWhiteSpace([Environment]::GetEnvironmentVariable($key))) { throw "Missing environment variable $key" }
}
$reserved=@('DEMO_REPORT','DEMO_POLICY','DEMO_DATASET','DEMO_TASK','EXAMPLE')
if ($FieldType -eq $ScopeType -or $FieldType -in $reserved -or $ScopeType -in $reserved) { throw 'Field and scope types must have separate purposes.' }
$adminHeaders=@{Authorization="Bearer $env:ADMIN_TOKEN"}
$serviceHeaders=@{'X-Credential-Id'=$env:EXAMPLE_CREDENTIAL_ID;'X-Credential-Secret'=$env:EXAMPLE_CREDENTIAL_SECRET}
$root=Split-Path -Parent $PSScriptRoot
$manifest=Get-Content -LiteralPath (Join-Path $root 'example-service/examples/permission-demo-interfaces.json') -Raw | ConvertFrom-Json -AsHashtable

function Invoke-DemoApi([string]$Path,$Body,$Headers=$adminHeaders,[int[]]$AllowedCodes=@(200)) {
    $admissionDeadline=[DateTime]::UtcNow.AddSeconds(30)
    try {
        do {
            $response=Invoke-RestMethod ($BaseUrl.AbsoluteUri.TrimEnd('/')+$Path) -Method Post -ContentType 'application/json; charset=utf-8' `
                -Headers $Headers -Body ($Body | ConvertTo-Json -Depth 30 -Compress) -SkipHttpErrorCheck -StatusCodeVariable status -TimeoutSec 30
            $retry=$Path.StartsWith('/api/example/') -and ($status -eq 403 -or ($status -eq 200 -and $response.code -eq 30004)) -and [DateTime]::UtcNow -lt $admissionDeadline
            if ($retry) { Start-Sleep -Milliseconds 250 }
        } while ($retry)
    } catch { throw "Request failed: $Path ($($_.Exception.GetType().Name))" }
    if ($status -ne 200 -or $response.code -notin $AllowedCodes) { throw "Request rejected: $Path HTTP=$status code=$($response.code)" }
    return $response
}

# Check the administrator's tenant view before allowing this credential to send a FULL declaration.
$service=@((Invoke-DemoApi '/api/access/service-config/list' @{}).data.items | Where-Object {$_.serviceCode -ceq 'example-service'})
if ($service.Count -ne 1 -or $service[0].status -ne 1) { throw 'Register and enable example-service before initializing the demonstration.' }
$tenantCredentials=@((Invoke-DemoApi '/api/access/service-credential/list' @{serviceCode='example-service'}).data.items)
$credential=@($tenantCredentials|Where-Object {$_.credentialId -ceq $env:EXAMPLE_CREDENTIAL_ID -and $_.serviceCode -ceq 'example-service' -and $_.status -eq 1})
if ($credential.Count -ne 1) { throw 'The provided service credential is not enabled for example-service in the administrator tenant.' }

# FULL preflight: keep the identities of supported existing routes and reject unknown or altered routes.
$current=(Invoke-DemoApi '/api/access/service-config/apis' @{serviceCode='example-service'}).data.items
foreach ($mapping in $current) {
    $api=@($manifest.groups[0].apis | Where-Object { ('/api/example'+$_.path) -ceq $mapping.pathPattern -and $_.httpMethod -ceq $mapping.httpMethod })
    if ($api.Count -ne 1 -or $mapping.maintainSource -ne 'SERVICE_SYNC' -or -not $mapping.enabled -or $mapping.matchOrder -ne 0) {
        throw 'Existing routes require an explicit complete manifest; no FULL request has been sent.'
    }
    if ($null -eq $mapping.requiredPermission -or
        $api[0].requiredPermission.resourceTypeCode -cne $mapping.requiredPermission.resourceTypeCode -or
        $api[0].requiredPermission.operationCode -cne $mapping.requiredPermission.operationCode) {
        throw 'Existing route permission differs from the demonstration contract.'
    }
    $api[0].resourceCode=$mapping.resourceCode
}

function Ensure-DemoType([string]$Code,[bool]$Sync,[string]$AssociationMode = 'NONE') {
    $page=1; $found=@()
    do {
        $result=(Invoke-DemoApi '/api/access/type-definition/list' @{typeKey='resource_type';keyword=$Code;pageNum=$page;pageSize=200}).data
        $found+=@($result.items | Where-Object {$_.typeCode -ceq $Code}); $page++
    } while ($result.hasNext)
    if ($found.Count -gt 1) { throw "Ambiguous type $Code" }
    if ($found.Count -eq 0) {
        $req=@{
            typeKey='resource_type'
            typeCode=$Code
            name=$Code
            managedMode=$(if ($Sync) {'SYNC'} else {'MANAGED'})
            associationMode=$AssociationMode
        }
        if ($Sync) { $req.syncSourceService='example-service' }
        if ($AssociationMode -ne 'NONE') { $req.associationParentTypeCodes=@('DEMO_REPORT') }
        $null=Invoke-DemoApi '/api/access/type-definition/create' $req
    } else {
        $mode=if ([string]::IsNullOrWhiteSpace($found[0].managedMode)) {'MANAGED'} else {$found[0].managedMode}
        $source=if ($null -ne $found[0].syncSourceService) {$found[0].syncSourceService} else {''}
        if (($Sync -and ($mode -ne 'SYNC' -or $source -cne 'example-service')) -or (-not $Sync -and $mode -ne 'MANAGED')) {
            throw "Existing type $Code has incompatible ownership."
        }
        $association=if ([string]::IsNullOrWhiteSpace($found[0].associationMode)) {'NONE'} else {$found[0].associationMode}
        $parents=@(if ($null -ne $found[0].associationParentTypeCodes) { $found[0].associationParentTypeCodes })
        if ($association -cne $AssociationMode -or ($AssociationMode -ne 'NONE' -and ($parents.Count -ne 1 -or $parents[0] -cne 'DEMO_REPORT'))) {
            throw "Existing type $Code has incompatible association declaration; use a new type or an empty demonstration environment."
        }
    }
}
function Ensure-DemoOperation([string]$Type,[string]$Code) {
    $ops=@((Invoke-DemoApi '/api/access/operation-permission/list' @{resourceTypeCode=$Type}).data.items)
    $existing=@($ops|Where-Object {$_.code -ceq $Code})
    if ($existing.Count -gt 0) {
        # CRUD 以外的演示操作须保持零覆盖（以该操作为覆盖方的蕴含边即视为异常继承）
        if ($Code -notin @('CREATE','VIEW','UPDATE','DELETE')) {
            $edges=@((Invoke-DemoApi '/api/access/operation-permission/implication/list' @{resourceTypeCode=$Type}).data.items)
            if (@($edges|Where-Object {$_.parentOperationCode -ceq $Code}).Count -gt 0) { throw "Unexpected inherited permission: $Type/$Code" }
        }
        return
    }
    $null=Invoke-DemoApi '/api/access/operation-permission/create' @{resourceTypeCode=$Type;code=$Code;name=$Code}
}

Ensure-DemoType 'EXAMPLE' $false
foreach ($op in @('EXPORT','SUB_VIEW')) { Ensure-DemoOperation 'EXAMPLE' $op }
Ensure-DemoType 'DEMO_REPORT' $true
Ensure-DemoType $FieldType $true 'EXCLUSIVE'
Ensure-DemoType $ScopeType $false 'SHARED'
foreach ($type in @('DEMO_REPORT',$FieldType,$ScopeType)) {
    foreach ($op in @('DATA_READ','DATA_EDIT')) { Ensure-DemoOperation $type $op }
}
Ensure-DemoOperation 'DEMO_REPORT' 'EXPORT'
foreach ($type in @('DEMO_POLICY','DEMO_DATASET','DEMO_TASK')) { Ensure-DemoType $type $false }
Ensure-DemoOperation 'DEMO_POLICY' 'MANAGE'
Ensure-DemoOperation 'DEMO_DATASET' 'MANAGE'
foreach ($op in @('ENABLE','TRIGGER')) { Ensure-DemoOperation 'DEMO_TASK' $op }

$types=@('DEMO_REPORT',$FieldType,$ScopeType,'DEMO_POLICY','DEMO_DATASET','DEMO_TASK')
$domain=(Invoke-DemoApi '/api/access/biz-domain/detail' @{domainCode='EXAMPLE_DEMO'}).data
if ($null -eq $domain) {
    $null=Invoke-DemoApi '/api/access/biz-domain/create' @{code='EXAMPLE_DEMO';name='权限演示';global=$false;classificationDeclared=$true;resourceTypeCodes=$types}
} else {
    $actualTypes=@(if ($null -ne $domain.resourceTypeCodes) { $domain.resourceTypeCodes })
    if ($actualTypes.Count -eq 0 -and -not $domain.classificationDeclared) {
        $null=Invoke-DemoApi '/api/access/biz-domain/update' @{domainCode='EXAMPLE_DEMO';classificationDeclared=$true;resourceTypeCodes=$types}
    } else {
        $matches=(($actualTypes|Sort-Object)-join ',') -ceq (($types|Sort-Object)-join ',')
        if (-not $matches) { throw "Existing EXAMPLE_DEMO classification differs; it has not been overwritten." }
    }
}
$null=Invoke-DemoApi '/api/access/service-config/sync-v2' $manifest $serviceHeaders

function Wait-DemoPublication([string]$Type,[string]$Code) {
    $until=[DateTime]::UtcNow.AddSeconds(90)
    do {
        $event=(Invoke-DemoApi '/api/example/demo-publication/get' @{resourceTypeCode=$Type;resourceCode=$Code;codeType='default'}).data
        if ($event.status -eq 'PUBLISHED') { return }
        if ($event.status -eq 'FAILED') { throw "Publication failed for $Type/$Code ($($event.reason)); correct configuration and use demo-publication/retry." }
        Start-Sleep -Milliseconds 250
    } while ([DateTime]::UtcNow -lt $until)
    throw "Publication deadline exceeded for $Type/$Code"
}
$null=Invoke-DemoApi '/api/example/demo-report/create' @{reportCode=$ReportCode;name='销售记录权限演示';datasetCode='sales-records';fieldResourceTypeCode=$FieldType;referencedTypeCodes=@($ScopeType)} $adminHeaders @(200,30103)
Wait-DemoPublication 'DEMO_REPORT' $ReportCode
$report=(Invoke-DemoApi '/api/example/demo-report/get' @{reportCode=$ReportCode}).data
if ($report.datasetCode -ne 'sales-records' -or $report.fieldResourceTypeCode -cne $FieldType -or @($report.referencedTypeCodes).Count -ne 1 -or $report.referencedTypeCodes[0] -cne $ScopeType) { throw 'Existing report identity differs from the requested configuration.' }
$fields=@((Invoke-DemoApi '/api/example/demo-field/list' @{reportCode=$ReportCode;pageNum=1;pageSize=200}).data.items)
$missing=@(@('recordCode','ownerUserId','teamCode','departmentCode','regionCode','saleDate','productName','amount','remark') | Where-Object {$_ -notin @($fields|ForEach-Object {$_.fieldKey})})
if ($missing.Count -gt 0) {
    $null=Invoke-DemoApi '/api/example/demo-field/register' @{reportCode=$ReportCode;expectedCatalogVersion=$report.catalogVersion;fieldKeys=$missing}
    $fields=@((Invoke-DemoApi '/api/example/demo-field/list' @{reportCode=$ReportCode;pageNum=1;pageSize=200}).data.items)
}
foreach ($field in $fields) { Wait-DemoPublication $field.resourceTypeCode $field.resourceCode }
$configuration=Get-Content -LiteralPath (Join-Path $root 'example-service/examples/permission-demo-policy.json') -Raw | ConvertFrom-Json -AsHashtable
foreach ($mode in @('read','edit')) {
    $configuration[$mode].rowResourceTypeCode=$ScopeType
    $configuration[$mode].fieldResourceTypeCode=$FieldType
}
$scopeNames=@{'self'='本人';'team-t1'='团队 T1';'department-d1'='部门 D1';'region-r1'='地区 R1'}
$scopeDefinitions=@($configuration.bindings | ForEach-Object {
    $_.resourceTypeCode=$ScopeType
    @{code=$_.resourceCode;name=$(if ($scopeNames.ContainsKey($_.resourceCode)) {$scopeNames[$_.resourceCode]} else {$_.resourceCode})}
})
foreach ($scope in $scopeDefinitions) {
    $resource=Invoke-DemoApi '/api/access/resource-entity/detail' @{resourceTypeCode=$ScopeType;code=$scope.code;codeType='default'} $adminHeaders @(200,20004)
    if ($resource.code -eq 20004) {
        $null=Invoke-DemoApi '/api/access/resource-entity/create' @{resourceTypeCode=$ScopeType;code=$scope.code;codeType='default';name=$scope.name;status=1}
    } elseif ($resource.data.status -ne 1) {
        throw "Shared resource $ScopeType/$($scope.code) is disabled; review it in IAM before continuing."
    }
}
$policy=Invoke-DemoApi '/api/example/demo-policy/get' @{datasetCode='sales-records'} $adminHeaders @(200,30102)
if ($policy.code -eq 30102) {
    $null=Invoke-DemoApi '/api/example/demo-policy/save' @{datasetCode='sales-records';expectedVersion=0;configuration=$configuration}
} else {
    $actual=[System.Text.Json.Nodes.JsonNode]::Parse(($policy.data.configuration|ConvertTo-Json -Depth 30 -Compress))
    $desired=[System.Text.Json.Nodes.JsonNode]::Parse(($configuration|ConvertTo-Json -Depth 30 -Compress))
    if (-not [System.Text.Json.Nodes.JsonNode]::DeepEquals($actual,$desired)) {
        throw 'Existing policy differs; it has not been overwritten. Review it and use demo-policy/save with its current version.'
    }
}
Write-Output "Example metadata and policy ready: report=$ReportCode; fieldType=$FieldType; scopeType=$ScopeType. No business records or reader grants were created."
