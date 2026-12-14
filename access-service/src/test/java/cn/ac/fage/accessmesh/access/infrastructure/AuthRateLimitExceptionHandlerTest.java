package cn.ac.fage.accessmesh.access.infrastructure;

import cn.ac.fage.accessmesh.access.auth.security.AuthRateLimitedException;
import cn.ac.fage.accessmesh.access.auth.security.AuthRateLimitUnavailableException;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.common.enums.GlobalErrorCode;
import cn.ac.fage.accessmesh.common.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 认证限流两种拒绝的 HTTP 映射回归锁（T-ACCESS-182）。
 * <p>
 * 走 MockMvc standalone（仓库先例 LockBusyExceptionHandlerTest）：stub 控制器经真实抛出路径触发，
 * common 兜底 advice 排在前——{@code @Order(0)} 是承重件，摘除即被 Exception 兜底吞成 500。
 * </p>
 */
class AuthRateLimitExceptionHandlerTest {

    @RestController
    static class StubController {

        @PostMapping("/stub/rate-limited")
        public void rateLimited() {
            throw new AuthRateLimitedException(30);
        }

        @PostMapping("/stub/rate-unavailable")
        public void rateUnavailable() {
            throw new AuthRateLimitUnavailableException(new IllegalStateException("redis detail"));
        }
    }

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new StubController())
            .setControllerAdvice(new GlobalExceptionHandler(), new AuthRateLimitExceptionHandler())
            .build();
    }

    @Test
    void rateLimitedMustMapToHttp429WithRetryAfterAndFixedCode() throws Exception {
        mockMvc.perform(post("/stub/rate-limited").contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isTooManyRequests())
            .andExpect(header().string("Retry-After", "30"))
            .andExpect(jsonPath("$.code").value(AccessErrorCode.AUTH_RATE_LIMITED.getCode()))
            .andExpect(jsonPath("$.message").value(AccessErrorCode.AUTH_RATE_LIMITED.getMessage()))
            .andExpect(jsonPath("$.data").doesNotExist());
    }

    @Test
    void rateLimitedEnvelopeMustNotExposeInternalDetails() throws Exception {
        mockMvc.perform(post("/stub/rate-limited").contentType(MediaType.APPLICATION_JSON).content("{}"))
            // 对外只有固定文案：异常内部消息、限流键与阈值都不出现在响应体
            .andExpect(content().string(not(org.hamcrest.Matchers.containsString("retryAfterSeconds"))))
            .andExpect(content().string(not(org.hamcrest.Matchers.containsString("auth-rate"))))
            .andExpect(jsonPath("$.code").value(not(equalTo(GlobalErrorCode.SYSTEM_ERROR.code()))));
    }

    @Test
    void rateUnavailableMustMapToHttp503InsteadOfSystemFallback() throws Exception {
        mockMvc.perform(post("/stub/rate-unavailable").contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isServiceUnavailable())
            .andExpect(header().doesNotExist("Retry-After"))
            .andExpect(jsonPath("$.code").value(503))
            .andExpect(jsonPath("$.message").value(AuthRateLimitExceptionHandler.UNAVAILABLE_MESSAGE))
            .andExpect(content().string(not(org.hamcrest.Matchers.containsString("redis detail"))));
    }
}
