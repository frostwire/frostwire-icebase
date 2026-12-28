// ASCII only, even for malformed text or embedded terminal escapes.
static void display(char *out, size_t cap, const char *s, char type) {
    if (!s) s = "<unavailable>";
    if (type == 'p') {
        BYTE digest[32];
        SHA256_CTX ctx;
        sha256_init(&ctx);
        sha256_update(&ctx, (const BYTE *)s, strlen(s));
        sha256_final(&ctx, digest);
        snprintf(out, cap, "sha256:%02x%02x%02x%02x%02x%02x", digest[0], digest[1], digest[2], digest[3],
                 digest[4], digest[5]);
        return;
    }
    if (type == 'h' && cap > 13) cap = 13;
    size_t i = 0;
    for (; i + 1 < cap && s[i]; i++) {
        unsigned char c = s[i];
        out[i] = c < 32 || c > 126 || c == '"' || c == '\\' ? '?' : c;
    }
    out[i] = 0;
}

static void difference(Shadow *s, int table, int kind, Cursor *a, Cursor *b, int col) {
    Count n = s->events[kind]++;
    if (n >= 20) return;
    Example *e = &s->examples[kind][n];
    const Layout *l = &layouts[table];
    Cursor *q = a ? a : b;
    e->column = l->columns[col];
    snprintf(e->key, sizeof e->key, "%s", l->name);
    int keys = l->keys;
    if (table == REPORT) {
        if (*cell(q, 9))
            snprintf(e->key, sizeof e->key, "reports nonce=%.32s", cell(q, 9));
        else
            keys = 1;
    }
    for (int i = 0; i < keys; i++) {
        char v[36];
        display(v, sizeof v, cell(q, i), l->types[i]);
        size_t used = strlen(e->key);
        snprintf(e->key + used, sizeof e->key - used, " %s=%s", l->columns[i], v);
    }
    for (int side = 0; side < 2; side++) {
        Cursor *row = side ? b : a;
        display(e->value[side], sizeof e->value[side], row ? cell(row, col) : "<missing>",
                row ? l->types[col] : 's');
    }
}

static const char notes[] =
    "Titles checked by parity tests. viewed_count tracks dashboard reads. "
    "not checked here: dashboard pages, MCP answers, refused requests, memory and response times.";

static int summary(Shadow *s, int json) {
    int mismatch = 0, tables = s->request_table ? TABLES : REQUESTS;
    int keys = s->hashes[0] && s->hashes[1] && !s->overlap;
    if (json)
        printf("{\"tables\":{");
    else
        printf("%-17s %9s %9s %9s %9s %9s\n", "what", "old", "new", "equal", "different", "explained");
    for (int i = 0; i < tables; i++) {
        Totals *t = &s->totals[i];
        mismatch |= t->different != 0;
        if (json)
            printf("%s\"%s\":{\"old\":%lld,\"new\":%lld,\"equal\":%lld,\"different\":%lld,\"explained\":%lld,"
                   "\"excluded\":[%lld,%lld],\"before_since\":[%lld,%lld]}",
                   i ? "," : "", layouts[i].name, t->rows[0], t->rows[1], t->equal, t->different,
                   t->explained, t->excluded[0], t->excluded[1], t->before[0], t->before[1]);
        else
            printf("%-17s %9lld %9lld %9lld %9lld %9lld\n", layouts[i].name, t->rows[0], t->rows[1], t->equal,
                   t->different, t->explained);
    }
    if (json)
        printf(
            "},\"equal\":%s,\"oldest_read\":%lld,\"since\":%lld,\"until\":%lld,\"without_nonce\":[%lld,%lld],"
            "\"partial_issues\":%lld,\"max_received_gap\":%lld,\"keys_probably_differ\":%s,\"notes\":\"%s\","
            "\"kinds\":{",
            mismatch ? "false" : "true", s->oldest, s->since, s->until, s->fallback[0], s->fallback[1],
            s->partial, s->gap, keys ? "true" : "false", notes);
    else {
        printf("UTC seconds [%lld, %lld), older read %lld. Excluded at upper bound old/new:", s->since,
               s->until, s->oldest);
        for (int i = 0; i < tables; i++) {
            Totals *t = &s->totals[i];
            printf(" %s %lld/%lld", layouts[i].name, t->excluded[0] - t->before[0],
                   t->excluded[1] - t->before[1]);
        }
        if (s->since != -62167219200LL) {
            printf("\nBefore since old/new:");
            for (int i = 0; i < tables; i++)
                printf(" %s %lld/%lld", layouts[i].name, s->totals[i].before[0], s->totals[i].before[1]);
        }
        printf("\nMissing/invalid nonce %lld/%lld, partial issues %lld, largest received_at gap %lld s\n",
               s->fallback[0], s->fallback[1], s->partial, s->gap);
        if (keys) puts("No session hash matches. Presence keys probably differ.");
        puts(notes);
    }
    for (int k = 0; k < KINDS; k++) {
        if (json)
            printf("%s\"%s\":{\"count\":%lld,\"examples\":[", k ? "," : "", kinds[k], s->events[k]);
        else if (s->events[k])
            printf("%s (%lld)\n", kinds[k], s->events[k]);
        for (int i = 0; i < 20 && i < s->events[k]; i++) {
            Example *e = &s->examples[k][i];
            if (json)
                printf("%s{\"key\":\"%s\",\"column\":\"%s\",\"old\":\"%s\",\"new\":\"%s\"}", i ? "," : "",
                       e->key, e->column, e->value[0], e->value[1]);
            else
                printf("  %s %s old=%s new=%s\n", e->key, e->column, e->value[0], e->value[1]);
        }
        if (json) printf("]}");
    }
    if (json) puts("}}");
    return mismatch;
}
