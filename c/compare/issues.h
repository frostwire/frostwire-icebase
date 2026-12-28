// Lifetime counters include history before --since. Remove only the tail
// actually present on each side, keeping any pre-existing count discrepancy.
static int compare_issues(Shadow *s) {
    Cursor *q = NULL;
    if (!prepare_sql(s->work, &q,
                     "CREATE TABLE history AS SELECT side,issue_fingerprint AS fp,sum(at>=?1) AS recent,"
                     "max(CASE WHEN at<?1 THEN received_at END) AS stable "
                     "FROM reports GROUP BY side,issue_fingerprint") ||
        sqlite3_bind_int64(q, 1, s->until) || sqlite3_step(q) != SQLITE_DONE || sqlite3_finalize(q) ||
        !execute_sql(s->work, "CREATE UNIQUE INDEX history_key ON history(side,fp)"))
        return 0;
    return simple_merge(
        s, ISSUE,
        "WITH projected AS (SELECT fingerprint,status,occurrence_count-coalesce(recent,0) AS amount,"
        "first_seen_at,CASE WHEN recent>0 AND at>=?3 AND stable IS NOT NULL THEN stable ELSE last_seen_at "
        "END AS last,"
        "viewed_count,coalesce(recent,0) AS tail,stable,at "
        "FROM issues i LEFT JOIN history h ON h.side=i.side AND h.fp=i.fingerprint WHERE i.side=?1) "
        "SELECT "
        "fingerprint,status,amount,first_seen_at,last,viewed_count,unixepoch(first_seen_at),unixepoch(last),"
        "tail,"
        "(unixepoch(last)<?2 AND (stable IS NULL OR unixepoch(stable)<?2)) OR "
        "(tail>0 AND amount=0 AND stable IS NULL AND unixepoch(first_seen_at)>=?3 AND at>=?3) "
        "FROM projected ORDER BY fingerprint");
}

static int copy_status(Shadow *s, int dry) {
    Stream p[2];
    Cursor *update = NULL;
    sqlite3 *target = s->source[1][0];
    if (!streams(s, p, "SELECT fingerprint,status FROM issues WHERE side=?1 ORDER BY fingerprint") ||
        (!dry &&
         !prepare_sql(target, &update,
                      "UPDATE issues SET status=?1 WHERE fingerprint COLLATE BINARY=?2 AND status=?3")))
        return 0;
    Count changed = 0;
    while (current(p) && current(p + 1)) {
        Cursor *a = current(p), *b = current(p + 1);
        int order = key_order(a, b, 0, 1);
        if (!order && key_order(a, b, 1, 2)) {
            if (!dry && (sqlite3_reset(update) || sqlite3_bind_value(update, 1, sqlite3_column_value(a, 1)) ||
                         sqlite3_bind_value(update, 2, sqlite3_column_value(a, 0)) ||
                         sqlite3_bind_value(update, 3, sqlite3_column_value(b, 1)) ||
                         sqlite3_step(update) != SQLITE_DONE || sqlite3_changes(target) != 1))
                return 0;
            char fp[13];
            display(fp, sizeof fp, cell(a, 0), 'h');
            printf("%s %s %s -> %s\n", dry ? "would change" : "pending", fp, cell(b, 1), cell(a, 1));
            changed++;
        }
        if (!consume(p, order)) return 0;
    }
    if (!end_streams(p) || sqlite3_finalize(update) || fflush(stdout) || ferror(stdout) ||
        (!dry && !execute_sql(target, "COMMIT")))
        return 0;
    printf("%lld status changes%s\n", changed, dry ? " (dry run)" : " committed");
    return 1;
}
