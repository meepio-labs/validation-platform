package meepio.reconcile.web.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import javax.servlet.http.HttpServletRequest;

/** 静态令牌认证，用于独立部署和本机联调；生产多用户场景优先使用 SSO 网关头或自定义提供者。 */
public final class StaticTokenAuthenticationProvider implements AuthenticationProvider {
  /** 令牌到身份的映射；构造时完成唯一性和长度校验。 */
  private final Map<String, AuthenticationResult> identities = new LinkedHashMap<>();

  /** 按主体、令牌和角色构建静态身份表。 */
  public StaticTokenAuthenticationProvider(
      Map<String, String> tokens, Map<String, BearerAuthenticationFilter.Role> roles) {
    if (tokens == null || tokens.isEmpty())
      throw new IllegalArgumentException("At least one authentication token required");
    Set<String> uniqueTokens = new HashSet<>();
    for (Map.Entry<String, String> entry : tokens.entrySet()) {
      String principal = entry.getKey();
      String token = entry.getValue();
      if (principal == null || principal.trim().isEmpty() || principal.length() > 128)
        throw new IllegalArgumentException("Token principal must be 1~128 characters");
      if (token == null || token.length() < 16)
        throw new IllegalArgumentException("Tokens must be at least 16 characters");
      if (!uniqueTokens.add(token))
        throw new IllegalArgumentException("Authentication tokens must be unique");
      identities.put(
          token,
          new AuthenticationResult(
              principal,
              roles.getOrDefault(principal, BearerAuthenticationFilter.Role.APPLICATION),
              "STATIC_TOKEN"));
    }
    for (String principal : roles.keySet()) {
      if (!tokens.containsKey(principal))
        throw new IllegalArgumentException("Every declared role must match a configured principal");
    }
  }

  /** 使用常量时间比较校验 Bearer 令牌，避免按令牌长度或前缀泄露信息。 */
  @Override
  public AuthenticationResult authenticate(HttpServletRequest request) {
    String authorization = request.getHeader("Authorization");
    if (authorization == null || !authorization.startsWith("Bearer ")) return null;
    String supplied = authorization.substring(7);
    for (Map.Entry<String, AuthenticationResult> entry : identities.entrySet()) {
      if (MessageDigest.isEqual(
          supplied.getBytes(StandardCharsets.UTF_8), entry.getKey().getBytes(StandardCharsets.UTF_8)))
        return entry.getValue();
    }
    return null;
  }
}
