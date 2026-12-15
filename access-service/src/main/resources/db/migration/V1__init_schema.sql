-- =============================================================================
-- access-service 最终 DDL（Flyway V1 基线 = 唯一权威 DDL 编辑源，target: access_db.public）
-- =============================================================================
-- 本文件是 access-service 数据库结构的唯一权威定义（access-service-architecture §5.1）。
-- docs/design/schema/access-service.sql 自 T-ACCESS-163 起仅为指向本文件的索引，不再承载 DDL。
-- 取代：admin-service.sql、permission-center.sql、seed-admin-operations.sql、seed-perm-operations.sql
--       （四份旧文件已随 T-ACCESS-012 归档至 docs/archive/2026-08-22/schema/，不再作为实现依据）
--
-- 表覆盖以 AccessServiceSchemaPostgresTest 为准；资源归属/整类引用由 resource_association 承载。
--
-- 剥离说明（阶段一）：
--   sys_sync_task 已移除（T-ACCESS-005）；租户三张旧审计表已移除（T-ACCESS-164）；
--   dict/notice/file/job/TaskLease 与零业务消费的 system_config 已移除（T-ACCESS-165 / 阶段一评审）。
--
-- 软删约定（与旧库一致）：
--   delete_flag BIGINT：0 = 未删除，删除时填本行 id（确保唯一约束不冲突）
--   deleted_at TIMESTAMPTZ：纯审计字段，记录删除时间，不参与索引条件
--   租户业务唯一索引和业务查询使用 WHERE delete_flag = 0；sys_tenant.code 全局唯一且不复用
--   例外：platform_audit_log 不做软删除
--
-- 本地投影所有权（access-service-architecture §4.2）：
--   abstract_user / abstract_role / user_role 增加可空列 owner_service_code：
--     'access-service' → 管理事实派生的本地投影，禁止权限管理 API 直接修改
--     NULL            → 非本地管理投影（人工维护 / 外部同步，外部同步所有权以 sync_metadata 为准）
--   resource_entity 复用既有 owner_service_code/maintain_source 字段，不复制到其他表
--
-- 种子数据（各组计数以 AccessServiceSchemaPostgresTest 断言为准，注释不复制数字——project-rules §文档治理去计数化）：
--   type_definition / operation_permission：由本文件末尾
--     initialize_tenant_baseline(p_tenant_id) 在租户开通事务中显式初始化；执行 DDL 不种租户。
--   sys_oauth2_client：不预置客户端，各租户经管理入口自行注册。
--   oauth2_authorization / oauth2_authorization_consent：协议层运行期写入，执行 DDL 不写入任何行。
--   type_definition：user_type/role_type/resource_type 三组；type_value 为权威数值，按
--     T-ACCESS-016 §13 定稿重编（T-ACCESS-018 落地）；代码不硬编码数值，运行时经
--     TypeResolutionService 动态解析；退役值 16/17/18/19/20/21/22/24/25/26/28/30/31 不复用
--     （自动分配时跳过；退役值不出现在本表，清单登记于 ResourceTypeCode.RETIRED_TYPE_VALUES）
--   operation_permission：三组——①全部静态 resource_type 各预置 CRUD 四操作（CREATE/VIEW/UPDATE/
--     DELETE，CROSS JOIN 派生，DDL 直接种入的类型不会触发运行时生成必须在初始化阶段种入）；
--     ②非预置扩展操作（ORG 六码迁移自 ADMIN_ORG、USER:ENABLE、USER:RESET_PASSWORD；
--     ADMIN_ROLE:GRANT/REVOKE 零消费者删除不迁移）；③权限中心运行时必需
--     操作（代码实际校验的 MANAGE/ASSIGN/REVOKE/MANAGE_API_MAPPING/SYNC_INTERFACE/ACCESS，
--     缺失时权限引擎 fail-closed 全量拒绝；原 USER:MANAGE 已随 T-ACCESS-034 USER 轨细粒度化
--     退役——update/remove 门禁换绑 UPDATE/DELETE 通用码；DEPENDENCY:SYNC
--     已随 T-PERM-071 依赖 MANIFEST 独占写入退役删除）
--   operation_implication：写类操作 → 同类型 VIEW 的覆盖边随 operation_permission 种子一并种入
--     （T-ACCESS-172）
--
-- 执行：由 Flyway 在 access-service 启动时自动执行（T-ACCESS-163）——应用连接空库即一次建成
--   全部结构，版本与 checksum 记录于 flyway_schema_history，启动时校验 checksum。
--   改写规则（重构方案 §8.3）：首个正式版本发布前允许直接重写本文件；发布后严禁修改已发布
--   迁移文件，表结构变更改为新增 V<n> 脚本。重写本文件后 checksum 变化，已有库启动 fail-fast，
--   须按 access-service-rebuild-runbook 清库重建（不做旧库在线迁移，也不自动 baseline 收编）。
--   迁移只建结构与函数，不创建租户、管理员或 OAuth2 客户端。
--
-- type_value 终值分配表（T-ACCESS-016 定稿 2026-08-23，T-ACCESS-018 已落地重编；
-- 本注释是终态权威，INSERT 与本表一致，退役值不复用、后续新类型取大于现用最大值的未退役值顺延）：
--   user_type：USER=1 / SERVICE=2 / LOCAL_USER=3（原 ADMIN_USER 更名，值不变；
--     主体来源语义，不再兼任资源类型；subjectTypeCode 与保留业务键 subject 侧同步更名，无兼容别名。
--     保留业务键终态（T-ACCESS-016）：subject 侧 ADMIN_USER→LOCAL_USER；role 侧 ORG|POSITION 与
--     SYS_USER_ORG 不变；resource 侧取消类型级保留——USER/MENU 为公共基础类型，本地投影行改按
--     所有权保护（外部 sync UPSERT/DISABLE/DELETE 任一 mutation 分支前置 owner=access-service 即 20045，
--     新建撞 code 由 uk 兜底），
--     管理入口类型保留清单换值 {USER, ORG, MENU}）
--   role_type：ORG=1 / POSITION=2 / PERSONAL=3 / BASIC_ROLE=6（4 留空；5=原分组角色，
--     已退役不复用，T-ACCESS-170）
--     （role_type.ORG=1 与 resource_type.ORG=29 属不同 type_key，不冲突）
--   resource_type（终态）：MENU=1 / BUTTON=2 / API=3 / DATA=4 / ROLE=5 / USER=6 /
--     RESOURCE=7 / SERVICE=8 / DOMAIN=9 / TYPE_DEFINITION=10 / SYSTEM_CONFIG=11 /
--     OPERATION=12 / CONDITION=13 / CONFLICT_RULE=14 / DEPENDENCY=15 /
--     ADMIN_OAUTH2_CLIENT=23 / ADMIN_ORG_TREE_CONFIG=27 / ORG=29（新值，退役值 17 不复用）
--   收敛映射：ADMIN_USER(16)→USER(6)、ADMIN_ROLE(18)→ROLE(5)、ADMIN_MENU(19)→MENU(1)、
--     ADMIN_CONFIG(22)→SYSTEM_CONFIG(11)、ADMIN_ORG(17)→ORG(29)；ADMIN_SYNC_TASK(28) 删除；
--     退役段 16/17/18/19/20/21/22/24/25/26/28/30/31 不复用（30/31 为随 T-ACCESS-164 移除的租户审计日志查询门禁类型；
--     20/21/24/25/26 为随 T-ACCESS-165 移除的字典/通知公告/文件/定时任务管理类型）；
--     ADMIN_OAUTH2_CLIENT/ADMIN_ORG_TREE_CONFIG 无重复对象不改名
--   扩展操作归属（T-ACCESS-016 定稿；操作不再占位，T-ACCESS-172 去位掩码后同类型仅 code 唯一）：
--     ADMIN_USER:ENABLE→USER:ENABLE；
--     ADMIN_USER:RESET_PASSWORD→USER:RESET_PASSWORD；
--     ADMIN_ROLE:GRANT/REVOKE 删除不迁移（零生产消费者，职责由 ROLE:MANAGE 承担）；
--     ADMIN_ORG:CREATE_POSITION 等 6 码同名迁移 ORG；
--     ADMIN_ORG:VIEW 与 ADMIN_USER:VIEW 由 CRUD 预置 VIEW 覆盖（去重语义保持）
-- =============================================================================

-- -----------------------------------------------------------------------------
-- 1. sys_oauth2_client - OAuth2 客户端配置
-- -----------------------------------------------------------------------------
CREATE TABLE sys_oauth2_client (
    id                BIGSERIAL PRIMARY KEY,
    tenant_id         BIGINT NOT NULL,
    client_id         VARCHAR(128) NOT NULL,
    client_secret     VARCHAR(256),
    client_type       VARCHAR(16) NOT NULL DEFAULT 'CONFIDENTIAL',
    client_name       VARCHAR(128) NOT NULL,
    grant_types       VARCHAR(256) NOT NULL,
    redirect_uris     VARCHAR(1024),
    scopes            VARCHAR(512),
    audiences         VARCHAR(512),
    access_token_ttl  INT NOT NULL DEFAULT 7200,
    refresh_token_ttl INT NOT NULL DEFAULT 604800,
    status            SMALLINT NOT NULL DEFAULT 1,
    created_by        BIGINT,
    updated_by        BIGINT,
    deleted_by        BIGINT,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at        TIMESTAMPTZ,
    delete_flag       BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT ck_oauth2_client_type_secret CHECK (
        (client_type = 'PUBLIC' AND client_secret IS NULL)
        OR (client_type = 'CONFIDENTIAL' AND client_secret IS NOT NULL)
    )
);

CREATE UNIQUE INDEX uk_oauth2_client_id ON sys_oauth2_client (tenant_id, client_id) WHERE delete_flag = 0;

COMMENT ON TABLE sys_oauth2_client IS 'OAuth2 客户端配置';
COMMENT ON COLUMN sys_oauth2_client.client_id IS '客户端标识，租户内唯一（T-ACCESS-097：跨租户可同名，认证链按凭据记录租户解析）';
COMMENT ON COLUMN sys_oauth2_client.client_secret IS '机密客户端 BCrypt 密钥；公开客户端为 NULL';
COMMENT ON COLUMN sys_oauth2_client.client_type IS 'CONFIDENTIAL（缺省）/PUBLIC；类型创建后不可切换，PUBLIC 必须使用 S256 PKCE';
COMMENT ON COLUMN sys_oauth2_client.grant_types IS '允许的授权模式（逗号分隔）：authorization_code,client_credentials,refresh_token；password 模式已淘汰，管理入口拒绝写入';
COMMENT ON COLUMN sys_oauth2_client.redirect_uris IS '允许的回调地址（逗号分隔）';
COMMENT ON COLUMN sys_oauth2_client.scopes IS '允许的权限范围（逗号分隔）';
COMMENT ON COLUMN sys_oauth2_client.audiences IS '允许的令牌受众/目标资源服务器标识（逗号分隔，T-ACCESS-013）；配置后签发的访问令牌写入 aud claim，业务开放路径按 audience 强制校验';
COMMENT ON COLUMN sys_oauth2_client.access_token_ttl IS 'Access Token 有效期（秒），默认 7200（2小时）';
COMMENT ON COLUMN sys_oauth2_client.refresh_token_ttl IS 'Refresh Token 有效期（秒），首次授权链绝对期限，默认 604800（7天）';
COMMENT ON COLUMN sys_oauth2_client.status IS '状态：0=停用，1=启用';
COMMENT ON COLUMN sys_oauth2_client.delete_flag IS '逻辑删除：0=未删除，删除时填本行id';

-- 预置客户端数据
-- OAuth2 客户端由各租户自行注册，不随建表或开通预置。

-- -----------------------------------------------------------------------------
-- 35. oauth2_authorization - 标准 OAuth2/OIDC 协议层的授权记录（T-ACCESS-183）
-- -----------------------------------------------------------------------------
-- 框架读写的列名与列集由 Spring Authorization Server 的 JdbcOAuth2AuthorizationService 约定，不得自行增删改名。
-- 框架脚本里的 blob 列在 PostgreSQL 一律建为 TEXT：该实现按数据库元数据里的列类型绑定参数，
-- 列是 TEXT 时按字符串写入、按 UTF-8 字节读回；建成 BYTEA 时读回的是转义后的十六进制文本，无法解析。
-- 授权码、访问令牌、ID 令牌与刷新令牌各占一组「值 / 签发时间 / 过期时间 / 元数据」列；设备码两组列
-- 本服务不使用，仅为保持框架约定的列形态而保留。attributes 等元数据列是框架序列化的 JSON 文本。
-- created_at 是本服务追加的列（框架按列名读写，不读也不写它）：等待用户同意的授权记录只有 state、
-- 没有任何带过期时间的令牌，清理任务靠这一列判断它已存在多久。
-- 租户隔离不依赖本表的租户列：授权记录以 registered_client_id 指向 sys_oauth2_client.id，客户端行归属租户，
-- 跨租户的授权码/令牌在客户端绑定校验处被拒。不建物理外键，客户端删除后的残留记录由过期清理回收。
CREATE TABLE oauth2_authorization (
    id                               VARCHAR(100) PRIMARY KEY,
    registered_client_id             VARCHAR(100) NOT NULL,
    principal_name                   VARCHAR(200) NOT NULL,
    authorization_grant_type         VARCHAR(100) NOT NULL,
    authorized_scopes                VARCHAR(1000),
    attributes                       TEXT,
    created_at                       TIMESTAMPTZ NOT NULL DEFAULT now(),
    state                            VARCHAR(500),
    authorization_code_value         TEXT,
    authorization_code_issued_at     TIMESTAMPTZ,
    authorization_code_expires_at    TIMESTAMPTZ,
    authorization_code_metadata      TEXT,
    access_token_value               TEXT,
    access_token_issued_at           TIMESTAMPTZ,
    access_token_expires_at          TIMESTAMPTZ,
    access_token_metadata            TEXT,
    access_token_type                VARCHAR(100),
    access_token_scopes              VARCHAR(1000),
    oidc_id_token_value              TEXT,
    oidc_id_token_issued_at          TIMESTAMPTZ,
    oidc_id_token_expires_at         TIMESTAMPTZ,
    oidc_id_token_metadata           TEXT,
    refresh_token_value              TEXT,
    refresh_token_issued_at          TIMESTAMPTZ,
    refresh_token_expires_at         TIMESTAMPTZ,
    refresh_token_metadata           TEXT,
    user_code_value                  TEXT,
    user_code_issued_at              TIMESTAMPTZ,
    user_code_expires_at             TIMESTAMPTZ,
    user_code_metadata               TEXT,
    device_code_value                TEXT,
    device_code_issued_at            TIMESTAMPTZ,
    device_code_expires_at           TIMESTAMPTZ,
    device_code_metadata             TEXT
);

