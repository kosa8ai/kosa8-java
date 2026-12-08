package com.kosa8;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** cloud.pqc() against a stub control plane. */
public final class CloudPqcTest extends ClientTest {
  static CloudTest.Answer ok(Object body) { return new CloudTest.Answer(200, body); }

  static Map<String, Object> m(Object... kv) { return CloudFeaturesTest.m(kv); }

  static Map<String, Object> job(String state) {
    Map<String, Object> j = m("id", "pqc_1", "repo", "acme/api", "ref", "main", "state", state, "score", 80,
        "counts", m("pass", 6, "warn", 2, "fail", 1, "na", 3), "fix", List.of("go_version"), "url", "u");
    if (state.equals("done")) {
      j.put("report", m("content", m("format", "kosa8.pqc-report.v1"), "sha256", "abc",
          "signature", m("alg", "Ed25519+ML-DSA-65", "ed25519", m("public_key", "E", "sig", "e"), "ml_dsa_65", m("public_key", "M", "sig", "m"))));
    }
    return j;
  }

  static Map<String, Object> pqa() {
    return m("id", "pqa_1", "score", 90, "shared", true, "share_url", "https://app.kosa8.com/attest/t",
        "content", m("format", "kosa8.pq-attestation.v1"), "sha256", "def", "signature", m("alg", "Ed25519+ML-DSA-65"));
  }

