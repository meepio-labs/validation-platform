package meepio.reconcile.spring.config;

import java.io.IOException;
import meepio.reconcile.api.http.HttpJsonClient;

/** 基于平台 HTTP JSON 协议的配置拉取实现；复用统一认证和有界响应读取。 */
public final class HttpConfigPullTransport implements ConfigPullTransport {
  /** 平台部署的 HTTP 客户端，生命周期由调用方管理。 */
  private final HttpJsonClient client;
  /** 固定配置拉取路径，避免请求正文影响路由。 */
  public static final String PATH = "/sdk/config";

  /** 注入已配置服务地址和认证令牌的客户端。 */
  public HttpConfigPullTransport(HttpJsonClient client) {
    if (client == null) throw new IllegalArgumentException("HTTP client required");
    this.client = client;
  }

  /** 发送配置拉取请求；网络、认证和协议错误直接交给刷新器降级处理。 */
  public ConfigPullResponse pull(ConfigPullRequest request) throws IOException {
    return client.post(PATH, request, ConfigPullResponse.class);
  }
}
