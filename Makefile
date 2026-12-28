# macOS make 3.81 ignores an exported PATH for simple commands, so name the compiler in full.
BLOOD ?= $(HOME)/.local/share/blood/0.0.25/blood
export PYTHONDONTWRITEBYTECODE := 1

CASES := transport java stacks combinations groups cli dropped rollback busy heartbeat sessions short_key

.PHONY: build check test parity gates version

build: icebase

version:
	@$(BLOOD) --version | grep '^blood 0\.0\.25 '

icebase: $(filter-out %_tests.blood,$(wildcard *.blood)) package.lock c/shim.c c/sqlite/sqlite3.c c/sqlite/sqlite3.h | version
	$(BLOOD) build icebase.main --release --frozen -o $@

check: version
	$(BLOOD) check --frozen

test: version
	@set -e; file=$$(mktemp "$$PWD/.vectors.XXXXXX"); trap 'rm -f "$$file"' EXIT; \
	PYTHONPATH=tests/parity python3 tests/vectors.py > "$$file"; \
	ICEBASE_TITLE_VECTORS="$$file" BLOOD_NO_VERDICT_CACHE=1 $(BLOOD) test --frozen

parity: build
	@set -e; for c in $(CASES); do \
		python3 tests/parity/run.py --target command --only $$c -- ./icebase; \
	done
	python3 tests/ingestion.py

gates: check test parity
