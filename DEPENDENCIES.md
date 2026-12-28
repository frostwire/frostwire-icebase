# Dependencies

Use Blood **0.0.25**. The Makefile verifies the compiler version and uses
`--frozen` with [package.lock](package.lock).

| Component | Version | License |
| --- | --- | --- |
| Blood `http` | 0.1.0 from Blood tag `v0.0.25`, commit `427981f4d5a53da52eaa1f70b75170bd23c2de46` | MIT |
| `html`, `schedule`, `tls`, `tls.io` pulled by `http` | 0.1.0 from the same commit | MIT |
| SQLite amalgamation in `c/sqlite/` | 3.55.0 | Public domain |

The only package fetch is the pinned Blood HTTP dependency tree. SQLite
is compiled locally with extension loading disabled and single-threaded
access. Run one synchronous HTTP worker per process.

SHA-256 and HMAC use system CommonCrypto on macOS and OpenSSL libcrypto
on Linux. Linux builds need local development headers and libraries for
libcrypto and libcrypt with bcrypt support. The password function fails
closed on macOS. The ingestion endpoints do not use password authentication.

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
