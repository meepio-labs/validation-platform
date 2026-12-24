package meepio.reconcile;

import static org.junit.Assert.*;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import meepio.reconcile.api.http.HttpJsonClient;
import meepio.reconcile.api.model.Models.*;
import meepio.reconcile.api.support.Json;
import meepio.reconcile.sdk.transport.HttpEvidenceTransport;
import meepio.reconcile.server.ServerApplication;
import org.junit.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;

/** 显式执行的真实 MySQL 全链路回归；覆盖建库、启动、上报、调度、结果和落库校验。 */
public class MySqlE2EIT {
  /** 平台管理员令牌，长度满足静态令牌校验。 */
  private static final String ADMIN_TOKEN = "mysql-e2e-admin-token-123456";
  /** 业务侧 BASELINE 令牌。 */
  private static final String SOURCE_TOKEN = "mysql-e2e-source-token-123456";
  /** 业务侧 CANDIDATE 令牌。 */
  private static final String TARGET_TOKEN = "mysql-e2e-target-token-123456";

  /** 读取环境变量；空密码是合法值，只有未设置才视为配置缺失。 */
  private static String env(String name) {
    String value = System.getenv(name);
    assertNotNull(name + " is required for MySQL E2E", value);
    return value;
  }

  /** 生成并校验数据库名，防止拼 SQL 时引入注入内容。 */
  private static String databaseName() {
    String configured = System.getenv("MYSQL_E2E_DATABASE");
    String value =
        configured == null || configured.trim().isEmpty()
            ? "validation_e2e_" + UUID.randomUUID().toString().replace("-", "")
            : configured.trim();
    assertTrue(
        "MYSQL_E2E_DATABASE must be 1~64 characters [A-Za-z0-9_]",
        value.length() <= 64 && value.matches("[A-Za-z0-9_]+"));
    return value;
  }

  /** 将管理连接串转换为目标库连接串；要求管理连接串不以库名结尾。 */
  private static String targetUrl(String adminUrl, String database) {
    int queryAt = adminUrl.indexOf('?');
    String base = queryAt >= 0 ? adminUrl.substring(0, queryAt) : adminUrl;
    String query =
        queryAt >= 0
            ? adminUrl.substring(queryAt + 1)
            : "useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC";
    if (!base.endsWith("/")) throw new IllegalArgumentException("MYSQL_E2E_ADMIN_URL must end with '/'");
    return base + database + "?" + query;
  }

  /** 建一个本次回归专用数据库；重复执行时先删除旧库。 */
  private static void createDatabase(String adminUrl, String user, String password, String name)
      throws SQLException {
    try (Connection c = DriverManager.getConnection(adminUrl, user, password);
        Statement s = c.createStatement()) {
      s.execute("DROP DATABASE IF EXISTS `" + name + "`");
      s.execute("CREATE DATABASE `" + name + "` CHARACTER SET utf8mb4");
    }
  }

  /** 回归结束后删除专用库，避免本机和 CI 留下可回收垃圾。 */
  private static void dropDatabase(String adminUrl, String user, String password, String name) {
    try (Connection c = DriverManager.getConnection(adminUrl, user, password);
        Statement s = c.createStatement()) {
      s.execute("DROP DATABASE IF EXISTS `" + name + "`");
    } catch (SQLException cleanupFailure) {
      // 数据库删除失败不影响主流程断言，测试报告仍应优先暴露原始失败。
    }
  }

  /** 从发布样例读取真实限额限次方案。 */
  private static ScenePlan plan() throws Exception {
    Path file =
        Paths.get("..").toAbsolutePath().normalize().resolve("docs/examples/limit-onboarding/plan.json");
    return Json.read(new String(Files.readAllBytes(file), StandardCharsets.UTF_8), ScenePlan.class);
  }

  /** 构造一条真实业务侧证据；两侧字段名保持与发布方案一致。 */
  private static EvidenceEvent evidence(
      String planId, String side, String matchKey, String eventId, boolean pass) {
    EvidenceEvent e = new EvidenceEvent();
    e.appId = "trade-source";
    e.sceneId = "LIMIT_CHECK";
    e.planId = planId;
    e.runId = "mysql-e2e";
    e.side = side;
    e.eventId = eventId;
    e.matchKey = matchKey;
    e.observedAt = System.currentTimeMillis();
    e.input = Json.read("{}", JsonNode.class);
    e.evidence = Json.read("{}", JsonNode.class);
    e.result =
        Json.tree(
            Collections.singletonMap("BASELINE".equals(side) ? "allowed" : "pass", pass));
    return e;
  }

