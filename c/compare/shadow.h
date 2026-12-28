#include "model.h"
#include "storage.h"
#include "output.h"
#include "merge.h"
#include "issues.h"

static int compare_tables(Shadow *s) {
    snprintf(s->error, sizeof s->error, "report comparison failed");
    if (!cancel_pairs(
            s, REPORT,
            "SELECT *,rowid FROM reports WHERE side=?1 AND at>=?2 AND at<?3 ORDER BY 1,2,3,4,5,6,7,8") ||
        !leftovers(s, REPORT,
                   "SELECT * FROM reports WHERE side=?1 AND rowid IN residual ORDER BY "
                   "nonce,issue_fingerprint,at,id"))
        return 0;
    snprintf(s->error, sizeof s->error, "issue comparison failed");
    if (!compare_issues(s)) return 0;
    snprintf(s->error, sizeof s->error, "metrics comparison failed");
    return cancel_pairs(s, SESSION, "SELECT *,rowid FROM session_hours WHERE side=?1 ORDER BY 1,2") &&
           leftovers(s, SESSION,
                     "SELECT * FROM session_hours WHERE side=?1 AND rowid IN residual ORDER BY 1,2") &&
           simple_merge(s, RELEASE, "SELECT * FROM release_metrics WHERE side=?1 ORDER BY 1,2,3,4,5") &&
           simple_merge(s, ROLL, "SELECT * FROM rolled_up WHERE side=?1 ORDER BY 1,2") &&
           simple_merge(s, REQUESTS, "SELECT * FROM request_hours WHERE side=?1 ORDER BY 1,2,3,4");
}

static int shadow_run(Shadow *s, const char *old, const char *target, const char *since, const char *until,
                      int mode) {
    int copy = mode >= 2;
    char dirs[2][PATH_MAX];
    struct stat st[2];
    Cursor *clock = NULL;
    strcpy(s->error, "invalid arguments, see icebase help");
    if (mode < 0 || mode > 3 || !*old || !*target) return 2;
    strcpy(s->error, "expected two readable database directories");
    for (int i = 0; i < 2; i++)
        if (!realpath(i ? target : old, dirs[i]) || stat(dirs[i], &st[i]) || !S_ISDIR(st[i].st_mode) ||
            !(st[i].st_mode & 0444))
            return 2;
    if (st[0].st_dev == st[1].st_dev && st[0].st_ino == st[1].st_ino) {
        strcpy(s->error, "same directory on both sides");
        return 2;
    }
    strcpy(s->error, "cannot initialize scratch database");
    if (sqlite3_open("", &s->work) ||
        !execute_sql(s->work, "PRAGMA page_size=4096; PRAGMA max_page_count=2097152; PRAGMA cache_size=-4096;"
                              "PRAGMA temp_store=FILE; PRAGMA journal_mode=OFF; BEGIN") ||
        !make_clock(s->work, &clock))
        return 2;
    time_t now = time(NULL);
    if (now < 120) {
        strcpy(s->error, "cannot read UTC clock");
        return 2;
    }
    s->oldest = now;
    s->since = -62167219200LL;
    s->until = s->oldest - 120;
    Count requested;
    strcpy(s->error, "expected UTC YYYY-MM-DDTHH:MM:SSZ and since before until");
    if ((*since && !utc_seconds(clock, since, &s->since)) ||
        (*until && (!utc_seconds(clock, until, &requested) || requested <= s->since)))
        return 2;
    if (*until && requested < s->until) s->until = requested;
    if (s->since >= s->until) return 2;
    // Reserve the destination before sampling the authoritative status.
    // A later mirrored report must see the copied status when it runs.
    for (int file = 0; file <= (copy ? 0 : 1); file++) {
        if (!pin_source(s, 1, file, dirs[1], mode == 2) || !pin_source(s, 0, file, dirs[0], 0)) return 2;
    }
    if (!stage(s, copy, clock)) return 2;
    if (copy) {
        strcpy(s->error, "status copy failed, no changes committed");
        return copy_status(s, mode == 3) ? 0 : 2;
    }
    if (!compare_tables(s)) return 2;
    return summary(s, mode == 1);
}

// CLI only. Blood supplies two bounded paths and two optional UTC strings.
// Modes 0/1 compare text/JSON, 2/3 copy/apply or preview. No handles escape.
int icebase_shadow(const char *old, const char *target, const char *since, const char *until, int mode) {
    Shadow s = {0};
    sqlite3_int64 limit = sqlite3_hard_heap_limit64(96LL << 20);
    int rc = shadow_run(&s, old, target, since, until, mode);
    for (int i = 0; i < 2; i++)
        for (int j = 0; j < 2; j++)
            close_sql(s.source[i][j]);
    close_sql(s.work);
    sqlite3_hard_heap_limit64(limit);
    if (rc == 2) {
        if (mode == 1)
            printf("{\"equal\":false,\"error\":\"%s\",\"notes\":\"%s\"}\n", s.error, notes);
        else {
            fprintf(stderr, "icebase: %s\n", s.error);
            if (mode == 0) fprintf(stderr, "%s\n", notes);
        }
    }
    return fflush(stdout) || ferror(stdout) ? 2 : rc;
}