  public void testPqcUsesTheContractPathsAndBodies() throws Exception {
    try (CloudTest.Stub stub = new CloudTest.Stub(s -> {
      String u = s.path(), me = s.method();
      if (u.equals("/v1/pqc/catalog")) return ok(m("checks", List.of(m("id", "go_version", "area", "Dependencies", "title", "Go 1.24+")),
          "agents", List.of(m("id", "pq-inventory", "kind", "assess", "read_only", true)), "statement", "Self-assessment"));
      if (u.equals("/v1/pqc/jobs") && me.equals("POST")) {
        Map<?, ?> b = (Map<?, ?>) s.body();
        if (b.containsKey("repos")) return new CloudTest.Answer(202, m("program", m("id", "pqp_1", "repos", 2, "state", "queued")));
        return new CloudTest.Answer(202, m("job", job("queued")));
      }
      if (u.equals("/v1/pqc/jobs")) return ok(m("jobs", List.of(job("running"))));
      if (u.endsWith("/cancel")) return ok(m("job", job("cancelled")));
      if (u.equals("/v1/pqc/jobs/pqc_1/report")) return ok("# Post-quantum cryptography report: acme/api\n".getBytes(StandardCharsets.UTF_8));
      if (u.equals("/v1/pqc/jobs/pqc_2/report")) return new CloudTest.Answer(409, m("error", "no_report", "message", "the report is written when the job finishes"));
      if (u.startsWith("/v1/pqc/jobs/")) return ok(m("job", job("done")));
      if (u.startsWith("/v1/pqc/programs/")) return ok(m("program", m("id", "pqp_1", "state", "done"), "report", m("sha256", "p")));
      if (u.equals("/v1/pqc/posture")) return ok(m("sandboxes", m("sbx_1", m("status", "pass")), "swarms", m(), "runs", m(), "agents", null,
          "tool_policy", null, "attestation", m("id", "pqa_1")));
      if (u.equals("/v1/pqc/attestations") && me.equals("GET")) return ok(m("attestations", List.of(pqa())));
      if (u.endsWith("/report")) return ok("# Attestation\n".getBytes(StandardCharsets.UTF_8));
      if (u.startsWith("/v1/pqc/attestations")) return new CloudTest.Answer(me.equals("POST") && u.equals("/v1/pqc/attestations") ? 201 : 200, m("attestation", pqa()));
      if (u.equals("/v1/pqc/key")) return ok(m("alg", "Ed25519+ML-DSA-65", "ed25519", "E", "ml_dsa_65", "M", "both_required", true));
      if (u.equals("/v1/pqc/verify")) return ok(m("valid", true, "ed25519", true, "ml_dsa_65", true, "sha256", "abc", "signed", true));
      return new CloudTest.Answer(404, m("error", "not_found", "message", u));
    })) {
      CloudPqc p = stub.cloud().pqc();
      eq("go_version", p.catalog().get("checks") instanceof List<?> l ? ((Map<?, ?>) l.get(0)).get("id") : null, "catalog");
      Map<String, Object> j = p.scan("acme/api", "main", List.of("api.acme.com"), List.of("pq-inventory"));
      eq("queued", j.get("state"), "scan");
      p.scan(new CloudOptions.PqcScan().repo("acme/api").checks(List.of("go_version")).agent("claude").minScore(70).failOnFail(true)
          .require(List.of("go_version")));
      eq("pqp_1", p.scanRepos(List.of("acme/api", "acme/web"), null).get("id"), "scanRepos");
      eq(1, p.jobs().size(), "jobs");
      Map<String, Object> done = p.job("pqc_1");
      eq("abc", ((Map<?, ?>) done.get("report")).get("sha256"), "job report");
      eq("cancelled", p.cancel("pqc_1").get("state"), "cancel");
      eq("# Post-quantum cryptography report: acme/api\n", p.report("pqc_1"), "report markdown");
      raises(Kosa8Exception.ConflictException.class, () -> p.report("pqc_2"));
      eq("p", ((Map<?, ?>) p.program("pqp_1").get("report")).get("sha256"), "program");
      eq("pqa_1", ((Map<?, ?>) p.posture().get("attestation")).get("id"), "posture");
      eq(true, p.attest(true).get("shared"), "attest");
      p.attest();
      eq(1, p.attestations().size(), "attestations");
      eq("def", p.attestation("pqa_1").get("sha256"), "attestation");
      eq("# Attestation\n", p.attestationReport("pqa_1"), "attestation markdown");
      p.share("pqa_1");
      p.unshare("pqa_1");
      eq(true, p.key().get("both_required"), "key");
      eq(true, p.verify(castReport((Map<?, ?>) done.get("report"))).get("valid"), "verify");

      List<String> lines = new ArrayList<>();
      for (CloudTest.Seen s : stub.seen) lines.add(s.method() + " " + s.path());
      eq(List.of("GET /v1/pqc/catalog", "POST /v1/pqc/jobs", "POST /v1/pqc/jobs", "POST /v1/pqc/jobs", "GET /v1/pqc/jobs",
          "GET /v1/pqc/jobs/pqc_1", "POST /v1/pqc/jobs/pqc_1/cancel", "GET /v1/pqc/jobs/pqc_1/report", "GET /v1/pqc/jobs/pqc_2/report",
          "GET /v1/pqc/programs/pqp_1", "GET /v1/pqc/posture", "POST /v1/pqc/attestations", "POST /v1/pqc/attestations",
          "GET /v1/pqc/attestations", "GET /v1/pqc/attestations/pqa_1", "GET /v1/pqc/attestations/pqa_1/report",
          "POST /v1/pqc/attestations/pqa_1/share", "DELETE /v1/pqc/attestations/pqa_1/share", "GET /v1/pqc/key", "POST /v1/pqc/verify"),
          lines, "paths");
      eq(m("repo", "acme/api", "ref", "main", "endpoints", List.of("api.acme.com"), "agents", List.of("pq-inventory")), stub.seen.get(1).body(), "scan body");
      eq(m("repo", "acme/api", "checks", List.of("go_version"), "agent", "claude",
          "gate", m("min_score", 70L, "fail_on_fail", true, "require", List.of("go_version"))), stub.seen.get(2).body(), "scan options body");
      eq(m("repos", List.of("acme/api", "acme/web")), stub.seen.get(3).body(), "program body");
      eq(m("share", true), stub.seen.get(11).body(), "attest share body");
      eq(m(), stub.seen.get(12).body(), "attest body");
      Map<?, ?> vb = (Map<?, ?>) stub.seen.get(19).body();
      eq(m("format", "kosa8.pqc-report.v1"), vb.get("content"), "verify content");
      eq("m", ((Map<?, ?>) ((Map<?, ?>) vb.get("signature")).get("ml_dsa_65")).get("sig"), "verify signature");
      eq(null, stub.seen.get(18).body(), "key has no body");
    }
  }