COMMENT ON TABLE oauth2_authorization IS 'OAuth2/OIDC 授权记录：授权码、访问令牌、ID 令牌与刷新令牌的签发状态（Spring Authorization Server 存储）';
COMMENT ON COLUMN oauth2_authorization.id IS '授权记录标识（框架生成的 UUID）';
COMMENT ON COLUMN oauth2_authorization.registered_client_id IS '所属客户端，取值 sys_oauth2_client.id；租户归属由客户端行决定，无物理外键';
COMMENT ON COLUMN oauth2_authorization.principal_name IS '主体名：用户授权为用户 ID，client_credentials 为 client_id';
COMMENT ON COLUMN oauth2_authorization.authorization_grant_type IS '授权类型：authorization_code / client_credentials / refresh_token';
COMMENT ON COLUMN oauth2_authorization.attributes IS '框架序列化的授权属性 JSON（含委托主体与授权请求）';
COMMENT ON COLUMN oauth2_authorization.created_at IS '记录创建时间（本服务过期清理任务用，框架不读写）';
COMMENT ON COLUMN oauth2_authorization.access_token_value IS '访问令牌值（JWT 原文）';
COMMENT ON COLUMN oauth2_authorization.refresh_token_value IS '刷新令牌值（不透明随机值，轮换后旧值作废）';

-- 令牌/授权码按值定位是令牌端点、撤销与自省端点的查找路径；框架不带这些索引。
-- 按「令牌类型未知」查找时是对以下全部列的 OR 查询，每一列都要有索引才能走位图 OR，否则整表扫描。
-- 部分索引只收非空值：未签发的令牌类型不占索引空间。
-- 存 JWT 的两列用 hash 索引：B-tree 索引项有约 2700 字节的上限，范围与受众登记得多的客户端用 4096 位密钥签名时
-- 访问令牌会超过它，签发随即失败；这两列只做等值查找，hash 索引足够。其余列的值很短，保持 B-tree。
CREATE INDEX idx_oauth2_authorization_state ON oauth2_authorization (state) WHERE state IS NOT NULL;
CREATE INDEX idx_oauth2_authorization_code ON oauth2_authorization (authorization_code_value) WHERE authorization_code_value IS NOT NULL;
CREATE INDEX idx_oauth2_authorization_access_token ON oauth2_authorization USING hash (access_token_value) WHERE access_token_value IS NOT NULL;
CREATE INDEX idx_oauth2_authorization_id_token ON oauth2_authorization USING hash (oidc_id_token_value) WHERE oidc_id_token_value IS NOT NULL;
CREATE INDEX idx_oauth2_authorization_refresh_token ON oauth2_authorization (refresh_token_value) WHERE refresh_token_value IS NOT NULL;
CREATE INDEX idx_oauth2_authorization_user_code ON oauth2_authorization (user_code_value) WHERE user_code_value IS NOT NULL;
CREATE INDEX idx_oauth2_authorization_device_code ON oauth2_authorization (device_code_value) WHERE device_code_value IS NOT NULL;

-- -----------------------------------------------------------------------------
-- 36. oauth2_authorization_consent - 用户对客户端的授权同意记录（T-ACCESS-183）
-- -----------------------------------------------------------------------------
-- 列集由 JdbcOAuth2AuthorizationConsentService 约定。同意范围以「客户端 + 主体」为单位保存，
-- 之后同一组合的授权请求若不超出已同意的范围则不再询问。无物理外键。
CREATE TABLE oauth2_authorization_consent (
    registered_client_id  VARCHAR(100) NOT NULL,
    principal_name        VARCHAR(200) NOT NULL,
    authorities           VARCHAR(1000) NOT NULL,
    PRIMARY KEY (registered_client_id, principal_name)
);

COMMENT ON TABLE oauth2_authorization_consent IS '用户对客户端已同意的授权范围（Spring Authorization Server 存储）';
COMMENT ON COLUMN oauth2_authorization_consent.registered_client_id IS '所属客户端，取值 sys_oauth2_client.id；租户归属由客户端行决定，无物理外键';
COMMENT ON COLUMN oauth2_authorization_consent.principal_name IS '主体名（用户 ID）';
COMMENT ON COLUMN oauth2_authorization_consent.authorities IS '已同意的权限范围，逗号分隔';

-- -----------------------------------------------------------------------------
-- 3. sys_user - 用户表（管理面事实源，投影到权限面 abstract_user）
-- -----------------------------------------------------------------------------
CREATE TABLE sys_user (
    id              BIGINT PRIMARY KEY,
    tenant_id       BIGINT NOT NULL,
    username        VARCHAR(64) NOT NULL,
    password        VARCHAR(256) NOT NULL,
    name            VARCHAR(128) NOT NULL,
    phone           VARCHAR(32),
    email           VARCHAR(128),
    avatar          VARCHAR(512),
    gender          SMALLINT NOT NULL DEFAULT 0,
    status          SMALLINT NOT NULL DEFAULT 1,
    user_type       INT NOT NULL DEFAULT 1,
    force_reset_pwd BOOLEAN NOT NULL DEFAULT true,
    credential_version BIGINT NOT NULL DEFAULT 1 CHECK (credential_version > 0),
    created_by      BIGINT,
    updated_by      BIGINT,
    deleted_by      BIGINT,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at      TIMESTAMPTZ,
    delete_flag     BIGINT NOT NULL DEFAULT 0
);

CREATE UNIQUE INDEX uk_user_username ON sys_user (tenant_id, username) WHERE delete_flag = 0;
CREATE UNIQUE INDEX uk_user_phone ON sys_user (tenant_id, phone) WHERE delete_flag = 0 AND phone IS NOT NULL;

COMMENT ON TABLE sys_user IS '用户表，access-service 管理面事实源；默认组织树是用户目录/身份池，负责用户生命周期。id = abstract_user.id 同值（主体 ID，T-ORG-001 已落地）：列 BIGINT 显式赋值（无自增），本地用户创建先 nextval(pg_get_serial_sequence(abstract_user.id)) 预取主体 ID N，再显式插 abstract_user(id=N, external_id=N) 与本表(id=N)；外部主体仅插 abstract_user（自增取号），两向创建顺序均不碰撞（architecture §12.2）';
COMMENT ON COLUMN sys_user.username IS '登录账号，租户内唯一';
COMMENT ON COLUMN sys_user.password IS '密码（BCrypt 加密，前端 SHA256 摘要传输）';
COMMENT ON COLUMN sys_user.gender IS '性别：0=未知，1=男，2=女';
COMMENT ON COLUMN sys_user.status IS '状态：0=停用，1=启用';
COMMENT ON COLUMN sys_user.user_type IS '用户类型（对应 type_definition user_type 的 type_value），默认 1=人员（USER）；本地登录用户为 3=LOCAL_USER（主体 ID 与 abstract_user 同源，T-ORG-001）';
COMMENT ON COLUMN sys_user.force_reset_pwd IS '是否需要强制修改密码（首次登录/管理员重置后）';
COMMENT ON COLUMN sys_user.credential_version IS '凭据代次；自助改密与管理员重置密码时递增，原生会话标记必须等于当前值';
COMMENT ON COLUMN sys_user.delete_flag IS '逻辑删除：0=未删除，删除时填本行id';

-- -----------------------------------------------------------------------------
-- 4. sys_org - 统一组织表（部门/岗位/团队同表，org_type 强约束两值：1=组织 2=岗位）
-- -----------------------------------------------------------------------------
CREATE TABLE sys_org (
    id           BIGSERIAL PRIMARY KEY,
    tenant_id    BIGINT NOT NULL,
    parent_id    BIGINT,
    org_type     SMALLINT NOT NULL CHECK (org_type IN (1, 2)),
    code         VARCHAR(64) NOT NULL,
    name         VARCHAR(128) NOT NULL,
    level        INT NOT NULL DEFAULT 1,
    sort_order   INT NOT NULL DEFAULT 0,
    leader_id    BIGINT,
    status       SMALLINT NOT NULL DEFAULT 1,
    created_by   BIGINT,
    updated_by   BIGINT,
    deleted_by   BIGINT,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at   TIMESTAMPTZ,
    delete_flag  BIGINT NOT NULL DEFAULT 0
);

CREATE UNIQUE INDEX uk_org_code ON sys_org (tenant_id, code) WHERE delete_flag = 0;
CREATE INDEX idx_org_parent ON sys_org (tenant_id, parent_id) WHERE delete_flag = 0;

COMMENT ON TABLE sys_org IS '统一组织表：部门/岗位/团队同表；默认组织树承担用户目录语义，非默认树只管理成员关系；组织/岗位同步为 ORG resource_entity（管理权限，T-ACCESS-018 收敛，原 ADMIN_ORG 并入）和 ORG/POSITION abstract_role（角色容器），均使用业务键定位，不存权限面内部 ID';
COMMENT ON COLUMN sys_org.parent_id IS '父节点ID，管理面创建与初始化以0表示根节点';
COMMENT ON COLUMN sys_org.org_type IS '组织类型：1=组织/部门，2=岗位（CHECK 强约束两值）';
COMMENT ON COLUMN sys_org.code IS '组织编码，租户内唯一';
COMMENT ON COLUMN sys_org.level IS '层级深度（根节点=1），最大 10 层';
COMMENT ON COLUMN sys_org.delete_flag IS '逻辑删除：0=未删除，删除时填本行id';

-- -----------------------------------------------------------------------------
-- 5. sys_org_tree_config - 组织树配置
-- -----------------------------------------------------------------------------
CREATE TABLE sys_org_tree_config (
    id           BIGSERIAL PRIMARY KEY,
    tenant_id    BIGINT NOT NULL,
    root_org_id  BIGINT NOT NULL,
    tree_name    VARCHAR(128) NOT NULL,
    tree_type    VARCHAR(32) NOT NULL DEFAULT 'ORG',
    is_default   BOOLEAN NOT NULL DEFAULT false,
    single_assoc BOOLEAN NOT NULL DEFAULT true,
    created_by   BIGINT,
    updated_by   BIGINT,
    deleted_by   BIGINT,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at   TIMESTAMPTZ,
    delete_flag  BIGINT NOT NULL DEFAULT 0
);

CREATE UNIQUE INDEX uk_tree_config_root ON sys_org_tree_config (tenant_id, root_org_id) WHERE delete_flag = 0;
CREATE UNIQUE INDEX uk_tree_config_default ON sys_org_tree_config (tenant_id) WHERE is_default = true AND delete_flag = 0;

COMMENT ON TABLE sys_org_tree_config IS '组织树配置：每棵树一条记录，绑定根节点';
COMMENT ON COLUMN sys_org_tree_config.root_org_id IS '配置的树根组织ID（sys_org.id）；管理面顶级组织parent_id=0，树根配置还须满足不重叠约束';
COMMENT ON COLUMN sys_org_tree_config.tree_type IS '树类型：ORG=组织树，POSITION=职位树';
COMMENT ON COLUMN sys_org_tree_config.is_default IS '是否默认组织树（每租户最多一棵）；默认树即用户目录/身份池，不只是展示默认值';
COMMENT ON COLUMN sys_org_tree_config.single_assoc IS '是否单关联（用户在该树下只能属于一个节点）。POSITION 树始终 false';
COMMENT ON COLUMN sys_org_tree_config.delete_flag IS '逻辑删除：0=未删除，删除时填本行id';

-- -----------------------------------------------------------------------------
-- 6. sys_user_org - 用户-组织关联（多对多）
-- -----------------------------------------------------------------------------
CREATE TABLE sys_user_org (
    id             BIGSERIAL PRIMARY KEY,
    tenant_id      BIGINT NOT NULL,
    user_id        BIGINT NOT NULL,
    org_id         BIGINT NOT NULL,
    tree_config_id BIGINT NOT NULL,
    is_primary     BOOLEAN NOT NULL DEFAULT false,
    created_by     BIGINT,
    updated_by     BIGINT,
    deleted_by     BIGINT,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at     TIMESTAMPTZ,
    delete_flag    BIGINT NOT NULL DEFAULT 0
);

CREATE UNIQUE INDEX uk_user_org ON sys_user_org (tenant_id, user_id, org_id) WHERE delete_flag = 0;
-- 默认树主组织唯一：非默认树禁止写入 is_primary = true，故 is_primary = true 的有效行全部位于默认树，
-- (tenant_id, user_id) 唯一即「每个用户在默认树内至多一个主归属」
CREATE UNIQUE INDEX uk_user_org_primary ON sys_user_org (tenant_id, user_id) WHERE is_primary = true AND delete_flag = 0;
CREATE INDEX idx_user_org_user ON sys_user_org (tenant_id, user_id) WHERE delete_flag = 0;
CREATE INDEX idx_user_org_org ON sys_user_org (tenant_id, org_id) WHERE delete_flag = 0;

COMMENT ON TABLE sys_user_org IS '用户-组织关联：多对多；默认树关系表示用户目录归属，非默认树关系表示业务组织成员关系；tree_config_id 为关系写入时 org_id 所属的组织树配置（sys_org_tree_config.id），single_assoc 与 is_primary 按该列在 (tenant_id, user_id, tree_config_id) 维度校验，不再展开默认树反查';
COMMENT ON COLUMN sys_user_org.tree_config_id IS '所属组织树配置ID（sys_org_tree_config.id，逻辑引用、无物理外键）';
COMMENT ON COLUMN sys_user_org.is_primary IS '是否主组织；仅默认组织树可写 true（非默认树禁止），首期表示用户在默认组织树下的主归属';
COMMENT ON COLUMN sys_user_org.delete_flag IS '逻辑删除：0=未删除，删除时填本行id';

-- -----------------------------------------------------------------------------
-- 7. sys_menu - 菜单表（UI 路由元数据 + 关联资源 link，v3.5 菜单零权限化）
-- -----------------------------------------------------------------------------
CREATE TABLE sys_menu (
    id               BIGSERIAL PRIMARY KEY,
    tenant_id        BIGINT NOT NULL,
    parent_id        BIGINT,
    display_name     VARCHAR(128) NOT NULL,
    path             VARCHAR(256),
    icon             VARCHAR(64),
    sort_order       INT NOT NULL DEFAULT 0,
    menu_type        VARCHAR(16) NOT NULL,   -- DIR/MENU/EXTERNAL/IFRAME/HIDDEN
    status           SMALLINT NOT NULL DEFAULT 1,  -- 0=DISABLED, 1=ENABLED
    resource_type    VARCHAR(64),            -- 关联业务资源类型（不参与鉴权决策）
    resource_code    VARCHAR(64),            -- 关联业务资源实例（不参与鉴权决策）
    source_service   VARCHAR(64),            -- 业务服务标识（链路追溯）
    created_by       BIGINT,
    updated_by       BIGINT,
    deleted_by       BIGINT,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at       TIMESTAMPTZ,
    delete_flag      BIGINT NOT NULL DEFAULT 0
);

CREATE UNIQUE INDEX uk_sys_menu_tenant_resource ON sys_menu (tenant_id, resource_type, resource_code) WHERE delete_flag = 0 AND resource_type IS NOT NULL;
CREATE UNIQUE INDEX uk_sys_menu_tenant_path ON sys_menu (tenant_id, path) WHERE delete_flag = 0 AND path IS NOT NULL;
CREATE INDEX idx_menu_parent ON sys_menu (tenant_id, parent_id) WHERE delete_flag = 0;

