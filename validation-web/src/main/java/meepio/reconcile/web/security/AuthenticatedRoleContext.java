package meepio.reconcile.web.security;

/**
 * 当前请求线程的可信角色上下文。
 *
 * <p>BearerAuthenticationFilter 在进入业务控制器前写入该值，并在请求结束时清理。
 * 服务层不能从请求参数、请求头或请求体读取角色，只允许读取本类暴露的上下文。
 */
public final class AuthenticatedRoleContext {
  /** 请求线程绑定的角色；null 表示调用没有经过新过滤器，只能走兼容授权。 */
  private static final ThreadLocal<BearerAuthenticationFilter.Role> CURRENT = new ThreadLocal<>();

  /** 工具类禁止实例化。 */
  private AuthenticatedRoleContext() {}

  /** 过滤器专用写入方法；重复写入会覆盖前值，用于请求重放或测试隔离。 */
  public static void set(BearerAuthenticationFilter.Role role) {
    CURRENT.set(role);
  }

  /** 请求结束或异常返回前必须清理，避免线程池复用导致角色串扰。 */
  public static void clear() {
    CURRENT.remove();
  }

  /** 读取当前线程角色；非HTTP后台任务和旧装配可能返回null。 */
  public static BearerAuthenticationFilter.Role current() {
    return CURRENT.get();
  }
}
