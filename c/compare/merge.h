typedef struct {
    Cursor *q;
    int rc;
} Stream;
static int advance(Stream *p) {
    p->rc = sqlite3_step(p->q);
    return p->rc == SQLITE_ROW || p->rc == SQLITE_DONE;
}
static int streams(Shadow *s, Stream *p, const char *sql) {
    for (int i = 0; i < 2; i++) {
        if (!prepare_sql(s->work, &p[i].q, sql) || sqlite3_bind_int(p[i].q, 1, i)) return 0;
        if (sqlite3_bind_parameter_count(p[i].q) == 3 &&
            (sqlite3_bind_int64(p[i].q, 2, s->since) || sqlite3_bind_int64(p[i].q, 3, s->until)))
            return 0;
        if (!advance(&p[i])) return 0;
    }
    return 1;
}
static Cursor *current(Stream *p) { return p->rc == SQLITE_ROW ? p->q : NULL; }
static int consume(Stream *p, int order) {
    return (order > 0 || advance(p)) && (order < 0 || advance(p + 1));
}
static int end_streams(Stream *p) { return !sqlite3_finalize(p->q) && !sqlite3_finalize(p[1].q); }
static int key_order(Cursor *a, Cursor *b, int start, int end) {
    if (!a || !b) return a ? -1 : 1;
    for (int i = start; i < end; i++) {
        if (sqlite3_column_type(a, i) == SQLITE_INTEGER) {
            Count x = sqlite3_column_int64(a, i), y = sqlite3_column_int64(b, i);
            if (x != y) return x < y ? -1 : 1;
            continue;
        }
        int diff = strcmp(cell(a, i), cell(b, i));
        if (diff) return diff;
    }
    return 0;
}

// This classification cannot make a byte mismatch pass. Compare paths and
// typed atoms, preserving array positions and ignoring object member order.
static int encoding_only(Cursor *test, Cursor *a, Cursor *b) {
    if (sqlite3_reset(test) || sqlite3_bind_value(test, 1, sqlite3_column_value(a, 6)) ||
        sqlite3_bind_value(test, 2, sqlite3_column_value(b, 6)) || sqlite3_step(test) != SQLITE_ROW)
        return -1;
    return sqlite3_column_int(test, 0);
}
static int compare_pair(Shadow *s, int table, Cursor *a, Cursor *b, Cursor *test) {
    const Layout *l = &layouts[table];
    int different = 0;
    int end = strlen(l->types) - (table == REPORT || table == ISSUE);
    for (int i = l->keys; i < end; i++) {
        int kind = FIELD;
        if (l->types[i] == 'i') {
            if (sqlite3_column_int64(a, i) == sqlite3_column_int64(b, i)) continue;
        } else if (l->types[i] == 't') {
            // Epoch seconds follow the stored columns in the projections.
            int epoch = table == REPORT ? 10 : i + 3;
            Count gap = llabs(sqlite3_column_int64(a, epoch) - sqlite3_column_int64(b, epoch));
            if (table == REPORT && gap > s->gap) s->gap = gap;
            if (gap <= 5) continue;
            kind = TIME_GAP;
        } else {
            if (!strcmp(cell(a, i), cell(b, i))) continue;
            if (l->types[i] == 'p') {
                int same = encoding_only(test, a, b);
                if (same < 0) return 0;
                if (same) kind = ENCODING;
            }
        }
        difference(s, table, kind, a, b, i);
        different = 1;
    }
    if (different)
        s->totals[table].different++;
    else
        s->totals[table].equal++;
    return 1;
}

static void missing(Shadow *s, int table, Cursor *a, Cursor *b) {
    s->totals[table].different++;
    difference(s, table, ABSENT, a, b, table >= RELEASE ? 1 : 0);
}

