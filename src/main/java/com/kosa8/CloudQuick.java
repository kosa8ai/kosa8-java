package com.kosa8;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Quick jobs ({@code box.quick()}): what a sandbox can do, in plain words. The jobs and the wording are the
 * API's, the same as in the kosa8 web app, desktop app and CLI. A command kosa8 AI wrote never runs unless
 * {@code confirmed} says a person agreed to it.
 */
public final class CloudQuick {
  private final CloudSandbox sb;

  CloudQuick(CloudSandbox sb) { this.sb = sb; }

  /** One job; kind is quick (answers at once), long (runs until it ends) or serve (until a page is up). */
  public record Job(String id, String title, String says, String kind, Integer port, String command, boolean drafted) {
    public Job(String id, String title, String says, String kind, Integer port, String command) { this(id, title, says, kind, port, command, false); }

    static Job of(Map<String, Object> m) {
      return new Job(CloudSandbox.s(m.get("id")), CloudSandbox.s(m.get("title")), CloudSandbox.s(m.get("says")), CloudSandbox.s(m.get("kind")),
          m.get("port") instanceof Number n ? n.intValue() : null, CloudSandbox.s(m.get("command")), Boolean.TRUE.equals(m.get("drafted")));
    }
  }

  /** What words came to; kind is job, command (show shown and says to a person first) agent (job is null), or answer (headline and says answer a question; it runs nothing). */
  public record Plan(String kind, Job job, boolean drafted, String shown, String risk, String says, String task, String headline) {}

  /** How a job went. url is set for a job that opened a page: a private link, good for one hour.
   *  exitCode is null when the sandbox gave none. */
  public record Result(boolean ok, String headline, String detail, Integer exitCode, String output, String url) {}

  /** Jobs that fit what the sandbox holds. Runs nothing, wakes nothing. */
  public List<Job> jobs() {
    return Kosa8Cloud.objs(Kosa8Cloud.obj(sb.cloud().request("GET", path("/quick"), null)).get("jobs")).stream().map(Job::of).toList();
  }

  /** What to suggest next, in words {@link #plan} takes, or null. {@code after}: the id of the job that just went well, or null. */
  public String next(String after) {
    String q = after == null ? "" : "?after=" + java.net.URLEncoder.encode(after, java.nio.charset.StandardCharsets.UTF_8);
    return (String) Kosa8Cloud.obj(sb.cloud().request("GET", path("/quick") + q, null)).get("suggest");
  }

  /** Plain words to a proposal. Runs nothing. */
  public Plan plan(String say) {
    Map<String, Object> m = Kosa8Cloud.obj(sb.cloud().request("POST", path("/quick"), new LinkedHashMap<>(Map.of("say", say))));
    return new Plan(CloudSandbox.s(m.get("kind")), m.get("job") == null ? null : Job.of(Kosa8Cloud.obj(m.get("job"))), Boolean.TRUE.equals(m.get("drafted")),
        CloudSandbox.s(m.get("shown")), CloudSandbox.s(m.get("risk")), CloudSandbox.s(m.get("says")), CloudSandbox.s(m.get("task")), CloudSandbox.s(m.get("headline")));
  }

  /** Run a plan's job. A drafted command needs {@code confirmed}: a person has seen it and said yes. */
  public Result run(Plan p, boolean confirmed) { return run(p, confirmed, Duration.ofMinutes(10), Duration.ofSeconds(1)); }

  /** As {@link #run(Plan, boolean)}, waiting at most {@code timeout} and looking every {@code poll}. */
  public Result run(Plan p, boolean confirmed, Duration timeout, Duration poll) {
    if ("answer".equals(p.kind())) throw new Kosa8Exception("this is an answer, not a job: " + p.says());
    if (p.job() == null) throw new Kosa8Exception("this is a task for the kosa8 AI agent, not a job: start it in the kosa8 app, or with kosa8 cloud do");
    if ((p.drafted() || p.job().drafted()) && !confirmed) {
      throw new Kosa8Exception("kosa8 AI wrote this command: " + p.shown() + ". " + p.says() + " Show it to a person, then pass confirmed");
    }
    return go(p.job(), p.drafted() || p.job().drafted(), timeout, poll); // a person said yes
  }

  /** Do a job from {@link #jobs()} and say how it went. */
  public Result run(Job j) { return run(j, Duration.ofMinutes(10), Duration.ofSeconds(1)); }

  /** As {@link #run(Job)}, waiting at most {@code timeout} and looking every {@code poll}. */
  public Result run(Job j, Duration timeout, Duration poll) {
    if (j.drafted()) throw new Kosa8Exception("kosa8 AI wrote this command: " + j.command() + ". Show it to a person, then run its plan with confirmed");
    return go(j, false, timeout, poll);
  }

