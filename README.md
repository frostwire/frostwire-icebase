<p align="center"><img src="logo/icebase.svg" alt="Icebase: a flame made of ice" width="170"></p>

<h1 align="center">Icebase</h1>

<p align="center"><b>Know when your Java app breaks. Without telling Google who uses it.</b></p>

<p align="center">
<a href="https://github.com/frostwire/frostwire-icebase/actions/workflows/ci.yml"><img src="https://github.com/frostwire/frostwire-icebase/actions/workflows/ci.yml/badge.svg" alt="CI"></a>
<a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-blue.svg" alt="License: MIT"></a>
</p>

Your app crashed on somebody's computer last night. To find out why, you shouldn't have to hand
an advertising company a list of everyone who runs it.

Icebase is the open source, self-hosted alternative to Firebase's crash reporting and release
monitoring, made for Java developers. Desktop, server and Android, on one dashboard, on a machine
you own. Your users' data goes to you and nobody else.

- **Crashes, grouped.** A thousand reports of one bug are one issue. Close it, and it reopens by
  itself if a newer build still has the bug.
- **Freezes, explained.** A stuck window, a stuck request, a blocked event loop, an exhausted thread
  pool, a deadlock: you get the stack that is holding things up.
- **Releases, compared.** How many sessions run each version right now, and how many of them are
  free of crashes and freezes.
- **Nothing to leak.** Reports have no user, no device id, no address and no exception message, with
  one exception: when Java can't find a class, the message is its name, and that is sent
  ([the exact rule](docs/JAVA.md#tell-users-and-provide-a-switch)). Sessions are random numbers that
  end with the run. What was never collected can't be sold, stolen or subpoenaed.
- **Your coding agent can read it.** A built-in MCP server lets it look up an issue, read the stack
  and close the issue once it is fixed.
- **One small program.** About 3 MB, with SQLite inside. No PHP, no Redis, no cloud account, no
  bill that grows with your users.

It comes from [FrostWire](https://www.frostwire.com), where it has been catching crashes and
freezes on real people's computers. This version is a rewrite in [Blood](https://github.com/anomalyco/blood).

## What works today

| Your app | Icebase server | Java library |
| --- | --- | --- |
| Server: Spring Boot 2.7 to 4, servlets, Netty | yes | yes |
| Desktop: Swing and JavaFX | yes | yes |
| Android | yes | [API 26+](docs/ANDROID.md), crashes, UI stalls, exit counts and active sessions |
| Native programs, such as Rust | yes | not needed, send the [JSON reports](docs/PARITY.md) |
| Error logs of a Linux server: PHP, nginx, Rust, the journal | yes | not needed, [`icebase watch`](docs/LOGS.md) reads them |

Icebase replaces Crashlytics and release health. It has no push messages, no database, no screen or
country statistics, and on purpose no way to count or follow people.
Download the server from [frostwire.com/downloads](https://www.frostwire.com/downloads#icebase), for
Linux, macOS and Windows. The Java library is in FrostWire's Maven repository.

## Try it

[Download it](https://www.frostwire.com/downloads#icebase), extract it and run

```sh
./icebase run
```

The first start prints the address of the dashboard, the user `admin`, a password and an MCP token.
Everything stays in the folder `icebase-data`. To build it yourself, get [Blood 0.0.25](docs/INGESTION.md)
and use `make fetch` and `make run`.

## Add your app

Sign in and open **Settings → Apps → Add app**. Enter a name, review the
suggested id and choose your kind of app. The guide fills in this server’s
address and your app id. Choose Gradle Kotlin, Gradle Groovy or Maven.
For the Java test switch, use [the client built from this checkout](docs/JAVA.md).
Send a test crash, click **Check again**, then open the issue.

![Swing setup with the Gradle Kotlin dependency and a test crash](docs/setup.png)

Return with **Setup** beside the app. See [Java](docs/JAVA.md),
[Android](docs/ANDROID.md) and [Settings](docs/SETTINGS.md) for details.

## Install

On a Linux server with systemd:

```sh
curl -fsSL https://github.com/frostwire/frostwire-icebase/releases/latest/download/install.sh | sudo sh
```

Press Enter for one Java app and local access. Save the generated password
and token when they appear. Sign in as **admin** at
`http://127.0.0.1:8787/admin` on that server. Run `icebase doctor` to
check the installation.

## Connect an app

Use the application id shown by setup as `platform`. With defaults it is
`app`. Send JSON reports to `POST /` and heartbeats to `POST /presence`.
Use a fresh random session id on each launch. Use HTTPS for remote apps.
The [Java client](docs/JAVA.md) catches crashes and detects Swing freezes.
It also watches Spring Boot and servlet applications.
For other clients see the
[wire format](docs/PARITY.md) and [application settings](docs/SETTINGS.md).

[Installation, HTTPS and backups](docs/INSTALL.md) ·
[Server and MCP](docs/INGESTION.md) · [Shadow and compare](docs/SHADOW.md) · [Design](docs/DESIGN.md) ·
[Changelog](changelog.txt) · [Dependencies](DEPENDENCIES.md) · [For coding agents](AGENTS.md) · [MIT license](LICENSE)

Firebase and Crashlytics are trademarks of Google. Icebase is not affiliated with Google.
