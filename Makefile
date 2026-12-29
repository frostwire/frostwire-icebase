# Makefile of Icebase. `make` lists the targets. `make gates` is what CI runs, and every CI step is
# one of these targets, so nobody has to remember the long compiler lines.
.PHONY: help build run check lint test parity e2e gates fetch version linux linux-x86_64 linux-aarch64 macos macos-arm64 macos-x86_64 windows \
	examples client client-test client-smoke client-publish release release-test

default: help

# macOS make 3.81 ignores an exported PATH for simple commands, so name the compiler in full.
BLOOD ?= $(HOME)/.local/share/blood/0.0.25/blood
export PYTHONDONTWRITEBYTECODE := 1
GRADLE ?= ./gradlew
PORT ?= 8787
# The settings of the FrostWire server: every behaviour of the original one is on.
CONFIG := examples/frostwire.toml
SOURCES := $(shell find src c -type f) package.blood package.lock

# Behaviour shared with the original PHP server. CASE="charts signin" runs only those.
CASE ?= transport java stacks combinations groups cli dropped rollback busy heartbeat sessions short_key \
	titles grouping schema existing legacy lifecycle large_filter rollup ranking access protocol \
	arguments changes listing short_bearer long_bearer copies \
	live charts settlement assets signin remember filters actions escaping disabled misconfigured unavailable
# Icebase's own behaviour, against the built program: tests/NAME.py. E2E=install runs only that.
# Blood discovers tests/log_contract.blood and tests/log_parse.blood automatically.
LOG_E2E := $(patsubst tests/%.py,%,$(wildcard tests/watch.py tests/log_ingest.py tests/log_views.py))
E2E ?= maps android addresses ingestion compare mcp_limits dashboard settings setup_guide server restart run support install $(LOG_E2E)

# ----------------------------------------------------------------------------------------------------------------------
# Build and run
# ----------------------------------------------------------------------------------------------------------------------

help: ## List the targets
	@grep -hE '^[a-zA-Z0-9_-]+:.*?## ' $(MAKEFILE_LIST) | awk 'BEGIN {FS = ":.*?## "}; {printf "  %-14s %s\n", $$1, $$2}'

build: icebase ## Release build for this computer: ./icebase

# PREBUILT=1 tests the ./icebase that is there, on a computer without the compiler.
ifdef PREBUILT
icebase:
	@test -x $@
else
icebase: $(SOURCES) | version
	$(BLOOD) build icebase.main --release --frozen -o $@
	@touch $@
endif

run: build ## Start a local server (PORT=8787). The first start prints the sign-in, .run/server/ keeps it all
	@mkdir -p .run
	@ICEBASE_PORT=$(PORT) ./icebase run .run/server

fetch: ## Download the packages named in package.lock (once per checkout)
	$(BLOOD) pkg fetch

version:
	@$(BLOOD) --version | grep '^blood 0\.0\.25 ' || { echo "Icebase builds with Blood 0.0.25: set BLOOD=/path/to/blood"; exit 1; }

# ----------------------------------------------------------------------------------------------------------------------
# Quality gates
# ----------------------------------------------------------------------------------------------------------------------

check: version ## Types and ownership
	$(BLOOD) check --frozen

lint: version ## Strict lint, any warning fails
	$(BLOOD) lint --frozen

test: version ## Unit tests, with the title vectors of the parity suite
	@set -e; file=$$(mktemp "$$PWD/.vectors.XXXXXX"); trap 'rm -f "$$file"' EXIT; \
	PYTHONPATH=tests/parity python3 tests/vectors.py > "$$file"; \
	ICEBASE_TEST_CONFIG=$(CONFIG) ICEBASE_TITLE_VECTORS="$$file" BLOOD_NO_VERDICT_CACHE=1 $(BLOOD) test --frozen

parity: build ## Same answers as the original PHP server (CASE="charts signin" for some)
	@set -e; for c in $(CASE); do \
		python3 tests/parity/run.py --target command --only $$c -- ./icebase --config $(CONFIG); \
	done

e2e: build ## The built program from the outside (E2E="settings install" for some)
	@set -e; for t in $(E2E); do echo "tests/$$t.py"; python3 tests/$$t.py; done

release-test: ## Tests of the release script, without network
	python3 tests/release.py

release: ## Plan the release of VERSION: GitHub, Maven, website, blog. GO=1 does the steps that are left
	@test -n "$(VERSION)" || { echo "usage: make release VERSION=1.2.0 [GO=1]"; exit 1; }
	python3 tools/release.py $(VERSION) $(if $(GO),--go)

