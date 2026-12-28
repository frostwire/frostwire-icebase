// The servers wait only a few seconds for a lock, so the slow work happens on a private copy.
// Reading the file first keeps the locked copy short: it then comes from the page cache.
// Do this before SQLite opens the file, since closing any descriptor drops its POSIX locks.
static void warm_cache(const char *path) {
    char buffer[65536];
    int fd = open(path, O_RDONLY | O_NOFOLLOW | O_CLOEXEC);
    if (fd < 0) return;
    while (read(fd, buffer, sizeof buffer) > 0) {
    }
    close(fd);
}
static int snapshot_source(sqlite3 **handle) {
    sqlite3 *copy = NULL;
    if (sqlite3_open("", &copy) || !execute_sql(copy, "PRAGMA cache_size=-1024; PRAGMA journal_mode=OFF")) {
        close_sql(copy);
        return 0;
    }
    sqlite3_backup *b = sqlite3_backup_init(copy, "main", *handle, "main");
    int done = b && sqlite3_backup_step(b, -1) == SQLITE_DONE;
    done = b && !sqlite3_backup_finish(b) && done;
    close_sql(*handle);
    *handle = copy;
    return done;
}

// Opening a WAL database, even read-only, can write shared memory.
// Check before starting any transaction. The servers use DELETE journals.
static int pin_source(Shadow *s, int side, int file, const char *dir, int write) {
    char path[PATH_MAX];
    struct stat st;
    snprintf(s->error, sizeof s->error, "%s %s: cannot open or lock a nonempty rollback-journal database",
             side ? "new" : "old", database_names[file]);
    int n = snprintf(path, sizeof path, "%s/%s", dir, database_names[file]);
    if (n < 0 || n >= PATH_MAX || lstat(path, &st) || !S_ISREG(st.st_mode) || st.st_nlink != 1 ||
        !(st.st_mode & 0444) || st.st_size < 100)
        return 0;
    if (!write) warm_cache(path);
    sqlite3 **handle = &s->source[side][file];
    int flags = write ? SQLITE_OPEN_READWRITE : SQLITE_OPEN_READONLY;
    if (sqlite3_open_v2(path, handle, flags | SQLITE_OPEN_NOFOLLOW, NULL)) return 0;
    sqlite3 *conn = *handle;
    sqlite3_file *f = NULL;
    unsigned char version[2];
    if (sqlite3_file_control(conn, "main", SQLITE_FCNTL_FILE_POINTER, &f) || !f ||
        f->pMethods->xRead(f, version, 2, 18) || version[0] != 1 || version[1] != 1 ||
        sqlite3_db_readonly(conn, "main") != !write || sqlite3_busy_timeout(conn, 2000))
        return 0;
    if (!write) {
        if (!snapshot_source(handle)) return 0;
        conn = *handle;
    }
    sqlite3_limit(conn, SQLITE_LIMIT_LENGTH, 1048576);
    if (!execute_sql(conn, "PRAGMA trusted_schema=OFF; PRAGMA cell_size_check=ON; PRAGMA cache_size=-1024") ||
        !execute_sql(conn, write ? "BEGIN IMMEDIATE" : "PRAGMA query_only=ON; BEGIN") ||
        !execute_sql(conn, "SELECT count(*) FROM sqlite_schema"))
        return 0;
    return 1;
}

// copy-status keeps its target locked meanwhile, so it leaves the full check to compare. Every
// issue row is still read and validated before the first change.
static int verify_source(Shadow *s, int side, int file, int full) {
    sqlite3 *conn = s->source[side][file];
    snprintf(s->error, sizeof s->error, "%s %s: integrity check failed or unsupported schema",
             side ? "new" : "old", database_names[file]);
    return (!full || single_text(conn, "PRAGMA integrity_check(1)", "ok")) &&
           single_text(conn, "SELECT count(*) FROM sqlite_schema WHERE type IN ('trigger','view')", "0") &&
           single_text(conn, "PRAGMA encoding", "UTF-8");
}