COMMENT ON TABLE sys_menu IS '菜单表：access-service 管理面事实源，仅承载 UI 路由元数据 + 关联资源 link（v3.5 菜单零权限化，不承载权限语义）';
COMMENT ON COLUMN sys_menu.menu_type IS '类型：DIR=目录，MENU=菜单，EXTERNAL=外链，IFRAME=嵌入，HIDDEN=隐藏路由（派生同 MENU，不进 menus[] 下发 hiddenRoutes[]）';
COMMENT ON COLUMN sys_menu.status IS '状态：0=DISABLED，1=ENABLED';
COMMENT ON COLUMN sys_menu.resource_type IS '关联业务资源类型（不参与鉴权决策，仅 link；v3.5 §4.1 派生公式用）';
COMMENT ON COLUMN sys_menu.resource_code IS '关联业务资源实例（不参与鉴权决策，仅 link）';
COMMENT ON COLUMN sys_menu.source_service IS '业务服务标识（链路追溯，替代原 service_code）';
COMMENT ON COLUMN sys_menu.delete_flag IS '逻辑删除：0=未删除，删除时填本行id';

-- 15. system_config 已随阶段一评审移除（全仓零业务消费；SYSTEM_CONFIG 门禁资源类型保留供 biz-domain 复用）。

-- -----------------------------------------------------------------------------
-- 17. type_definition - 类型定义表（预置 + 租户可扩展，is_system 区分）
--     本表种子为权威数值：user_type USER=1/SERVICE=2；role_type ORG=1/POSITION=2/
--     PERSONAL=3/BASIC_ROLE=6；resource_type MENU=1/BUTTON=2/API=3/DATA=4
--     （均与 RoleType/ResourceType 枚举一致），其余按声明顺序从 5 起分配。
-- -----------------------------------------------------------------------------
CREATE TABLE type_definition (
    id                   BIGSERIAL PRIMARY KEY,
    tenant_id            BIGINT NOT NULL,
    type_key             VARCHAR(64) NOT NULL,
    type_code            VARCHAR(64) NOT NULL,
    type_value           INT NOT NULL,
    name                 VARCHAR(128) NOT NULL,
    description          VARCHAR(512),
    is_system            BOOLEAN NOT NULL DEFAULT false,
    sort_order           INT DEFAULT 0,
    managed_mode         VARCHAR(16) NOT NULL DEFAULT 'MANAGED',
    sync_source_service  VARCHAR(128),
    association_mode     VARCHAR(16) NOT NULL DEFAULT 'NONE',
    grant_origin_role_id BIGINT,
    extra                JSONB DEFAULT '{}',
    created_by           BIGINT,
    updated_by           BIGINT,
    deleted_by           BIGINT,
    created_at           TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at           TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at           TIMESTAMPTZ,
    delete_flag          BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT ck_type_definition_managed_mode CHECK (managed_mode IN ('MANAGED', 'SYNC')),
    CONSTRAINT ck_type_definition_sync_source CHECK (
        (managed_mode = 'SYNC' AND sync_source_service IS NOT NULL)
        OR (managed_mode = 'MANAGED' AND sync_source_service IS NULL)
    ),
    CONSTRAINT ck_type_definition_association_mode CHECK (association_mode IN ('NONE', 'EXCLUSIVE', 'SHARED')),
    CONSTRAINT ck_type_definition_association_ownership CHECK (
        association_mode = 'NONE'
        OR (association_mode = 'EXCLUSIVE' AND managed_mode = 'SYNC')
        OR (association_mode = 'SHARED' AND managed_mode = 'MANAGED')
    ),
    CONSTRAINT ck_type_definition_resource_only_columns CHECK (
        type_key = 'resource_type'
        OR (managed_mode = 'MANAGED' AND sync_source_service IS NULL
            AND association_mode = 'NONE' AND grant_origin_role_id IS NULL)
    )
);

CREATE UNIQUE INDEX uk_type_definition_value ON type_definition (tenant_id, type_key, type_value) WHERE delete_flag = 0;
CREATE UNIQUE INDEX uk_type_definition_code ON type_definition (tenant_id, type_key, type_code) WHERE delete_flag = 0;
CREATE INDEX idx_type_definition_grant_origin_role ON type_definition (tenant_id, grant_origin_role_id)
    WHERE delete_flag = 0 AND grant_origin_role_id IS NOT NULL;

COMMENT ON TABLE type_definition IS '类型定义：type_code 是对外稳定编码，type_value 是内部存储和计算值。type_key 如 user_type/role_type/resource_type，is_system=true 为系统预置不可删改。强约束安全元数据（managed_mode/sync_source_service/association_mode/grant_origin_role_id）已结构化为正式表列（T-ACCESS-169），extra 仅保留纯展示或非安全扩展属性。创建 resource_type 时自动预置 CRUD 四个 operation_permission；删除 resource_type（非系统、类型下无有效资源行）时同事务级联软删该类型全部有效 operation_permission 与该类型下有效授权行，并清理 resource_type_relation 与 biz_domain_resource_type 关联行；删除 user_type/role_type（非系统、类型下存在有效 abstract_user/abstract_role 行）时整批拒绝（20056）';
COMMENT ON COLUMN type_definition.type_key IS '类型键，如 user_type、role_type、resource_type';
COMMENT ON COLUMN type_definition.type_code IS '对外稳定编码，如 USER、SERVICE、BASIC_ROLE、MENU、DATA';
COMMENT ON COLUMN type_definition.type_value IS '内部枚举值；同一 tenant_id + type_key 内全局唯一，只用于存储、索引和计算，不作为外部 API 契约';
COMMENT ON COLUMN type_definition.name IS '显示名称';
COMMENT ON COLUMN type_definition.description IS '描述';
COMMENT ON COLUMN type_definition.is_system IS '是否系统预置：true=预置不可删改，false=租户自定义可扩展';
COMMENT ON COLUMN type_definition.sort_order IS '排序';
COMMENT ON COLUMN type_definition.managed_mode IS '资源维护方模式（仅 resource_type 有效）：MANAGED=IAM 管理员维护（缺省），SYNC=外部/内部事实同步维护';
COMMENT ON COLUMN type_definition.sync_source_service IS '同步来源服务编码（managed_mode=SYNC 时必填，MANAGED 时必空）；内部事实链路类型由种子设为 access-service';
COMMENT ON COLUMN type_definition.association_mode IS '资源关联模式（仅自定义 resource_type 有效）：NONE=普通资源，EXCLUSIVE=专属资源（须 SYNC），SHARED=通用整类引用资源（须 MANAGED）';
COMMENT ON COLUMN type_definition.grant_origin_role_id IS '类型授权根所有者角色 ID（逻辑引用有效 BASIC_ROLE，仅自定义 resource_type 可选携带，缺省指向租户引导管理员角色）';
COMMENT ON COLUMN type_definition.extra IS '纯展示或非安全扩展配置(JSON)，如 {"max_depth": 5}；禁止再写入 managedMode/syncSourceService/associationMode/associationParentTypeCodes/grantOriginRole 安全键（T-ACCESS-169）';
COMMENT ON COLUMN type_definition.delete_flag IS '逻辑删除：0=未删除，删除时填本行id';

-- -----------------------------------------------------------------------------
-- 17b. resource_type_relation - 资源类型逻辑关系表（无物理外键，T-ACCESS-169）
--      替代原 type_definition.extra.associationParentTypeCodes 与 domain_config(SUB_PERM)，
--      取消 SUB_PERM 通配 *（ALLOW_ALL），不按业务域分叉。
-- -----------------------------------------------------------------------------
CREATE TABLE resource_type_relation (
    id             BIGSERIAL PRIMARY KEY,
    tenant_id      BIGINT NOT NULL,
    parent_type_id BIGINT NOT NULL,
    child_type_id  BIGINT NOT NULL,
    relation_kind  VARCHAR(32) NOT NULL,
    created_by     BIGINT,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_resource_type_relation_kind CHECK (relation_kind IN ('ASSOCIATION_PARENT', 'SUB_PERM_CHILD')),
    CONSTRAINT ck_resource_type_relation_not_self CHECK (parent_type_id <> child_type_id),
    CONSTRAINT uk_resource_type_relation UNIQUE (tenant_id, parent_type_id, child_type_id, relation_kind)
);

CREATE INDEX idx_resource_type_relation_parent ON resource_type_relation (tenant_id, parent_type_id, relation_kind);
CREATE INDEX idx_resource_type_relation_child ON resource_type_relation (tenant_id, child_type_id, relation_kind);

COMMENT ON TABLE resource_type_relation IS '资源类型逻辑关系表（零物理外键，以 type_definition.id 逻辑关联，RESOURCE_ENTITY 锁内校验同租户有效性）：ASSOCIATION_PARENT=专属/通用子类型允许归属或引用的主类型（运行时自动允许作为该主类型的授权子权限），SUB_PERM_CHILD=独立维护的普通子权限白名单（取消通配 *，不按业务域分叉）';
COMMENT ON COLUMN resource_type_relation.parent_type_id IS '父资源类型定义 ID（type_definition.id）';
COMMENT ON COLUMN resource_type_relation.child_type_id IS '子资源类型定义 ID（type_definition.id）';
COMMENT ON COLUMN resource_type_relation.relation_kind IS '关系种类：ASSOCIATION_PARENT=关联主子类型关系，SUB_PERM_CHILD=普通子权限白名单';

-- 预置类型种子（tenant 1；type_value 为权威数值，与文件头 type_value 终值分配表一致——
-- T-ACCESS-016 定稿收敛映射，T-ACCESS-018 重编：五组 ADMIN_* 管理类型并入既有公共类型、
-- ADMIN_SYNC_TASK 删除、user_type ADMIN_USER 更名 LOCAL_USER、ORG 取新值 29）
-- 基础种子统一见文件末尾 initialize_tenant_baseline(p_tenant_id)。

-- T-PERM-052 内部来源声明（2026-09-05 定案）：事实链路类型——资源行由用户/组织/菜单/角色管理
-- 经 LocalProjectionDomainService 同事务自动维护（SYNC + 来源=access-service），外部同步一律拒绝
-- （来源不匹配）、管理面资源 CRUD 一律 20055；收编原类型保留清单与行级 owner=access-service 防线。
-- T-PERM-051（2026-09-07）增 TYPE_DEFINITION：类型定义自身实例（code={typeKey}:{typeCode} 复合
-- 业务键）由 type-definition 写路径同事务投影维护 + bootstrap 自愈补种，人工不得构造（同款 20055）。
-- T-PERM-048（2026-09-11）增 CONDITION：管理页条件实例（code=条件 code，租户内唯一无需复合键）
-- 由条件写路径同事务投影维护 + bootstrap 自愈补种（T-ACCESS-175 起条件表只存公共条件模板；
-- 内联条件随授权行存储、不投影），人工不得构造（同款 20055）。
-- T-PERM-069（2026-09-18 定案「仅 API 收紧」，Q-008 定案）增 API：API 资源行唯一事实入口=
-- service-config/sync-v2 接口声明通道（契约 §19.8，SERVICE_SYNC 维护来源）+ bootstrap 固定图种子，
-- 两条通道均领域直写不经管理面门禁；管理面资源 CRUD 20055 enforcement——堵手工 MANUAL 行
-- 口径外通道（FULL diff 清理与服务删除级联只覆盖 SERVICE_SYNC，MANUAL 行成永久孤儿）。
-- SERVICE 维持 MANAGED：新 SERVICE 行唯一通道=管理面手工建行（按服务实例级授权目标行），
-- 收紧即零 writer 死局（配套事实链另议，见 docs/archive/2026-09-26/decision-registry-before.md（历史决定） 同日行）。
-- 基础种子统一见文件末尾 initialize_tenant_baseline(p_tenant_id)。

-- -----------------------------------------------------------------------------
-- 18. biz_domain - 业务域表（扁平列表，无启停，引用检查拒删）
-- -----------------------------------------------------------------------------
CREATE TABLE biz_domain (
    id                      BIGSERIAL PRIMARY KEY,
    tenant_id               BIGINT NOT NULL,
    code                    VARCHAR(64) NOT NULL,
    name                    VARCHAR(128) NOT NULL,
    global                  BOOLEAN NOT NULL DEFAULT false,
    classification_declared BOOLEAN NOT NULL DEFAULT false,
    description             VARCHAR(512),
    created_by              BIGINT,
    updated_by              BIGINT,
    deleted_by              BIGINT,
    created_at              TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at              TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at              TIMESTAMPTZ,
    delete_flag             BIGINT NOT NULL DEFAULT 0
);

CREATE UNIQUE INDEX uk_biz_domain ON biz_domain (tenant_id, code) WHERE delete_flag = 0;
CREATE UNIQUE INDEX uk_biz_domain_global ON biz_domain (tenant_id) WHERE global = TRUE AND delete_flag = 0;

COMMENT ON TABLE biz_domain IS '业务域，扁平列表，对权限对象分类，无启停，删除前检查引用。全局域(global=true)每个租户仅一个；其范围：classification_declared=true 时按 biz_domain_resource_type 显式声明集（无行=显式空集），false 时为未被其他域认领的资源类型动态补集（T-ACCESS-169）';
COMMENT ON COLUMN biz_domain.code IS '域编码';
COMMENT ON COLUMN biz_domain.name IS '域名称';
COMMENT ON COLUMN biz_domain.global IS '是否全局域：true=全局域（每租户仅一个，不可删除）';
COMMENT ON COLUMN biz_domain.classification_declared IS '是否已显式声明分类范围：全局域 true 且关联表无行=显式空集，false=未被其他域认领的资源类型动态补集';

-- -----------------------------------------------------------------------------
-- 18b. biz_domain_resource_type - 业务域与资源类型逻辑关联表（无物理外键，T-ACCESS-169）
--      替代原 domain_config(CLASSIFY) 自由 JSON；支持同一资源类型归属多域，
--      反查按 biz_domain.id ASC 确定性排序。
-- -----------------------------------------------------------------------------
CREATE TABLE biz_domain_resource_type (
    id               BIGSERIAL PRIMARY KEY,
    tenant_id        BIGINT NOT NULL,
    biz_domain_id    BIGINT NOT NULL,
    resource_type_id BIGINT NOT NULL,
    created_by       BIGINT,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uk_biz_domain_resource_type UNIQUE (tenant_id, biz_domain_id, resource_type_id)
);

CREATE INDEX idx_biz_domain_resource_type_type ON biz_domain_resource_type (tenant_id, resource_type_id);

COMMENT ON TABLE biz_domain_resource_type IS '业务域与资源类型多对多逻辑关联（零物理外键，以 type_definition.id 逻辑关联，替代原 domain_config CLASSIFY）';
COMMENT ON COLUMN biz_domain_resource_type.biz_domain_id IS '业务域 ID（biz_domain.id）';
COMMENT ON COLUMN biz_domain_resource_type.resource_type_id IS '资源类型定义 ID（type_definition.id）';

