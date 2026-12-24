package meepio.reconcile.brpc;

import static org.junit.Assert.*;

import meepio.reconcile.api.exception.ProtocolException;
import meepio.reconcile.api.model.Models.*;
import meepio.reconcile.rpc.*;
import java.util.*;
import org.junit.Test;

/** 使用真实协议 socket 验证上报、身份拒绝和资源关闭。 */
public class NativeRoundTripTest {
  @Test(timeout = 30000)
  public void signedRoundTrip() throws Exception {
    EvidenceRpc endpoint =
        new AuthenticatedEvidenceEndpoint(
            Collections.singletonMap("source", "0123456789abcdef"),
            (principal, event) -> {
              assertEquals("source", principal);
              assertEquals("e1", event.eventId);
              return new Receipt("c1", "ACCEPTED");
            });
    // macOS 和本机其他测试进程可能在预留端口释放后立即抢占。最多尝试5个临时端口；
    // 每次绑定失败都关闭可能半启动的 RpcServer，避免泄漏 Netty 线程。
    BrpcEvidenceServer server = null;
    RuntimeException bindFailure = null;
    int port = -1;
    for (int attempt = 0; attempt < 5 && server == null; attempt++) {
      try (java.net.ServerSocket socket = new java.net.ServerSocket(0)) {
        port = socket.getLocalPort();
      }
      BrpcEvidenceServer candidate = new BrpcEvidenceServer(endpoint, port);
      try {
        candidate.start();
        server = candidate;
      } catch (RuntimeException failure) {
        bindFailure = failure;
      }
    }
    if (server == null)
      throw bindFailure == null ? new IllegalStateException("No ephemeral port available") : bindFailure;
    try {
      verifyDiscovery("127.0.0.1", port, "Reconcile.Evidence.Service");
      BrpcEvidenceClient client = new BrpcEvidenceClient("list://127.0.0.1:" + port, 3000);
      try {
        EvidenceEvent event = new EvidenceEvent();
        event.eventId = "e1";
        assertEquals(
            "c1", new RpcEvidenceTransport(client, "source", "0123456789abcdef").send(event).id);
        try {
          new RpcEvidenceTransport(client, "source", "incorrect-secret1").send(event);
          fail("bad signature accepted");
        } catch (ProtocolException expected) {
          assertEquals(401, expected.status);
        }
      } finally {
        client.close();
      }
    } finally {
      server.close();
    }
  }

  /** 公共配置入口拒绝不兼容注册中心，不能降级为直连。 */
  @Test
  public void incompatibleRegistryIsRejected() {
    meepio.reconcile.rpc.discovery.RpcClientOptions options =
        new meepio.reconcile.rpc.discovery.RpcClientOptions();
    options.getDiscovery().setMode(meepio.reconcile.discovery.DiscoveryMode.REGISTRY);
    options.getDiscovery().setType(meepio.reconcile.discovery.RegistryType.TARS);
    options.getDiscovery().setServerAddress("unused:1234");
    try {
      meepio.reconcile.rpc.discovery.RpcClients.connect(
          meepio.reconcile.discovery.TransportProtocol.BRPC, options);
      fail("Unsupported registry accepted");
    } catch (IllegalArgumentException expected) {
      assertTrue(expected.getMessage().contains("Unsupported discovery combination"));
    } catch (Exception e) {
      throw new AssertionError(e);
    }
  }

  /** 真实 RPC socket + HTTP 注册中心 fixture，验证发现模式与直连模式共用同一协议。 */
  private void verifyDiscovery(String host, int port, String alias) throws Exception {
    meepio.reconcile.discovery.ServiceInstance instance =
        new meepio.reconcile.discovery.ServiceInstance(
            "node", host, port, meepio.reconcile.discovery.TransportProtocol.BRPC, alias, false);
    com.sun.net.httpserver.HttpServer registry =
        com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
    registry.createContext(
        "/v1/health/service/",
        x -> {
          String body =
              meepio.reconcile.api.support.Json.write(
                  Collections.singletonList(
                      meepio.reconcile.discovery.RegistryHttp.map(
                          "Service",
                          meepio.reconcile.discovery.RegistryHttp.map(
                              "Meta",
                              meepio.reconcile.discovery.RegistryHttp.map(
                                  "reconcile", meepio.reconcile.api.support.Json.write(instance))))));
          byte[] bytes = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
          x.sendResponseHeaders(200, bytes.length);
          x.getResponseBody().write(bytes);
          x.close();
        });
    registry.start();
    try {
      meepio.reconcile.rpc.discovery.RpcClientOptions o =
          new meepio.reconcile.rpc.discovery.RpcClientOptions();
      o.setAlias(alias);
      o.getDiscovery().setMode(meepio.reconcile.discovery.DiscoveryMode.REGISTRY);
      o.getDiscovery().setType(meepio.reconcile.discovery.RegistryType.CONSUL);
      o.getDiscovery().setServerAddress("http://127.0.0.1:" + registry.getAddress().getPort());
      EvidenceEvent event = new EvidenceEvent();
      event.eventId = "e1";
      try (meepio.reconcile.rpc.discovery.ManagedEvidenceRpc client =
          meepio.reconcile.rpc.discovery.RpcClients.connect(
              meepio.reconcile.discovery.TransportProtocol.BRPC, o)) {
        assertEquals(
            "c1", new RpcEvidenceTransport(client, "source", "0123456789abcdef").send(event).id);
      }
      o.setDiscovery(new meepio.reconcile.discovery.DiscoveryOptions());
      o.setAddress(host + ":" + port);
      try (meepio.reconcile.rpc.discovery.ManagedEvidenceRpc client =
          meepio.reconcile.rpc.discovery.RpcClients.connect(
              meepio.reconcile.discovery.TransportProtocol.BRPC, o)) {
        assertEquals(
            "c1", new RpcEvidenceTransport(client, "source", "0123456789abcdef").send(event).id);
      }
    } finally {
      registry.stop(0);
    }
  }
}
