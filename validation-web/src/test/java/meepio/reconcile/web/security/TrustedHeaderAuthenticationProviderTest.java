package meepio.reconcile.web.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

/** 验证SSO网关可信头的HMAC签名、时钟窗口和角色合法性。 */
public final class TrustedHeaderAuthenticationProviderTest {
  /** 测试密钥长度满足32字节要求。 */
  private static final String SECRET = "01234567890123456789012345678901";
  /** 测试使用最大时间偏差，避免本机时钟抖动造成偶发失败。 */
  private static final long MAX_SKEW = 600000L;

  /** 构建默认可信头提供者。 */
  private TrustedHeaderAuthenticationProvider provider() {
    return new TrustedHeaderAuthenticationProvider(SECRET, MAX_SKEW);
  }

  /** 计算网关约定签名。 */
  private static String signature(String timestamp, String user, String role) throws Exception {
    Mac mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
    return Base64.getEncoder()
        .encodeToString(
            mac.doFinal((timestamp + "\n" + user + "\n" + role).getBytes(StandardCharsets.UTF_8)));
  }

  /** 正确签名返回可信用户和角色。 */
  @Test
  public void validSignatureProducesIdentity() throws Exception {
    String timestamp = Long.toString(System.currentTimeMillis());
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/scenes");
    request.addHeader(TrustedHeaderAuthenticationProvider.DEFAULT_USER_HEADER, "zhangsan");
    request.addHeader(TrustedHeaderAuthenticationProvider.DEFAULT_ROLE_HEADER, "TENANT_ADMIN");
    request.addHeader(TrustedHeaderAuthenticationProvider.DEFAULT_TIMESTAMP_HEADER, timestamp);
    request.addHeader(
        TrustedHeaderAuthenticationProvider.DEFAULT_SIGNATURE_HEADER,
        signature(timestamp, "zhangsan", "TENANT_ADMIN"));
    AuthenticationResult result = provider().authenticate(request);
    assertNotNull(result);
    assertEquals("zhangsan", result.principal);
    assertEquals(BearerAuthenticationFilter.Role.TENANT_ADMIN, result.role);
    assertEquals("TRUSTED_HEADER", result.authenticationType);
  }

  /** 签名不匹配时凭据失败，不能进入业务层。 */
  @Test
  public void invalidSignatureIsRejected() {
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/scenes");
    request.addHeader(TrustedHeaderAuthenticationProvider.DEFAULT_USER_HEADER, "zhangsan");
    request.addHeader(TrustedHeaderAuthenticationProvider.DEFAULT_ROLE_HEADER, "ADMIN");
    request.addHeader(
        TrustedHeaderAuthenticationProvider.DEFAULT_TIMESTAMP_HEADER,
        Long.toString(System.currentTimeMillis()));
    request.addHeader(TrustedHeaderAuthenticationProvider.DEFAULT_SIGNATURE_HEADER, "bad-signature");
    assertThrows(IllegalArgumentException.class, () -> provider().authenticate(request));
  }

  /** 时间戳超出窗口时拒绝，避免旧签名被长期重放。 */
  @Test
  public void expiredTimestampIsRejected() {
    String timestamp = Long.toString(System.currentTimeMillis() - MAX_SKEW - 2000L);
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/scenes");
    request.addHeader(TrustedHeaderAuthenticationProvider.DEFAULT_USER_HEADER, "zhangsan");
    request.addHeader(TrustedHeaderAuthenticationProvider.DEFAULT_ROLE_HEADER, "ADMIN");
    request.addHeader(TrustedHeaderAuthenticationProvider.DEFAULT_TIMESTAMP_HEADER, timestamp);
    request.addHeader(TrustedHeaderAuthenticationProvider.DEFAULT_SIGNATURE_HEADER, "ignored");
    assertThrows(IllegalArgumentException.class, () -> provider().authenticate(request));
  }

  /** 角色必须是平台枚举，网关不能自定义管理员角色。 */
  @Test
  public void unknownRoleIsRejected() {
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/scenes");
    request.addHeader(TrustedHeaderAuthenticationProvider.DEFAULT_USER_HEADER, "zhangsan");
    request.addHeader(TrustedHeaderAuthenticationProvider.DEFAULT_ROLE_HEADER, "SUPER_ADMIN");
    request.addHeader(
        TrustedHeaderAuthenticationProvider.DEFAULT_TIMESTAMP_HEADER,
        Long.toString(System.currentTimeMillis()));
    request.addHeader(TrustedHeaderAuthenticationProvider.DEFAULT_SIGNATURE_HEADER, "ignored");
    assertThrows(IllegalArgumentException.class, () -> provider().authenticate(request));
  }

  /** 密钥长度不足时启动失败，防止弱密钥进入生产配置。 */
  @Test
  public void shortSecretIsRejectedAtConstruction() {
    assertThrows(
        IllegalArgumentException.class,
        () -> new TrustedHeaderAuthenticationProvider("short-secret", MAX_SKEW));
  }
}
