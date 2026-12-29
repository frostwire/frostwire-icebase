# Dependencies

Use Blood **0.0.25**. The Makefile verifies the compiler version and uses
`--frozen` with [package.lock](package.lock).

| Component | Version | License |
| --- | --- | --- |
| Blood `http` | 0.1.0 from Blood tag `v0.0.25`, commit `427981f4d5a53da52eaa1f70b75170bd23c2de46` | MIT |
| `html`, `schedule`, `tls`, `tls.io` pulled by `http` | 0.1.0 from the same commit | MIT |
| [SHA-256](https://github.com/B-Con/crypto-algorithms/tree/cfbde48414baacf51fc7c74f275190881f037d32) in `c/sha256/` | crypto-algorithms `cfbde48414baacf51fc7c74f275190881f037d32` | [Public domain](https://github.com/B-Con/crypto-algorithms/blob/cfbde48414baacf51fc7c74f275190881f037d32/README.md) |
| [Openwall crypt_blowfish](https://www.openwall.com/crypt/crypt_blowfish-1.3.tar.gz) in `c/crypt_blowfish/` | 1.3 | [Public domain with permissive fallback](c/crypt_blowfish/NOTICE) |
| SQLite amalgamation in `c/sqlite/` | 3.55.0 | Public domain |

On Linux and macOS, `icebase map upload` uses the system curl already
used by the installer (curl 7.55 or later for headers from stdin).

The Linux watcher needs curl 7.55 or later with HTTPS and a system trust
store. It reads the bearer header from a pipe. Journal inputs also need
systemd journalctl with JSON output, `--output-fields` and cursor support.
Use a trusted PATH for both helpers. Membership
in systemd-journal grants access to the entire journal.

The Android jar compiles against SDK platform 36 (Android SDK license).
It depends only on the Java core. Tests use JUnit Jupiter 5.14.4 (EPL 2.0).
The optional sample uses Android Gradle Plugin 9.5.3 (Apache 2.0),
JUnit 4.13.2 (EPL 1.0) and Robolectric 4.18.1 (MIT) for local tests.

The only Blood package fetch is the pinned HTTP dependency tree. SQLite
is compiled locally with extension loading disabled and single-threaded
access. Run one synchronous HTTP worker per process.

The vendored SHA-256 is adapted from Brad Conte's public-domain implementation,
provided without warranty. Local changes include an unsigned shift for the high
byte, a size-based update loop and clearing the schedule and context. The local
HMAC wrapper is MIT licensed under [LICENSE](LICENSE). The same sources build
on both platforms. [Tests](tests/crypto_tests.blood) cover [NIST SHA-256 examples](https://csrc.nist.gov/CSRC/media/Projects/Cryptographic-Standards-and-Guidelines/documents/examples/SHA256.pdf)
and [RFC 4231](https://www.rfc-editor.org/rfc/rfc4231.html) cases 1, 2, 6 and 7.

The macOS and Linux builds compile the same Openwall C implementation.
The upstream archive SHA-256 is
`83fa01fca6996fe8d882b7f8e9ba0305a5664936100b01481ea3c6a8ce8d72fd`.
Only `crypt_blowfish.c` and `crypt_blowfish.h` are needed. Their opening
comments are preserved in NOTICE. The implementation is unchanged.
[Password tests](tests/crypto_tests.blood) include vectors from the archive's
`wrapper.c`. The shim accepts bcrypt variants 2a, 2b and 2y at costs 4–12.

The [embedded stylesheet and JavaScript](src/dashboard/assets.blood) are FrostWire's
dashboard assets. They use no third-party scripts, fonts or images.

See [the build instructions](docs/INGESTION.md#static-linux-builds) for sysroots.

The tests use Python 3.9 or later and its standard library. The optional
memory measurement uses the system `ps` command.

## Blood license

MIT License

Copyright (c) 2026 Anomaly

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
