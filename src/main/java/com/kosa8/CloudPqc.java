package com.kosa8;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * {@code cloud.pqc()}: post-quantum cryptography. A job scans a repository of the org's connected GitHub in a fresh
 * sandbox (static checks, no AI), probes the live TLS endpoints given (did the server negotiate hybrid
 * X25519MLKEM768?), runs the chosen pq-* AI agents (a read-only answer or a draft pull request each) and writes a
 * report signed with Ed25519 and ML-DSA-65 (FIPS 204). An attestation records what kosa8 observed for the whole org.
 *
 * <p>Reports and attestations are self-assessments with evidence, not certifications: no body certifies an
 * application as post-quantum. For expert help with a migration see https://kosa8.com/post-quantum-migration.
 */
public final class CloudPqc {
  /** The states a job ends in. */
  public static final Set<String> DONE = Set.of("done", "failed", "cancelled");

  /** Where a post-quantum service is paid for: {@code CHECKOUT_BASE + item}. */
  public static final String CHECKOUT_BASE = "https://app.kosa8.com/pay/service/";

  /** Where the Enterprise service starts: a call with kosa8's people. */
  public static final String ENTERPRISE_URL = "https://cal.com/kosa8/30min";

  /** item, name, kind of each post-quantum service; prices are at https://kosa8.com/pricing/#pq-services. */
  private static final String[][] SERVICES = {
    {"pq_review", "Readiness Review (up to 10 repositories)", "one_time"},
    {"pq_review_large", "Readiness Review (up to 50 repositories)", "one_time"},
    {"pq_essentials", "Essentials retainer", "monthly"},
    {"pq_growth", "Growth retainer (3-month minimum)", "monthly"},
    {"pq_fix_pack", "5 extra fix pull requests", "one_time"},
    {"enterprise", "Enterprise", "contact"},
  };

  private final Kosa8Cloud cloud;

  CloudPqc(Kosa8Cloud cloud) { this.cloud = cloud; }

  private static String jobPath(String id) { return "/v1/pqc/jobs/" + CloudBots.id("a job", id); }

  private static String att(String id) { return "/v1/pqc/attestations/" + CloudBots.id("an attestation", id); }

  private Map<String, Object> call(String method, String path, Object body, String key) {
    return Kosa8Cloud.obj(Kosa8Cloud.obj(cloud.request(method, path, body)).get(key));
  }

  /** The checks and agents a job can run: {checks: [{id, area, title}], agents: [{id, title, says, read_only, kind}], statement}. */
  public Map<String, Object> catalog() { return Kosa8Cloud.obj(cloud.request("GET", "/v1/pqc/catalog", null)); }

  /**
   * Start a job on one repository (owner/name): the scan and live TLS probe, then the agents, then the signed
   * report. Answers the job at once ({id, repo, state, items, ...}); {@link #waitFor} for the end.
   */
  public Map<String, Object> scan(String repo, String ref, List<String> endpoints, List<String> agents) {
    return scan(new CloudOptions.PqcScan().repo(repo).ref(ref).endpoints(endpoints).agents(agents));
  }

  /** Start a job on one repository with every option (checks, agent, validate, gate). */
  public Map<String, Object> scan(CloudOptions.PqcScan o) {
    if (o == null || o.repo == null || o.repo.isEmpty()) throw new IllegalArgumentException("scan needs a repo (owner/name)");
    return call("POST", "/v1/pqc/jobs", o.body(), "job");
  }

  /**
   * One job per repository (each on its default branch) as one program with a combined report: {id, repos, state,
   * score, gate_passed, pull_requests, jobs, url}. o may be null; its repo and ref must be unset.
   */
  public Map<String, Object> scanRepos(List<String> repos, CloudOptions.PqcScan o) {
    if (repos == null || repos.isEmpty()) throw new IllegalArgumentException("scanRepos needs at least one repository");
    if (o == null) o = new CloudOptions.PqcScan();
    if (o.repo != null || o.ref != null) throw new IllegalArgumentException("scanRepos takes repos, not repo or ref");
    Map<String, Object> b = o.body();
    b.put("repos", repos);
    Map<String, Object> r = Kosa8Cloud.obj(cloud.request("POST", "/v1/pqc/jobs", b));
    return r.get("program") != null ? Kosa8Cloud.obj(r.get("program")) : Kosa8Cloud.obj(r.get("job"));
  }

  /** The org's 30 most recent jobs, newest first. */
  public List<Map<String, Object>> jobs() {
    return Kosa8Cloud.objs(Kosa8Cloud.obj(cloud.request("GET", "/v1/pqc/jobs", null)).get("jobs"));
  }

  /** One job, with each item's summary and, once done, report {content, sha256, signature}. */
  public Map<String, Object> job(String id) { return call("GET", jobPath(id), null, "job"); }

  /** Stop a job (ConflictException when it has finished). */
  public Map<String, Object> cancel(String id) { return call("POST", jobPath(id) + "/cancel", new LinkedHashMap<>(), "job"); }

  /**
   * Poll every interval until the job is done, failed or cancelled ({@link #DONE}); TimeoutException after timeout
   * (the job keeps running).
   */
  public Map<String, Object> waitFor(String id, Duration timeout, Duration interval) {
    if (timeout == null || interval == null) throw new IllegalArgumentException("waitFor needs a timeout and an interval");
    long deadline = System.nanoTime() + timeout.toNanos();
    while (true) {
      Map<String, Object> j = job(id);
      if (DONE.contains(String.valueOf(j.get("state")))) return j;
      if (System.nanoTime() >= deadline) {
        throw new Kosa8Exception.TimeoutException("post-quantum job " + id + " was still " + j.get("state") + " after "
            + timeout.toSeconds() + " s", "GET", jobPath(id));
      }
      cloud.sleeper().accept(interval);
    }
  }

