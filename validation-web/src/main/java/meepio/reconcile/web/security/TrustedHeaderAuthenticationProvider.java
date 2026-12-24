package meepio.reconcile.web.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.servlet.http.HttpServletRequest;

/** 可信网关注入身份认证，用于 SSO 网关在边界完成登录后向平台传递用户和角色。 */
public final class TrustedHeaderAuthenticationProvider implements AuthenticationProvider {
  /** 默认用户头，网关必须删除外网请求携带的同名头。 */
  public static final String DEFAULT_USER_HEADER = "X-Reconcile-Auth-User";
  /** 默认角色头，值必须是平台角色枚举名。 */
  public static final String DEFAULT_ROLE_HEADER = "X-Reconcile-Auth-Role";
  /** 默认时间戳头，Unix 秒或毫秒均可，签名按原文计算。 */
  public static final String DEFAULT_TIMESTAMP_HEADER = "X-Reconcile-Auth-Timestamp";
  /** 默认签名头，HMAC-SHA256(timestamp + '\n' + user + '\n' + role)。 */
  public static final String DEFAULT_SIGNATURE_HEADER = "X-Reconcile-Auth-Signature";

  /** 用户头名称。 */
  private final String userHeader;
  /** 角色头名称。 */
  private final String roleHeader;
  /** 时间戳头名称。 */
  private final String timestampHeader;
  /** 签名头名称。 */
  private final String signatureHeader;
  /** 与网关共享的 HMAC 密钥。 */
  private final byte[] secret;
  /** 允许的时间偏差，单位毫秒。 */
  private final long maxSkewMs;

  /** 创建可信头认证器；密钥至少32字节，默认只识别平台约定的四个头。 */
  public TrustedHeaderAuthenticationProvider(String secret, long maxSkewMs) {
    this(
        DEFAULT_USER_HEADER,
        DEFAULT_ROLE_HEADER,
        DEFAULT_TIMESTAMP_HEADER,
        DEFAULT_SIGNATURE_HEADER,
        secret,
        maxSkewMs);
  }

  /** 自定义网关头名；适合网关已有固定头命名时保持接入方式不变。 */
  public TrustedHeaderAuthenticationProvider(
      String userHeader,
      String roleHeader,
      String timestampHeader,
      String signatureHeader,
      String secret,
      long maxSkewMs) {
    if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < 32)
      throw new IllegalArgumentException("Trusted header secret must be at least 32 bytes");
    if (maxSkewMs < 1000L || maxSkewMs > 600000L)
      throw new IllegalArgumentException("Trusted header clock skew must be 1s~10min");
    this.userHeader = requireHeaderName(userHeader);
    this.roleHeader = requireHeaderName(roleHeader);
    this.timestampHeader = requireHeaderName(timestampHeader);
    this.signatureHeader = requireHeaderName(signatureHeader);
    this.secret = secret.getBytes(StandardCharsets.UTF_8);
    this.maxSkewMs = maxSkewMs;
  }

  /** 校验网关身份头和 HMAC；缺少用户头表示不属于本认证域。 */
  @Override
  public AuthenticationResult authenticate(HttpServletRequest request) {
    String user = request.getHeader(userHeader);
    if (user == null || user.trim().isEmpty()) return null;
    String roleText = request.getHeader(roleHeader);
    String timestamp = request.getHeader(timestampHeader);
    String signature = request.getHeader(signatureHeader);
    if (roleText == null || timestamp == null || signature == null)
      throw new IllegalArgumentException("Incomplete trusted identity headers");
    BearerAuthenticationFilter.Role role;
    try {
      role = BearerAuthenticationFilter.Role.valueOf(roleText.trim().toUpperCase());
    } catch (IllegalArgumentException badRole) {
      throw new IllegalArgumentException("Unknown trusted identity role");
    }
    if (!timestamp.matches("[0-9]{10,13}"))
      throw new IllegalArgumentException("Invalid trusted identity timestamp");
    long timestampMs =
        timestamp.length() == 10 ? Long.parseLong(timestamp) * 1000L : Long.parseLong(timestamp);
    long now = System.currentTimeMillis();
    if (Math.abs(now - timestampMs) > maxSkewMs)
      throw new IllegalArgumentException("Trusted identity timestamp expired");
    byte[] expected = hmac(timestamp + "\n" + user + "\n" + role.name());
    byte[] supplied;
    try {
      supplied = Base64.getDecoder().decode(signature);
    } catch (IllegalArgumentException badSignature) {
      throw new IllegalArgumentException("Invalid trusted identity signature");
    }
    if (!MessageDigest.isEqual(expected, supplied))
      throw new IllegalArgumentException("Trusted identity signature mismatch");
    return new AuthenticationResult(user.trim(), role, "TRUSTED_HEADER");
  }

  /** 计算 HMAC-SHA256；算法固定，避免依赖部署环境配置。 */
  private byte[] hmac(String payload) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(secret, "HmacSHA256"));
      return mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
    } catch (Exception failure) {
      throw new IllegalStateException("Unable to calculate trusted identity signature", failure);
    }
  }

  /** 校验自定义头名，防止配置空值或异常字符。 */
  private static String requireHeaderName(String value) {
    if (value == null || !value.matches("[A-Za-z0-9-]{1,64}"))
      throw new IllegalArgumentException("Invalid trusted identity header name");
    return value;
  }
}
