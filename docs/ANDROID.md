# Icebase for Android

```groovy
repositories {
    maven { url = 'https://dl.frostwire.com/maven'; content { includeGroup 'com.frostwire' } }
}
dependencies { implementation 'com.frostwire:icebase-android:1.2.0' }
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

> Send anonymous crash and freeze reports to help improve the app.
> Reports include code locations, app and system versions, basic resource
> information and why Android stopped the app. While the app is active,
> a random session number helps count sessions. You can turn this off
> at any time and clear reports waiting on this device.

Save the choice in the app and call `IcebaseAndroid.setEnabled(choice)`
when it changes. Disabled startup and opt-out discard queued reports and
the local exit record. A fresh opt-in begins a new window. Reports already
delivered cannot be recalled. Include any additional fields in your notice.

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
  From API 31 the adapter reads up to 1 MiB of the native tombstone and sends
  up to 64 frames of the crashing thread. Only library basenames, symbols,
  build IDs and relative offsets leave the phone. A missing or broken trace
  still gives an exit. A foreground service ANR counts once as a stall.
  Earlier exits never increment the new session's crash or stall totals.
  On HTTP 400 the adapter retries once as an empty-stack crash named
  `system-exit:IMPORTANCE:REASON`. Network failures keep the original queued.
* For R8 builds add `field.r8_map_id = "text:74 R8 map"` under the Android
  app on the server **before** calling `.mapIds(true)`. The adapter then
  emits at most one exact `r8-map-id-` plus 64 hex digits found in a frame.
  Without the declaration leave this off. Keep mapping.txt private for
  the build. [Translation](DESIGN.md#r8-translation-before-grouping) is
  a proposed server feature.

## Sessions and network

A session starts with activity or declared work. It ends on process death
or after 30 consecutive inactive minutes. This avoids counting rotations
and short interruptions as new sessions, even if Android keeps a process
cached for days. The next active period gets a fresh random in-memory ID.
Use `IcebaseAndroid.working(true)` at foreground service start and
`working(false)` when the last job finishes. While an activity is started
or work continues, the daemon can send queued reports and one heartbeat
per minute. Otherwise it waits without an alarm or wake lock.
Active traffic can use metered data. With only INTERNET the adapter
doesn't query network cost. The destination can see the network address.
Check proxy logging.

## Verification

`make gates` includes plain JUnit tests with the SDK present. For the
optional minified APK and Robolectric tests use JDK 21 or later, set
`ANDROID_HOME`, and run from `client` with the SDK installed.

```sh
./gradlew jar
cd android/sample
../../gradlew assembleRelease testDebugUnitTest
```

The sample uses AGP 9.5.3, R8 full mode and an invalid destination.
The adapter ships consumer rules for the optional JVM APIs. Keep the
rules when repackaging. Test with your own shrinker and release settings.
