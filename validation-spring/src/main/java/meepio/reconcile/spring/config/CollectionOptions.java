package meepio.reconcile.spring.config;

import meepio.reconcile.sdk.capture.CaptureBinding;
import meepio.reconcile.spring.aop.MethodCapture;
import java.util.*;

/** XML/Java/Boot 共用的接入配置；通过 JSON 资源固定绑定，避免旧 Spring 对公共字段绑定不一致。 */
public class CollectionOptions extends meepio.reconcile.sdk.capture.DeliveryOptions {
  /** 跨进程上下文传递配置；缺省为空，通道全部关闭。 */
  public meepio.reconcile.sdk.context.PropagationOptions propagation =
      new meepio.reconcile.sdk.context.PropagationOptions();
  /** 校验投递配置与上下文通道配置。 */
  @Override
  public void validate() {
    super.validate();
    if (propagation == null) throw new IllegalArgumentException("Propagation options required");
    propagation.validate();
    if (bindings == null || methods == null || scopes == null)
      throw new IllegalArgumentException("Collection collections required");
    Set<String> bindingIds = new HashSet<String>();
    for (CaptureBinding b : bindings) {
      if (b == null) throw new IllegalArgumentException("Binding required");
      meepio.reconcile.api.support.Json.id(b.bindingId);
      meepio.reconcile.api.support.Json.id(b.appId);
      meepio.reconcile.api.support.Json.id(b.sceneId);
      meepio.reconcile.api.support.Json.id(b.planId);
      meepio.reconcile.api.support.Json.id(b.side);
      meepio.reconcile.api.support.Json.id(b.runId);
      meepio.reconcile.api.support.Json.id(b.stage);
      if (b.sampleRate < 0
          || b.sampleRate > 1
          || Double.isNaN(b.sampleRate)
          || b.correlationMode == null)
        throw new IllegalArgumentException("Invalid sampling or correlation mode");
      if (!bindingIds.add(b.bindingId)) throw new IllegalArgumentException("Duplicate binding");
    }
    Set<String> mappedBindings = new HashSet<String>();
    for (Map.Entry<String, MethodCapture> entry : methods.entrySet()) {
      if (entry.getKey() == null || entry.getKey().isEmpty() || entry.getValue() == null)
        throw new IllegalArgumentException("Invalid method mapping");
      meepio.reconcile.api.support.Json.id(entry.getValue().binding);
      if (entry.getValue().timing == null)
        throw new IllegalArgumentException("Capture timing required");
      mappedBindings.add(entry.getValue().binding);
    }
    for (Map.Entry<String, String> entry : scopes.entrySet()) {
      if (entry.getKey() == null || entry.getKey().isEmpty())
        throw new IllegalArgumentException("Invalid scope method");
      meepio.reconcile.api.support.Json.id(entry.getValue());
    }
    if (!bindingIds.containsAll(mappedBindings))
      throw new IllegalArgumentException("Method mapping references unknown binding");
  }
  /** 所有采集点绑定，可在同一应用中包含多个场景。 */
  public List<CaptureBinding> bindings = new ArrayList<CaptureBinding>();
  /** 无注解方法采集映射，键使用 CaptureAdvisor.signature 定义的完整签名。 */
  public Map<String, MethodCapture> methods = new LinkedHashMap<String, MethodCapture>();
  /** 无注解入口映射，值为场景。 */
  public Map<String, String> scopes = new LinkedHashMap<String, String>();
}
