# Icebase for Java

Add the client jar and set two environment variables. Spring Boot and
servlet containers that scan initializers start it automatically. In Swing, JavaFX and command
line programs, put one line first in `main`.

```java
com.frostwire.icebase.Icebase.start();
```

The jar targets Java 8 and has no runtime dependencies. For Android use
[the adapter](ANDROID.md). The test setting and JavaFX watcher are in
this checkout. To try them before release run [the examples](#run-the-examples)
or run `make client` and replace the repository URL below with the
`file:` URL of your checkout's `client/build/repo`.

## Add the jar

Both Gradle formats accept the same repository and dependency.

```kotlin
repositories {
    mavenCentral()
    maven {
        url = uri("https://dl.frostwire.com/maven")
        content { includeGroup("com.frostwire") }
    }
}

dependencies {
    implementation("com.frostwire:icebase-client:1.2.0")
}
```

For Maven, add this entry inside `<repositories>`.

```xml
<repository>
  <id>icebase</id>
  <url>https://dl.frostwire.com/maven</url>
</repository>
```

Add this entry inside `<dependencies>`.

```xml
<dependency>
  <groupId>com.frostwire</groupId>
  <artifactId>icebase-client</artifactId>
  <version>1.2.0</version>
</dependency>
```

## Set the destination

Use the origin of your [server](INSTALL.md) and a registered app id.
Use HTTPS outside loopback. A default server uses `app` on port 8787.
With [the Java settings file](../examples/java.toml), use this pair
for Spring Boot or servlets.

```sh
export ICEBASE_URL=http://127.0.0.1:8788
export ICEBASE_APP=ledger
```

For Swing, JavaFX or a Java command line tool, use the desktop entry.

```sh
export ICEBASE_URL=http://127.0.0.1:8788
export ICEBASE_APP=canvas
```

## Check the connection

Enable the test for one launch. Use `ICEBASE_TEST=true` to check command
line tools that exit right away. Without it, the program can finish before
the first heartbeat and give no warning about an unregistered app id.

```sh
export ICEBASE_TEST=true
```

Look for **IcebaseTestCrash** on the dashboard, then remove the test
setting. Nothing is thrown.
With reporting enabled, Icebase prints a reminder at startup and tries
once per JVM, even across servlet redeployments. The test uses no queue
space and has no retries. It sends `exception_class = "IcebaseTestCrash"`
and an empty stack, even with a tag.
A test launch sends only this report. It sends no heartbeats, so it leaves
session counts and crash-free and freeze-free rates unchanged. Preview prints it locally.

A missing or invalid URL turns reporting off. So does an invalid explicit
app id. Without an id the library still tries Spring, the manifest and
finally `app`. Check standard error for one setup hint if it uses the
fallback, cannot connect or gets a rejection. It never prints setting values.

## Swing and JavaFX

Start Icebase before building the UI. For JavaFX, put the call at the
start of your launcher’s `main`, before `Application.launch` or
`Platform.startup`. Use a desktop app id for both toolkits.
Icebase looks for JavaFX in the starting thread's context class loader
and in the client's own loader. One extra daemon posts probes with
`Platform.runLater` so a failed toolkit cannot stop crash reports.
It never starts the toolkit. It retries until the UI thread answers, so a
freeze before that first reply can be missed. The existing daemon samples
late probes and stops probing when that thread dies. Both toolkits can
run in one app. Both keep watching without the `java.management` module,
leaving out CPU and garbage collection figures.

On macOS, a queued `runLater` call from the app or Icebase can outlive
the JavaFX main thread. Icebase passes the dispatcher's “Main Java thread
is detached” exception to the previous handler without reporting or
counting it as a crash.

The server accepts the same `strictmode` and `watchdog` reports for both.
For JavaFX the event is `javafx.application.Platform.runLater` and
`edt_cpu_ms` measures the JavaFX Application Thread. No server change is needed.

## Servers

### First run

Register the application with `kind = "server"`. The default id `app`
already has this kind. Set the server's presence key as described in
[Installation](INSTALL.md). Set `ICEBASE_VERSION`, `ICEBASE_BUILD` and
`ICEBASE_PACKAGES` for useful release labels and application frames.
Set the same packages in Icebase's application settings.

### Plain servlets

Put the jar in the web application's library directory. Containers that
scan servlet initializers register the filter for incoming requests and
start Icebase when they initialize it. If initializer scanning is off,
register the listener and filter in `web.xml` before application filters.
The listener lets the container finish error dispatches before counting.

```xml
<listener>
  <listener-class>com.frostwire.icebase.JakartaFilter$Completion</listener-class>
</listener>
<filter>
  <filter-name>icebase</filter-name>
  <filter-class>com.frostwire.icebase.JakartaFilter</filter-class>
  <async-supported>true</async-supported>
</filter>
<filter-mapping>
  <filter-name>icebase</filter-name>
  <url-pattern>/*</url-pattern>
  <dispatcher>REQUEST</dispatcher>
  <dispatcher>ASYNC</dispatcher>
  <dispatcher>ERROR</dispatcher>
</filter-mapping>
```

For `javax.servlet`, replace `JakartaFilter` with `JavaxFilter` in both names.
A WAR can run both the container filter and the Spring filter. They share
one request attribute so each request has one watch and one outcome.
A valid URL installs the integration even with `ICEBASE_ENABLED=false`.
Call `Icebase.setEnabled(true)` to start collecting future requests.

When several WARs load their own copies of the jar, they share one daemon
through the JVM default exception handler. Each keeps its own configuration
and counters. The last filter in an application releases an automatically
started reporter. Another deployment takes over if the daemon's owner
unloads. If your application calls `Icebase.start()` itself, call
`Icebase.stop()` as part of its shutdown.

### Spring Boot

Boot 2.7, 3 and 4 discover the auto-configuration from the jar.
No filter mapping or start call is needed. Boot supplies
`spring.application.name` when available. MVC retains the exception on
the request through resolution and async completion. WebFlux decides at
response commit, after error handling sets the status. An exception that
a WebFlux `@ExceptionHandler` turns into a 500 counts as a failed request,
but the library doesn't see its stack. Call `Icebase.report(exception)` in
such a handler to have it reported. Spring MVC needs no such call.
WebFlux watches synchronous subscription work and releases the thread
when subscription returns. A long asynchronous wait has no dedicated
thread to sample.

Boot also inspects already initialized singleton pools and public
Tomcat and Jetty web server APIs after context refresh.

### Pools and event loops

After startup, register any executors Icebase cannot discover. Use
`Icebase.watchPool(pool)` with a `ThreadPoolExecutor` or `ForkJoinPool`.
For embedded Tomcat or Jetty call `Icebase.watchServer(server)` after
the server starts. For Netty pass the event loop group to
`Icebase.watchServer(group)` or a single loop to
`Icebase.watchEventLoop(loop)`. Only use a single-threaded event loop
that queues tasks promptly. The first successful probe learns its thread.

Icebase watches up to 64 resources through weak references. A
healthy loop gets at most one probe per second. After a second of delay,
the watcher samples its thread every 250 ms or more. A pool must stay
saturated for five seconds before sampling. Both require three matching
samples. A thread pool qualifies when all current workers are busy, the
pool has reached its core size and work is waiting. Future timers do
not count. For a scheduled queue above 4,096 entries the reported count
is a lower bound of one due task to avoid copying a large heap.

Pool sampling checks up to 512 platform threads once
on sustained saturation and revisits at most 64 candidates. Fork/join
threads expose their pool. Standard executors don't expose their workers,
so attribution by common stack is approximate and ambiguous pools can
be missed. Container versions without accessible counters are skipped.
Virtual threads are sampled directly for tracked requests. JVM deadlock
visibility varies and there is no virtual-thread pool exhaustion signal.

### Server settings and data

The [common settings](#configuration) apply. Use these overrides before
startup or on the builder before `install()`.

| Variable | Method | Default and meaning |
|---|---|---|
| ICEBASE_SERVER | server | auto activates on servlet filter initialization or Spring Boot web startup. A servlet API jar or Netty on the class path leaves Swing detection active. Set true for standalone Netty and other JVM services, false to disable. Explicit Swing monitoring suppresses automatic server detection. |
| ICEBASE_STUCK_SECONDS | stuckSeconds | 30 for requests, 5 for the UI. An explicit setting of 1–3600 seconds applies to both. |
| ICEBASE_EXCLUDE_PATHS | excludePaths | Empty. Up to 16 space-separated exact request paths or trailing-star prefixes including context path, for example `/poll/* /wait`. Include synchronous long polls here. |

Exceptions escaping a filter are rethrown unchanged. Up to 256 recent
throwables are tracked weakly by identity to recognize wrappers and
rethrows. Only a final status of 500 or higher counts as a failure.
A 5xx response without an exception increments the failure count alone.
Client disconnects count as completed requests and produce no failure
or crash. Icebase recognizes container disconnect classes and checks
a bounded portion of I/O error messages locally for broken pipes and
connection resets. The heartbeat adds completed requests,
failed requests and newly detected stuck requests since the previous
beat, each capped at one billion. Failed delivery can lose a minute.
The dashboard and MCP show counts by release.

The local filter benchmark measured a median 50 ns per call (46–58 ns
across 20 runs) on an arm64 Mac with Corretto 18. Each run measured the
last of five batches of 200,000 calls through the active javax filter
with mock request and response objects, attribute cleanup, no path rules
and an empty chain. This measures the success path without real container
or network work. Run the `ServletTest.javaxCost` test to measure on your system.

The filter checks upgrade and event-stream indicators locally and can
check the path for exclusions. Servlet async work, SSE and WebSocket
upgrades are excluded from stuck sampling. An h2c upgrade stays watched.
The report contains code locations from the stack, including the handler
when available. No request path, query,
header, user, address, thread name or exception message is serialized.
The JVM envelope and declared fields are described below.

The watcher tracks up to 8,192 calls with four slot attempts per request.
Overflow still contributes to counts and errors. At most 32 overdue
requests are sampled per pass. Three matching stacks at least 250 ms
apart identify a blocked thread. After four times the threshold, a moving
stack can also qualify if its shared outer methods include a servlet or
an application package. Set `ICEBASE_PACKAGES` for custom launchers.
Each request can trigger at most one stuck report. A pause resets the
waiting period.

JVM deadlock detection runs once per minute. A timer at least a second
late sends `process_stall` with the elapsed window and GC time. It leaves
the stack empty because execution has already resumed. Clock disagreement
over one second, pauses over two minutes and a detected JDWP launch
suppress this signal. Short system sleep, a debugger attached later and
CPU starvation can look alike. Time spent delivering reports is excluded.
Each new kind has its own ten-distinct-reports-per-minute budget.

## Run the examples

The [setup projects](../examples/setup) share their marked snippets with
this guide. Each directory contains one source tree, a Maven POM and
two Gradle builds. Keep only the Gradle build file you want when copying
a project. Use `gradle run` for a program or `gradle war` for a servlet.
With Maven 3.9.9 use `mvn package` for a WAR. For a program run

```sh
mvn compile exec:exec -Dexec.executable=java -Dexec.args="-cp %classpath demo.Main"
```

| Project | What runs |
|---|---|
| [Spring Boot](../examples/setup/spring-boot) | A web endpoint on Boot 3.5.6. The test repeats with 4.0.0. |
| [javax](../examples/setup/servlet/javax) and [jakarta](../examples/setup/servlet/jakarta) | A servlet in a WAR on Tomcat 9 and 10 respectively |
| [Swing](../examples/setup/swing) | A label on the event dispatch thread |
| [JavaFX](../examples/setup/javafx) | A callback on the JavaFX Application Thread |
| [Command line](../examples/setup/cli) | A program that prints a line and exits |

From the checkout run `make fetch` once, then `make examples` with JDK 17
or later, Python 3.9 or later and a graphical session. It builds the local
jar, checks each marked region against this guide and runs every build
against a temporary Icebase server. It checks the saved crash and visits
each web endpoint. It checks the JavaFX launcher and tests Swing and
JavaFX freezes without `java.management`, loading JavaFX in a child loader.

This is outside `make gates` because it needs a display, builds 21 projects
and downloads test tools and libraries from Maven Central. The Gradle
wrapper supplies Gradle. The test keeps Maven and its cache under
`client/build/setup`. Run `make examples OFFLINE=1` after the first pass.

## Try it

Run from the checkout with a JDK and Gradle 9.9.4. The first run below
prints the exact JSON locally. No running server is needed.

```sh
make client
jar=client/build/libs/icebase-client-1.2.0.jar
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
| ICEBASE_TEST | property or environment only | false. Set to `true` for one test per JVM. |
| ICEBASE_TAG | tag | Empty. Optional development prefix for exception and violation classes. |
| ICEBASE_SWING | swing | auto detects a running AWT dispatch thread. Set true to request a probe, false to disable both Swing and JavaFX probes. Swing requires a graphical environment. |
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
  and seconds since reporting started unless overridden.
* Exception class and up to 64 class, method and line triples. The server
  accepts one cause, so the client walks up to 16 distinct exceptions
  and sends the deepest cause it reached. Out-of-memory and stack overflow
  use prebuilt reports with empty stacks and release an emergency memory reserve.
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

The client leaves out source file names, local paths, thread names, machine or user names, logs, command
lines or a persistent identifier. Use nonpersonal names in your application
metadata, code symbols and extra values. The destination sees the network
address. Check proxy logging separately. Your existing uncaught exception
handler can still log locally.

## Tell users and provide a switch

> Send anonymous crash and freeze reports to help us fix problems. Reports
> include code locations and basic system details.
> For a missing class, the app may send the full error message as the class name if it fits the class name format and has at most 200 characters. It sends no other error messages.
> A random number for this run lets us count active sessions each minute.
> You can turn this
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

### Application detectors and details

```java
Icebase.configure().swing(false).tag("dev")
    .declare("palette", "enum:light,dark")
    .details(() -> Collections.singletonMap("palette", "dark"))
    .install();
Icebase.reportStall("Layout", stack, measurements);
Icebase.reportStall(3);
```

Use the first report for a known event and the second for missed beats
alone (1–100). A fixed event label must be 1–200 printable ASCII characters.
Use no user input. A tag starts with a lowercase letter and contains up to
32 lowercase letters, digits or hyphens. It prefixes the exception or
violation class with a colon separator. The combined name is cut at 200.
Watchdogs have no class. Omit the tag in production. Explicit
`swing(false)` declares that you supply UI monitoring. This sends zero
stalls on quiet beats. Leave auto detection on for unknown coverage.
Repeated, rate-limited and queue-overflow stalls still count.

Pass null for unavailable data. The client copies up to 512 stack elements.
Leave the measurements map and nested lists unchanged after handing them
over. Use Integer or Long for counters. Supply all three of `gc_window_ms`,
`gc_time_ms` and `gc_count` together. Optional independent fields are
`edt_cpu_ms`, `process_cpu_ms`, `system_cpu_pct`, `phys_free_mb` and
`cpu_threads` (a List of maps). See [limits and shapes](PARITY.md#desktop-and-android).

The details supplier runs on a daemon for each admitted ordinary report.
It has two seconds. Failure or timeout leaves the base report intact.
An uninterruptible supplier can prevent later details. Return printable
strings for `os_arch`, `jre_version`, `java_vendor`, `max_memory_mb`,
integers for `heap_used_mb`, `uptime_s`, `thread_count`, `thread_peak`,
`thread_stack_mb`, and a List of maps for `thread_groups`. Invalid values
are omitted and a warning names the field once. Declare dynamic extras with
the same type as on the server, without the label (`bool`, `int:N`,
`version:N`, `enum:a,b`, or, on desktop and Android, `text:N`).
Mirror required pairs with `.declare("ready", "bool+duration")` and
`.declare("duration", "int:500")`. If one is missing or invalid, both
are omitted. Both fixed and dynamic fields share 16 slots.
**Text can leak private data.** Even printable ASCII up to 800 characters
can contain messages, paths, addresses or identifiers. Only use reviewed,
application-controlled strings. Include any extras in your consent text.

For an immediate process exit call `Icebase.reportNow(failure)` after
installation. It bypasses report limits and saves directly on the caller
for the next launch without network work. Encoding has a 400 ms budget
(including at most 300 ms for details). A stuck throwable falls back to
its class. Allow about 500 ms overall on healthy storage. Java cannot
bound a synchronous filesystem call. A full or inaccessible disk can lose it.
Prebuilt emergency reports skip callbacks. Out-of-memory failures include
only a fixed category. For ClassNotFoundException and NoClassDefFoundError,
`missing_class` accepts up to 200 ASCII characters in identifier segments
separated by dots or slashes. A single identifier also qualifies.

## Agent

With the same environment variables, launch your application with
`java -javaagent:client/build/libs/icebase-client-1.2.0.jar -jar demo.jar`.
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
  The HTTP suite starts isolated Boot 2.7, 3 and 4 applications in parallel
  with Tomcat, Jetty and Reactor Netty. It checks the actual Icebase databases.
  JDK 21 or later adds a virtual-thread run. From `client`, run
  `./gradlew timings -PtimingRuns=20` to repeat the timing tests separately.
