-- 租户门禁单键协议：不调用 INFO、不使用多键命令，单机、哨兵、Redis Cluster 与禁用 INFO 的托管 Redis 均可执行。
-- 值为 {status}|{session_epoch}|{gate_revision}，每次写入都带过期时间（ARGV[5]，毫秒）。
-- BLOCK   状态变更在数据库租户行锁内写入预阻断记录（无条件）。
-- PUBLISH 数据库提交后的条件发布：现存记录代次不小于本次即拒绝，旧发布不能覆盖新状态或同代次的预阻断。
-- REPAIR 持行锁核对数据库事实后的修复：额外允许用同代次的已提交事实替换预阻断记录。
local pattern = '^[1-9][0-9]*$'
local longMax = '9223372036854775807'
local function greaterDigits(left, right)
    for i = 1, #left do
        local a, b = string.byte(left, i), string.byte(right, i)
        if a ~= b then return a > b end
    end
    return false
end
-- 正整数且不超出有符号 64 位范围；溢出的代次不是可信记录
local function positiveLong(value)
    if value == nil or not string.match(value, pattern) then return false end
    return #value < #longMax or (#value == #longMax and not greaterDigits(value, longMax))
end
local key = KEYS[1]
local operation = ARGV[1]
local status = ARGV[2]
local epoch = ARGV[3]
local revision = ARGV[4]
if not positiveLong(epoch) or not positiveLong(revision) then
    return redis.error_reply('invalid tenant gate number')
end
if operation == 'BLOCK' then
    if status ~= 'BLOCKED' then return redis.error_reply('invalid tenant gate block status') end
    redis.call('SET', key, status .. '|' .. epoch .. '|' .. revision, 'PX', ARGV[5])
    return 'BLOCKED'
end
if (operation ~= 'PUBLISH' and operation ~= 'REPAIR') or (status ~= 'ENABLED' and status ~= 'DISABLED') then
    return redis.error_reply('unknown tenant gate operation')
end
local current = redis.pcall('GET', key)
if current and type(current) == 'string' then
    local currentStatus, currentEpoch, currentRevision = string.match(current, '^([^|]+)|([^|]+)|([^|]+)$')
    local valid = currentStatus ~= nil
        and (currentStatus == 'ENABLED' or currentStatus == 'DISABLED' or currentStatus == 'BLOCKED')
        and positiveLong(currentEpoch) and positiveLong(currentRevision)
    if valid then
        -- 代次按十进制字符串比较：先比位数再逐字节比较，不经 Lua 数值转换，超出 2^53 仍然精确。
        local greater = #revision > #currentRevision
            or (#revision == #currentRevision and greaterDigits(revision, currentRevision))
        local replaceBlocked = operation == 'REPAIR' and currentStatus == 'BLOCKED' and revision == currentRevision
        if not greater and not replaceBlocked then return 'REJECTED' end
    end
end
redis.call('SET', key, status .. '|' .. epoch .. '|' .. revision, 'PX', ARGV[5])
return 'PUBLISHED'