-- -----------------------------------------------------------------------------
-- 19. abstract_user - 抽象用户表
--     owner_service_code：'access-service'=本地投影（管理事实派生，禁止权限管理 API 直接修改），
--     NULL=人工维护/外部同步（外部同步所有权以 sync_metadata 为准）
-- -----------------------------------------------------------------------------
CREATE TABLE abstract_user (
    id                BIGSERIAL PRIMARY KEY,
    tenant_id         BIGINT NOT NULL,
    user_type         INT NOT NULL,
    external_id       VARCHAR(256) NOT NULL,
    name              VARCHAR(256),
    enabled           BOOLEAN NOT NULL DEFAULT true,
    extra             JSONB DEFAULT '{}',
    owner_service_code VARCHAR(128),
    created_by        BIGINT,
    updated_by        BIGINT,
    deleted_by        BIGINT,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at        TIMESTAMPTZ,
    delete_flag       BIGINT NOT NULL DEFAULT 0
);

CREATE UNIQUE INDEX uk_abstract_user ON abstract_user (tenant_id, user_type, external_id) WHERE delete_flag = 0;
CREATE INDEX idx_abstract_user_tenant ON abstract_user (tenant_id) WHERE delete_flag = 0;

COMMENT ON TABLE abstract_user IS '抽象用户，user_type 来自 type_definition。支持外部系统 API 同步（幂等）。LOCAL_USER（原 ADMIN_USER，T-ACCESS-016 更名）类型表示访问主体，不等同于被管理用户资源；具体同步方由调用方 serviceCode 标识；id 为唯一主体 ID 生成源（sys_user.id 同值，§12.2）。PERSONAL 个人角色类型在 type_definition 保留，但生命周期机制未实现，创建 abstract_user 时不自动创建（T-ACCESS-016 §14.1：bootstrap 固定图亦不含个人角色）';
COMMENT ON COLUMN abstract_user.user_type IS '用户类型枚举值：USER(1)外部人员/SERVICE(2)外部服务/LOCAL_USER(3，原 ADMIN_USER)本地访问主体，来自 type_definition';
COMMENT ON COLUMN abstract_user.external_id IS '外部业务系统唯一标识；本地投影使用 external_id = sys_user.id.toString()';
COMMENT ON COLUMN abstract_user.name IS '显示名';
COMMENT ON COLUMN abstract_user.enabled IS '是否启用：false 时鉴权不通过';
COMMENT ON COLUMN abstract_user.extra IS '扩展属性(JSON)，权限面主体管理 API 读写；本地投影不写 extra（username 投影零读取方已退役，T-ACCESS-035），已有行值在投影刷新中保留（update(entity) 忽略 null 列；batchUpdateValues 以 COALESCE 防御性保留）';
COMMENT ON COLUMN abstract_user.owner_service_code IS '所有权标识：access-service=管理事实派生的本地投影（禁止权限管理 API 直接修改）；NULL=人工维护或外部同步（外部同步所有权以 sync_metadata 为准）';
COMMENT ON COLUMN abstract_user.delete_flag IS '逻辑删除：0=未删除，删除时填本行id。删除级联：user_role + 个人角色的 role_resource_permission + 失效缓存';

-- -----------------------------------------------------------------------------
-- 20. abstract_role - 抽象角色表（树形结构，通过 parent_id 支持层级）
--     角色类型说明：
--       ORG(1) 组织：树形，随 sys_org 同事务维护
--       POSITION(2) 职位：平铺（不可有子级），分配给用户时 user_role.relation_id 记录所属组织 abstract_role.id
--       PERSONAL(3) 个人：平铺，独立；随用户创建的生命周期机制未实现，手工创建入口冻结
--                         （abstract-role/create 拒绝 20022，T-ACCESS-170）
--       BASIC_ROLE(6) 基本角色：支持同类型嵌套（删除级联子孙），承载实际权限配置；
--                            自定义 role_type 的角色行只能经角色同步创建（abstract-role/create 只接受预置类型值）
--     owner_service_code 语义同 abstract_user
-- -----------------------------------------------------------------------------
CREATE TABLE abstract_role (
    id                BIGSERIAL PRIMARY KEY,
    tenant_id         BIGINT NOT NULL,
    parent_id         BIGINT,
    role_type         INT NOT NULL,
    external_id       VARCHAR(256),
    name              VARCHAR(256) NOT NULL,
    status            INT NOT NULL DEFAULT 1,
    sort_order        INT DEFAULT 0,
    extra             JSONB DEFAULT '{}',
    owner_service_code VARCHAR(128),
    created_by        BIGINT,
    updated_by        BIGINT,
    deleted_by        BIGINT,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at        TIMESTAMPTZ,
    delete_flag       BIGINT NOT NULL DEFAULT 0
);

CREATE INDEX idx_abstract_role_tenant_type ON abstract_role (tenant_id, role_type) WHERE delete_flag = 0;

CREATE INDEX idx_abstract_role_parent ON abstract_role (parent_id) WHERE delete_flag = 0;
CREATE UNIQUE INDEX uk_abstract_role_external ON abstract_role (tenant_id, role_type, external_id)
    WHERE external_id IS NOT NULL AND delete_flag = 0;

COMMENT ON TABLE abstract_role IS '抽象角色，树形结构（parent_id）；角色类型经 type_definition 区分。ORG/POSITION 由能力写编排层随组织事实同事务维护为角色容器（本地投影），外部同步拒绝。删除级联：user_role + role_resource_permission';
COMMENT ON COLUMN abstract_role.parent_id IS '父角色ID，用于树形层级；父子角色类型一致（create/move 应用层校验，同类型内嵌套合法）';
COMMENT ON COLUMN abstract_role.role_type IS '角色类型枚举：ORG(1)组织/POSITION(2)职位/PERSONAL(3)个人/BASIC_ROLE(6)基本角色，来自 type_definition（值 5 已退役不复用）';
COMMENT ON COLUMN abstract_role.external_id IS '外部业务标识；对外接口按 tenant_id + role_type + external_id 定位角色；本地投影使用 external_id = sys_org.id 等管理事实 ID';
COMMENT ON COLUMN abstract_role.name IS '名称';
COMMENT ON COLUMN abstract_role.status IS '状态：0=停用 1=启用，预留扩展空间';
COMMENT ON COLUMN abstract_role.sort_order IS '排序序号，功能角色管理面使用；ORG/POSITION 容器行投影停写（零读取方，T-ACCESS-035），列本体保留';
COMMENT ON COLUMN abstract_role.extra IS '扩展属性(JSON)；容器行 orgType 键已消亡（语义由 role_type 承载，T-ACCESS-035）';
COMMENT ON COLUMN abstract_role.owner_service_code IS '所有权标识：access-service=管理事实派生的本地投影（禁止权限管理 API 直接修改）；NULL=人工维护或外部同步';
COMMENT ON COLUMN abstract_role.delete_flag IS '逻辑删除：0=未删除，删除时填本行id';

-- -----------------------------------------------------------------------------
-- 21. operation_permission - 操作权限表（绑定资源类型；操作数不设上限，T-ACCESS-172 去位掩码）
--     创建 resource_type 时自动预置 CRUD 四个操作（v1.4 起词法统一为 VIEW）：
--     CREATE VIEW UPDATE DELETE；UPDATE/DELETE 对 VIEW 的覆盖关系由 operation_implication 表达
--     操作无启停状态，用删除代替
-- -----------------------------------------------------------------------------
CREATE TABLE operation_permission (
    id            BIGSERIAL PRIMARY KEY,
    tenant_id     BIGINT NOT NULL,
    resource_type INT,
    code          VARCHAR(64) NOT NULL,
    name          VARCHAR(128) NOT NULL,
    created_by    BIGINT,
    updated_by    BIGINT,
    deleted_by    BIGINT,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at    TIMESTAMPTZ,
    delete_flag   BIGINT NOT NULL DEFAULT 0
);

CREATE UNIQUE INDEX uk_operation_permission_typed ON operation_permission (tenant_id, resource_type, code) WHERE resource_type IS NOT NULL AND delete_flag = 0;
-- 全局操作概念退役（2026-08-30 设计定案）：操作按类型隔离，resource_type 强制非空。
-- 原 uk_operation_permission_global / 全局回退合并语义（T-PERM-040 includeGlobalFallback）随概念一并退役。
ALTER TABLE operation_permission ADD CONSTRAINT ck_operation_permission_resource_type_required CHECK (resource_type IS NOT NULL);

COMMENT ON TABLE operation_permission IS '操作权限定义；(tenant, resource_type, code) 唯一身份，主键 id 被授权行与依赖图直接引用；操作间覆盖关系由 operation_implication 的有向无环边表达（T-ACCESS-172）；预置 CRUD：CREATE/VIEW/UPDATE/DELETE；所属 resource_type 删除时该类型全部有效操作行同事务级联软删（对称于创建联动预置，T-PERM-050）';
COMMENT ON COLUMN operation_permission.resource_type IS '适用的资源类型枚举值（type_definition type_value）；全局操作（NULL=适用所有）概念已退役（2026-08-30 设计定案），CHECK 强制非空';
COMMENT ON COLUMN operation_permission.code IS '操作编码，如 CREATE、VIEW、UPDATE、DELETE（v1.4 起统一用 VIEW，原 READ 为历史命名）';

-- -----------------------------------------------------------------------------
-- 21a. operation_implication - 操作蕴含边（parent_op_id 覆盖 implied_op_id；无物理外键，边为物理删除）
--      语义：DAG 传递覆盖、写时禁环（持有 MANAGE 即覆盖 UPDATE 覆盖 VIEW）；两端须为同租户同类型有效操作。
--      写入口持 RESOURCE_ENTITY 树写锁串行执行；两端任一操作被引用时操作定义不可删除。
-- -----------------------------------------------------------------------------
CREATE TABLE operation_implication (
    id            BIGSERIAL PRIMARY KEY,
    tenant_id     BIGINT NOT NULL,
    resource_type INT NOT NULL,
    parent_op_id  BIGINT NOT NULL,
    implied_op_id BIGINT NOT NULL,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    created_by    BIGINT,
    CONSTRAINT ck_operation_implication_not_self CHECK (parent_op_id <> implied_op_id)
);

CREATE UNIQUE INDEX uk_operation_implication ON operation_implication (tenant_id, resource_type, parent_op_id, implied_op_id);
CREATE INDEX idx_operation_implication_implied ON operation_implication (tenant_id, implied_op_id);

COMMENT ON TABLE operation_implication IS '操作蕴含边：parent_op_id 指向的操作覆盖 implied_op_id 指向的操作，引擎按资源类型装载全部边计算传递闭包；同租户同类型内禁止有向环（含双向互相覆盖），判环在写入口完成；无物理外键，T-ACCESS-172';
COMMENT ON COLUMN operation_implication.resource_type IS '两端操作所属资源类型（type_definition type_value），与两端操作行的 resource_type 一致';
COMMENT ON COLUMN operation_implication.parent_op_id IS '覆盖方操作 ID（operation_permission.id，无物理外键）';
COMMENT ON COLUMN operation_implication.implied_op_id IS '被覆盖操作 ID（operation_permission.id，无物理外键）';

-- 静态资源类型 CRUD 预置种子（全部 resource_type × CREATE/VIEW/UPDATE/DELETE）：
-- DDL 直接种入的 resource_type 不会触发运行时自动生成（运行时联动预置仅覆盖经
-- type-definition/create 新建的类型，见 TypeDefinitionAppServiceImpl——T-PERM-028），
-- 初始化阶段种入的类型必须在此预置。
-- 基础种子统一见文件末尾 initialize_tenant_baseline(p_tenant_id)。

-- 非预置操作码种子（按 T-ACCESS-016 §13.3 随类型收敛重新归属；ADMIN_ORG 六码迁 ORG(29)、
-- ADMIN_USER 两码迁 USER(6)；ADMIN_ROLE:GRANT/REVOKE 零消费者删除不迁移）
-- ORG(29)：岗位 CRUD 精化 + 成员关系（普通组织 VIEW 由 CRUD 预置覆盖）
-- 基础种子统一见文件末尾 initialize_tenant_baseline(p_tenant_id)。

-- 权限中心运行时必需操作码：代码实际校验但 CRUD/Admin 扩展码未覆盖；
-- 缺失时 TypeResolutionServiceImpl 解析返回 null → 判定面 fail-closed 全量拒绝。
-- 写类操作对 VIEW 的覆盖由 initialize_tenant_baseline 的 operation_implication 种子边表达；
-- API:ACCESS 为接口鉴权专用识别码（不再参与任何授权判定，无覆盖边）。
-- 基础种子统一见文件末尾 initialize_tenant_baseline(p_tenant_id)。

-- -----------------------------------------------------------------------------
-- 22. resource_entity - 权限资源实体表（树形，支持多编码类型 code_type）
--     数据权限也是一种资源实体（resource_type=DATA）
--     同一资源可有多行不同 code_type，默认 "default"
-- -----------------------------------------------------------------------------
CREATE TABLE resource_entity (
    id            BIGSERIAL PRIMARY KEY,
    tenant_id     BIGINT NOT NULL,
    parent_id     BIGINT,
    resource_type INT NOT NULL,
    code          VARCHAR(256) NOT NULL,
    code_type     VARCHAR(64) NOT NULL DEFAULT 'default',
    name          VARCHAR(256) NOT NULL,
    path          VARCHAR(1024),
    status        INT NOT NULL DEFAULT 1,
    extra         JSONB DEFAULT '{}',
    source_entity_id VARCHAR(256),
    owner_service_code VARCHAR(128),
    maintain_source    VARCHAR(32) NOT NULL DEFAULT 'MANUAL',
    created_by    BIGINT,
    updated_by    BIGINT,
    deleted_by    BIGINT,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at    TIMESTAMPTZ,
    delete_flag   BIGINT NOT NULL DEFAULT 0
);

CREATE UNIQUE INDEX uk_resource_entity ON resource_entity (tenant_id, resource_type, code, code_type) WHERE delete_flag = 0;
CREATE UNIQUE INDEX uk_resource_entity_source_identity ON resource_entity (tenant_id, resource_type, code, code_type, source_entity_id)
    WHERE source_entity_id IS NOT NULL;
COMMENT ON COLUMN resource_entity.source_entity_id IS '参与资源关系的业务实例来源身份；有效实例不可原地修改，同业务键历史身份不可复用，普通未参与关系类型保持 NULL';
CREATE INDEX idx_resource_entity_parent ON resource_entity (parent_id) WHERE delete_flag = 0;
CREATE INDEX idx_resource_entity_type ON resource_entity (tenant_id, resource_type) WHERE delete_flag = 0;
CREATE INDEX idx_resource_entity_sync_owner ON resource_entity (tenant_id, owner_service_code, maintain_source) WHERE delete_flag = 0 AND owner_service_code IS NOT NULL;