  private Result go(Job j, boolean drafted, Duration timeout, Duration poll) {
    boolean serve = "serve".equals(j.kind());
    List<CloudPort> first = serve ? ports() : List.of();
    Set<Integer> had = reach(first);
    if (serve && j.port() != null && had.contains(j.port())) return ready(j.port());
    Map<String, Object> b = new LinkedHashMap<>();
    b.put("cmd", List.of("sh", "-c", j.command()));
    if (drafted) { // for the audit log
      b.put("drafted", true);
      b.put("asked", j.title() == null ? "" : j.title());
    }
    if ("quick".equals(j.kind())) {
      Map<String, Object> r = Kosa8Cloud.obj(sb.cloud().request("POST", path("/exec"), b));
      return said(j, r.get("exit") instanceof Number n ? n.intValue() : null, text(r.get("stdout")) + text(r.get("stderr")));
    }
    b.put("background", true);
    String bg = CloudBackgroundExec.of(Kosa8Cloud.obj(Kosa8Cloud.obj(sb.cloud().request("POST", path("/exec"), b)).get("exec"))).id();
    long end = System.nanoTime() + timeout.toNanos();
    int misses = 0;
    while (true) {
      CloudBackgroundExec x = null;
      try {
        x = sb.backgroundExec(bg);
        misses = 0;
      } catch (Kosa8Exception e) { // the command goes on without us
        if (++misses >= 5) throw new Kosa8Exception(j.title() + ": can not tell how " + bg + " is doing: " + e.getMessage(), e);
      }
      if (x != null && x.done()) return said(j, x.exitCode(), output(x));
      List<CloudPort> now = serve ? ports() : List.of();
      Set<Integer> open = reach(now);
      Integer up = null;
      if (j.port() != null) up = open.contains(j.port()) ? j.port() : null;
      else if (first != null) up = open.stream().filter(p -> !had.contains(p)).min(Integer::compare).orElse(null);
      if (up != null) return ready(up);
      if (System.nanoTime() > end) {
        boolean local = now != null && now.stream().anyMatch(p -> p.loopback() && (j.port() == null || j.port() == p.port()));
        throw new Kosa8Exception.TimeoutException(j.title() + ": still going, as " + bg
            + (local ? "; its server listens on 127.0.0.1 only, so start it on 0.0.0.0" : ""), "GET", path("/exec"));
      }
      try {
        Thread.sleep(poll.toMillis());
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new Kosa8Exception("interrupted while waiting for " + bg, e);
      }
    }
  }

  private static String text(Object o) { return o instanceof String t ? t : ""; }

  /** null where the host can not list them. */
  private List<CloudPort> ports() {
    try {
      return sb.ports();
    } catch (Kosa8Exception e) {
      return null;
    }
  }

  /** One bound to 127.0.0.1 can not be previewed. */
  private static Set<Integer> reach(List<CloudPort> l) {
    return l == null ? Set.of() : l.stream().filter(p -> !p.loopback()).map(CloudPort::port).collect(Collectors.toSet());
  }

  /** What it printed; past 1 MiB, its end. */
  private String output(CloudBackgroundExec x) {
    if (x.output() != null || !x.outputTruncated()) return x.output() == null ? "" : x.output();
    long at = Math.max(0, (x.outputBytes() == null ? 0 : x.outputBytes()) - 16_000);
    try {
      return text(Kosa8Cloud.obj(Kosa8Cloud.obj(sb.cloud().request("GET", path("/exec/" + Transport.enc(x.id()) + "?offset=" + at), null)).get("exec")).get("output"));
    } catch (Kosa8Exception e) {
      return "(the output is long: read " + x.outputPath() + ")";
    }
  }

  private Result ready(int port) {
    return new Result(true, "It is ready", "Only people you give the link to can open it. The link works for one hour.", null, null,
        sb.previews().create(port, false, 3600, null).url());
  }

  /** Words for a command that has run: a failure to word it must not look like one of the command. */
  private Result said(Job j, Integer exit, String out) {
    if (exit == null) return new Result(false, "It stopped without an answer", "Try again.", null, out, null);
    String part = out.length() > 8000 ? out.substring(0, 4000) + "\n" + out.substring(out.length() - 4000) : out;
    Map<String, Object> b = new LinkedHashMap<>();
    b.put("job", j.id());
    b.put("exit", exit);
    b.put("output", part);
    try {
      Map<String, Object> m = Kosa8Cloud.obj(sb.cloud().request("POST", path("/quick/result"), b));
      return new Result(Boolean.TRUE.equals(m.get("ok")), CloudSandbox.s(m.get("headline")), CloudSandbox.s(m.get("detail")), exit, out, null);
    } catch (Kosa8Exception e) {
      return new Result(exit == 0, exit == 0 ? "Done" : "That did not work", "", exit, out, null);
    }
  }

  private String path(String suffix) { return "/v1/sandboxes/" + Transport.enc(sb.id()) + suffix; }
}
