package meepio.reconcile.sdk.transport;

import meepio.reconcile.api.model.Models.*;
import meepio.reconcile.api.transport.EvidenceTransport;
import meepio.reconcile.api.transport.ValidationGateway;

/** 包装使用方容器中的 ValidationGateway 代理，代理可由 HTTP 创建；不依赖 HTTP 特定版本。 */
public final class GatewayEvidenceTransport implements EvidenceTransport {
  /** 已配置服务地址、身份凭据及超时的 RPC 代理。 */
  private final ValidationGateway gateway;
  /** 注入已有 HTTP/RPC 代理；本适配器不管理注册中心或代理生命周期。 */
  public GatewayEvidenceTransport(ValidationGateway gateway) {
    this.gateway = gateway;
  }
  /** 同步取得平台持久化回执；由 AsyncEvidencePublisher 放到后台执行。 */
  public Receipt send(EvidenceEvent event) {
    return gateway.submitEvidence(event);
  }
}
