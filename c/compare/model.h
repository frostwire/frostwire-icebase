#include <time.h>
typedef sqlite3_stmt Cursor;
typedef long long Count;
enum { REPORT, ISSUE, SESSION, RELEASE, ROLL, REQUESTS, TABLES };
typedef struct {
    const char *name, *columns[10], *types;
    int keys;
} Layout;

// Column order here is independent of the order after legacy migrations.
// t = UTC timestamp, i = integer, p = payload, h = hash, s = text.
static const Layout layouts[] = {
    {"reports",
     {"issue_fingerprint", "report_type", "platform", "app_version", "app_build", "os_family", "payload_json",
      "received_at", "id"},
     "hssssspti",
     0},
    {"issues",
     {"fingerprint", "status", "occurrence_count", "first_seen_at", "last_seen_at", "viewed_count"},
     "hsitti",
     1},
    {"session_hours",
     {"session_hash", "hour", "platform", "app_version", "app_build", "crashed", "stall_known", "stalled"},
     "hssssiii",
     2},
    {"release_metrics",
     {"period", "bucket", "platform", "app_version", "app_build", "sessions", "crashed_sessions",
      "stall_known_sessions", "stalled_sessions"},
     "sssssiiii",
     5},
    {"rolled_up", {"period", "bucket"}, "ss", 2},
    {"request_hours", {"platform", "hour", "app_version", "app_build", "requests", "failed_requests",
                       "stuck_requests"}, "ssssiii", 4}};
typedef struct {
    Count rows[2], excluded[2], before[2], equal, different, explained;
} Totals;
enum { FIELD, TIME_GAP, ABSENT, ENCODING, BOUNDARY, KINDS };
static const char *kinds[] = {"column", "time_gap", "missing", "json_encoding", "hour_boundary"};
typedef struct {
    const char *column;
    char key[192], value[2][96];
} Example;
typedef struct {
    sqlite3 *work, *source[2][2];
    Count since, until, oldest, gap, fallback[2], partial, events[KINDS];
    Totals totals[TABLES];
    Example examples[KINDS][20];
    int request_table, overlap, hashes[2];
    char error[256];
} Shadow;

static const char *cell(Cursor *q, int i) { return (const char *)sqlite3_column_text(q, i); }
static int prepare_sql(sqlite3 *conn, Cursor **q, const char *sql) {
    return !sqlite3_prepare_v2(conn, sql, -1, q, NULL) && *q;
}
static int execute_sql(sqlite3 *conn, const char *sql) { return !sqlite3_exec(conn, sql, NULL, NULL, NULL); }
static int single_text(sqlite3 *conn, const char *sql, const char *expected) {
    Cursor *q = NULL;
    int ok = prepare_sql(conn, &q, sql) && sqlite3_step(q) == SQLITE_ROW && cell(q, 0) &&
             !strcmp(cell(q, 0), expected) && sqlite3_step(q) == SQLITE_DONE;
    return !sqlite3_finalize(q) && ok;
}
static void close_sql(sqlite3 *conn) {
    if (!conn) return;
    Cursor *q;
    while ((q = sqlite3_next_stmt(conn, NULL)))
        sqlite3_finalize(q);
    sqlite3_close(conn);
}

// Fixed width UTC in storage. Round-trip also rejects normalized invalid dates.
static int utc_seconds(Cursor *clock, const char *s, Count *out) {
    if (strlen(s) != 20 || sqlite3_reset(clock) || sqlite3_bind_text(clock, 1, s, -1, SQLITE_TRANSIENT) ||
        sqlite3_step(clock) != SQLITE_ROW || !cell(clock, 0) || strcmp(s, cell(clock, 0)))
        return 0;
    *out = sqlite3_column_int64(clock, 1);
    return 1;
}
static int make_clock(sqlite3 *conn, Cursor **q) {
    return prepare_sql(conn, q, "SELECT strftime('%Y-%m-%dT%H:%M:%SZ',?1,'+0 seconds'),unixepoch(?1)");
}
