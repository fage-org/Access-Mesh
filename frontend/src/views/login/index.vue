<script setup lang="ts">
import { oauthReturnTarget } from "@/views/oauth-consent/flow";
import Motion from "./utils/motion";
import { useRouter } from "vue-router";
import { message } from "@/utils/message";
import { loginRules } from "./utils/rule";
import { ref, reactive, toRaw, onMounted } from "vue";
import { debounce } from "@pureadmin/utils";
import { useNav } from "@/layout/hooks/useNav";
import { useEventListener } from "@vueuse/core";
import type { FormInstance } from "element-plus";
import { useLayout } from "@/layout/hooks/useLayout";
import { getCaptcha } from "@/api/auth";
import { authEntryErrorMessage, isRateLimitRejection } from "@/api/_envelope";
import { useUserStoreHook } from "@/store/modules/user";
import { initRouter, getTopMenu } from "@/router/utils";
import { resolveLoginMessages } from "./utils/messages";
import { bg, avatar, illustration } from "./utils/static";
import { useRenderIcon } from "@/components/ReIcon/src/hooks";
import { useDataThemeChange } from "@/layout/hooks/useDataThemeChange";

import dayIcon from "@/assets/svg/day.svg?component";
import darkIcon from "@/assets/svg/dark.svg?component";
import Lock from "~icons/ri/lock-fill";
import User from "~icons/ri/user-3-fill";
import Cyanpass from "~icons/ri/shield-keyhole-line";

defineOptions({
  name: "Login"
});

const router = useRouter();
const loading = ref(false);
const disabled = ref(false);
const ruleFormRef = ref<FormInstance>();

const { initStorage } = useLayout();
initStorage();

const { dataTheme, overallStyle, dataThemeChange } = useDataThemeChange();
dataThemeChange(overallStyle.value);
const { title } = useNav();

const ruleForm = reactive({
  tenantCode: "",
  username: "",
  password: "",
  captchaCode: ""
});

/** 当前验证码 ID（后端一次性消费，登录失败后必须刷新） */
const captchaId = ref("");
/** 验证码图片（base64，后端已含 data:image/png;base64, 前缀） */
const captchaImage = ref("");

/** 拉取/刷新验证码：页面加载与每次进入业务处理的登录失败后调用（被限流拒绝的登录不消费验证码，不重拉） */
const refreshCaptcha = async () => {
  captchaId.value = "";
  ruleForm.captchaCode = "";
  try {
    const { captchaId: id, image } = await getCaptcha();
    captchaId.value = id;
    captchaImage.value = image;
  } catch (error) {
    // 旧验证码已随 captchaId 一起失效：清掉旧图片回到可点击的占位，不留「看着有图、提交却无效」的状态
    captchaImage.value = "";
    // 验证码入口按 IP 限流（HTTP 429）与认证服务不可用（HTTP 503）有专门提示（T-ACCESS-182）
    message(
      authEntryErrorMessage(
        error,
        "captcha",
        "验证码获取失败，请检查服务后点击图片重试"
      ),
      { type: "error" }
    );
  }
};

onMounted(refreshCaptcha);

const onLogin = async (formEl: FormInstance | undefined) => {
  if (!formEl) return;
  await formEl.validate(valid => {
    if (valid) {
      loading.value = true;
      useUserStoreHook()
        .loginByUsername({
          tenantCode: ruleForm.tenantCode,
          username: ruleForm.username,
          password: ruleForm.password,
          captchaId: captchaId.value,
          captchaCode: ruleForm.captchaCode
        })
        .then(() => {
          // 获取后端路由
          return initRouter().then(() => {
            disabled.value = true;
            router
              .push(
                oauthReturnTarget(router.currentRoute.value.query.returnTo) ??
                  getTopMenu(true).path
              )
              .then(() => {
                // 登录成功提示语义（T-FE-049 半成功诚实提示）：菜单/权限加载失败或
                // 账号无菜单时不弹 success，如实 warning 告知（纯函数提取，spec 锁分支）。
                // forceResetPwd 不再提示（T-FE-046）：登录响应标记写入 userKey 后由
                // 路由守卫阻断至 /change-password，改密成功才放行
                const userStore = useUserStoreHook();
                for (const toast of resolveLoginMessages({
                  menusCount: userStore.menus.length,
                  menuLoadFailed: userStore.menuLoadFailed
                })) {
                  message(toast.text, { type: toast.type });
                }
              })
              .finally(() => (disabled.value = false));
          });
        })
        .catch((error: unknown) => {
          // 业务失败（HTTP 200 + code≠200，经 unwrap 抛 RequestError）展示后端 message：
          // 锁定期内无论密码对错都是 10004 临时锁定提示（后端先判锁再验密）；
          // 登录限流（HTTP 429）与认证服务不可用（HTTP 503）由 authEntryErrorMessage 给出
          // 专门提示与重试引导，不透出 axios 默认错误串（T-ACCESS-182）。
          // 验证码一次性消费，进入业务处理的失败均刷新——返回 promise 使 loading 覆盖刷新过程，
          // 期间按钮不可重复提交（评审修复：避免慢网下用已消费旧码立即重试）。
          // 被限流拒绝（HTTP 429，或限流器不可用的 HTTP 503）时后端没有消费验证码：保留当前验证码不重拉
          message(authEntryErrorMessage(error, "login", "登录失败"), {
            type: "error"
          });
          return isRateLimitRejection(error) ? undefined : refreshCaptcha();
        })
        .finally(() => (loading.value = false));
    }
  });
};