  /** 等待平台后台调度完成，避免把上报 ACCEPTED 误判为最终结果。 */
  private static void assertStatus(HttpJsonClient admin, Receipt receipt, String expected)
      throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
    CaseView view;
    do {
      view = admin.post("/cases", receipt, CaseView.class);
      if (expected.equals(view.status)) return;
      Thread.sleep(50);
    } while (System.nanoTime() < deadline);
    assertEquals(expected, view.status);
  }

  /** 校验真实 MySQL 中的核心落库结果，证明不是只依赖内存对象。 */
  private static void assertDatabaseRows(String url, String user, String password, Receipt... receipts)
      throws SQLException {
    Map<String, String> expected = new LinkedHashMap<>();
    expected.put(receipts[0].id, "MATCH");
    expected.put(receipts[1].id, "DIFF");
    expected.put(receipts[2].id, "MISSING");
    try (Connection c = DriverManager.getConnection(url, user, password)) {
      try (PreparedStatement s =
          c.prepareStatement("SELECT COUNT(*) FROM scene_plan WHERE app_id=? AND scene_id=?")) {
        s.setString(1, "trade-source");
        s.setString(2, "LIMIT_CHECK");
        try (ResultSet r = s.executeQuery()) {
          assertTrue(r.next());
          assertEquals(2, r.getLong(1));
        }
      }
      try (PreparedStatement s =
          c.prepareStatement("SELECT COUNT(*) FROM validation_evidence WHERE app_id=? AND scene_id=?")) {
        s.setString(1, "trade-source");
        s.setString(2, "LIMIT_CHECK");
        try (ResultSet r = s.executeQuery()) {
          assertTrue(r.next());
          assertEquals(5, r.getLong(1));
        }
      }
      for (Map.Entry<String, String> row : expected.entrySet()) {
        try (PreparedStatement s =
            c.prepareStatement("SELECT status FROM validation_case WHERE case_id=?")) {
          s.setString(1, row.getKey());
          try (ResultSet r = s.executeQuery()) {
            assertTrue(r.next());
            assertEquals(row.getValue(), r.getString(1));
          }
        }
      }
    }
  }

  /** 启动真实平台、走 HTTP 上报并校验 MySQL 落库。 */
  @Test(timeout = 180000)
  public void fullChainRunsOnRealMysql() throws Exception {
    String adminUrl = env("MYSQL_E2E_ADMIN_URL");
    String user = env("MYSQL_E2E_USER");
    String password = env("MYSQL_E2E_PASSWORD");
    String database = databaseName();
    String dbUrl = targetUrl(adminUrl, database);
    createDatabase(adminUrl, user, password, database);
    try (ServletWebServerApplicationContext context =
        (ServletWebServerApplicationContext)
            new SpringApplicationBuilder(ServerApplication.class)
                .run(
                    "--server.port=0",
                    "--server.address=127.0.0.1",
                    "--spring.main.banner-mode=off",
                    "--validation.server.jdbc-url=" + dbUrl,
                    "--validation.server.db-user=" + user,
                    "--validation.server.db-password=" + password,
                    "--validation.server.schema=/schema-mysql.sql",
                    "--validation.server.initialize-schema=true",
                    "--validation.server.authentication.mode=STATIC_TOKEN",
                    "--validation.server.authentication.admin-tokens.mysql-e2e-admin="
                        + ADMIN_TOKEN,
                    "--validation.server.authentication.application-tokens.trade-source="
                        + SOURCE_TOKEN,
                    "--validation.server.authentication.application-tokens.trade-target="
                        + TARGET_TOKEN,
                    "--validation.server.work-scheduling.claim-mode=SKIP_LOCKED",
                    "--validation.server.work-scheduling.poll-interval-ms=50",
                    "--validation.server.work-scheduling.max-batches-per-poll=8",
                    "--validation.server.work-scheduling.lease-ms=3000")) {
      String base = "http://127.0.0.1:" + context.getWebServer().getPort();
      HttpJsonClient admin = new HttpJsonClient(base, ADMIN_TOKEN, 5000);
      HttpEvidenceTransport source =
          new HttpEvidenceTransport(new HttpJsonClient(base, SOURCE_TOKEN, 5000), "/evidence");
      HttpEvidenceTransport target =
          new HttpEvidenceTransport(new HttpJsonClient(base, TARGET_TOKEN, 5000), "/evidence");
      ScenePlan matchPlan = plan();
      matchPlan.planId = "mysql-e2e-match";
      matchPlan.evidenceTimeoutMs = 5000;
      ScenePlan missingPlan = Json.copy(matchPlan, ScenePlan.class);
      missingPlan.planId = "mysql-e2e-missing";
      missingPlan.evidenceTimeoutMs = 300;
      admin.post("/scenes", matchPlan, Receipt.class);
      admin.post("/scenes", missingPlan, Receipt.class);
      Receipt match =
          source.send(evidence(matchPlan.planId, "BASELINE", "mysql-e2e-match", "match-base", true));
      Receipt diff =
          source.send(evidence(matchPlan.planId, "BASELINE", "mysql-e2e-diff", "diff-base", true));
      Receipt missing =
          source.send(
              evidence(missingPlan.planId, "BASELINE", "mysql-e2e-missing", "missing-base", true));
      target.send(
          evidence(matchPlan.planId, "CANDIDATE", "mysql-e2e-match", "match-candidate", true));
      diff =
          target.send(
              evidence(matchPlan.planId, "CANDIDATE", "mysql-e2e-diff", "diff-candidate", false));
      assertStatus(admin, match, "MATCH");
      assertStatus(admin, diff, "DIFF");
      assertStatus(admin, missing, "MISSING");
      assertDatabaseRows(dbUrl, user, password, match, diff, missing);
    } finally {
      dropDatabase(adminUrl, user, password, database);
    }
  }
}