// Only compile-time names enter generated SQL. Bind every value from disk.
static int columns(Shadow *s, int side, int table, int *map) {
    const Layout *l = &layouts[table];
    sqlite3 *conn = s->source[side][table >= SESSION];
    Cursor *q = NULL;
    snprintf(s->error, sizeof s->error, "%s %s: unexpected schema", side ? "new" : "old", l->name);
    if (!prepare_sql(conn, &q, "SELECT name,hidden FROM pragma_table_xinfo(?1,'main') ORDER BY cid") ||
        sqlite3_bind_text(q, 1, l->name, -1, SQLITE_STATIC))
        return 0;
    int count = 0, rc;
    while ((rc = sqlite3_step(q)) == SQLITE_ROW) {
        if (!cell(q, 0) || sqlite3_column_int(q, 1)) return 0;
        for (int i = 0; l->columns[i]; i++)
            if (!strcmp(l->columns[i], cell(q, 0))) map[i] = count + 1;
        count++;
    }
    if (rc != SQLITE_DONE || sqlite3_finalize(q)) return 0;
    for (int i = 0; l->columns[i]; i++) {
        if (!map[i]) {
            snprintf(s->error, sizeof s->error, "%s %s: missing column %s", side ? "new" : "old", l->name,
                     l->columns[i]);
            return 0;
        }
        map[i]--;
    }
    return count == (int)strlen(l->types);
}

static int create_stage(sqlite3 *work, int table, Cursor **insert) {
    const Layout *l = &layouts[table];
    sqlite3_str *sql = sqlite3_str_new(work);
    sqlite3_str_appendf(sql, "CREATE TABLE %s(", l->name);
    for (int i = 0; l->columns[i]; i++)
        sqlite3_str_appendf(sql, "%s,", l->columns[i]);
    sqlite3_str_appendall(sql, "nonce,at,side)");
    char *text = sqlite3_str_finish(sql);
    int ok = text && execute_sql(work, text);
    sqlite3_free(text);
    if (!ok) return 0;
    sql = sqlite3_str_new(work);
    sqlite3_str_appendf(sql, "INSERT INTO %s VALUES(", l->name);
    for (int i = 0; l->columns[i]; i++)
        sqlite3_str_appendall(sql, "?,");
    sqlite3_str_appendall(sql, "?,?,?)");
    text = sqlite3_str_finish(sql);
    ok = text && prepare_sql(work, insert, text);
    sqlite3_free(text);
    return ok;
}

static int read_nonce(Cursor *parse, const char *payload, const char **nonce) {
    if (sqlite3_reset(parse) || sqlite3_bind_text(parse, 1, payload, -1, SQLITE_TRANSIENT) ||
        sqlite3_step(parse) != SQLITE_ROW || !sqlite3_column_int(parse, 0))
        return 0;
    *nonce = "";
    if (sqlite3_column_int(parse, 1) == 1 && sqlite3_column_type(parse, 2) == SQLITE_TEXT) {
        const char *v = cell(parse, 2);
        if (!v) return 0;
        if (sqlite3_column_bytes(parse, 2) == 32 && strspn(v, "0123456789abcdef") == 32) *nonce = v;
    }
    return 1;
}

static int bucket_time(Cursor *clock, const char *period, const char *bucket, Count *at, int *width) {
    if (strcmp(period, "day") && strcmp(period, "hour")) return 0;
    int day = !strcmp(period, "day");
    if (strlen(bucket) != (day ? 10 : 13)) return 0;
    char date[21];
    snprintf(date, sizeof date, "%s%s", bucket, day ? "T00:00:00Z" : ":00:00Z");
    *width = day ? 86400 : 3600;
    return utc_seconds(clock, date, at);
}