CREATE TABLE resource_association (
    id                    BIGSERIAL PRIMARY KEY,
    tenant_id             BIGINT NOT NULL,
    primary_resource_id   BIGINT NOT NULL,
    exclusive_resource_id BIGINT,
    shared_type_id        BIGINT,
    created_by            BIGINT,
    updated_by            BIGINT,
    deleted_by            BIGINT,
    created_at            TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at            TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at            TIMESTAMPTZ,
    delete_flag           BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT ck_resource_association_target CHECK (num_nonnulls(exclusive_resource_id, shared_type_id) = 1),
    CONSTRAINT ck_resource_association_not_self CHECK (exclusive_resource_id IS NULL OR exclusive_resource_id <> primary_resource_id)
);
CREATE UNIQUE INDEX uk_resource_association_exclusive ON resource_association(tenant_id, exclusive_resource_id)
    WHERE delete_flag = 0 AND exclusive_resource_id IS NOT NULL;
CREATE UNIQUE INDEX uk_resource_association_shared ON resource_association(tenant_id, primary_resource_id, shared_type_id)
    WHERE delete_flag = 0 AND shared_type_id IS NOT NULL;
CREATE INDEX idx_resource_association_primary ON resource_association(tenant_id, primary_resource_id) WHERE delete_flag = 0;
CREATE INDEX idx_resource_association_shared_type ON resource_association(tenant_id, shared_type_id)
    WHERE delete_flag = 0 AND shared_type_id IS NOT NULL;
COMMENT ON TABLE resource_association IS '主资源的专属实例归属或通用类型整体引用（零物理外键，T-ACCESS-169）；同租户目标存在性、类型模式、来源与软删除级联在共同 RESOURCE_ENTITY 树写锁内由领域服务保障，部分唯一索引保证专属基数和引用去重';

COMMENT ON TABLE resource_entity IS '权限资源实体，树形；同一资源可有多行不同 code_type 用于编码转换（如 "default"="100", "en"="Britain", "cn"="英国"）。用户/组织等管理对象通过既有资源类型（如 USER/ORG）建模实例级权限（T-ACCESS-018 收敛，原 ADMIN_* 管理类型已并入）；owner_service_code/maintain_source 仅记录行归属（service-config 声明通道的撞码归属消歧与前端展示），写入门禁不依赖该列——资源边界以 type_definition 结构化所有权列（managed_mode/sync_source_service）为准（T-ACCESS-169，architecture §4.3）';
COMMENT ON COLUMN resource_entity.code IS '资源业务编码。长度上限 256（T-PERM-051：TYPE_DEFINITION 实例投影为复合键 {typeKey}:{typeCode}，type_key/type_code 各 ≤64，最坏 129 字符超出原 128 列宽而加宽；手工/同步入口的编码长度语义不变，仅列宽放行）';
COMMENT ON COLUMN resource_entity.parent_id IS '父节点ID';
COMMENT ON COLUMN resource_entity.resource_type IS '资源类型枚举（type_definition type_value），来自 type_definition；除 MENU/BUTTON/API/DATA 等公共基础类型外，租户可通过 type_definition 扩展管理资源类型（终态注册表见 type_definition 种子与头部终值分配表）';
COMMENT ON COLUMN resource_entity.code_type IS '编码类型，默认 "default"；同一资源不同编码体系用不同 code_type 区分';
COMMENT ON COLUMN resource_entity.name IS '名称';
COMMENT ON COLUMN resource_entity.path IS '树路径（物化路径）';
COMMENT ON COLUMN resource_entity.status IS '状态：0=停用 1=启用';
COMMENT ON COLUMN resource_entity.extra IS '扩展属性(JSON)，如菜单图标/路由等';
COMMENT ON COLUMN resource_entity.owner_service_code IS '资源维护方服务编码；仅用于 service-config/sync-v2、资源依赖等既有维护来源标记。新 resource-entity/sync/full-sync：本地管理投影由 access.application 同一事务写入 access-service（sync 入口已拒绝旧内部来源 admin-service，20045）；外部业务服务同步保持 NULL，其 ownership 以 sync_metadata 为准';
COMMENT ON COLUMN resource_entity.maintain_source IS '维护来源（记录值，判定不依赖本列——资源所有权由类型结构化列 type_definition.managed_mode/sync_source_service 承载，T-ACCESS-169）：MANUAL=人工维护，SERVICE_SYNC=service-config/sync-v2 自动维护，SYNC=resource-entity 外部同步通道写入值（owner_service_code=NULL，所有权由类型声明+sync_metadata 承载），SDK_SCAN/MANIFEST/ADMIN_UI 可用于后续扩展；列无 CHECK 约束，新值须同步登记本注释';

-- -----------------------------------------------------------------------------
-- 23. resource_api_mapping - 接口资源映射表
-- -----------------------------------------------------------------------------
CREATE TABLE resource_api_mapping (
    id                 BIGSERIAL PRIMARY KEY,
    tenant_id          BIGINT NOT NULL,
    resource_entity_id BIGINT NOT NULL,
    service_code       VARCHAR(128) NOT NULL,
    required_operation_id BIGINT,
    maintain_source    VARCHAR(32) NOT NULL DEFAULT 'MANUAL'
        CHECK (maintain_source IN ('MANUAL', 'SERVICE_SYNC', 'BOOTSTRAP')),
    http_method        VARCHAR(16) NOT NULL,
    path_pattern       VARCHAR(512) NOT NULL,
    match_order        INT NOT NULL DEFAULT 0,
    enabled            BOOLEAN NOT NULL DEFAULT true,
    extra              JSONB DEFAULT '{}',
    created_by         BIGINT,
    updated_by         BIGINT,
    deleted_by         BIGINT,
    created_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at         TIMESTAMPTZ,
    delete_flag        BIGINT NOT NULL DEFAULT 0
);

CREATE UNIQUE INDEX uk_resource_api_mapping_route ON resource_api_mapping (tenant_id, resource_entity_id, service_code, http_method, path_pattern) WHERE delete_flag = 0;
CREATE INDEX idx_resource_api_mapping_lookup ON resource_api_mapping (tenant_id, service_code, http_method, match_order) WHERE delete_flag = 0 AND enabled = true;
CREATE INDEX idx_resource_api_mapping_resource ON resource_api_mapping (resource_entity_id) WHERE delete_flag = 0;
CREATE INDEX idx_resource_api_mapping_operation ON resource_api_mapping (tenant_id, required_operation_id) WHERE delete_flag = 0 AND required_operation_id IS NOT NULL;

COMMENT ON TABLE resource_api_mapping IS '接口登记映射：resource_entity_id 引用 API 登记实体，required_operation_id 引用业务准入操作；完整匹配启用路由后同要求去重、不同要求报配置故障；绑定不产生 API 授权，业务服务仍须检查实际目标';
COMMENT ON COLUMN resource_api_mapping.service_code IS '所属服务编码';
COMMENT ON COLUMN resource_api_mapping.required_operation_id IS '业务准入操作 ID，类型从操作定义取得；共同保存入口要求有效引用，启用映射缺失或损坏引用报 20071 配置故障，不回退默认操作；不得以 API 类型操作作准入要求（API 授权已退役，恒无候选，读侧同报 20071）；有效引用阻止操作删除';
COMMENT ON COLUMN resource_api_mapping.maintain_source IS '映射独立维护来源 MANUAL/SERVICE_SYNC/BOOTSTRAP；FULL 仅清所属服务的 SERVICE_SYNC 映射，不从资源来源或 extra 推断；存量迁移保守回填 MANUAL';
COMMENT ON COLUMN resource_api_mapping.http_method IS 'HTTP 方法，如 GET/POST/PUT/DELETE';
COMMENT ON COLUMN resource_api_mapping.path_pattern IS '接口路径模式（完整路径含前缀）';

-- -----------------------------------------------------------------------------
-- 24. service_config - 接入服务配置表（全量同步，支持手动增删改接口映射）
-- -----------------------------------------------------------------------------
CREATE TABLE service_config (
    id           BIGSERIAL PRIMARY KEY,
    tenant_id    BIGINT NOT NULL,
    service_code VARCHAR(128) NOT NULL,
    name         VARCHAR(256) NOT NULL,
    base_path    VARCHAR(512),
    description  VARCHAR(512),
    status       INT NOT NULL DEFAULT 1,
    config_generation BIGINT NOT NULL DEFAULT 0,
    extra        JSONB DEFAULT '{}',
    created_by   BIGINT,
    updated_by   BIGINT,
    deleted_by   BIGINT,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at   TIMESTAMPTZ,
    delete_flag  BIGINT NOT NULL DEFAULT 0
);

CREATE UNIQUE INDEX uk_service_config ON service_config (tenant_id, service_code) WHERE delete_flag = 0;

COMMENT ON TABLE service_config IS '接入服务配置：全量同步策略，支持手动增删改接口映射。extra.syncTypes 声明服务可同步的类型白名单（见 api-contract §19.9）；停用(status=0)后其接口不参与授权且 sync/full-sync 全部拒绝';
COMMENT ON COLUMN service_config.service_code IS '服务编码，租户内唯一';
COMMENT ON COLUMN service_config.config_generation IS '准入快照配置代次（T-ACCESS-059 计数列载体，2026-09-28 拍板）：该服务映射写路径（共用保存入口/删除/FULL 清理）与服务启停同事务 +1；准入快照构建事务内先读代次→构建→复读比对（复读语句 flushCache 强制落库，绕开会话一级缓存），变更即废弃重建（2026-09-25 拍板限定语义：构建期自一致校验；T-ACCESS-060 边界推导裁定 2026-09-28：接收侧不单独消费代次，由失效代际 epoch＋快照 TTL 承载，不承诺跨节点强一致）';
COMMENT ON COLUMN service_config.base_path IS '基础路径前缀';
COMMENT ON COLUMN service_config.extra IS '扩展属性(JSON)：syncTypes 声明同步类型白名单（subjectTypeCodes/roleTypeCodes/sourceTypes 字符串数组，缺失分类=无权限；资源维度已随 T-PERM-052 类型级所有权退役，保存含 resourceTypeCodes 拒绝）；保存时校验结构，运行时 fail-closed';
COMMENT ON COLUMN service_config.status IS '状态：0=停用 1=启用。停用后该服务的接口不参与授权；资源/依赖同步通道（sync/full-sync、manifest）拒绝（SECURITY_DENIED），接口声明同步（service-config/sync-v2）拒绝 20025（T-ACCESS-058；旧 service-config/sync 已随 T-ACCESS-062 删除）';

-- -----------------------------------------------------------------------------
-- 25. permission_condition - 权限条件表（公共条件模板，一行=一条 CEL 表达式；T-ACCESS-175）
--     授权页内联条件不落本表：随授权行存 role_resource_permission.inline_condition
-- -----------------------------------------------------------------------------
CREATE TABLE permission_condition (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT NOT NULL,
    code            VARCHAR(64) NOT NULL,
    name            VARCHAR(128) NOT NULL,
    expression      TEXT NOT NULL,
    enabled         BOOLEAN NOT NULL DEFAULT true,
    gateway_evaluable BOOLEAN NOT NULL DEFAULT false,
    description     VARCHAR(512),
    created_by      BIGINT,
    updated_by      BIGINT,
    deleted_by      BIGINT,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at      TIMESTAMPTZ,
    delete_flag     BIGINT NOT NULL DEFAULT 0
);

CREATE UNIQUE INDEX uk_permission_condition ON permission_condition (tenant_id, code) WHERE delete_flag = 0;

COMMENT ON TABLE permission_condition IS '权限生效条件（公共条件模板）；expression 存规范化后的 CEL 表达式，一行=一个条件。多个 role_resource_permission 可引用同一 condition_id 复用；授权页内联条件存授权行（role_resource_permission.inline_condition），不落本表（T-ACCESS-175）';
COMMENT ON COLUMN permission_condition.code IS '条件编码';
COMMENT ON COLUMN permission_condition.name IS '名称';
COMMENT ON COLUMN permission_condition.expression IS 'CEL 条件表达式（规范化文本，服务端编译通过后落库）：结果类型 bool；可引用 request.ip/date/time/hour/dayOfWeek、subject.userId/typeCode/externalId/attrs、resource.typeCode/code/attrs；自定义函数 cidrMatch(ip, cidrList) 做字节级网段匹配（畸形地址一律不通过）';
COMMENT ON COLUMN permission_condition.enabled IS '是否启用';
COMMENT ON COLUMN permission_condition.gateway_evaluable IS '是否仅引用 request.*：由服务端编译期 AST 静态分析自动置位，客户端不可写（T-ACCESS-175）。true 时表达式可随接口快照下发 Gateway 本地重评；引用 subject.* 或 resource.* 的条件恒为 false';

-- -----------------------------------------------------------------------------
-- 26. user_role - 用户关联表（统一关联角色，target_type 标记角色类型）
--     owner_service_code 语义同 abstract_user（组织成员关系与人工功能角色分配共用本表）
-- -----------------------------------------------------------------------------
CREATE TABLE user_role (
    id               BIGSERIAL PRIMARY KEY,
    tenant_id        BIGINT NOT NULL,
    abstract_user_id BIGINT NOT NULL,
    target_type      VARCHAR(32) NOT NULL,
    target_id        BIGINT NOT NULL,
    relation_id      BIGINT,
    valid_from       TIMESTAMPTZ,
    valid_to         TIMESTAMPTZ,
    owner_service_code VARCHAR(128),
    created_by       BIGINT,
    updated_by       BIGINT,
    deleted_by       BIGINT,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at       TIMESTAMPTZ,
    delete_flag      BIGINT NOT NULL DEFAULT 0
);

CREATE UNIQUE INDEX uk_user_role ON user_role (tenant_id, abstract_user_id, target_type, target_id, COALESCE(relation_id, 0)) WHERE delete_flag = 0;
CREATE INDEX idx_user_role_user ON user_role (tenant_id, abstract_user_id) WHERE delete_flag = 0;
CREATE INDEX idx_user_role_target ON user_role (tenant_id, target_type, target_id) WHERE delete_flag = 0;

COMMENT ON TABLE user_role IS '用户关联表：target=abstract_role.id；POSITION 类型时 relation_id 记录所属组织 abstract_role.id，决定数据权限范围。外部系统的组织-用户关系变更须稳定映射为本表事实';
COMMENT ON COLUMN user_role.target_type IS '关联角色类型：写路径固定为 ROLE（组织/岗位成员绑定同样写 ROLE，目标角色的类型以 abstract_role.role_type 为准）';
COMMENT ON COLUMN user_role.target_id IS '关联角色ID（abstract_role.id）';
COMMENT ON COLUMN user_role.relation_id IS '关联ID，POSITION 类型时记录所属组织 abstract_role.id（由 relationKey=ORG:{orgExternalId} 解析，决定数据权限范围），其他类型时为 NULL';
COMMENT ON COLUMN user_role.valid_from IS '生效开始时间，NULL 不限制';
COMMENT ON COLUMN user_role.valid_to IS '生效结束时间，NULL 不限制';
COMMENT ON COLUMN user_role.owner_service_code IS '所有权标识：access-service=管理事实派生的本地投影；NULL=人工维护或外部同步（外部同步所有权以 sync_metadata 为准）';

