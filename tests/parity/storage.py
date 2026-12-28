# Created by Angel Leon (@gubatron)
# Copyright (c) 2026 FrostWire LLC. SPDX-License-Identifier: MIT

import re
import sqlite3
import stat
import time
from contextlib import closing
from pathlib import Path
from client import UNKNOWN, digest, equal, wire
from reports import CRASH, INDEX, OOM, STALL

SCHEMAS = Path(__file__).with_name('schema.sql').read_text().split('-- Metrics')


def schema(c):
    c.report(CRASH)
    c.tool('release_metrics')
    for metrics, path in enumerate((c.reports, c.metrics)):
        equal(stat.S_IMODE(path.stat().st_mode), 0o600)
        for name, value in dict(journal_mode='delete', page_size=4096, auto_vacuum=0,
                                user_version=0, application_id=0, encoding='UTF-8',
                                integrity_check='ok').items():
            equal(c.sql('PRAGMA '+name, metrics=metrics), [(value,)], name)
        equal(c.sql('PRAGMA foreign_key_check', metrics=metrics), [])
        actual = c.sql("SELECT sql FROM sqlite_master WHERE name NOT LIKE 'sqlite_%'", metrics=metrics)
        normalize = lambda s: re.sub(r'\s+', '', s)
        equal(sorted(normalize(sql) for sql, in actual),
              sorted(normalize(sql) for sql in SCHEMAS[metrics].split(';') if sql.strip()))
    c.report(dict(CRASH, extra=UNKNOWN), False)
    c.post(dict(session_id='0'*32, extra=UNKNOWN), 400, '/presence.php')
    c.count()


def seed_existing(c):
    for path, schema_text in zip((c.reports, c.metrics), SCHEMAS):
        with closing(sqlite3.connect(path)) as db:
            db.executescript(schema_text)
        path.chmod(0o644)
    c.sql("INSERT INTO issues VALUES(?, 'closed', ?, ?, 1, 1)", (digest('old'), c.stamp, c.stamp))
    c.sql("INSERT INTO reports VALUES(77, ?, ?, 'crash', 'desktop', '1', '5', 'other', ?)",
          (digest('old'), c.stamp, wire(dict(report_type='crash', exception_class='Old')).decode()))
    c.sql("INSERT INTO session_hours VALUES(?, ?, 'cli', '2', '7', 1, 1, 0)",
          (c.stamp[:13], digest('hour')), True)


def existing(c):
    c.saved = 77
    c.report(CRASH)
    equal(c.tool('list_issues', status='closed')['issues'][0]['title'], 'Old')
    equal(c.tool('release_metrics', product='cli')['edt_stall_free_percent'], 100)
    for path in (c.reports, c.metrics):
        equal(stat.S_IMODE(path.stat().st_mode), 0o600)


def seed_legacy(c):
    for path, schema_text in zip((c.reports, c.metrics), SCHEMAS):
        old = re.sub(r'^.*(?:os_family|viewed_count|stall_known|stalled).*$', '', schema_text,
                     flags=re.MULTILINE)
        with closing(sqlite3.connect(path)) as db:
            db.executescript(re.sub(r',\s*\);', ');', old))
    for os_name in ('Darwin', 'Windows', 'Linux', 'unknown'):
        fp = digest(os_name)
        c.sql("INSERT INTO issues VALUES(?, 'open', ?, ?, 1)", (fp, c.stamp, c.stamp))
        c.sql("INSERT INTO reports VALUES(NULL, ?, ?, 'crash', 'desktop', '1', '5', ?)",
              (fp, c.stamp, wire(dict(os_name=os_name, report_type='strictmode', violation_class=[])).decode()))
    c.sql("UPDATE reports SET payload_json=? WHERE id=4", (wire(dict(
        report_type='crash', exception_class='<Tag>\x00\x1b[\u202e\n', stack_frames=[
            {'class': 'com.frostwire.<Box>', 'method': 'run\n'}, 'bad', {'class': 7}])).decode(),))
    c.sql("INSERT INTO session_hours VALUES(?, ?, 'desktop','1','5',0)", (c.stamp[:13], digest('old')), True)
    c.sql("INSERT INTO release_metrics VALUES('day','2031-12-31','desktop','1','5',9,1)", metrics=True)
    c.sql("INSERT INTO rolled_up VALUES('day','2031-12-31')", metrics=True)