const immediateDebounce: any = debounce(
  formRef => onLogin(formRef),
  1000,
  true
);

useEventListener(document, "keydown", ({ code }) => {
  if (
    ["Enter", "NumpadEnter"].includes(code) &&
    !disabled.value &&
    !loading.value
  )
    immediateDebounce(ruleFormRef.value);
});
</script>

<template>
  <div class="select-none">
    <img :src="bg" class="wave" />
    <div class="flex-c absolute right-5 top-3">
      <!-- 主题 -->
      <el-switch
        v-model="dataTheme"
        inline-prompt
        :active-icon="dayIcon"
        :inactive-icon="darkIcon"
        @change="dataThemeChange"
      />
    </div>
    <div class="login-container">
      <div class="img">
        <component :is="toRaw(illustration)" />
      </div>
      <div class="login-box">
        <div class="login-form">
          <avatar class="avatar" />
          <Motion>
            <h2 class="outline-hidden">{{ title }}</h2>
          </Motion>

          <el-form
            ref="ruleFormRef"
            :model="ruleForm"
            :rules="loginRules"
            size="large"
          >
            <el-form-item prop="tenantCode">
              <el-input
                v-model="ruleForm.tenantCode"
                placeholder="租户编码"
                maxlength="64"
                autocomplete="organization"
              />
            </el-form-item>
            <Motion :delay="100">
              <el-form-item
                :rules="[
                  {
                    required: true,
                    message: '请输入账号',
                    trigger: 'blur'
                  }
                ]"
                prop="username"
              >
                <el-input
                  v-model="ruleForm.username"
                  clearable
                  placeholder="账号"
                  :prefix-icon="useRenderIcon(User)"
                />
              </el-form-item>
            </Motion>

            <Motion :delay="150">
              <el-form-item prop="password">
                <el-input
                  v-model="ruleForm.password"
                  clearable
                  show-password
                  placeholder="密码"
                  :prefix-icon="useRenderIcon(Lock)"
                />
              </el-form-item>
            </Motion>

            <Motion :delay="200">
              <el-form-item prop="captchaCode">
                <el-input
                  v-model="ruleForm.captchaCode"
                  clearable
                  maxlength="4"
                  placeholder="验证码"
                  :prefix-icon="useRenderIcon(Cyanpass)"
                >
                  <template #append>
                    <img
                      v-if="captchaImage"
                      :src="captchaImage"
                      alt="验证码"
                      title="点击刷新验证码"
                      class="cursor-pointer select-none"
                      style="width: 120px; height: 40px"
                      @click="refreshCaptcha"
                    />
                    <span
                      v-else
                      class="cursor-pointer"
                      style="
                        display: inline-block;
                        width: 120px;
                        height: 40px;
                        font-size: 12px;
                        line-height: 40px;
                        color: var(--el-text-color-secondary);
                        text-align: center;
                      "
                      @click="refreshCaptcha"
                    >
                      点击加载
                    </span>
                  </template>
                </el-input>
              </el-form-item>
            </Motion>

            <Motion :delay="250">
              <el-button
                class="w-full mt-4!"
                size="default"
                type="primary"
                :loading="loading"
                :disabled="disabled"
                @click="onLogin(ruleFormRef)"
              >
                登录
              </el-button>
            </Motion>
            <el-button link @click="router.push('/platform/login')"
              >平台运营登录</el-button
            >
          </el-form>
        </div>
      </div>
    </div>
  </div>
</template>

<style scoped>
@import url("@/style/login.css");
</style>

<style lang="scss" scoped>
:deep(.el-input-group__append, .el-input-group__prepend) {
  padding: 0;
}
</style>
