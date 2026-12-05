package cn.ac.fage.accessmesh.common.cache;

import cn.ac.fage.accessmesh.common.cache.impl.CaffeineLocalCacheStore;
import cn.ac.fage.accessmesh.common.cache.impl.RedissonBucketStore;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class CacheAutoConfigurationTest {

    @Test
    void shouldReuseAHostMapperDeclaredAsObjectMapper() {
        ObjectMapper hostMapper = JsonMapper.builder().build();
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(ObjectMapper.class, () -> hostMapper);
            context.register(CacheAutoConfiguration.class);
            context.refresh();
            assertEquals(1, context.getBeanNamesForType(ObjectMapper.class).length);
            assertSame(hostMapper, context.getBean(ObjectMapper.class));
        }
    }

    @Test
    void cacheObjectMapperShouldUseUtcTimezone() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.register(CacheAutoConfiguration.class);
            context.refresh();

            ObjectMapper mapper = context.getBean(ObjectMapper.class);

            // T-ACCESS-024：时间序列化统一 UTC。LocalDateTime 本身无时区（ISO 无偏移），
            // setTimeZone(UTC) 是对未来引入 Date 等带时区类型的防御性兜底
            assertEquals("UTC", mapper.serializationConfig().getTimeZone().getID());
        }
    }

    @Test
    void cacheServiceShouldFallbackToL1OnlyWhenRedissonStoresAreUnavailable() throws Exception {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.register(CacheAutoConfiguration.class);
            context.refresh();

            CacheService cacheService = context.getBean(CacheService.class);

            assertNotNull(cacheService);
            assertEquals(1, context.getBeanNamesForType(CacheService.class).length);
            assertNull(readField(cacheService, "l2OnlyStore"));
            assertInstanceOf(CaffeineLocalCacheStore.class, readField(cacheService, "l1OnlyStore"));
        }
    }

    @Test
    void cacheServiceShouldUseRedissonStoresWhenAvailable() throws Exception {
        RedissonClient redisson = mock(RedissonClient.class);
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(SimpleMeterRegistry.class, SimpleMeterRegistry::new);
            context.registerBean(RedissonClient.class, () -> redisson);
            context.register(CacheAutoConfiguration.class);
            context.register(RedissonCacheAutoConfiguration.class);
            context.refresh();

            CacheService cacheService = context.getBean(CacheService.class);

            assertNotNull(cacheService);
            assertEquals(1, context.getBeanNamesForType(CacheService.class).length);
            assertInstanceOf(RedissonBucketStore.class, readField(cacheService, "l2OnlyStore"));
            assertInstanceOf(CaffeineLocalCacheStore.class, readField(cacheService, "l1OnlyStore"));
        }
    }

    /**
     * L1_L2 复合模式与 RTopic 跨实例 L1 失效广播已删除（T-ACCESS-166）：Redisson 可用时也只装配
     * L2 存储，不再订阅失效 topic。
     */
    @Test
    void redissonAvailableShouldNotSubscribeAnyCacheInvalidationTopic() {
        RedissonClient redisson = mock(RedissonClient.class);
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(SimpleMeterRegistry.class, SimpleMeterRegistry::new);
            context.registerBean(RedissonClient.class, () -> redisson);
            context.register(CacheAutoConfiguration.class);
            context.register(RedissonCacheAutoConfiguration.class);
            context.refresh();

            context.getBean(CacheService.class);
            verify(redisson, never()).getTopic(anyString());
        }
    }

    private Object readField(Object target, String fieldName) throws Exception {
        Field field = DefaultCacheService.class.getDeclaredField(fieldName);
        field.setAccessible(true);
        return field.get(target);
    }
}