// Cancel exact content first. For duplicate reports pair the earliest
// compatible timestamps. An earlier outlier cannot match any later row.
static int cancel_pairs(Shadow *s, int table, const char *sql) {
    Stream p[2];
    Cursor *save = NULL;
    if (!execute_sql(s->work, "CREATE TABLE residual(id INTEGER PRIMARY KEY)") ||
        !prepare_sql(s->work, &save, "INSERT INTO residual VALUES(?1)") || !streams(s, p, sql))
        return 0;
    while (current(p) || current(p + 1)) {
        Cursor *a = current(p), *b = current(p + 1);
        int order = key_order(a, b, 0, table == REPORT ? 7 : 2);
        if (table == SESSION) {
            if (a) s->hashes[0] = 1;
            if (b) s->hashes[1] = 1;
            if (!key_order(a, b, 0, 1)) s->overlap = 1;
        } else if (!order) {
            Count delta = sqlite3_column_int64(a, 10) - sqlite3_column_int64(b, 10);
            if (llabs(delta) > 5) order = delta < 0 ? -1 : 1;
        }
        if (order) {
            Cursor *q = order < 0 ? a : b;
            if (sqlite3_reset(save) ||
                sqlite3_bind_int64(save, 1, sqlite3_column_int64(q, sqlite3_column_count(q) - 1)) ||
                sqlite3_step(save) != SQLITE_DONE)
                return 0;
        } else if (!compare_pair(s, table, a, b, NULL))
            return 0;
        if (!consume(p, order)) return 0;
    }
    return end_streams(p) && !sqlite3_finalize(save);
}

static int leftovers(Shadow *s, int table, const char *sql) {
    Stream p[2];
    Cursor *test = NULL;
    if (!streams(s, p, sql) ||
        !prepare_sql(s->work, &test,
                     "WITH nodes AS (SELECT fullkey,type,atom,1 AS d FROM json_tree(?1) UNION ALL "
                     "SELECT fullkey,type,atom,-1 FROM json_tree(?2)) "
                     "SELECT NOT EXISTS(SELECT 1 FROM nodes GROUP BY fullkey,CASE type WHEN 'real' THEN "
                     "'integer' ELSE type END,atom HAVING sum(d)<>0)"))
        return 0;
    while (current(p) || current(p + 1)) {
        Cursor *a = current(p), *b = current(p + 1);
        int order;
        if (table == REPORT) {
            order = key_order(a, b, 9, 10);
            // Without a nonce, align remaining rows by fingerprint for
            // diagnostics only. All exact matches have already been removed.
            if (!order && !*cell(a, 9)) order = key_order(a, b, 0, 1);
        } else {
            order = key_order(a, b, 0, 1);
            if (!order) {
                Count delta = sqlite3_column_int64(a, 9) - sqlite3_column_int64(b, 9);
                if (llabs(delta) != 3600 || key_order(a, b, 2, 8)) order = delta < 0 ? -1 : 1;
            }
        }
        if (order)
            missing(s, table, order < 0 ? a : NULL, order > 0 ? b : NULL);
        else if (table == SESSION) {
            s->totals[table].explained++;
            difference(s, table, BOUNDARY, a, b, 1);
        } else if (!compare_pair(s, table, a, b, test))
            return 0;
        if (!consume(p, order)) return 0;
    }
    return end_streams(p) && !sqlite3_finalize(test) && execute_sql(s->work, "DROP TABLE residual");
}

static int simple_merge(Shadow *s, int table, const char *sql) {
    Stream p[2];
    if (!streams(s, p, sql)) return 0;
    while (current(p) || current(p + 1)) {
        Cursor *a = current(p), *b = current(p + 1);
        int order = key_order(a, b, 0, layouts[table].keys);
        if (order < 0) b = NULL;
        if (order > 0) a = NULL;
        if (table == ISSUE) {
            if ((a && sqlite3_column_int64(a, 8)) || (b && sqlite3_column_int64(b, 8))) s->partial++;
            for (int side = 0; side < 2; side++) {
                Cursor *q = side ? b : a;
                if (!q) continue;
                if (sqlite3_column_int(q, 9)) {
                    s->totals[ISSUE].excluded[side]++;
                    if (sqlite3_column_int64(q, 7) < s->since) s->totals[ISSUE].before[side]++;
                    if (side)
                        b = NULL;
                    else
                        a = NULL;
                } else
                    s->totals[ISSUE].rows[side]++;
            }
        }
        if (a && b) {
            if (!compare_pair(s, table, a, b, NULL)) return 0;
        } else if (a || b)
            missing(s, table, a, b);
        if (!consume(p, order)) return 0;
    }
    return end_streams(p);
}
