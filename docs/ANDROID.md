# Icebase for Android

```groovy
repositories {
    maven { url = 'https://dl.frostwire.com/maven'; content { includeGroup 'com.frostwire' } }
}
dependencies { implementation 'com.frostwire:icebase-android:1.3.0' }
```

The adapter is new: it is tested on emulated Android versions, not yet in a
released application on real phones. To build it yourself run `make client`
with SDK platform 36 in `ANDROID_HOME` or `~/Library/Android/sdk`. Without
that platform the build skips Android and says so. The plain Java 8 jar brings in the core. It needs
API 26 or later, no resources, Google services or lifecycle library.
Declare only `android.permission.INTERNET` for Icebase.

In the main process, after `super.onCreate()` in your Application, call
`com.frostwire.icebase.IcebaseAndroid` with the saved preference available
in memory. Supply your own HTTPS origin.

```java
IcebaseAndroid.configure(this).url(origin).app("android")
    .enabled(consent).install();
```

Register that id on the server with `kind = "android"`. Installation
registers activity and crash callbacks and starts a daemon. The daemon
reads versionName and versionCode from the package manager. Override them
with `.version("1.2").build("42")`. Use [release tokens](JAVA.md#configuration).
Call the installer once. Use `Icebase.report(error)` for handled failures
after startup. See [application detectors and details](JAVA.md#application-detectors-and-details)
for custom measurements, `.details(...)`, `.declare(...)` and `.tag("dev")`.
Review every text value for private data.

## What users can choose

> Help improve the app by sending error, crash, freeze and process exit
> reports. Each report includes the app ID, version and build, a random
> report number, report type and format version, Android API and Java
> versions, processor count, memory range and time since reporting began.
> It can include error and cause names, a memory error
> category, code locations (classes, methods and line numbers), freeze
> type and counts, and why Android stopped the app and its priority.
> Native crashes can include library and function names, build IDs and
> code offsets. A code map ID may help identify the original code.
> For a missing class, the app may send the full error message as the class name if it fits the class name format and has at most 200 characters. It sends no other error messages.
>
> While you use the app or it runs a background job, it also sends a
> regular message with the app ID, version and build, a random number
> for this session and counts of crashes and freezes. This helps count
> active sessions and how often problems occur. The receiving server
> always sees the sender's IP address. You can turn reporting off at
> any time and clear reports waiting on this device.

Save the choice in the app and call `IcebaseAndroid.setEnabled(choice)`
when it changes. Disabled startup and opt-out discard queued reports and
the local exit record. A fresh opt-in begins a new window. Reports already
delivered cannot be recalled. Name any tags, custom event labels, measurements
and additional fields your app sends in the notice. Remove unused options.

## What goes over the wire

* Uncaught exceptions use the [Java envelope](JAVA.md#what-leaves-the-application)
  with Android API level. The startup thread doubles as a fatal writer.
  The handler allows 480 ms for local saving, including any pending startup,
  and calls its predecessor even on failure or timeout. The next active
  run sends the file. Slow storage or a process killed early can lose it.
* From API 30 the daemon checks up to 16 recent exits on startup. The
  private no-backup directory holds the preceding run's PID, start time,
  release and last exit timestamp. These local PID and time values never
  leave the device. We match process name, PID and time. Required version
  and build use `0` when unknown. An upgrade never substitutes its own
  release for a previous one. History can be incomplete. There is no
  recovery of events preceding the first consenting startup.
* A Java crash before installation can be lost. Android's Java crash record
  has no link to a saved report. Files have no process ID and may already
  have been sent or removed. To avoid duplicates we skip Java crash records
  in exit history, even if the queue is empty.
* An ANR becomes one strictmode stall with a fixed label from
  `input`, `broadcast`, `service`, `foreground_service`, `content_provider`
  or `other`. Only Java frames of the main thread are read, at most 64
  from the first 256 KiB. Lines are cut at 2 KiB. Missing traces give
  an empty stack. No description, raw trace, ordinary source filename,
  exception message, device ID, account, log or path is sent.
* From API 26 through 29 a foreground activity gets a main Looper probe.
  Five seconds without a reply plus three agreeing samples at least
  250 ms apart produce a stall. Debugging, inactivity, sleep and long
  scheduling gaps reset the timer. This can miss stalls during slow I/O.
* Native crashes, low memory, excessive resource use, initialization failure
  and foreground service timeouts each send one `process_exit` with importance.
  We skip routine low-memory reclaims of cached or gone processes.
  From API 31 the adapter reads up to 1 MiB of the native tombstone and sends
  up to 64 frames of the crashing thread. Only library basenames, symbols,
  build IDs and relative offsets leave the phone. A missing or broken trace
  still gives an exit. A foreground service ANR counts once as a stall.
  Earlier exits never increment the new session's crash or stall totals.
  On HTTP 400 the adapter retries once as an empty-stack crash named
  `system-exit:IMPORTANCE:REASON`. Network failures keep the original queued.
* With `.mapIds(true)` the adapter sends at most one `r8_map_id` from the
  stack or cause. It must be `r8-map-id-` followed by 64 hex digits. On
  HTTP 400 the adapter retries without this field.

## Read minified stacks

Use the adapter and server built from this checkout for these features.
The dependency example above names the last published release. Add
`.mapIds(true)` before `.install()` and use an Android app id on the server.
No extra field declaration is needed. An existing `field.r8_map_id` text
declaration can stay. Keep each release's mapping.txt private.

### Once per server

Use Linux or macOS. Generate a separate random write token in your build
secret store. For example, in a private build shell with tracing off:

```sh
export ICEBASE_MAP_TOKEN="$(openssl rand -hex 32)"
printf %s "$ICEBASE_MAP_TOKEN" | openssl dgst -sha256
```

Save the token in CI. Put only the 64 lowercase hex digits printed by the
second command in `ICEBASE_MAP_TOKEN_SHA256` in the server environment
(the service's icebase.env for setup installs, or the folder's icebase.env
for `icebase run`). Restart the server.
Keep the token out of app code, Gradle files, command arguments and logs.
It can add a map for any active Android app. Pausing or removing the app,
changing its kind or changing its build rule cancels an unfinished upload.
Installed maps stay on disk. The token cannot read reports or
replace a different map. Reusing the MCP token disables uploads.

Use a private HTTPS route for `POST /private/map` and restrict access to
the build network. With an older Icebase nginx site, add these lines beside
the existing Authorization header and reload nginx after checking the file.

```nginx
proxy_set_header X-Map-App $http_x_map_app;
proxy_set_header X-Map-Offset $http_x_map_offset;
```

### Each release

Use the same app id and build the phone sends. Set `ICEBASE_URL` to the
HTTPS origin without a trailing slash and supply `ICEBASE_MAP_TOKEN` from
CI. Run the commands before distributing the app.

```sh
icebase map pack --app android --build 42 --input mapping.txt --output release.ibmap
icebase map upload release.ibmap
```

For a single release variant, copy [icebase-map.gradle](../client/android/sample/icebase-map.gradle)
beside the app's Groovy build.gradle. Adjust the app id and add
`apply from: 'icebase-map.gradle'` after the Android block. Put icebase
and curl on PATH. The task uses versionCode, skips upload if either
variable is missing and warns on failure after `assembleRelease`. For
flavors, match the mapping path and version code to each variant.
Serialize uploads. If interrupted, repeat the upload from the start.

The dashboard and MCP show translated stacks and exception names.
System classes stay as sent. Icebase marks R8 outlines and their call
sites as synthesized. Only the call sites count toward grouping and titles.
For methods missing from a known class in the map, Icebase restores the
class name and keeps the method and line as sent.
The pack command counts unknown metadata lines it skips.
If upload returns 503, check server storage and free space. An unresolved frame keeps
its original location. Uploading later only helps future reports. Retain
the packed files separately from `icebase backup` for restoring a server.
See [format and limits](DESIGN.md#r8-translation-before-grouping).

## Sessions and network

A session starts with activity or declared work. It ends on process death
or after 30 consecutive inactive minutes. This avoids counting rotations
and short interruptions as new sessions, even if Android keeps a process
cached for days. The next active period gets a fresh random in-memory ID.
Use `IcebaseAndroid.working(true)` at foreground service start and
`working(false)` when the last job finishes. While an activity is started
or work continues, the daemon can send queued reports. With neither,
it waits without an alarm or wake lock.

The first heartbeat starts the live count. With a started activity it
repeats every minute. With work alone it repeats about every four minutes.
After a failed beat, quiet work retries after one minute. A successful
beat or three failures in a row restore the four-minute interval.
The server counts a session as live for five minutes after a beat. Sleep
or a lost message can leave a gap. Starting an activity wakes the reporter
and restores the minute schedule without changing the session ID.

The server learns about crashes and freezes from heartbeat counts.
Pending counts keep the one-minute deadline from the last beat, even
during background work. Counts clear on success. Only events counted
before a successful beat can affect that session's rates. A fatal crash
saved for the next start cannot update the old session.

In the background the crash handler still saves exceptions. The app
can report errors and stalls. There is no live freeze check on a service
or background thread. On API 26 to 29 the main thread probe runs only
with a started activity. From API 30 Android can supply past ANRs at
the next start. A quiet service waits for the next beat, a state change,
a report or a queued retry.

Without a main thread probe, heartbeats and queued reports allow about
five seconds to connect and start receiving a reply. Each TLS handshake
read gets its own timeout, so the handshake can take longer. During a
live probe both keep the short 800 ms socket timeouts. A slow exchange can
delay the reporter. The crash handler never waits for the network.

### Cost of one quiet service hour

| Android | Reporter wake-ups before | After | Connections before | After |
|---|---:|---:|---:|---:|
| API 26 | 14,400 | 15 | 60 | 15 |
| API 36 | 3,600 | 15 | 60 | 15 |

We advanced a simulated hour by each requested wait in Robolectric,
with continuous work, no activity, no reports and successful replies.
We counted reporter cycles and TCP connections accepted by one local
HTTP listener. Each HTTPS post also opens one connection. These figures
measure the schedule, not phone wake-ups or battery use.

Active traffic can use metered data. With only INTERNET the adapter
doesn't query network cost. The destination can see the network address.
Check proxy logging.

## Verification

`make gates` includes plain JUnit tests with the SDK present. For the
optional minified APK and Robolectric tests use JDK 21 or later, set
`ANDROID_HOME`, and run from `client` with the SDK installed.

```sh
./gradlew --offline jar
cd android/sample
../../gradlew --offline -Pandroid.builder.sdkDownload=false assembleRelease testDebugUnitTest
cd ../../..
python3 tests/maps.py --sample
```

The sample uses AGP 9.5.3, R8 full mode and an invalid destination.
The adapter ships consumer rules for the optional JVM APIs. Keep the
rules when repackaging. Test with your own shrinker and release settings.
