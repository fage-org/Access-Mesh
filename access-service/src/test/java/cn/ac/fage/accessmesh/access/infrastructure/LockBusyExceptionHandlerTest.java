package cn.ac.fage.accessmesh.access.infrastructure;

import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.common.enums.GlobalErrorCode;
import cn.ac.fage.accessmesh.common.exception.GlobalExceptionHandler;
import cn.ac.fage.accessmesh.common.lock.LockBusyException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 事务锁等待超时的 HTTP 映射回归锁（T-ACCESS-166）。
 * <p>
 * 走 MockMvc standalone（仓库先例 QueryValidationExceptionHandlerTest）：stub 控制器经真实抛出路径
 * 触发，common 兜底 advice 排在前——{@code @Order(0)} 是承重件，摘除即被 Exception 兜底吞成 500。
 * </p>
 */
class LockBusyExceptionHandlerTest {

    @RestController
    static class StubController {

        @PostMapping("/stub/lock-busy")
        public void trigger() {
            throw new LockBusyException("accessmesh:tree-write-lock:3:1", Duration.ofSeconds(10));
        }
    }

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new StubController())
            .setControllerAdvice(new GlobalExceptionHandler(), new LockBusyExceptionHandler())
            .build();
    }

    @Test
    void lockBusyMustMapToHttp409WithConcurrencyBusyEnvelope() throws Exception {
        mockMvc.perform(post("/stub/lock-busy").contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value(AccessErrorCode.LOCK_BUSY.getCode()))
            .andExpect(jsonPath("$.message").value(AccessErrorCode.LOCK_BUSY.getMessage()))
            .andExpect(jsonPath("$.data").doesNotExist());
    }

    @Test
    void lockBusyEnvelopeMustNotLeakInternalLockKey() throws Exception {
        mockMvc.perform(post("/stub/lock-busy").contentType(MediaType.APPLICATION_JSON).content("{}"))
            // 对外只回友好提示：锁键（含租户与树编号）只进日志，不出现在响应体
            .andExpect(content().string(not(containsString("tree-write-lock"))))
            // 不是系统错误：不落 500/99999 兜底
            .andExpect(jsonPath("$.code").value(not(equalTo(GlobalErrorCode.SYSTEM_ERROR.code()))));
    }
}