  /** {@link #waitFor(String, Duration, Duration)} polling every 5 s. */
  public Map<String, Object> waitFor(String id, Duration timeout) { return waitFor(id, timeout, Duration.ofSeconds(5)); }

  /** A finished job's signed report as Markdown (ConflictException until it finishes). */
  public String report(String id) { return new String(cloud.requestBytes("GET", jobPath(id) + "/report"), StandardCharsets.UTF_8); }

  /** A whole-platform run: {program, report?}; report (signed like a job's) once every job is done. */
  public Map<String, Object> program(String id) {
    return Kosa8Cloud.obj(cloud.request("GET", "/v1/pqc/programs/" + CloudBots.id("a program", id), null));
  }

  /**
   * Each running or sleeping sandbox's post-quantum status: {sandboxes: {id: row}, swarms, runs, agents (null
   * without audit:read), tool_policy, attestation}.
   */
  public Map<String, Object> posture() { return Kosa8Cloud.obj(cloud.request("GET", "/v1/pqc/posture", null)); }

  /** Make and sign a new attestation of the org, valid 30 days. */
  public Map<String, Object> attest() { return attest(false); }

  /** Make and sign a new attestation; share true (an admin key) also makes a public link. */
  public Map<String, Object> attest(boolean share) {
    Map<String, Object> b = new LinkedHashMap<>();
    if (share) b.put("share", true);
    return call("POST", "/v1/pqc/attestations", b, "attestation");
  }

  /** The org's attestations, newest first (without their content). */
  public List<Map<String, Object>> attestations() {
    return Kosa8Cloud.objs(Kosa8Cloud.obj(cloud.request("GET", "/v1/pqc/attestations", null)).get("attestations"));
  }

  /** One attestation with its signed content: {id, score, counts, ..., content, sha256, signature}. */
  public Map<String, Object> attestation(String id) { return call("GET", att(id), null, "attestation"); }

  /** One attestation as Markdown. */
  public String attestationReport(String id) { return new String(cloud.requestBytes("GET", att(id) + "/report"), StandardCharsets.UTF_8); }

  /** A public link to an attestation until it expires (admin): share_url. */
  public Map<String, Object> share(String id) { return call("POST", att(id) + "/share", new LinkedHashMap<>(), "attestation"); }

  /** Remove an attestation's public link (admin). */
  public Map<String, Object> unshare(String id) { return call("DELETE", att(id) + "/share", null, "attestation"); }

  /** kosa8's public keys, to check a report offline: {alg, ed25519, ml_dsa_65, encoding, signs, both_required}. */
  public Map<String, Object> key() { return Kosa8Cloud.obj(cloud.request("GET", "/v1/pqc/key", null)); }

  /**
   * Check a report's two signatures: {valid, ed25519, ml_dsa_65, sha256, signed}. Pass a job's, program's or
   * attestation's content and signature unchanged; valid only when both verify.
   */
  public Map<String, Object> verify(Map<String, ?> content, Map<String, ?> signature) {
    if (content == null || signature == null) throw new IllegalArgumentException("verify needs the report's content and signature");
    Map<String, Object> b = new LinkedHashMap<>();
    b.put("content", content);
    b.put("signature", signature);
    return Kosa8Cloud.obj(cloud.request("POST", "/v1/pqc/verify", b));
  }

  /** Check a report as kosa8 gave it: a map with content and signature (a job's report, an attestation). */
  public Map<String, Object> verify(Map<String, ?> report) {
    if (report == null || !(report.get("content") instanceof Map<?, ?>) || !(report.get("signature") instanceof Map<?, ?>)) {
      throw new IllegalArgumentException("verify needs a report with content and signature");
    }
    return verify(Kosa8Cloud.obj(report.get("content")), Kosa8Cloud.obj(report.get("signature")));
  }

  /**
   * kosa8's post-quantum services, fresh maps each call: [{item, name, kind}], kind one_time, monthly or contact.
   * No network. No prices here; they are at https://kosa8.com/pricing/#pq-services.
   */
  public List<Map<String, Object>> services() {
    List<Map<String, Object>> out = new ArrayList<>();
    for (String[] s : SERVICES) {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("item", s[0]);
      m.put("name", s[1]);
      m.put("kind", s[2]);
      out.add(m);
    }
    return out;
  }

  /** The page that pays for one service, with no code or email; see {@link #checkoutUrl(String, String, String)}. */
  public String checkoutUrl(String item) { return checkoutUrl(item, null, null); }

  /**
   * The page that pays for one post-quantum service, with no network call: {@code CHECKOUT_BASE + item}, with code
   * (a discount or referral code) and email as URL-encoded query parameters when not null or empty. "enterprise"
   * answers {@link #ENTERPRISE_URL}. An item not in {@link #services()} throws IllegalArgumentException.
   */
  public String checkoutUrl(String item, String code, String email) {
    List<String> items = new ArrayList<>();
    for (String[] s : SERVICES) items.add(s[0]);
    if (item == null || !items.contains(item)) {
      throw new IllegalArgumentException("unknown post-quantum service \"" + item + "\"; it is one of " + String.join(", ", items));
    }
    if (item.equals("enterprise")) return ENTERPRISE_URL;
    List<String> q = new ArrayList<>();
    if (code != null && !code.isEmpty()) q.add("code=" + enc(code));
    if (email != null && !email.isEmpty()) q.add("email=" + enc(email));
    return CHECKOUT_BASE + item + (q.isEmpty() ? "" : "?" + String.join("&", q));
  }

  private static String enc(String v) { return URLEncoder.encode(v, StandardCharsets.UTF_8).replace("+", "%20"); }
}
