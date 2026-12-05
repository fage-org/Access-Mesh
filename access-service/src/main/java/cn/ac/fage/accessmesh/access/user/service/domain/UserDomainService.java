package cn.ac.fage.accessmesh.access.user.service.domain;

import cn.ac.fage.accessmesh.access.user.entity.SysUser;

import java.util.List;
import java.util.Set;

/**
 * 用户领域服务接口
 * <p>
 * 封装用户实体的核心领域逻辑，提供批量查询、软删除、状态管理等操作。
 * 用于跨多个业务场景的用户数据操作，避免业务层直接操作 Mapper。
 * 所有方法均遵循租户隔离原则，确保多租户数据安全。
 * </p>
 */
public interface UserDomainService {

    /**
     * 查询有效的用户实体
     * <p>
     * 查询未删除且属于指定租户的用户记录。
     * 用于需要精确验证用户存在性的场景。
     * </p>
     *
     * @param tenantId 租户ID，用于多租户隔离
     * @param userId   用户ID
     * @return 用户实体，不存在或已删除返回 null
     */
    SysUser selectValidById(Long tenantId, Long userId);

    /**
     * 批量查询有效的用户实体
     * <p>
     * 批量查询未删除且属于指定租户的用户记录。
     * 用于批量加载用户信息避免 N+1 查询问题。
     * </p>
     *
     * @param tenantId 租户ID，用于多租户隔离
     * @param userIds  用户ID集合
     * @return 用户实体列表，不存在的ID会被忽略
     */
    List<SysUser> selectValidByIds(Long tenantId, Set<Long> userIds);

    /**
     * 批量软删除用户
     * <p>
     * 将用户的 delete_flag 设置为用户ID，deleted_at 设置为当前时间。
     * 用于批量删除场景，保留数据记录便于审计追溯。
     * </p>
     *
     * @param tenantId 租户ID，用于多租户隔离
     * @param userIds  待删除的用户ID列表
     */
    void softDeleteBatch(Long tenantId, List<Long> userIds);

    /**
     * 批量更新用户状态
     * <p>
     * 批量启用或停用用户账号。
     * 用于批量状态管理场景，如批量启用新员工账号。
     * </p>
     *
     * @param tenantId 租户ID，用于多租户隔离
     * @param userIds  待更新的用户ID列表
     * @param status   目标状态（1=启用，0=停用）
     */
    void batchUpdateStatus(Long tenantId, List<Long> userIds, Integer status);

    /**
     * 根据用户名查询用户
     * <p>
     * 通过用户名查找用户，用于登录验证和唯一性检查。
     * </p>
     *
     * @param tenantId 租户ID，用于多租户隔离
     * @param username 用户名
     * @return 用户实体，不存在返回 null
     */
    SysUser findByUsername(Long tenantId, String username);

    /**
     * 按用户名加行锁读取用户（FOR UPDATE，事务内调用）。
     * <p>
     * 登录「验密→签发」与 resetPassword「改密→吊销」的串行化边界（2026-10-06 复评轮拍板）：
     * 行锁持续到事务提交，交错两侧其一必然看到对方已提交的结果——重置先提交则旧密码
     * 按新哈希校验失败，登录先提交则重置的 logout 覆盖其后签发的会话。锁持有期间占用
     * 数据库连接，仅用于登录关键段，禁作普通查询。
     * </p>
     *
     * @param tenantId 租户ID，用于多租户隔离
     * @param username 用户名
     * @return 用户实体，不存在返回 null
     */
    SysUser lockValidByUsername(Long tenantId, String username);

    /**
     * 按主键行锁读有效用户（FOR UPDATE）。
     * <p>
     * 2026-10-06 逐任务评审 P2（行锁串行化拍板延伸，同 {@link #lockValidByUsername}）：
     * OAuth2 authorize 签发关键段使用——行锁持续到事务提交，与 resetPassword 的 UPDATE
     * 行锁互斥，交错两侧其一必见对方已提交结果（配合锁窗内会话复核，关闭「在途授权经已
     * 吊销会话签出新代际链」窗口）。锁持有期间占用数据库连接，仅用于签发关键段，禁作普通查询。
     * </p>
     *
     * @param tenantId 租户ID，用于多租户隔离
     * @param userId   用户主键
     * @return 用户实体，不存在返回 null
     */
    SysUser lockValidById(Long tenantId, Long userId);

    /**
     * 判断用户是否处于活跃状态（认证入口共享判定，T-ACCESS-160）
     * <p>
     * 活跃 = 用户存在、已启用（status=1）且未处于强制重置密码状态。OAuth2 已签发令牌入口
     * （{@code RequestContextInterceptor}）与授权码签发（含授权预览）、兑换及刷新令牌路径（{@code OAuth2AppServiceImpl}）
     * 共用本方法，停用形态的增减只改这一处；各入口的拒绝形态（HTTP 状态、错误码、失败日志）
     * 仍由调用方决定。纯内存判断，不访问数据库：用户行须由调用方经 {@link #selectValidById}、
     * {@link #lockValidById} 等有效读取取得。
     * </p>
     *
     * @param user 用户实体；有效读取未命中时传 null
     * @return 活跃返回 true；用户不存在、未启用或处于强制重置密码状态返回 false
     */
    boolean isActive(SysUser user);

    /**
     * 根据手机号查询用户
     * <p>
     * 通过手机号查找用户，用于手机号唯一性校验（短信登录已删除，历史调用面不复存在）。
     * </p>
     *
     * @param tenantId 租户ID，用于多租户隔离
     * @param phone    手机号
     * @return 用户实体，不存在返回 null
     */
    SysUser findByPhone(Long tenantId, String phone);

    /**
     * 检查用户名是否已存在
     * <p>
     * 验证用户名的唯一性，用于用户注册时的前置校验。
     * </p>
     *
     * @param tenantId 租户ID，用于多租户隔离
     * @param username 用户名
     * @return 用户名已存在返回 true，不存在返回 false
     */
    boolean existsByUsername(Long tenantId, String username);

    /**
     * 检查手机号是否已存在
     * <p>
     * 验证手机号的唯一性，用于用户注册时的前置校验。
     * </p>
     *
     * @param tenantId 租户ID，用于多租户隔离
     * @param phone    手机号
     * @return 手机号已存在返回 true，不存在返回 false
     */
    boolean existsByPhone(Long tenantId, String phone);

    /**
     * 批量查询已存在的用户名
     * <p>
     * 从给定的用户名集合中筛选出已存在的用户名。
     * 用于批量创建用户时的唯一性批量校验。
     * </p>
     *
     * @param tenantId  租户ID，用于多租户隔离
     * @param usernames 用户名集合
     * @return 已存在的用户名集合
     */
    Set<String> findExistingUsernames(Long tenantId, Set<String> usernames);

    /**
     * 批量查询已存在的手机号
     * <p>
     * 从给定的手机号集合中筛选出已存在的手机号。
     * 用于批量创建用户时的唯一性批量校验。
     * </p>
     *
     * @param tenantId 租户ID，用于多租户隔离
     * @param phones   手机号集合
     * @return 已存在的手机号集合
     */
    Set<String> findExistingPhones(Long tenantId, Set<String> phones);

    /**
     * 插入单个用户并回填主键。
     *
     * @param user 用户实体
     */
    void insert(SysUser user);

    /**
     * 更新用户可变字段。
     *
     * @param user 用户实体
     */
    void update(SysUser user);
}