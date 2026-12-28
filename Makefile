# macOS make 3.81 ignores an exported PATH for simple commands, so name the compiler in full.
BLOOD ?= $(HOME)/.local/share/blood/0.0.25/blood
export PYTHONDONTWRITEBYTECODE := 1

CASES := transport java stacks combinations groups cli dropped rollback busy heartbeat sessions short_key \
         titles grouping schema existing legacy lifecycle large_filter rollup ranking access protocol \
         arguments changes listing short_bearer long_bearer copies \
         live charts settlement assets signin remember filters actions escaping disabled misconfigured unavailable

.PHONY: build check test parity gates version

build: icebase

version:
	@$(BLOOD) --version | grep '^blood 0\.0\.25 '

icebase: $(filter-out %_tests.blood,$(wildcard *.blood)) package.lock $(wildcard c/crypt_blowfish/*) c/sha256/sha256.c c/sha256/sha256.h $(wildcard c/*.h c/compare/*.h) c/shim.c c/sqlite/sqlite3.c c/sqlite/sqlite3.h | version
	$(BLOOD) build icebase.main --release --frozen -o $@

check: version
	$(BLOOD) check --frozen

test: version
	@set -e; file=$$(mktemp "$$PWD/.vectors.XXXXXX"); trap 'rm -f "$$file"' EXIT; \
	PYTHONPATH=tests/parity python3 tests/vectors.py > "$$file"; \
	ICEBASE_TEST_CONFIG=examples/frostwire.toml ICEBASE_TITLE_VECTORS="$$file" BLOOD_NO_VERDICT_CACHE=1 $(BLOOD) test --frozen

parity: build
	@set -e; for c in $(CASES); do \
		python3 tests/parity/run.py --target command --only $$c -- ./icebase --config examples/frostwire.toml; \
	done
	python3 tests/ingestion.py
	python3 tests/compare.py
	python3 tests/mcp_limits.py
	python3 tests/dashboard.py
	python3 tests/settings.py
	python3 tests/server.py
	python3 tests/restart.py
	python3 tests/support.py
	python3 tests/install.py

gates: check test parity

.PHONY: linux linux-x86_64 linux-aarch64
linux: linux-x86_64 linux-aarch64

linux-x86_64 linux-aarch64: linux-%: version
	@set -e; root="$${BLOOD_MUSL_SYSROOT:-/}"; \
	if test -d "$$root/musl-$*"; then root="$$root/musl-$*"; fi; \
	BLOOD_CPU=generic BLOOD_MUSL_SYSROOT="$$root" $(BLOOD) build icebase.main --release --frozen \
	    --target $*-linux-musl -o icebase-linux-$*

.PHONY: client client-test client-smoke
GRADLE ?= ./gradlew
client:
	cd client && $(GRADLE) publishClientPublicationToFolderRepository

client-test: build
	cd client && $(GRADLE) test javadoc

# The jar on another JDK: make client-smoke SMOKE_JDK=/path/to/jdk8
SMOKE := client/build/smoke
client-smoke: client
	mkdir -p $(SMOKE)
	"$(SMOKE_JDK)/bin/javac" -cp client/build/libs/icebase-client-1.0.0.jar -d $(SMOKE) client/src/smoke/Smoke.java
	! "$(SMOKE_JDK)/bin/java" -Djava.awt.headless=true -cp client/build/libs/icebase-client-1.0.0.jar:$(SMOKE) Smoke 2>$(SMOKE)/log
	grep '"exception_class":"java.lang.IllegalStateException"' $(SMOKE)/log
	grep 'Exception in thread "main"' $(SMOKE)/log

ifneq ($(shell javac -version 2>/dev/null || test -x "$(JAVA_HOME)/bin/javac" && echo yes),)
gates: client-test
endif