-- -----------------------------------------------------------------------------
-- 27. sync_metadata - 同步元数据表（统一记录外部同步所有权、syncKey 与最后版本）
-- -----------------------------------------------------------------------------
CREATE TABLE sync_metadata (
    id                    BIGSERIAL PRIMARY KEY,
    tenant_id             BIGINT NOT NULL,
    entity_kind           VARCHAR(64) NOT NULL,
    source_service        VARCHAR(128) NOT NULL,
    scope_key             TEXT NOT NULL,
    scope_key_hash        CHAR(64) NOT NULL,
    business_key          TEXT NOT NULL,
    business_key_hash     CHAR(64) NOT NULL,
    sync_key              TEXT NOT NULL,
    sync_key_hash         CHAR(64) NOT NULL,
    target_id             BIGINT,
    target_status         VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    last_sync_occurred_at TIMESTAMPTZ NOT NULL,
    last_sync_sequence_no BIGINT NOT NULL,
    last_publication_generation BIGINT,
    last_publication_hash CHAR(64),
    last_incremental_hash CHAR(64),
    extra                 JSONB DEFAULT '{}',
    created_at            TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at            TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at            TIMESTAMPTZ,
    delete_flag           BIGINT NOT NULL DEFAULT 0
);

CREATE UNIQUE INDEX uk_sync_metadata_key ON sync_metadata (tenant_id, entity_kind, source_service, scope_key_hash, business_key_hash) WHERE delete_flag = 0;
CREATE INDEX idx_sync_metadata_scope ON sync_metadata (tenant_id, entity_kind, source_service, scope_key_hash) WHERE delete_flag = 0;
CREATE INDEX idx_sync_metadata_sync_key ON sync_metadata (tenant_id, source_service, sync_key_hash) WHERE delete_flag = 0;

COMMENT ON TABLE sync_metadata IS '外部同步元数据表，统一记录 abstract_user/abstract_role/user_role/resource_entity 的同步来源、scope、业务键、目标内部ID和最后 syncVersion；用于旧版本 no-op 和 full-sync 差异校准';
COMMENT ON COLUMN sync_metadata.entity_kind IS '同步实体类型：ABSTRACT_USER/ABSTRACT_ROLE/USER_ROLE/RESOURCE_ENTITY';
COMMENT ON COLUMN sync_metadata.source_service IS '同步来源服务（外部业务服务编码，如 example-service；access-service/admin-service 等内部来源被拒绝）；必须与服务间认证主体一致';
COMMENT ON COLUMN sync_metadata.scope_key IS 'full-sync 清理范围键原文，采用 api-contract §19.7 的规范化 scopeKey，不包含 tenantId/sourceService/entityKind';
COMMENT ON COLUMN sync_metadata.scope_key_hash IS 'scope_key 的 SHA-256 lowercase hex，用于唯一约束和索引';
COMMENT ON COLUMN sync_metadata.business_key IS '同步对象业务键原文，采用 api-contract §19.7 的规范化 businessKey，不包含 tenantId/sourceService/entityKind';
COMMENT ON COLUMN sync_metadata.business_key_hash IS 'business_key 的 SHA-256 lowercase hex，用于唯一约束和索引';
COMMENT ON COLUMN sync_metadata.sync_key IS '来源内稳定同步键原文，用于定位同一外部事实，格式为 sourceService|entityKind|businessKey';
COMMENT ON COLUMN sync_metadata.sync_key_hash IS 'sync_key 的 SHA-256 lowercase hex，用于查询索引';
COMMENT ON COLUMN sync_metadata.target_id IS '目标表内部ID，仅 access-service 内部使用，不作为对外契约';
COMMENT ON COLUMN sync_metadata.target_status IS '目标同步状态：ABSTRACT_USER/ABSTRACT_ROLE/RESOURCE_ENTITY 仅允许 ACTIVE/DISABLED/DELETED；USER_ROLE 仅允许 ACTIVE/UNBOUND';
COMMENT ON COLUMN sync_metadata.last_sync_occurred_at IS '最后一次已应用同步事件发生时间';
COMMENT ON COLUMN sync_metadata.last_sync_sequence_no IS '最后一次已应用同步事件序号，和 occurred_at 共同判断新旧版本';
COMMENT ON COLUMN sync_metadata.last_incremental_hash IS '资源纯增量已应用事件的规范化 SHA-256；与最后版本同事务保存，精确重放确认；NULL 不构成确认';

-- -----------------------------------------------------------------------------
-- 28. role_resource_permission - 角色-资源-操作中间表（支持子权限 depend_on，冗余 resource_type）
--     写链路：apply-grant-plan 唯一 MANUAL 入口（记录级 plan{creates/updates/removes}）；
--     AUTO_DEP 行由物化器同事务 diff 落库（T-PERM-072，完整 desired 重算，只读不可转授）；
--     角色删除级联回收全部有效授权行（拍板 A，2026-09-21）
--     只存勾选节点，查询接口支持展开父级/展开子级
--     scope_all=true 表示该操作覆盖 resource_type 下全部范围资源，此时 resource_entity_id 为空
-- -----------------------------------------------------------------------------
CREATE TABLE role_resource_permission (
    id                      BIGSERIAL PRIMARY KEY,
    tenant_id               BIGINT NOT NULL,
    abstract_role_id        BIGINT NOT NULL,
    resource_entity_id      BIGINT,
    operation_permission_id BIGINT NOT NULL,
    resource_type           INT NOT NULL,
    depend_on               BIGINT,
    scope_all               BOOLEAN NOT NULL DEFAULT false,
    can_grant              BOOLEAN NOT NULL DEFAULT false,
    condition_id            BIGINT,
    inline_condition        TEXT,
    inline_condition_hash   CHAR(64),
    inline_gateway_evaluable BOOLEAN,
    grant_source            VARCHAR(32) NOT NULL DEFAULT 'MANUAL',
    created_by              BIGINT,
    updated_by              BIGINT,
    deleted_by              BIGINT,
    created_at              TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at              TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at              TIMESTAMPTZ,
    delete_flag             BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT ck_role_resource_permission_scope_all CHECK (
        (scope_all = false AND resource_entity_id IS NOT NULL)
        OR
        (scope_all = true AND resource_entity_id IS NULL)
    ),
    -- 内联条件随授权行同生共死（T-ACCESS-175）：三列同步——要么全空，要么全有值
    CONSTRAINT ck_role_resource_permission_inline_condition_sync CHECK (
        (inline_condition IS NULL AND inline_condition_hash IS NULL AND inline_gateway_evaluable IS NULL)
        OR
        (inline_condition IS NOT NULL AND inline_condition_hash IS NOT NULL AND inline_gateway_evaluable IS NOT NULL)
    ),
    -- 公共条件（condition_id）与内联条件（inline_condition）二选一互斥
    CONSTRAINT ck_role_resource_permission_condition_exclusive CHECK (
        condition_id IS NULL OR inline_condition IS NULL
    ),
    -- 带条件（公共或内联）的主权限不可转授（T-PERM-041 评审确认；T-ACCESS-175 扩展到内联条件）
    CONSTRAINT ck_role_resource_permission_condition_can_grant CHECK (
        (condition_id IS NULL AND inline_condition IS NULL) OR can_grant = false
    ),
    -- 子权限属性系统不变量：子权限不承载条件/再授予（20043 同口径，T-PERM-034 产品确认）
    CONSTRAINT ck_role_resource_permission_child_attributes CHECK (
        depend_on IS NULL OR (condition_id IS NULL AND inline_condition IS NULL AND can_grant = false)
    ),
    -- 授权根种子形状焊死（T-PERM-062）：类型生命周期写路径（createType/createOperation/所有者
    -- 变更迁移）落库的 AUTHORITY_ROOT 行恒为「类型级 scopeAll + 可转授 + 无条件 + 无实例 + 无父权限」
    CONSTRAINT ck_role_resource_permission_authority_root CHECK (
        COALESCE(grant_source, 'MANUAL') <> 'AUTHORITY_ROOT'
        OR (scope_all = true AND can_grant = true AND condition_id IS NULL AND inline_condition IS NULL
            AND resource_entity_id IS NULL AND depend_on IS NULL)
    )
);

-- 每行只对应一个操作定义（operation_permission_id）；通用来源记录按来源+条件防止完全重复：
-- 公共条件按 condition_id 去重，内联条件按规范化哈希去重（同一角色的 AUTO_DEP 派生行直传内联条件，
-- T-ACCESS-175），不改变 AUTO_DEP 的既有存储语义。
CREATE UNIQUE INDEX uk_role_resource_permission ON role_resource_permission (tenant_id, abstract_role_id, COALESCE(resource_entity_id, 0), resource_type, operation_permission_id, COALESCE(depend_on, 0), scope_all, COALESCE(grant_source, 'MANUAL'), COALESCE(condition_id, 0), COALESCE(inline_condition_hash, '')) WHERE delete_flag = 0;
-- MANUAL 直接授权额外忽略 condition_id/inline_condition/can_grant 做唯一约束：条件是可变属性，
-- 同一角色 + 资源/范围 + 操作 + 父权限最多一条有效 MANUAL 记录；AUTO_DEP 不受此索引限制。
CREATE UNIQUE INDEX uk_role_resource_permission_manual_direct ON role_resource_permission (tenant_id, abstract_role_id, COALESCE(resource_entity_id, 0), resource_type, operation_permission_id, COALESCE(depend_on, 0), scope_all) WHERE delete_flag = 0 AND COALESCE(grant_source, 'MANUAL') = 'MANUAL';
CREATE INDEX idx_role_resource_permission_role ON role_resource_permission (abstract_role_id) WHERE delete_flag = 0;
CREATE INDEX idx_role_resource_permission_resource ON role_resource_permission (resource_entity_id) WHERE delete_flag = 0;
CREATE INDEX idx_role_resource_permission_depend ON role_resource_permission (depend_on) WHERE delete_flag = 0 AND depend_on IS NOT NULL;
-- 操作维度联合索引：实例级与准入候选按（租户 + 角色 + 类型 + 覆盖目标操作的操作 ID 集合）查授权行时下推（T-ACCESS-172）
CREATE INDEX idx_role_resource_permission_type ON role_resource_permission (tenant_id, abstract_role_id, resource_type, operation_permission_id) WHERE delete_flag = 0;
-- 类型级（scope_all）候选查询专用部分索引：只索引全量范围行，按角色+类型+操作下推，避免实例授权为主的租户扫全类型行再过滤
CREATE INDEX idx_role_resource_permission_scope_all ON role_resource_permission (tenant_id, abstract_role_id, resource_type, operation_permission_id) WHERE delete_flag = 0 AND scope_all = true;

COMMENT ON TABLE role_resource_permission IS '角色对某资源某操作的授权；同一角色+资源/范围+操作+父权限仅允许一条 MANUAL 直接授权，condition_id/inline_condition/can_grant 为可变属性；depend_on 实现子权限（单层）；scope_all=true 表示某资源类型全量范围授权；所属 resource_type 删除时该类型下有效授权行（scope_all 为主）同事务级联软删（T-PERM-050）';
COMMENT ON COLUMN role_resource_permission.resource_entity_id IS '资源实体ID；scope_all=false 时必填，scope_all=true 时为空';
COMMENT ON COLUMN role_resource_permission.operation_permission_id IS '授予的操作 ID（operation_permission.id，无物理外键，T-ACCESS-172）；覆盖判定由引擎按 operation_implication 传递闭包展开，行上只存直接授予的操作';
COMMENT ON COLUMN role_resource_permission.resource_type IS '资源类型；普通授权时从 resource_entity 自动填充，scope_all=true 时用于标识全量范围资源类型';
COMMENT ON COLUMN role_resource_permission.depend_on IS '父权限ID（本表自引用），NULL=主权限，非NULL=子权限。单层依赖。删除父权限时级联软删子权限';
COMMENT ON COLUMN role_resource_permission.scope_all IS '是否覆盖该 resource_type 下全部范围资源；true 时 resource_entity_id 必须为空';
COMMENT ON COLUMN role_resource_permission.can_grant IS '是否可授权(该权限可被当前角色关联的用户授予他人)';
COMMENT ON COLUMN role_resource_permission.condition_id IS '生效的公共条件ID（引用 permission_condition），NULL 表示未引用公共条件；与 inline_condition 二选一';
COMMENT ON COLUMN role_resource_permission.inline_condition IS '内联生效条件：规范化后的 CEL 表达式（与 permission_condition.expression 同一语法与变量集）；授权页随授权行创建，随行软删，不落 permission_condition（T-ACCESS-175）';
COMMENT ON COLUMN role_resource_permission.inline_condition_hash IS 'inline_condition 规范化文本的 SHA-256（64 位小写十六进制）；AUTO_DEP 派生行按它去重';
COMMENT ON COLUMN role_resource_permission.inline_gateway_evaluable IS '内联条件是否仅引用 request.*（服务端编译期 AST 静态分析置位）；与 inline_condition 同生同灭';
COMMENT ON COLUMN role_resource_permission.grant_source IS '授权来源：MANUAL=手动授权，BOOTSTRAP_SEED=平台初始化固定图（授权 API 只读 20074，旧库备份后重建），AUTO_DEP=resource_dependency 自动补全，AUTHORITY_ROOT=类型授权根种子（T-PERM-062：自定义 resource_type 的首授基座，类型创建/追加操作自动补种、所有者变更同事务迁移（先清后种）、类型删除级联清理（T-PERM-050）；apply-grant-plan 不可改删 20061，形状由 ck_role_resource_permission_authority_root 焊死）';

-- -----------------------------------------------------------------------------
-- role_grant_version - 角色授权版本表（T-ACCESS-171：apply-grant-plan 乐观并发控制）
--      独立于 abstract_role 行：绝不在 RESOURCE_ENTITY 锁内更新 abstract_role；
--      隶属 RESOURCE_ENTITY 锁域，全部改权入口同事务递增受影响角色的版本；无记录视为 0。
-- -----------------------------------------------------------------------------
CREATE TABLE role_grant_version (
    tenant_id        BIGINT NOT NULL,
    abstract_role_id BIGINT NOT NULL,
    grant_version    BIGINT NOT NULL DEFAULT 0,
    updated_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, abstract_role_id),
    CONSTRAINT ck_role_grant_version_nonnegative CHECK (grant_version >= 0)
);

COMMENT ON TABLE role_grant_version IS '角色授权版本（apply-grant-plan 乐观并发控制，T-ACCESS-171）：无记录视为 0；授权保存按 expectedGrantVersion 条件递增，不匹配即并发冲突；资源删除级联、外部同步清理、AUTO_DEP 重算与类型/操作级联清理同事务递增；隶属 RESOURCE_ENTITY 锁域，无物理外键';
COMMENT ON COLUMN role_grant_version.abstract_role_id IS '抽象角色ID（abstract_role.id，无物理外键）';
COMMENT ON COLUMN role_grant_version.grant_version IS '授权版本：从 0 起，任一改权入口递增；负数由检查约束拒绝';

-- 29. domain_config 已随 T-ACCESS-169 淘汰（CLASSIFY 迁至 biz_domain.classification_declared + biz_domain_resource_type，SUB_PERM 迁至 resource_type_relation）。