gates: check lint test parity e2e release-test ## Everything that has to pass before a commit
# The Java library too, where there is a JDK.
ifneq ($(shell javac -version 2>/dev/null || test -x "$(JAVA_HOME)/bin/javac" && echo yes),)
gates: client-test
endif

# ----------------------------------------------------------------------------------------------------------------------
# Static programs for servers
# ----------------------------------------------------------------------------------------------------------------------

linux: linux-x86_64 linux-aarch64 ## Both static Linux programs (ld.lld and musl, see docs/INGESTION.md)

linux-x86_64 linux-aarch64: linux-%: version
	@set -e; root="$${BLOOD_MUSL_SYSROOT:-/}"; \
	if test -d "$$root/musl-$*"; then root="$$root/musl-$*"; fi; \
	BLOOD_CPU=generic BLOOD_MUSL_SYSROOT="$$root" $(BLOOD) build icebase.main --release --frozen \
	    --target $*-linux-musl -o icebase-linux-$*

macos: macos-arm64 macos-x86_64 ## Both programs for macOS 15 and later (on a Mac)

macos-arm64 macos-x86_64: macos-%: version
	BLOOD_CPU=generic $(BLOOD) build icebase.main --release --frozen --target $(if $(filter arm64,$*),macos-arm64,macos-x64) -o icebase-macos-$*

windows: version ## The program for Windows on x86_64 (on Windows, with Visual Studio's C++ tools and Clang)
	BLOOD_CPU=x86-64 $(BLOOD) build icebase.main --release --frozen -o icebase-windows-x86_64.exe

# ----------------------------------------------------------------------------------------------------------------------
# Java library
# ----------------------------------------------------------------------------------------------------------------------

examples: build ## Build and run Java setup projects (OFFLINE=1 after the first run)
	cd client && $(GRADLE) $(if $(filter 1,$(OFFLINE)),--offline) :publishClientPublicationToFolderRepository
	python3 tests/examples.py

client: ## The Java library, as a Maven repository in client/build/repo
	cd client && $(GRADLE) publishClientPublicationToFolderRepository

# DEST is the maven folder of the web server, as rsync takes it. Older versions stay: Gradle adds this
# one to the published index, and --ignore-existing never replaces a file of a published version.
client-publish: ## Publish the Java library to a Maven repository (DEST=host:/path/maven URL=https://host/maven)
	@test -n "$(DEST)" && test -n "$(URL)" || { echo "Set DEST and URL"; exit 1; }
	@test -z "$$(git status --porcelain)" || { echo "Commit first"; exit 1; }
	rm -rf client/build/repo
	@set -e; for a in icebase-client icebase-android; do \
		d=client/build/repo/com/frostwire/$$a; mkdir -p $$d; \
		curl -fs -o $$d/maven-metadata.xml $(URL)/com/frostwire/$$a/maven-metadata.xml \
			&& grep -q "<artifactId>$$a<" $$d/maven-metadata.xml || rm -f $$d/maven-metadata.xml; \
	done
	$(MAKE) client
	test -d client/build/repo/com/frostwire/icebase-android/*/
	rsync -rt --ignore-existing --exclude 'maven-metadata.xml*' client/build/repo/ $(DEST)/
	rsync -rt --include '*/' --include 'maven-metadata.xml*' --exclude '*' client/build/repo/ $(DEST)/

client-test: build ## Tests and API documentation of the Java library
	cd client && $(GRADLE) test javadoc

VERSION_NOW = $(shell sed -n 's/^    version: "\(.*\)"/\1/p' package.blood)
SMOKE := client/build/smoke
client-smoke: client ## The jar on another JDK (SMOKE_JDK=/path/to/jdk8)
	mkdir -p $(SMOKE)
	"$(SMOKE_JDK)/bin/javac" -cp client/build/libs/icebase-client-$(VERSION_NOW).jar -d $(SMOKE) client/src/smoke/Smoke.java
	! "$(SMOKE_JDK)/bin/java" -Djava.awt.headless=true -cp client/build/libs/icebase-client-$(VERSION_NOW).jar:$(SMOKE) Smoke 2>$(SMOKE)/log
	grep '"exception_class":"java.lang.IllegalStateException"' $(SMOKE)/log
	grep 'Exception in thread "main"' $(SMOKE)/log
