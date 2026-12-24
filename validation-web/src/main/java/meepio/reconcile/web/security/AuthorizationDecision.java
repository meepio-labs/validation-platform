package meepio.reconcile.web.security;

/** 外部授权服务返回的决策；平台不区分拒绝原因，避免向调用方泄露内部权限拓扑。 */
public final class AuthorizationDecision {
  /** 是否允许继续进入业务控制器。 */
  private final boolean allowed;
  /** 拒绝原因，只保留给外部实现内部审计，平台不会返回给HTTP客户端。 */
  private final String reason;

  private AuthorizationDecision(boolean allowed, String reason) {
    this.allowed = allowed;
    this.reason = reason;
  }

  /** 创建允许决策。 */
  public static AuthorizationDecision allow() {
    return new AuthorizationDecision(true, null);
  }

  /** 创建拒绝决策；reason可为空，平台统一返回403。 */
  public static AuthorizationDecision deny(String reason) {
    return new AuthorizationDecision(false, reason);
  }

  /** 读取是否允许。 */
  public boolean isAllowed() {
    return allowed;
  }

  /** 读取拒绝原因；允许决策返回null。 */
  public String reason() {
    return reason;
  }
}