def legacy(c):
    equal(c.tool('list_issues', os='windows')['issues'][0]['title'], 'Watchdog report')
    equal(c.sql('SELECT os_family FROM reports ORDER BY id'), [('macos',), ('windows',), ('linux',), ('other',)])
    equal(c.sql('SELECT sum(viewed_count) FROM issues'), [(0,)])
    equal(c.tool('list_issues')['total'], 4)
    equal(sorted(item['title'] for item in c.tool('list_issues')['issues']),
          ['Tag in Box .run']+['Watchdog report']*3)
    stats = c.tool('release_metrics', range='7d')
    equal(stats['crash_free_percent'], 90)
    equal(stats['edt_stall_free_percent'], None)
    equal(c.sql('SELECT stall_known, stalled FROM session_hours', metrics=True), [(0, 0)])
    equal(c.sql('SELECT stall_known_sessions, stalled_sessions FROM release_metrics', metrics=True), [(0, 0)])
    c.post(dict(session_id=digest('new')[:32], platform='desktop', app_version='2', app_build='6',
                crash_reports=0, stall_reports=1), 200, '/presence.php')
    equal(c.sql("SELECT stall_known, stalled FROM session_hours WHERE app_build='6'", metrics=True), [(1, 1)])


def lifecycle(c):
    first = c.stamp
    for base in (CRASH, STALL):
        c.at(0)
        fp = c.report(base)
        equal(c.sql('SELECT * FROM issues WHERE fingerprint=?', (fp,)), [(fp, 'open', first, first, 1, 0)])
        c.tool('set_issue_status', fingerprints=[fp], status='closed')
        for i, build in enumerate(('11', '9', '0011', '12'), 1):
            c.at(i)
            equal(c.report(dict(base, app_build=build)), fp)
            status = 'closed' if i < 4 else 'open'
            equal(c.sql('SELECT * FROM issues WHERE fingerprint=?', (fp,)),
                  [(fp, status, first, c.stamp, i+1, 0)])
        c.tool('set_issue_status', fingerprints=[fp], status='ignored')
        c.report(dict(base, app_build='99'))
        equal(c.sql('SELECT status FROM issues WHERE fingerprint=?', (fp,)), [('ignored',)])
    fp = c.report(dict(OOM, **INDEX))
    c.tool('set_issue_status', fingerprints=[fp], status='closed')
    for build, status in [('22dev', 'closed'), ('21', 'closed'), ('23', 'open')]:
        equal(c.report(dict(OOM, app_build=build)), fp)
        equal(c.sql('SELECT status FROM issues WHERE fingerprint=?', (fp,)), [(status,)])
    for name, family in [('Darwin', 'macos'), ('MAC win', 'macos'), ('winLinux', 'windows'),
                         ('GNU/LINUX', 'linux'), ('BSD', 'other')]:
        c.report(dict(CRASH, os_name=name))
        equal(c.sql('SELECT os_family FROM reports ORDER BY id DESC LIMIT 1'), [(family,)])


def rollback(c):
    fp = c.report(CRASH)
    c.sql("CREATE TRIGGER fail BEFORE INSERT ON reports BEGIN SELECT RAISE(ABORT,'test'); END")
    for report in (CRASH, STALL):
        c.post(report, 503, error='temporarily_unavailable')
    equal(c.sql('SELECT fingerprint, occurrence_count FROM issues'), [(fp, 1)])
    c.count()


def large_filter(c):
    c.tool('list_issues')
    ids = [digest(f'issue {i}') for i in range(2000)]
    with closing(sqlite3.connect(c.reports)) as db, db:
        db.executemany("INSERT INTO issues VALUES(?, 'closed', ?, ?, 8, 0)",
                       ((fp, c.stamp, c.stamp) for fp in ids))
        db.executemany("INSERT INTO reports VALUES(NULL, ?, ?, 'strictmode', 'desktop', '1', ?, 'macos', '{}')",
                       ((fp, c.stamp, '99' if i == 0 and j == 0 else '9')
                        for i, fp in enumerate(ids) for j in range(8)))
    start = time.monotonic()
    result = c.tool('list_issues', status='closed', build='99', os='macos')
    elapsed = time.monotonic()-start
    equal([row['id'] for row in result['issues']], [ids[0][:12]])
    if elapsed >= 1:
        raise AssertionError(f'filter took {elapsed:.2f}s')
    equal(c.tool('list_issues', status='closed', build='99', os='windows')['total'], 0)


def busy(c):
    c.report(CRASH)
    with closing(sqlite3.connect(c.reports)) as db:
        db.execute('BEGIN IMMEDIATE')
        start = time.monotonic()
        c.post(CRASH, 503, error='temporarily_unavailable')
        elapsed = time.monotonic() - start
        if not 4.5 <= elapsed < 7.5:
            raise AssertionError(f'expected a five-second busy timeout, got {elapsed:.2f}s')
    c.count()


CASES = [schema, existing, legacy, lifecycle, rollback, large_filter, busy]
