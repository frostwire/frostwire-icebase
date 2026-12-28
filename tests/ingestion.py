"""Storage checks independent of the deferred read APIs."""
from argparse import Namespace
from pathlib import Path
import re
import secrets
import stat
import sys

sys.path.insert(0, str(Path(__file__).parent / "parity"))
from client import digest, equal
from presence import DAY, HOUR, PATH, beat
from reports import CRASH, STRICT, STALL, frames
from run import credentials, server
from storage import SCHEMAS
from titles import vectors


def files(c):
    c.report(CRASH)
    beat(c)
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


def existing(c):
    c.saved = 77
    c.report(CRASH)
    beat(c)
    equal(c.sql("SELECT status,viewed_count FROM issues WHERE fingerprint=?", (digest('old'),)),
          [('closed', 1)])
    equal(c.sql("SELECT * FROM session_hours WHERE session_hash=?", (digest('hour'),), True),
          [(c.stamp[:13], digest('hour'), 'cli', '2', '7', 1, 1, 0)])
    for path in (c.reports, c.metrics):
        equal(stat.S_IMODE(path.stat().st_mode), 0o600)


def legacy(c):
    c.saved = 4
    c.report(CRASH)
    beat(c, stall_reports=1)
    equal(c.sql('SELECT os_family FROM reports WHERE id<=4 ORDER BY id'),
          [('macos',), ('windows',), ('linux',), ('other',)])
    equal(c.sql('SELECT sum(viewed_count) FROM issues'), [(0,)])
    equal(c.sql('SELECT stall_known,stalled FROM session_hours ORDER BY stalled', metrics=True),
          [(0, 0), (1, 1)])
    equal(c.sql('SELECT sessions,crashed_sessions,stall_known_sessions,stalled_sessions FROM release_metrics',
                metrics=True), [(9, 1, 0, 0)])


def issues(c):
    for report, key, _ in vectors():
        equal(c.report(report), digest(key), key)
    for event, status in [('early-sample:render-queue:X', 'ignored'), ('process-stall:render-queue:X', 'open')]:
        fp = c.report(dict(STRICT, violation_class=event))
        equal(c.sql('SELECT status FROM issues WHERE fingerprint=?', (fp,)), [(status,)])
    fp = c.report(STALL)
    c.sql("UPDATE issues SET status='closed' WHERE fingerprint=?", (fp,))
    for i, (build, status) in enumerate([('11', 'closed'), ('12', 'open')], 1):
        c.at(i)
        equal(c.report(dict(STALL, app_build=build)), fp)
        equal(c.sql('SELECT status,last_seen_at FROM issues WHERE fingerprint=?', (fp,)),
              [(status, c.stamp)])
    fp = c.report(CRASH)
    c.sql("UPDATE issues SET status='closed' WHERE fingerprint=?", (fp,))
    for build, status in [('22dev', 'closed'), ('21', 'closed'), ('23', 'open')]:
        equal(c.report(dict(CRASH, app_build=build)), fp)
        equal(c.sql('SELECT status FROM issues WHERE fingerprint=?', (fp,)), [(status,)])


def settlement(c):
    sid = beat(c, stall_reports=0)
    c.at(HOUR+300)
    beat(c, sid, stall_reports=1)
    equal(c.sql('SELECT * FROM rolled_up', metrics=True), [('hour', '2032-01-01T00')])
    c.at(600)
    beat(c, crash_reports=1)
    for offset in (60, 300):
        c.at(2*HOUR+offset)
        beat(c, sid)
    equal(c.sql('SELECT count(*) FROM rolled_up', metrics=True), [(1,)])
    c.at(DAY+300)
    beat(c)
    equal(c.sql('SELECT sessions,crashed_sessions,stall_known_sessions,stalled_sessions '
                'FROM release_metrics ORDER BY period,bucket', metrics=True),
          [(2, 1, 1, 1), (1, 0, 1, 0), (1, 0, 1, 1), (1, 0, 0, 0)])
    c.at(2*DAY+300)
    beat(c)
    equal(c.sql("SELECT count(*) FROM session_hours WHERE hour LIKE '2032-01-01%'", metrics=True), [(0,)])


def unavailable(c):
    c.report(CRASH)
    beat(c)
    offline = c.data.parent / 'offline'
    c.data.rename(offline)
    try:
        c.post(CRASH, 503, error='temporarily_unavailable')
        beat(c)
    finally:
        offline.rename(c.data)
    c.count()
    equal(c.sql('SELECT count(*) FROM session_hours', metrics=True), [(1,)])


def no_key(c):
    c.post(dict(session_id=secrets.token_hex(16)), 503, PATH, 'temporarily_unavailable')


def limits(c):
    for bad in (b'['*60000, b'9'*65536, b'[0,'*20000, b'[0]'+b' '*60000,
                b'['+b'0,'*32000+b'0]', b'{"x":'+b'9'*60000+b'}'):
        c.post(bad, 400)
    c.report(dict(CRASH, stack_frames={"é": frames("Toy.run")[0]}))
    c.report(dict(CRASH, stack_frames=frames('A'*60000+'.run')))


args = Namespace(target='command', command=['./icebase', '--config', 'examples/frostwire.toml'])
keys = credentials()
for name, case in [('files', files), ('existing', existing), ('legacy', legacy), ('issues', issues),
                   ('settlement', settlement), ('unavailable', unavailable), ('disabled', no_key),
                   ('misconfigured', no_key), ('limits', limits)]:
    with server(args, keys, name) as client:
        case(client)
        client.privacy()
    print('PASS ingestion', name)
