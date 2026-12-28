"""Feed the same title vectors to Blood without an MCP transport."""
import json
from titles import vectors

for report, key, title in vectors():
    report = {k: v for k, v in report.items() if k != "report_nonce"}
    raw = report.get("exception_class", report.get("violation_class", title))
    if raw == "<>" or len(raw) > 100:
        raw = title
    print(json.dumps(dict(report=report, key=key, title=title, raw=raw)))
