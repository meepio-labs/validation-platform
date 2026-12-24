package meepio.reconcile.spring.config;

import java.io.IOException;

/** 配置拉取传输通道抽象；默认 HTTP 实现，后续可扩展注册中心、RPC或其他传输。 */
public interface ConfigPullTransport {
  /** 拉取一次配置；实现必须完成认证、超时和响应大小限制。 */
  ConfigPullResponse pull(ConfigPullRequest request) throws IOException;
}
