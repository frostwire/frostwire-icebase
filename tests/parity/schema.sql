CREATE TABLE issues (
    fingerprint TEXT PRIMARY KEY,
    status TEXT NOT NULL CHECK (status IN ('open', 'closed', 'ignored')),
    first_seen_at TEXT NOT NULL,
    last_seen_at TEXT NOT NULL,
    occurrence_count INTEGER NOT NULL,
    viewed_count INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE reports (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    issue_fingerprint TEXT NOT NULL REFERENCES issues(fingerprint),
    received_at TEXT NOT NULL,
    report_type TEXT NOT NULL,
    platform TEXT NOT NULL,
    app_version TEXT NOT NULL,
    app_build TEXT NOT NULL,
    os_family TEXT NOT NULL DEFAULT 'other' CHECK (os_family IN ('windows', 'macos', 'linux', 'other')),
    payload_json TEXT NOT NULL
);
CREATE INDEX reports_issue_idx ON reports(issue_fingerprint);
CREATE INDEX reports_received_at_idx ON reports(received_at);
CREATE INDEX reports_os_family_idx ON reports(os_family);
CREATE INDEX reports_product_idx ON reports(platform, app_build, os_family, issue_fingerprint);

-- Metrics
CREATE TABLE session_hours (
    hour TEXT NOT NULL,
    session_hash TEXT NOT NULL,
    platform TEXT NOT NULL,
    app_version TEXT NOT NULL,
    app_build TEXT NOT NULL,
    crashed INTEGER NOT NULL CHECK (crashed IN (0, 1)),
    stall_known INTEGER NOT NULL DEFAULT 0 CHECK (stall_known IN (0, 1)),
    stalled INTEGER NOT NULL DEFAULT 0 CHECK (stalled IN (0, 1)),
    PRIMARY KEY (hour, session_hash)
) WITHOUT ROWID;
CREATE TABLE release_metrics (
    period TEXT NOT NULL CHECK (period IN ('hour', 'day')),
    bucket TEXT NOT NULL,
    platform TEXT NOT NULL,
    app_version TEXT NOT NULL,
    app_build TEXT NOT NULL,
    sessions INTEGER NOT NULL,
    crashed_sessions INTEGER NOT NULL,
    stall_known_sessions INTEGER NOT NULL DEFAULT 0,
    stalled_sessions INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (period, bucket, platform, app_build, app_version)
) WITHOUT ROWID;
CREATE TABLE rolled_up (
    period TEXT NOT NULL,
    bucket TEXT NOT NULL,
    PRIMARY KEY (period, bucket)
) WITHOUT ROWID;