static int load_rows(Shadow *s, int table, int side, Cursor *insert, Cursor *clock, Cursor *parse) {
    const Layout *l = &layouts[table];
    int map[10] = {0}, n = strlen(l->types);
    // Older databases have no request counters. Treat them as an empty stream.
    if (table == REQUESTS) {
        if (single_text(s->source[side][1], "SELECT count(*) FROM sqlite_schema WHERE name='request_hours'", "0"))
            return 1;
        s->request_table = 1;
    }
    if (!columns(s, side, table, map)) return 0;
    snprintf(s->error, sizeof s->error, "%s %s: invalid data, read error or scratch limit",
             side ? "new" : "old", l->name);
    char sql[96];
    snprintf(sql, sizeof sql, "SELECT * FROM %s NOT INDEXED", l->name);
    Cursor *q = NULL;
    if (!prepare_sql(s->source[side][table >= SESSION], &q, sql) || sqlite3_column_count(q) != n) return 0;
    Totals *t = &s->totals[table];
    int rc;
    while ((rc = sqlite3_step(q)) == SQLITE_ROW) {
        Count at = 0;
        int width = 0;
        const char *nonce = "";
        if (sqlite3_reset(insert)) return 0;
        for (int i = 0; i < n; i++) {
            int j = map[i];
            char type = l->types[i];
            if (sqlite3_column_type(q, j) != (type == 'i' ? SQLITE_INTEGER : SQLITE_TEXT)) return 0;
            if (sqlite3_bind_value(insert, i + 1, sqlite3_column_value(q, j))) return 0;
            if (type == 'i') {
                Count value = sqlite3_column_int64(q, j);
                if ((value < 0 && table != REPORT) || (table == SESSION && value > 1)) return 0;
                continue;
            }
            const char *v = cell(q, j);
            if (!v || strlen(v) != (size_t)sqlite3_column_bytes(q, j)) return 0;
            if (type == 'h' && !*v) return 0;
            if (type == 't' && !utc_seconds(clock, v, &at)) return 0;
            if (type == 'p' && !read_nonce(parse, v, &nonce)) return 0;
        }
        if (table >= SESSION &&
            !bucket_time(clock, (table == SESSION || table == REQUESTS) ? "hour" : cell(q, map[0]), cell(q, map[1]), &at, &width))
            return 0;
        if (table == ISSUE) {
            const char *v = cell(q, map[1]);
            if (strcmp(v, "open") && strcmp(v, "closed") && strcmp(v, "ignored")) return 0;
        } else if (at < s->since || at >= s->until || at + width > s->until) {
            t->excluded[side]++;
            if (at < s->since) t->before[side]++;
            if (table != REPORT) continue;
        } else {
            t->rows[side]++;
            if (table == REPORT && !*nonce) s->fallback[side]++;
        }
        if (sqlite3_bind_text(insert, n + 1, nonce, -1, SQLITE_TRANSIENT) ||
            sqlite3_bind_int64(insert, n + 2, at) || sqlite3_bind_int(insert, n + 3, side) ||
            sqlite3_step(insert) != SQLITE_DONE)
            return 0;
    }
    return rc == SQLITE_DONE && !sqlite3_finalize(q);
}

static int stage(Shadow *s, int copy, Cursor *clock) {
    Cursor *parse = NULL;
    if (!prepare_sql(s->work, &parse,
                     "SELECT json_valid(?1),count(*),value FROM json_each(?1) WHERE key='report_nonce'"))
        return 0;
    for (int file = 0; file <= (copy ? 0 : 1); file++) {
        for (int side = 0; side < 2; side++)
            if (!verify_source(s, side, file, !copy)) return 0;
        for (int table = file ? SESSION : (copy ? ISSUE : REPORT); table <= (file ? REQUESTS : ISSUE); table++) {
            Cursor *insert = NULL;
            snprintf(s->error, sizeof s->error, "cannot stage %s", layouts[table].name);
            if (!create_stage(s->work, table, &insert)) return 0;
            for (int side = 0; side < 2; side++)
                if (!load_rows(s, table, side, insert, clock, parse)) return 0;
            if (sqlite3_finalize(insert)) return 0;
        }
        if (!copy)
            for (int side = 0; side < 2; side++) {
                close_sql(s->source[side][file]);
                s->source[side][file] = NULL;
            }
    }
    return !sqlite3_finalize(parse) && !sqlite3_finalize(clock);
}
