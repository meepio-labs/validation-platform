package meepio.reconcile.web.security;

/**
 * 公司授权体系适配扩展点。
 *
 * <p>平台先完成认证、HTTP方法校验和内置路径RBAC，再调用本扩展点。实现可以读取可信主体、平台角色、
 * 操作分类、路径、查询串和原始请求体，映射到公司按员工、应用、场景、操作授权的权限模型。
 * 返回null或抛出运行时异常时平台按授权服务不可用处理，返回503并拒绝进入业务层。
 */
public interface AuthorizationProvider {
  /** 对已认证请求做外部授权决策；实现不能修改请求，也不能把请求参数当成角色或主体。 */
  AuthorizationDecision authorize(AuthorizationRequest request);
}