-- -----------------------------------------------------------------------------
-- 30. resource_dependency - 资源依赖表（操作 ID 级别触发，支持自动补全；每条目标操作一行）
-- -----------------------------------------------------------------------------
CREATE TABLE resource_dependency (
    id                            BIGSERIAL PRIMARY KEY,
    tenant_id                     BIGINT NOT NULL,
    resource_entity_id            BIGINT NOT NULL,
    depends_on_resource_entity_id BIGINT NOT NULL,
    source_operation_id           BIGINT,
    required_operation_id         BIGINT NOT NULL,
    declaration_id                BIGINT,
    owner_service_code            VARCHAR(128),
    maintain_source               VARCHAR(32) NOT NULL DEFAULT 'MANIFEST',
    sync_key                      VARCHAR(256),
    description                   VARCHAR(512),
    created_by                    BIGINT,
    updated_by                    BIGINT,
    deleted_by                    BIGINT,
    created_at                    TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at                    TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at                    TIMESTAMPTZ,
    delete_flag                   BIGINT NOT NULL DEFAULT 0
);

CREATE UNIQUE INDEX uk_resource_dependency ON resource_dependency (tenant_id, resource_entity_id, depends_on_resource_entity_id, COALESCE(source_operation_id, 0), required_operation_id) WHERE delete_flag = 0;
CREATE INDEX idx_resource_dependency_resource ON resource_dependency (resource_entity_id) WHERE delete_flag = 0;
CREATE INDEX idx_resource_dependency_target ON resource_dependency (tenant_id, depends_on_resource_entity_id) WHERE delete_flag = 0;
CREATE INDEX idx_resource_dependency_sync_owner ON resource_dependency (tenant_id, owner_service_code, maintain_source) WHERE delete_flag = 0 AND owner_service_code IS NOT NULL;

COMMENT ON TABLE resource_dependency IS 'MANIFEST 声明的聚合编译图，旧规则仅保全到 resource_dependency_legacy；按角色完整重算物化消费（T-PERM-072 AutoGrantMaterializationDomainService，读取面经 loadCompiledEdges）；每条目标操作展开为独立边行（T-ACCESS-172）';
COMMENT ON COLUMN resource_dependency.resource_entity_id IS '源资源ID（被授权资源）。授权该资源且满足 source_operation_id 的触发条件时触发依赖补全';
COMMENT ON COLUMN resource_dependency.depends_on_resource_entity_id IS '被依赖资源ID（自动补全目标资源），即被 resource_entity_id 依赖的资源';
COMMENT ON COLUMN resource_dependency.source_operation_id IS '触发条件：源资源授权的操作覆盖该操作时才触发依赖，NULL=任意操作都触发；唯一约束中按 COALESCE(source_operation_id,0) 区分同一资源对下不同触发操作';
COMMENT ON COLUMN resource_dependency.required_operation_id IS '被依赖目标资源需要自动补全的操作 ID（operation_permission.id，无物理外键）';
COMMENT ON COLUMN resource_dependency.owner_service_code IS '声明所属服务，编译图按租户与服务替换';
COMMENT ON COLUMN resource_dependency.maintain_source IS '编译器固定为 MANIFEST';
COMMENT ON COLUMN resource_dependency.sync_key IS '保留诊断字段，编译图不以此键判断声明存续';

-- 依赖声明与发布状态（T-PERM-071；旧依赖保全由升级脚本处理）
CREATE TABLE permission_dependency_declaration (
    id BIGSERIAL PRIMARY KEY,
    tenant_id BIGINT NOT NULL,
    source_service VARCHAR(128) NOT NULL,
    declaration_key VARCHAR(128) NOT NULL,
    business_key TEXT NOT NULL,
    business_key_hash CHAR(64) NOT NULL,
    declaration_payload JSONB NOT NULL,
    semantic_hash CHAR(64) NOT NULL,
    compile_status VARCHAR(16) NOT NULL,
    reject_reason VARCHAR(64),
    source_resource_id BIGINT,
    target_resource_id BIGINT,
    source_operation_id BIGINT,
    required_operation_ids JSONB NOT NULL DEFAULT '[]'::jsonb,
    created_by BIGINT,
    updated_by BIGINT,
    deleted_by BIGINT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at TIMESTAMPTZ,
    delete_flag BIGINT NOT NULL DEFAULT 0,
    -- compile_status 值域 {RESOLVED, REJECTED}：代码侧唯一引用点为实体常量
    -- PermissionDependencyDeclaration.COMPILE_STATUS_*（T-PERM-079 收敛），改值须两处同批。
    -- required_operation_ids 为正整数操作 ID 的 JSON 数组（元素取值由编译器保证）。
    CONSTRAINT ck_dependency_declaration_state CHECK (
        (compile_status = 'RESOLVED' AND reject_reason IS NULL
         AND source_resource_id IS NOT NULL AND target_resource_id IS NOT NULL
         AND jsonb_typeof(required_operation_ids) = 'array'
         AND jsonb_array_length(required_operation_ids) > 0)
        OR (compile_status = 'REJECTED' AND reject_reason IS NOT NULL)
    )
);
CREATE UNIQUE INDEX uk_dependency_declaration_key ON permission_dependency_declaration
    (tenant_id, source_service, business_key_hash) WHERE delete_flag = 0;
CREATE INDEX idx_dependency_declaration_source ON permission_dependency_declaration
    (tenant_id, source_resource_id) WHERE delete_flag = 0;
CREATE INDEX idx_dependency_declaration_target ON permission_dependency_declaration
    (tenant_id, target_resource_id) WHERE delete_flag = 0;
COMMENT ON TABLE permission_dependency_declaration IS '所属服务 MANIFEST 唯一写入的声明事实；每声明目标一项，失败保留诊断，RESOLVED 按编译键聚合；无逐路径 support';
COMMENT ON COLUMN permission_dependency_declaration.declaration_payload IS '规范化声明：稳定键、源/目标业务键、触发操作、目标操作集合和描述；不含来源路径';

