package cn.ac.fage.accessmesh.access.auth.oauth2;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidationException;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 协议层端点的访问令牌解码（T-ACCESS-183）：验签解码器默认容忍时钟偏移，到期后的令牌在偏移窗口内仍能解码通过；
 * 这里按到期时间本身再判一次，到期的令牌不再进入黑名单与状态核对。
 */
class TenantAwareJwtDecoderTest {

    private static final String ISSUER = "https://access.example/oauth2/acme";

    private final JwtDecoder signatureDecoder = mock(JwtDecoder.class);

    private final OAuth2AuthorizationStateValidator states = mock(OAuth2AuthorizationStateValidator.class);

    private final TenantAwareJwtDecoder decoder = new TenantAwareJwtDecoder(this.signatureDecoder, this.states);

    @BeforeEach
    void bindTenant() {
        TenantRequestContext.bind(new TenantRequestContext(1L, "acme", ISSUER, 1L));
    }

    @AfterEach
    void unbindTenant() {
        TenantRequestContext.clear();
    }

    @Test
    @DisplayName("到期的访问令牌一律拒绝：不查撤销黑名单与当前状态，对外原因不区分")
    void expiredAccessTokenIsRejectedBeforeAnyStateCheck() {
        Instant now = Instant.now();
        when(this.signatureDecoder.decode("long-expired")).thenReturn(accessToken(now.minusSeconds(30)));
        when(this.signatureDecoder.decode("just-expired")).thenReturn(accessToken(now.minusSeconds(1)));

        for (String token : List.of("long-expired", "just-expired")) {
            assertThatThrownBy(() -> this.decoder.decode(token)).isInstanceOfSatisfying(JwtValidationException.class,
                    thrown -> assertThat(thrown.getErrors()).extracting(OAuth2Error::getErrorCode)
                            .containsExactly(OAuth2ErrorCodes.INVALID_TOKEN));
        }
        verifyNoInteractions(this.states);
    }

    @Test
    @DisplayName("未到期的访问令牌交给当前状态核对，核对通过才放行")
    void liveAccessTokenGoesThroughTheStateCheck() {
        Jwt live = accessToken(Instant.now().plusSeconds(300));
        when(this.signatureDecoder.decode("live")).thenReturn(live);

        assertThat(this.decoder.decode("live")).isSameAs(live);
        verify(this.states).verifyAccessToken(live, TenantRequestContext.current());
    }

    private static Jwt accessToken(Instant expiresAt) {
        return Jwt.withTokenValue("t").header("alg", "RS256").issuer(ISSUER).subject("42").jti("jti-1")
                .issuedAt(expiresAt.minusSeconds(600)).expiresAt(expiresAt).build();
    }
}
