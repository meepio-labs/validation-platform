package meepio.reconcile.server.config;

import meepio.reconcile.engine.operator.AggregateOperator;
import meepio.reconcile.engine.operator.ComparisonOperator;
import meepio.reconcile.engine.operator.ExpressionOperator;
import meepio.reconcile.engine.operator.OperatorDefinition;
import meepio.reconcile.engine.operator.RuleOperatorRegistry;
import meepio.reconcile.engine.operator.ValueTransformer;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.*;

/** 平台 Spring 算子装配；按 SPI 类型发现 Bean，以 Bean 名作为规则配置中的算子名称。 */
@Configuration(proxyBeanMethods = false)
public class RuleOperatorConfiguration {
  /** 扫描四类扩展并冻结目录，重复内置名称在服务启动时失败；扩展实现必须线程安全且只读。 */
  @Bean
  public RuleOperatorRegistry ruleOperatorRegistry(ApplicationContext context) {
    RuleOperatorRegistry registry = new RuleOperatorRegistry();
    context.getBeansOfType(ValueTransformer.class).forEach(registry::registerTransformer);
    context.getBeansOfType(ComparisonOperator.class).forEach(registry::registerComparison);
    context.getBeansOfType(ExpressionOperator.class).forEach(registry::registerExpression);
    context.getBeansOfType(AggregateOperator.class).forEach(registry::registerAggregate);
    context.getBeansOfType(OperatorDefinition.class).values().forEach(registry::describe);
    return registry.freeze();
  }
}
