package meepio.reconcile.server.controller;

import meepio.reconcile.server.model.ManagedDesignModels;
import meepio.reconcile.server.service.ManagedDesignService;
import meepio.reconcile.web.security.BearerAuthenticationFilter;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** SDK运行期配置拉取入口；与管理端下载分离，服务端按应用身份过滤生产者配置。 */
@RestController
public class SdkConfigController {
  /** 场景配置与已发布采集产物的统一管理服务。 */
  private final ManagedDesignService management;

  /** 注入配置管理服务；控制器不直接访问数据库或草稿。 */
  public SdkConfigController(ManagedDesignService management) {
    this.management = management;
  }

  /** 返回当前应用可运行的已发布采集配置；认证主体由平台过滤器写入请求属性。 */
  @PostMapping("/sdk/config")
  public ManagedDesignModels.SdkConfig pull(
      @RequestAttribute(BearerAuthenticationFilter.PRINCIPAL) String principal,
      @RequestBody ManagedDesignModels.SdkConfigPull body) {
    return management.sdkConfig(principal, body);
  }
}