CREATE TABLE service_manifest_sync (
    id BIGSERIAL PRIMARY KEY,
    tenant_id BIGINT NOT NULL,
    source_service VARCHAR(128) NOT NULL,
    publication_generation BIGINT NOT NULL CHECK (publication_generation > 0),
    revision VARCHAR(128) NOT NULL,
    payload_hash CHAR(64) NOT NULL,
    semantic_hash CHAR(64) NOT NULL,
    -- sync_status 值域 {SUCCESS, PARTIAL, FAILED}：代码侧唯一引用点为实体常量
    -- ServiceManifestSync.SYNC_STATUS_*（T-PERM-079 收敛；resource_publication_state.last_full_status
    -- 共用 SUCCESS/PARTIAL 子域），改值须两处同批。
    sync_status VARCHAR(16) NOT NULL CHECK (sync_status IN ('SUCCESS','PARTIAL','FAILED')),
    is_dirty BOOLEAN NOT NULL DEFAULT false,
    last_synced_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    created_by BIGINT,
    updated_by BIGINT,
    deleted_by BIGINT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at TIMESTAMPTZ,
    delete_flag BIGINT NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX uk_service_manifest_sync ON service_manifest_sync (tenant_id, source_service) WHERE delete_flag = 0;
COMMENT ON TABLE service_manifest_sync IS '服务依赖 FULL 的代次/不可变请求指纹与编译状态；旧代次不得回退声明，PARTIAL 同事务推进，dirty 阻止历史成功短路';

CREATE TABLE resource_publication_state (
    id BIGSERIAL PRIMARY KEY,
    tenant_id BIGINT NOT NULL,
    source_service VARCHAR(128) NOT NULL,
    scope_key TEXT NOT NULL,
    scope_key_hash CHAR(64) NOT NULL,
    max_generation BIGINT NOT NULL CHECK (max_generation > 0),
    last_full_generation BIGINT,
    last_full_payload_hash CHAR(64),
    last_full_status VARCHAR(16) CHECK (last_full_status IN ('SUCCESS','PARTIAL')),
    created_by BIGINT,
    updated_by BIGINT,
    deleted_by BIGINT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at TIMESTAMPTZ,
    delete_flag BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT ck_resource_publication_full CHECK (
        (last_full_generation IS NULL AND last_full_payload_hash IS NULL)
        OR (last_full_generation > 0 AND last_full_payload_hash IS NOT NULL AND last_full_generation <= max_generation)
    )
);
CREATE UNIQUE INDEX uk_resource_publication_scope ON resource_publication_state
    (tenant_id, source_service, scope_key_hash) WHERE delete_flag = 0;
COMMENT ON TABLE resource_publication_state IS '资源 scope 切入共同顺序后持久保留；max 防旧 FULL，last_full 防旧增量，逐键顺序另存 sync_metadata；不自动退回旧协议';

-- -----------------------------------------------------------------------------
-- 31. permission_conflict_rule - 权限冲突规则表（角色互斥 + 权限互斥）
-- -----------------------------------------------------------------------------
CREATE TABLE permission_conflict_rule (
    id                             BIGSERIAL PRIMARY KEY,
    tenant_id                      BIGINT NOT NULL,
    conflict_type                  VARCHAR(16) NOT NULL DEFAULT 'PERM_MUTEX',
    -- PERM_MUTEX 字段
    first_operation_permission_id  BIGINT,
    second_operation_permission_id BIGINT,
    resource_type_value            INT,
    -- ROLE_MUTEX 字段
    first_abstract_role_id         BIGINT,
    second_abstract_role_id        BIGINT,
    description                    VARCHAR(512),
    created_by                     BIGINT,
    updated_by                     BIGINT,
    deleted_by                     BIGINT,
    created_at                     TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at                     TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at                     TIMESTAMPTZ,
    delete_flag                    BIGINT NOT NULL DEFAULT 0
);

-- 权限互斥唯一约束（含 resource_type_value，允许同操作对不同资源类型；NULLS NOT DISTINCT 使 NULL 全局规则也受唯一约束，防并发重复插入）
CREATE UNIQUE INDEX uk_conflict_rule_perm ON permission_conflict_rule (tenant_id, first_operation_permission_id, second_operation_permission_id, resource_type_value) NULLS NOT DISTINCT WHERE conflict_type = 'PERM_MUTEX' AND delete_flag = 0;
-- 角色互斥唯一约束
CREATE UNIQUE INDEX uk_conflict_rule_role ON permission_conflict_rule (tenant_id, first_abstract_role_id, second_abstract_role_id) WHERE conflict_type = 'ROLE_MUTEX' AND delete_flag = 0;

COMMENT ON TABLE permission_conflict_rule IS '冲突规则：ROLE_MUTEX=角色互斥(写入检查拒绝) / PERM_MUTEX=权限互斥(查询时失效+异步通知)。存库时 first_id < second_id';
COMMENT ON COLUMN permission_conflict_rule.conflict_type IS 'ROLE_MUTEX=角色互斥 / PERM_MUTEX=权限互斥';
COMMENT ON COLUMN permission_conflict_rule.first_operation_permission_id IS '互斥操作一（PERM_MUTEX 时使用）';
COMMENT ON COLUMN permission_conflict_rule.second_operation_permission_id IS '互斥操作二（PERM_MUTEX 时使用）';
COMMENT ON COLUMN permission_conflict_rule.resource_type_value IS '资源类型枚举值（PERM_MUTEX 时使用），NULL=所有';
COMMENT ON COLUMN permission_conflict_rule.first_abstract_role_id IS '互斥角色一（ROLE_MUTEX 时使用）';
COMMENT ON COLUMN permission_conflict_rule.second_abstract_role_id IS '互斥角色二（ROLE_MUTEX 时使用）';

-- -----------------------------------------------------------------------------
-- 34. service_credential - 服务凭证表（T-PERM-070 per-service 静态凭证，设计稿
--     docs/design/service-authentication.md §3.1）
--     M2M 服务身份认证的存储面：credential_id 全局唯一（认证先于租户解析——
--     tenantId 由凭证行派生，跨租户同 id 会产生定位歧义=跨租户越权面）；
--     secret 只存带版本的 SHA-256 摘要（高熵随机服务凭证专用），
--     明文仅在签发响应回显一次；同服务多凭证并存支撑轮换（新凭证验证生效后再停旧）。
-- -----------------------------------------------------------------------------
CREATE TABLE service_credential (
    id            BIGSERIAL PRIMARY KEY,
    tenant_id     BIGINT NOT NULL,
    service_code  VARCHAR(128) NOT NULL,   -- 凭证绑定服务（须为 service_config 已注册且 status=1 启用）
    credential_id VARCHAR(64) NOT NULL,    -- 线上传输标识（签发生成：sc- + 22 字符 base64url，16 字节熵）
    secret_hash   VARCHAR(128) NOT NULL,   -- sha256-v1$ + UTF-8 SHA-256 小写 hex（64 字符）
    status        SMALLINT NOT NULL DEFAULT 1,   -- 0=停用 1=启用（停用立即失效）
    rotated_at    TIMESTAMPTZ,             -- 轮换标记（旧凭证停用时记录，供运维追溯轮换时间线）
    expires_at    TIMESTAMPTZ,             -- 过期时间（NULL=永不过期；过期立即失效）
    created_by    BIGINT,
    updated_by    BIGINT,
    deleted_by    BIGINT,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at    TIMESTAMPTZ,
    delete_flag   BIGINT NOT NULL DEFAULT 0
);

CREATE UNIQUE INDEX uk_service_credential ON service_credential (credential_id) WHERE delete_flag = 0;

CREATE INDEX idx_service_credential_service ON service_credential (tenant_id, service_code, status) WHERE delete_flag = 0;

COMMENT ON TABLE service_credential IS '服务凭证：per-service M2M 身份认证（X-Credential-Id + X-Credential-Secret 头，认证链见 service-authentication.md §3.2）。tenantId+serviceCode 均由凭证行派生，消除自报头信任面；同服务多凭证并存支撑轮换';
COMMENT ON COLUMN service_credential.service_code IS '凭证绑定的服务编码（service_config 按 (tenant_id, service_code) 注册，凭证绑定该行；认证前置校验服务注册且启用，停用即拒绝）';
COMMENT ON COLUMN service_credential.credential_id IS '线上传输标识（非自增）：签发生成 sc- + 22 字符 base64url；全局唯一（跨租户）——认证先于租户解析，跨租户同 id = 定位歧义越权面，签发生成器保证 + 全局唯一索引兜底';
COMMENT ON COLUMN service_credential.secret_hash IS 'sha256-v1$ 加完整 secret 的 UTF-8 SHA-256 小写十六进制摘要（64 字符）；固定长度摘要恒定时间比较；旧格式与损坏摘要拒绝，旧凭证须重新签发；明文仅签发响应回显一次，任何通道不可回查';
COMMENT ON COLUMN service_credential.status IS '状态：0=停用 1=启用。停用立即失效（认证链判定）；轮换收尾动作=停旧凭证';
COMMENT ON COLUMN service_credential.rotated_at IS '轮换标记：旧凭证因轮换停用时记录时间，供运维追溯轮换时间线';
COMMENT ON COLUMN service_credential.expires_at IS '过期时间（NULL=永不过期）；到期立即失效，管理面可 update 改期（T-PERM-070 拍板：update 支持 status + expiresAt）';


-- 平台身份独立于租户；以下平台主数据不含 tenant_id，不创建虚构租户。
CREATE TABLE platform_account (
    id BIGSERIAL PRIMARY KEY,
    username VARCHAR(64) NOT NULL,
    name VARCHAR(128) NOT NULL,
    password VARCHAR(100) NOT NULL,
    status SMALLINT NOT NULL DEFAULT 1 CHECK (status IN (0, 1)),
    force_reset_pwd BOOLEAN NOT NULL DEFAULT false,
    credential_version BIGINT NOT NULL DEFAULT 1 CHECK (credential_version > 0),
    created_by BIGINT,
    updated_by BIGINT,
    deleted_by BIGINT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at TIMESTAMPTZ,
    delete_flag BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT uk_platform_account_username UNIQUE (username)
);
COMMENT ON TABLE platform_account IS '独立平台运营账号，同权管理租户和平台账号；不映射为租户用户；首期不提供删除';
COMMENT ON COLUMN platform_account.password IS 'BCrypt 哈希；随机初始或重置密码仅生成响应展示一次';
COMMENT ON COLUMN platform_account.credential_version IS '平台凭据代次；密码重置或停用时递增，令牌会话必须匹配当前值';

CREATE TABLE sys_tenant (
    id BIGSERIAL PRIMARY KEY,
    code VARCHAR(64) NOT NULL CHECK (code ~ '^[a-z][a-z0-9-]{0,63}$'),
    name VARCHAR(128) NOT NULL,
    status SMALLINT NOT NULL DEFAULT 1 CHECK (status IN (0, 1)),
    session_epoch BIGINT NOT NULL DEFAULT 1 CHECK (session_epoch > 0),
    gate_revision BIGINT NOT NULL DEFAULT 1 CHECK (gate_revision > 0),
    admin_user_id BIGINT,
    created_by BIGINT,
    updated_by BIGINT,
    deleted_by BIGINT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at TIMESTAMPTZ,
    delete_flag BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT uk_sys_tenant_code UNIQUE (code)
);
COMMENT ON TABLE sys_tenant IS '平台运营的租户注册表；首次部署为空，全部租户通过运营入口开通；编码不可修改或复用，首期不提供删除';
COMMENT ON COLUMN sys_tenant.admin_user_id IS '开通时创建的首管理员 sys_user.id；开通事务提交前必须完成绑定，平台重置仅能作用于此账号';
COMMENT ON COLUMN sys_tenant.session_epoch IS '租户会话代次；停用递增，恢复不回退，用户会话与 OAuth2 链必须匹配';
COMMENT ON COLUMN sys_tenant.gate_revision IS '门禁代次；每次启停状态变更（1→0 与 0→1）递增，Redis 门禁记录只接受更大代次的写入';
COMMENT ON COLUMN sys_tenant.created_by IS '创建租户的平台账号 ID，不是租户用户 ID';
COMMENT ON COLUMN sys_tenant.updated_by IS '更新租户的平台账号 ID，不是租户用户 ID';

CREATE TABLE platform_audit_log (
    id BIGSERIAL PRIMARY KEY,
    operator_id BIGINT,
    operator_name VARCHAR(64),
    target_tenant_id BIGINT,
    target_type VARCHAR(64) NOT NULL,
    target_id VARCHAR(128),
    action VARCHAR(64) NOT NULL,
    outcome VARCHAR(16) NOT NULL CHECK (outcome IN ('SUCCESS', 'FAILURE', 'PENDING')),
    summary VARCHAR(512),
    request_id VARCHAR(64) NOT NULL,
    ip_address VARCHAR(64),
    request_url VARCHAR(256),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_platform_audit_time ON platform_audit_log (created_at DESC, id DESC);
CREATE INDEX idx_platform_audit_tenant ON platform_audit_log (target_tenant_id, created_at DESC);
CREATE INDEX idx_platform_audit_operator ON platform_audit_log (operator_id, created_at DESC);
COMMENT ON TABLE platform_audit_log IS '平台独立审计，永久保留、不软删除；关键数据库变更与成功审计同事务；不记录密码、哈希、密钥或请求体';
COMMENT ON COLUMN platform_audit_log.operator_id IS '真实平台账号 ID；匿名登录失败或首次安装可为空，不冒充租户用户';
COMMENT ON COLUMN platform_audit_log.target_tenant_id IS '被操作租户；平台账号自身管理或平台登录事件可为空';
COMMENT ON COLUMN platform_audit_log.action IS '大写事件码；数据库启用登记与 Redis 门禁就绪分别表达，不能把未就绪记为访问恢复';

-- 租户基础种子唯一来源；仅由开通事务显式调用，不在执行 DDL 时创建租户数据。
CREATE FUNCTION initialize_tenant_baseline(p_tenant_id BIGINT) RETURNS VOID
LANGUAGE plpgsql AS $tenant_baseline$
BEGIN
    IF p_tenant_id IS NULL OR p_tenant_id <= 0 THEN
        RAISE EXCEPTION 'tenant id must be positive' USING ERRCODE = '22023';
    END IF;

INSERT INTO type_definition (tenant_id, type_key, type_code, type_value, name, is_system, sort_order, created_by, created_at, updated_at) VALUES
    -- user_type（USER=外部人员 / SERVICE=外部服务 / LOCAL_USER=本地访问主体，
    --   access.application 本地投影以 LOCAL_USER 作为 subjectTypeCode 维护 abstract_user，必须可解析）
    (p_tenant_id, 'user_type', 'USER',        1, '人员', true, 1, 0, now(), now()),
    (p_tenant_id, 'user_type', 'SERVICE',     2, '服务', true, 2, 0, now(), now()),
    (p_tenant_id, 'user_type', 'LOCAL_USER',  3, '本地用户', true, 3, 0, now(), now()),
    -- role_type（RoleType 枚举权威值：4 留空不可用；5=原分组角色已退役不复用，T-ACCESS-170）
    (p_tenant_id, 'role_type', 'ORG',        1, '组织',     true, 1, 0, now(), now()),
    (p_tenant_id, 'role_type', 'POSITION',   2, '职位',     true, 2, 0, now(), now()),
    (p_tenant_id, 'role_type', 'PERSONAL',   3, '个人',     true, 3, 0, now(), now()),
    (p_tenant_id, 'role_type', 'BASIC_ROLE', 6, '基本角色', true, 6, 0, now(), now()),
    -- resource_type（T-ACCESS-016 §13.1 终态：五组管理类型已并入 USER/ROLE/MENU/
    --   SYSTEM_CONFIG/ORG，ADMIN_SYNC_TASK 删除；
    --   退役值 16/17/18/19/20/21/22/24/25/26/28/30/31 不复用；全表见文件头部终值分配表）
    (p_tenant_id, 'resource_type', 'MENU',                1,  '菜单',         true,  1, 0, now(), now()),
    (p_tenant_id, 'resource_type', 'BUTTON',              2,  '按钮',         true,  2, 0, now(), now()),
    (p_tenant_id, 'resource_type', 'API',                 3,  'API接口',      true,  3, 0, now(), now()),
    (p_tenant_id, 'resource_type', 'DATA',                4,  '数据',         true,  4, 0, now(), now()),
    (p_tenant_id, 'resource_type', 'ROLE',                5,  '角色',         true,  5, 0, now(), now()),
    (p_tenant_id, 'resource_type', 'USER',                6,  '用户',         true,  6, 0, now(), now()),
    (p_tenant_id, 'resource_type', 'RESOURCE',            7,  '资源实体',     true,  7, 0, now(), now()),
    (p_tenant_id, 'resource_type', 'SERVICE',             8,  '服务配置',     true,  8, 0, now(), now()),
    (p_tenant_id, 'resource_type', 'DOMAIN',              9,  '业务域',       true,  9, 0, now(), now()),
    (p_tenant_id, 'resource_type', 'TYPE_DEFINITION',    10,  '类型定义',     true, 10, 0, now(), now()),
    (p_tenant_id, 'resource_type', 'SYSTEM_CONFIG',      11,  '系统配置',     true, 11, 0, now(), now()),
    (p_tenant_id, 'resource_type', 'OPERATION',          12,  '操作权限',     true, 12, 0, now(), now()),
    (p_tenant_id, 'resource_type', 'CONDITION',          13,  '权限条件',     true, 13, 0, now(), now()),
    (p_tenant_id, 'resource_type', 'CONFLICT_RULE',      14,  '冲突规则',     true, 14, 0, now(), now()),
    (p_tenant_id, 'resource_type', 'DEPENDENCY',         15,  '资源依赖',     true, 15, 0, now(), now()),
    (p_tenant_id, 'resource_type', 'ADMIN_OAUTH2_CLIENT', 23, 'OAuth2客户端', true, 23, 0, now(), now()),
    (p_tenant_id, 'resource_type', 'ADMIN_ORG_TREE_CONFIG', 27, '组织树配置', true, 27, 0, now(), now()),
    (p_tenant_id, 'resource_type', 'ORG',                29, '组织管理',     true, 29, 0, now(), now());

UPDATE type_definition
SET managed_mode = 'SYNC',
    sync_source_service = 'access-service'
WHERE tenant_id = p_tenant_id AND type_key = 'resource_type'
  AND type_code IN ('USER', 'ORG', 'MENU', 'ROLE', 'TYPE_DEFINITION', 'CONDITION', 'API');

INSERT INTO operation_permission (tenant_id, resource_type, code, name, created_by, updated_by, delete_flag)
SELECT p_tenant_id, td.type_value, ops.code, ops.name, 0, 0, 0
FROM type_definition td
CROSS JOIN (VALUES
    ('CREATE', '创建'),
    ('VIEW',   '查看'),
    ('UPDATE', '更新'),
    ('DELETE', '删除')
) AS ops(code, name)
WHERE td.tenant_id = p_tenant_id AND td.type_key = 'resource_type' AND td.delete_flag = 0
ON CONFLICT (tenant_id, resource_type, code) WHERE resource_type IS NOT NULL AND delete_flag = 0 DO NOTHING;

INSERT INTO operation_permission (tenant_id, resource_type, code, name, created_by, updated_by, delete_flag) VALUES
    (p_tenant_id, 29, 'CREATE_POSITION',     '创建岗位',       0, 0, 0),
    (p_tenant_id, 29, 'UPDATE_POSITION',     '编辑/移动/启停岗位', 0, 0, 0),
    (p_tenant_id, 29, 'DELETE_POSITION',     '删除岗位',       0, 0, 0),
    (p_tenant_id, 29, 'ASSIGN_POSITION_USER','岗位用户挂载/卸载/设主', 0, 0, 0),
    (p_tenant_id, 29, 'MANAGE_MEMBER',       '管理组织成员',   0, 0, 0),
    (p_tenant_id, 29, 'VIEW_POSITION',       '查看岗位',       0, 0, 0),
    -- USER(6)：启停 + 重置密码（用户列表查看由 CRUD 预置 VIEW 覆盖）
    (p_tenant_id, 6,  'ENABLE',              '启用/禁用用户',  0, 0, 0),
    (p_tenant_id, 6,  'RESET_PASSWORD',      '重置密码',       0, 0, 0),
    -- ADMIN_ORG_TREE_CONFIG(27)：切换默认树/单关联
    (p_tenant_id, 27, 'TOGGLE',              '切换默认树/单关联', 0, 0, 0),
    -- ROLE(5)：双层门禁关键操作码（权限中心内部角色管理）
    (p_tenant_id, 5,  'MANAGE',              '管理',           0, 0, 0)
ON CONFLICT (tenant_id, resource_type, code) WHERE resource_type IS NOT NULL AND delete_flag = 0 DO NOTHING;

INSERT INTO operation_permission (tenant_id, resource_type, code, name, created_by, updated_by, delete_flag) VALUES
    -- ROLE(5)：角色分配/撤销
    (p_tenant_id, 5,  'ASSIGN',             '分配角色',         0, 0, 0),
    (p_tenant_id, 5,  'REVOKE',             '撤销角色',         0, 0, 0),
    -- RESOURCE(7)：更新/删除资源实体门禁
    (p_tenant_id, 7,  'MANAGE',             '管理资源实体',     0, 0, 0),
    -- SERVICE(8)：服务配置/API 映射/接口同步
    (p_tenant_id, 8,  'MANAGE',             '管理服务配置',     0, 0, 0),
    (p_tenant_id, 8,  'MANAGE_API_MAPPING', '管理API映射',      0, 0, 0),
    (p_tenant_id, 8,  'SYNC_INTERFACE',     '同步服务接口',     0, 0, 0),
    -- TYPE_DEFINITION(10)：更新/删除类型定义门禁
    (p_tenant_id, 10, 'MANAGE',             '管理类型定义',     0, 0, 0),
    -- SYSTEM_CONFIG(11)：系统配置/业务域/域配置管理门禁
    (p_tenant_id, 11, 'MANAGE',             '管理系统配置',     0, 0, 0),
    -- OPERATION(12)：更新/删除操作权限门禁
    (p_tenant_id, 12, 'MANAGE',             '管理操作权限',     0, 0, 0),
    -- API(3)：历史 API 操作编码——API 独立授权已随 T-ACCESS-062 退役，本行仅用于识别并拒绝
    -- API:ACCESS 形态的准入要求（ApiMappingWriteDomainServiceImpl 守卫），不再参与任何授权判定
    (p_tenant_id, 3,  'ACCESS',             '访问接口',         0, 0, 0)
ON CONFLICT (tenant_id, resource_type, code) WHERE resource_type IS NOT NULL AND delete_flag = 0 DO NOTHING;

-- 操作蕴含种子边（T-ACCESS-172）：写类操作覆盖同类型 VIEW；读类操作
-- （CREATE、VIEW、VIEW_POSITION、ACCESS）无出边，由管理员按需显式配置。
INSERT INTO operation_implication (tenant_id, resource_type, parent_op_id, implied_op_id, created_by)
SELECT p.tenant_id, p.resource_type, p.id, v.id, 0
FROM operation_permission p
JOIN operation_permission v
  ON v.tenant_id = p.tenant_id AND v.resource_type = p.resource_type
 AND v.code = 'VIEW' AND v.delete_flag = 0
WHERE p.tenant_id = p_tenant_id AND p.delete_flag = 0
  AND p.code IN ('UPDATE', 'DELETE',
                 'CREATE_POSITION', 'UPDATE_POSITION', 'DELETE_POSITION', 'ASSIGN_POSITION_USER', 'MANAGE_MEMBER',
                 'ENABLE', 'RESET_PASSWORD', 'TOGGLE',
                 'MANAGE', 'ASSIGN', 'REVOKE', 'MANAGE_API_MAPPING', 'SYNC_INTERFACE')
ON CONFLICT (tenant_id, resource_type, parent_op_id, implied_op_id) DO NOTHING;
END;
$tenant_baseline$;
