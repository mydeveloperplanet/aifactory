#!/usr/bin/env bash
set -euo pipefail

# M1 smoke: spawn a real opencode serve, create a session, send "hello world",
# wait for idle, print the reply/diff, then shut down. Uses a temp git repo.
# Requires: opencode 2.4.5 on PATH (or OPENCODE_BIN), JDK 25.

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OPENCODE_BIN="${OPENCODE_BIN:-opencode}"
WORK="$(mktemp -d "${TMPDIR:-/tmp}/aifactory-m1.XXXXXX")"
cleanup() { rm -rf "$WORK"; }
trap cleanup EXIT

echo "== temp repo =="
git init -q -b main "$WORK/repo"
git -C "$WORK/repo" config user.email smoke@example.com
git -C "$WORK/repo" config user.name Smoke
git -C "$WORK/repo" config commit.gpgsign false
printf '# smoke\n' > "$WORK/repo/README.md"
git -C "$WORK/repo" add -A
git -C "$WORK/repo" commit -q -m initial

echo "== build =="
"$ROOT/mvnw" -q -DskipTests -f "$ROOT/pom.xml" package
"$ROOT/mvnw" -q -f "$ROOT/pom.xml" dependency:build-classpath -DincludeScope=runtime -Dmdep.outputFile="$WORK/cp.txt"
CP="$ROOT/target/classes:$(cat "$WORK/cp.txt")"

cat > "$WORK/Smoke.java" <<'JAVA'
import com.mydeveloperplanet.aifactory.opencode.*;
import com.mydeveloperplanet.aifactory.opencode.dto.*;
import java.nio.file.*;
import java.time.Duration;

public class Smoke {
  public static void main(String[] args) throws Exception {
    Path repo = Path.of(System.getProperty("file")).toAbsolutePath();
    Path xdg = repo.resolve(".factory/xdg");
    Path log = repo.resolve(".factory/opencode-serve.log");
    String bin = System.getProperty("opencode", "opencode");
    try (ServerProcess server = ServerProcess.spawn(bin, repo, xdg, null, log, Duration.ofSeconds(30))) {
      OpenCodeClient client = new OpenCodeClient(server.baseUri(), server.password(), null);
      server.verifyVersion(client, "2.4.5");
      System.out.println("server=" + server.baseUri() + " version=2.4.5");
      var session = client.createSession(CreateSessionRequest.forDirectory("m1-smoke", "build", null, repo.toString()));
      System.out.println("session=" + session.id());
      SessionRunner runner = new SessionRunner(client, new PermissionPolicy(repo), repo.resolve(".factory/permissions.log"));
      SessionRunner.RunResult result = runner.runPrompt(session.id(), "Reply with exactly: hello world", Duration.ofMinutes(2));
      System.out.println("events=" + result.events().size() + " permissions=" + result.permissionDecisions().size());
      System.out.println("diff=" + client.diff(session.id()).size());
      client.close();
      System.out.println("SMOKE OK");
    }
  }
}
JAVA

echo "== run hello world =="
javac -cp "$CP" -d "$WORK" "$WORK/Smoke.java"
java -cp "$WORK:$CP" -Dfile="$WORK/repo" -Dopencode="$OPENCODE_BIN" Smoke