  @SuppressWarnings("unchecked")
  private static Map<String, ?> castReport(Map<?, ?> r) { return (Map<String, ?>) r; }

  public void testPqcArgumentsAreCheckedBeforeSending() throws Exception {
    try (CloudTest.Stub stub = new CloudTest.Stub(s -> ok(m()))) {
      CloudPqc p = stub.cloud().pqc();
      raises(IllegalArgumentException.class, () -> p.scan(null, null, null, null));
      raises(IllegalArgumentException.class, () -> p.scan(new CloudOptions.PqcScan().repo("a/b").validate(false)));
      raises(IllegalArgumentException.class, () -> new CloudOptions.PqcScan().minScore(101));
      raises(IllegalArgumentException.class, () -> p.scanRepos(List.of(), null));
      raises(IllegalArgumentException.class, () -> p.scanRepos(List.of("a/b"), new CloudOptions.PqcScan().ref("main")));
      raises(IllegalArgumentException.class, () -> p.job(""));
      raises(IllegalArgumentException.class, () -> p.verify(null, null));
      raises(IllegalArgumentException.class, () -> p.verify(m("content", m())));
      eq(0, stub.seen.size(), "nothing sent");
    }
  }

  public void testPqcWaitForPollsAndTimesOut() throws Exception {
    AtomicInteger n = new AtomicInteger();
    try (CloudTest.Stub stub = new CloudTest.Stub(s -> ok(m("job", job(n.incrementAndGet() < 3 ? "running" : "done"))))) {
      List<Duration> sleeps = new ArrayList<>();
      CloudPqc p = stub.cloud(sleeps).pqc();
      eq("done", p.waitFor("pqc_1", Duration.ofMinutes(5), Duration.ofSeconds(2)).get("state"), "waitFor");
      eq(List.of(Duration.ofSeconds(2), Duration.ofSeconds(2)), sleeps, "sleeps");
    }
    try (CloudTest.Stub stub = new CloudTest.Stub(s -> ok(m("job", job("running"))))) {
      CloudPqc p = stub.cloud(new ArrayList<>()).pqc();
      raises(Kosa8Exception.TimeoutException.class, () -> p.waitFor("pqc_1", Duration.ZERO, Duration.ofSeconds(1)));
    }
  }

  public void testPqcServicesAndCheckoutUrlSendNothing() throws Exception {
    try (CloudTest.Stub stub = new CloudTest.Stub(s -> ok(m()))) {
      CloudPqc p = stub.cloud().pqc();
      List<Map<String, Object>> svc = p.services();
      List<Object> items = new ArrayList<>();
      for (Map<String, Object> x : svc) items.add(x.get("item"));
      eq(List.of("pq_review", "pq_review_large", "pq_essentials", "pq_growth", "pq_fix_pack", "enterprise"), items, "items");
      eq(m("item", "pq_review", "name", "Readiness Review (up to 10 repositories)", "kind", "one_time"), svc.get(0), "first");
      eq("monthly", svc.get(3).get("kind"), "growth kind");
      eq("contact", svc.get(5).get("kind"), "enterprise kind");
      svc.get(0).put("item", "changed");
      eq("pq_review", p.services().get(0).get("item"), "fresh maps");
      eq("https://app.kosa8.com/pay/service/pq_review", p.checkoutUrl("pq_review"), "plain");
      eq("https://app.kosa8.com/pay/service/pq_growth?code=SPRING%2025&email=a%2Bb%40acme.com",
          p.checkoutUrl("pq_growth", "SPRING 25", "a+b@acme.com"), "encoded");
      eq("https://app.kosa8.com/pay/service/pq_fix_pack?email=x%40y.io", p.checkoutUrl("pq_fix_pack", "", "x@y.io"), "email only");
      eq("https://cal.com/kosa8/30min", p.checkoutUrl("enterprise", "X", null), "enterprise");
      for (String bad : new String[] {"nope", "", "PQ_REVIEW", null}) raises(IllegalArgumentException.class, () -> p.checkoutUrl(bad));
      eq(0, stub.seen.size(), "nothing sent");
    }
  }
}
