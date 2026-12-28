# Icebase for Java

1. Add `implementation 'com.frostwire:icebase-client:1.0.0'` under Gradle's
   `dependencies`. This version is local only. Run `make client` in the checkout
   and point your build's Maven repository at `client/build/repo`.
2. Set `ICEBASE_URL=http://127.0.0.1:8787` for a local [server](INSTALL.md).
   Use HTTPS elsewhere. With the default server set `ICEBASE_APP=app` if
   your manifest or Spring settings supply another name.
3. Call `com.frostwire.icebase.Icebase.start();` first in `main`.
   Uncaught failures and Swing freezes now appear on the dashboard.

The jar targets Java 8 and has no runtime dependencies. Spring integration,
server freeze detection and Android come later.

## Try it

Run from the checkout with a JDK and Gradle 9.9.4. The first run below
prints the exact JSON locally. No running server is needed.

```sh
make client
jar=client/build/libs/icebase-client-1.0.0.jar
cat >client/build/Demo.java <<'JAVA'
import com.frostwire.icebase.Icebase;

public class Demo {
    public static void main(String[] args) {
        Icebase.start();
        try {
            Integer.parseInt("demo");
        } catch (NumberFormatException caught) {
            Icebase.report(caught);
        }
        Icebase.stop();
    }
}
JAVA
javac -cp "$jar" client/build/Demo.java
export ICEBASE_URL=http://127.0.0.1:8787
ICEBASE_PREVIEW=true java -cp "$jar:client/build" Demo
```

With a local server running, omit `ICEBASE_PREVIEW` and leave the app
running for delivery. Explicit stop restores the previous handler and
allows up to 1.5 seconds to save pending reports. An immediate exit can
leave a report for the next start. For an uncaught crash, the shutdown
hook also attempts delivery. Forced termination can lose queued work.

## Configuration

An explicit method wins over a JVM property, which wins over the environment.
Use lowercase dots for properties, for example `-Dicebase.stuck.seconds=8`.
A bad setting logs its name once without its value. Use `install()` on the
builder **instead of** calling the static `start()` when overriding settings.

```java
Icebase.configure().app("canvas").version("2.1").build("7")
       .packages("example.canvas. example.shared.").swing(true).install();
```

| Variable | Method | Default and meaning |
|---|---|---|
| ICEBASE_URL | url | Disabled if missing or invalid. Supply an origin with no path, credentials, query or fragment. HTTP only for 127.0.0.1, localhost or [::1]. |
| ICEBASE_APP | app | spring.application.name, then manifest Implementation-Title, then app. Must match the registered id. |
| ICEBASE_VERSION | version | Manifest Implementation-Version or 0 |
| ICEBASE_BUILD | build | 0. Use increasing decimal strings for numeric build order. |
| ICEBASE_PACKAGES | packages | Main package. Up to 16 space-separated prefixes ending in dots. Set explicitly for custom launchers. |
| ICEBASE_ENVIRONMENT | environment | production. Separates local queues. No built-in wire field. |
| ICEBASE_KEY | key | No key. Optional bearer header for a reverse proxy. The built-in ingestion endpoints need none. |
| ICEBASE_SPOOL | spool | .icebase under the user's home. Choose a private, writable parent. |
| ICEBASE_ENABLED | enabled | true. Invalid values disable reporting. |
| ICEBASE_PREVIEW | preview | false. True prints JSON on standard error without sending or saving. Invalid values select preview. |
| ICEBASE_SWING | swing | auto detects a running AWT dispatch thread. Set true to request a probe, false to disable. Requires a graphical environment. |
| ICEBASE_STUCK_SECONDS | stuckSeconds | 5, from 1 to 3600 |

Use 1–32 ASCII letters, digits, dots, underscores or hyphens for version
and build. Avoid the reserved release `unknown`. Application ids start with
a lowercase letter and allow lowercase letters, digits, underscores and
hyphens. See [server settings](SETTINGS.md) for reserved ids and grouping.
Set packages there too. The client preserves a deep application caller when
truncating a stack. The server decides titles and grouping.

## What leaves the application

* Application id, version, build and a random report nonce. OS family,
  numeric OS and Java versions when available, CPU count, memory bucket
  and seconds since reporting started.
* Exception class and up to 64 class, method and line triples. The server
  accepts one cause, so the client walks up to 16 distinct exceptions
  and sends the deepest cause it reached. Out-of-memory and stack overflow
  use prebuilt class-only reports and release an emergency memory reserve.
* A late UI probe takes three samples of the stack. The report has the part
  they share, so it ends at the method that takes too long, and the available EDT, process, system CPU and GC measurements.
  Empty samples produce a watchdog count. A late watcher produces
  a `process-stall:` tag. Clock disagreement or a very long pause resets the
  probe. Sleep and a paused JVM can look alike when both clocks advance.
* A heartbeat on startup and every minute includes a random per-run session
  id, release, crash count and, when monitoring the UI, stall count. A
  shutdown heartbeat can carry final counts. Each count caps at 1,000.
  Repeated errors contribute to counts without repeating the report.
* Only the extra values you explicitly declare below.

The client never reads exception messages for reports or sends source file
names, local paths, thread names, machine or user names, logs, command
lines or a persistent identifier. Use nonpersonal names in your application
metadata, code symbols and extra values. The destination sees the network
address. Check proxy logging separately. Your existing uncaught exception
handler can still log locally.

## Tell users and provide a switch

> Send anonymous crash and freeze reports to help us fix problems. Reports
> include code locations and basic system details. A random number for
> this run lets us count active sessions each minute. You can turn this
> off at any time, which also clears reports waiting to be sent.

Read the saved choice before installation with `Icebase.configure().enabled(choice).install()`.
Save changes in your application's preferences and call `Icebase.setEnabled(choice)`
when the switch moves. Deletion runs on the worker. Data already delivered
cannot be recalled.

## Extra fields

Declare the field on the server first, for example
`field.palette = "enum:light,dark Palette"` under the appropriate
`[[app]]`. Then use `Icebase.configure().field("palette", "dark").install();`.
Up to 16 fixed fields accept booleans, nonnegative Integer or Long values
through 2⁴⁰ and short release-style tokens. Choose values that satisfy the
server's field rules. Never put user input or identifying data here.

## Agent

With the same environment variables, launch your application with
`java -javaagent:client/build/libs/icebase-client-1.0.0.jar -jar demo.jar`.
The agent calls start before main and changes no bytecode.

## Troubleshooting

* Check preview first. No output usually means a missing URL or disabled
  reporting. Verify the app id, field types and release rules if the server
  returns 400. The client discards rejected payloads. Redirects are never
  followed. Use a direct origin and a certificate trusted by the JVM.
* One daemon handles storage, sampling and HTTP. The normal queue holds
  32 failures. It admits ten distinct crashes and ten distinct stalls per
  minute. Excess work can be lost. Slow networks can delay sampling.
* Requests go straight to the server. The JVM's proxy settings are not used,
  so a host that needs an outbound proxy cannot send yet.
* The spool separates server, application and environment. Each queue
  keeps up to 32 files of at most 64 KiB each for seven days, with cleanup
  on access. On POSIX the directory is 0700 and files are 0600. Elsewhere
  the client requests an owner-only ACL. With unwritable storage
  only one pending payload can be kept in memory. Retries back off with jitter.
* For a local build use JDK 17 or later. `make client-test` also needs the
  Blood build tools and the sqlite3 command. The real window test skips on headless systems.
