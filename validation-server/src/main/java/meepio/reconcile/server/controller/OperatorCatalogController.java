package meepio.reconcile.server.controller;

import meepio.reconcile.api.exception.ProtocolException;
import meepio.reconcile.engine.operator.OperatorDefinition;
import meepio.reconcile.engine.operator.RuleOperatorRegistry;
import meepio.reconcile.web.security.BearerAuthenticationFilter;
import meepio.reconcile.web.security.RoleAuthorization;
import java.util.List;
import org.springframework.web.bind.annotation.*;

/** 平台规则编辑使用的算子目录接口，只返回本节点已注册的定义，不暴露计算实现。 */
@RestController
public class OperatorCatalogController {
  /** 与后台规则执行器共享的冻结目录。 */
  private final RuleOperatorRegistry operators;
  /** 注入平台实际使用的算子目录。 */
  public OperatorCatalogController(RuleOperatorRegistry operators) {
    this.operators = operators;
  }
  /** 管理员读取算子名称、类别、输入输出及参数说明，遵循平台 POST 和 Bearer 认证约定。 */
  @PostMapping("/operators")
  public List<OperatorDefinition> catalog(
      @RequestAttribute(BearerAuthenticationFilter.PRINCIPAL) String principal) {
    if (!RoleAuthorization.canManageConfiguration(principal))
      throw new ProtocolException(403, "需要租户管理员权限");
    return operators.catalog();
  }
}
