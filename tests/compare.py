"""Black-box checks against the parity schema and live command servers."""
from argparse import Namespace
from contextlib import closing, contextmanager, ExitStack
from pathlib import Path
import json
import resource
import secrets
import sqlite3
import subprocess
import sys
import tempfile
import time

sys.path.insert(0, str(Path(__file__).parent / 'parity'))
from client import START
from presence import beat
from reports import CRASH
from run import credentials, server
from storage import SCHEMAS

FILES = ('icebase.sqlite3', 'release-metrics.sqlite3')
STAMP = '2020-01-01T01:00:00Z'
HOUR = STAMP[:13]
FP, HASH = secrets.token_hex(32), secrets.token_hex(32)
PAYLOAD = dict(report_nonce=secrets.token_hex(16), stack_frames=['private-frame'])
BODY = json.dumps(PAYLOAD)
REPORT = (FP, STAMP, 'crash', 'app', '1', '2', 'other', BODY)


def sql(folder, statement, args=(), file=0):
    with closing(sqlite3.connect(folder / FILES[file])) as db, db:
        return db.execute(statement, args).fetchall()


@contextmanager
def pair():
    with tempfile.TemporaryDirectory() as tmp:
        folders = [Path(tmp) / name for name in ('old', 'new')]
        for d in folders:
            d.mkdir()
            for name, schema in zip(FILES, SCHEMAS):
                with closing(sqlite3.connect(d / name)) as db:
                    db.executescript(schema)
            sql(d, "INSERT INTO issues VALUES(?,'open',?,?,1,0)", (FP, STAMP, STAMP))
            sql(d, 'INSERT INTO reports VALUES(NULL,?,?,?,?,?,?,?,?)', REPORT)
            sql(d, "INSERT INTO session_hours VALUES(?,?,'app','1','2',0,0,0)", (HOUR, HASH), 1)
            sql(d, "INSERT INTO release_metrics VALUES('hour',?,'app','1','2',1,0,0,0)", (HOUR,), 1)
            sql(d, "INSERT INTO rolled_up VALUES('hour',?)", (HOUR,), 1)
        yield folders


def command(*args, code=0):
    p = subprocess.run(['./icebase', *args], capture_output=True, text=True, timeout=30)
    out = p.stdout + p.stderr
    assert p.returncode == code, (args, p.returncode, out[:2000])
    assert HASH[:13] not in out and 'private-frame' not in out
    assert all(c in '\n\t' or ' ' <= c <= '~' for c in out), repr(out)
    return out


def compare(dirs, code=0, *args):
    data = json.loads(command('compare', *dirs, '--json', *args, code=code))
    assert data['equal'] == (code == 0), data
    if code == 2:
        assert data['error']
    return data


def snapshot(dirs):
    return {p: (p.stat().st_mtime_ns, p.read_bytes()) for d in dirs for p in d.iterdir()}


def columns():
    replacements = dict(fingerprint='different', issue_fingerprint='different', status='closed',
                        os_family='linux', payload_json=json.dumps(PAYLOAD | {'x': 1}),
                        hour='2020-01-01T05', bucket='2020-01-01T05', period='day')
    with pair() as dirs:
        old, new = dirs
        for d in (new, old):
            sql(d, """CREATE TABLE request_hours(platform TEXT,hour TEXT,app_version TEXT,app_build TEXT,
                      requests INTEGER,failed_requests INTEGER,stuck_requests INTEGER)""", (), 1)
            sql(d, "INSERT INTO request_hours VALUES('app',?,'1','2',10,2,1)", (HOUR,), 1)
            if d == new:
                assert compare(dirs, 1)['tables']['request_hours']['different'] == 1
        before = snapshot(dirs)
        assert all(t['equal'] == 1 for t in compare(dirs)['tables'].values())
        assert snapshot(dirs) == before
        for file in range(2):
            tables = sql(old, "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'", (), file)
            for table, in tables:
                for _, name, kind, *_ in sql(old, f'PRAGMA table_info({table})', (), file):
                    original = sql(old, f'SELECT {name} FROM {table}', (), file)[0][0]
                    value = replacements.get(name, original+1 if kind == 'INTEGER' else 'changed')
                    if name.endswith('_at'):
                        value = STAMP[:-3] + '06Z'
                    update = f'UPDATE {table} SET {name}=?'
                    sql(new, update, (value,), file)
                    # Period and bucket form one typed UTC key.
                    if name == 'period':
                        sql(new, f'UPDATE {table} SET bucket=?', (STAMP[:10],), file)
                    skip = (table, name) in [('issues', 'viewed_count'), ('reports', 'id')]
                    data = compare(dirs, 0 if skip else 1)
                    assert bool(data['tables'][table]['different']) != skip, (table, name)
                    if name == 'session_hash':
                        assert data['keys_probably_differ']
                    sql(new, update, (original,), file)
                    if name == 'period':
                        sql(new, f'UPDATE {table} SET bucket=?', (HOUR,), file)
                sql(new, f'DELETE FROM {table}', (), file)
                assert compare(dirs, 1)['tables'][table]['different']
                row = sql(old, f'SELECT * FROM {table}', (), file)[0]
                sql(new, f'INSERT INTO {table} VALUES({",".join("?" for _ in row)})', row, file)


def reports():
    with pair() as dirs:
        old, new = dirs
        for d, builds in zip(dirs, [('3','4'), ('4','3')]):
            for build in builds:
                sql(d, 'INSERT INTO reports VALUES(NULL,?,?,?,?,?,?,?,?)', (*REPORT[:5], build, *REPORT[6:]))
        assert compare(dirs)['tables']['reports']['equal'] == 3
        sql(new, 'DELETE FROM reports WHERE id=2')
        assert compare(dirs, 1)['tables']['reports']['different'] == 1
        sql(old, 'DELETE FROM reports WHERE id=3')
        sql(new, 'UPDATE reports SET payload_json=? WHERE id=1',
            (json.dumps(dict(reversed(list(PAYLOAD.items()))), indent=2),))
        assert compare(dirs, 1)['kinds']['json_encoding']['count'] == 1
        for d in dirs:
            sql(d, "UPDATE reports SET payload_json='{}' WHERE id=1")
            sql(d, 'UPDATE reports SET payload_json=? WHERE id<>1', ('{"report_nonce":"bad"}',))
        assert compare(dirs)['without_nonce'] == [2, 2]
        for gap in (5, 6):
            sql(new, 'UPDATE reports SET received_at=?', (STAMP[:-3]+f'{gap:02}Z',))
            assert compare(dirs, int(gap>5))['max_received_gap'] == gap
        sql(new, 'UPDATE reports SET platform=?', ('\033[1m\n\r\"\\\u009b',))
        assert '?' in command('compare', *dirs, code=1)
        compare(dirs, 1)
        for i in range(25):
            sql(old, 'INSERT INTO reports VALUES(NULL,?,?,?,?,?,?,?,?)', REPORT)
        assert len(compare(dirs, 1)['kinds']['missing']['examples']) == 20


def windows():
    with pair() as dirs:
        old, new = dirs
        recent = time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime())
        sql(old, 'INSERT INTO reports VALUES(NULL,?,?,?,?,?,?,?,?)', (FP,recent,*REPORT[2:]))
        sql(old, 'UPDATE issues SET last_seen_at=?,occurrence_count=2', (recent,))
        data = compare(dirs)
        assert data['partial_issues'] == 1 and data['tables']['reports']['excluded'] == [1,0]
        for column, value in [('occurrence_count',3), ('first_seen_at',STAMP[:-3]+'09Z'), ('status','closed')]:
            original = sql(old, f'SELECT {column} FROM issues')[0][0]
            sql(old, f'UPDATE issues SET {column}=?', (value,))
            assert compare(dirs,1)['tables']['issues']['different']
            sql(old, f'UPDATE issues SET {column}=?', (original,))
        sql(old, "UPDATE reports SET report_type='different' WHERE id=1")
        compare(dirs,1)
        assert compare(dirs,0,'--until',STAMP)['tables']['reports']['excluded'] == [2,1]
        compare(dirs,0,'--since',STAMP[:-3]+'01Z')
        compare(dirs,2,'--until','2020-02-31T00:00:00Z')
        compare(dirs,2,'--since',STAMP,'--until',STAMP)
    with pair() as dirs:
        for d in dirs:
            sql(d, 'UPDATE reports SET received_at=?', (recent,))
            sql(d, 'UPDATE issues SET first_seen_at=?,last_seen_at=?', (recent,recent))
            sql(d, 'UPDATE session_hours SET hour=?', (recent[:13],),1)
        sql(dirs[1], 'DELETE FROM reports')
        sql(dirs[1], 'DELETE FROM issues')
        data = compare(dirs)
        assert data['tables']['issues']['excluded'] == [1,0]
        assert data['tables']['session_hours']['excluded'] == [1,1]
    with pair() as dirs:
        sql(dirs[1], "UPDATE session_hours SET hour='2020-01-01T02'", (),1)
        data = compare(dirs)
        assert data['kinds']['hour_boundary']['count'] == 1
        assert data['tables']['session_hours']['explained'] == 1 and not data['keys_probably_differ']
        sql(dirs[1], 'UPDATE session_hours SET stalled=1', (),1)
        assert not compare(dirs,1)['kinds']['hour_boundary']['count']


def boundaries():
    with pair() as dirs:
        old, new = dirs
        for gap in (5, 6):
            at = STAMP[:-3]+f'{gap:02}Z'
            sql(new,'UPDATE issues SET first_seen_at=?,last_seen_at=?',(at,at))
            assert compare(dirs,int(gap>5))['kinds']['time_gap']['count'] == (2 if gap>5 else 0)
        # Mixed duplicates must pair by content before comparing time.
        for d,seconds in zip(dirs, [(0,6,7), (5,6,12)]):
            sql(d,'DELETE FROM reports')
            for sec in reversed(seconds):
                sql(d,'INSERT INTO reports VALUES(NULL,?,?,?,?,?,?,?,?)',
                    (FP,STAMP[:-3]+f'{sec:02}Z',*REPORT[2:]))
            sql(d,'UPDATE issues SET first_seen_at=?,last_seen_at=?',(STAMP,STAMP))
        assert compare(dirs)['max_received_gap'] == 5
        sql(new,'UPDATE reports SET payload_json=? WHERE id=(SELECT max(id) FROM reports)',
            (json.dumps(PAYLOAD | {'report_nonce':secrets.token_hex(16)}),))
        assert compare(dirs,1)['kinds']['missing']['count'] == 2
        compare(dirs,2,'--unknown')
    with pair() as dirs:
        for d in dirs:
            sql(d,"INSERT INTO release_metrics VALUES('day',?,'app','1','2',1,0,0,0)",(STAMP[:10],),1)
            sql(d,"INSERT INTO rolled_up VALUES('day',?)",(STAMP[:10],),1)
        sql(dirs[1],"UPDATE release_metrics SET crashed_sessions=1 WHERE period='day'",(),1)
        assert compare(dirs,1)['tables']['release_metrics']['different'] == 1
        data = compare(dirs,0,'--until','2020-01-01T02:00:00Z')
        assert data['tables']['release_metrics']['excluded'] == [1,1]
        assert data['tables']['rolled_up']['equal'] == 1


def failures():
    for file in range(2):
        for case in ('missing','zero','corrupt','unreadable','wal','old'):
            with pair() as dirs:
                path = dirs[1] / FILES[file]
                if case == 'missing':
                    path.unlink()
                elif case == 'zero':
                    path.write_bytes(b'')
                elif case == 'corrupt':
                    path.write_bytes(b'x'*4096)
                elif case == 'unreadable':
                    path.chmod(0)
                elif case == 'wal':
                    sql(dirs[1], 'PRAGMA journal_mode=WAL', (), file)
                else:
                    table, col = ('session_hours','stalled') if file else ('issues','viewed_count')
                    sql(dirs[1], f'ALTER TABLE {table} RENAME COLUMN {col} TO legacy', (), file)
                before = None if case == 'unreadable' else snapshot(dirs)
                error = compare(dirs,2)['error']
                if case == 'old':
                    assert col in error
                if before is not None:
                    assert before == snapshot(dirs)
    with pair() as dirs:
        empty = dirs[0].parent / 'empty'
        compare([dirs[0], empty],2)
        empty.mkdir()
        compare([dirs[0], empty],2)
        with ExitStack() as stack:
            for d in dirs:
                for i, file in enumerate(FILES):
                    db = stack.enter_context(closing(sqlite3.connect(d / file)))
                    db.execute('BEGIN IMMEDIATE')
                    db.execute('DELETE FROM '+('issues' if not i else 'session_hours'))
            before = snapshot(dirs)
            compare(dirs)
            assert snapshot(dirs) == before
        sql(dirs[0], "UPDATE reports SET received_at='invalid'")
        compare(dirs,2)


def status():
    with pair() as dirs:
        old,new = dirs
        alias = old.parent / 'alias'
        alias.symlink_to(old, target_is_directory=True)
        for target in (old,alias):
            for flags in ([], ['--dry-run']):
                command('copy-status',old,target,*flags,code=2)
        for d,fp in zip(dirs, ('only-old','only-new')):
            sql(d, "INSERT INTO issues VALUES(?,'open',?,?,1,0)",(fp,STAMP,STAMP))
        sql(old,"UPDATE issues SET status='closed',viewed_count=1")
        before = snapshot(dirs)
        assert FP[:12] in command('copy-status',*dirs,'--dry-run')
        assert snapshot(dirs) == before
        assert FP[:12] in command('copy-status',*dirs)
        assert snapshot([old]) == {k:v for k,v in before.items() if k.parent==old}
        assert sql(new,'SELECT status,viewed_count FROM issues ORDER BY rowid') == [('closed',0),('open',0)]
        assert '0 status' in command('copy-status',*dirs)
        for state in ('ignored','open'):
            sql(old,'UPDATE issues SET status=?',(state,))
            command('copy-status',*dirs)
            assert sql(new,'SELECT status FROM issues WHERE fingerprint=?',(FP,)) == [(state,)]
        sql(new,"CREATE TRIGGER interfere AFTER UPDATE ON issues BEGIN DELETE FROM reports; END")
        sql(old,"UPDATE issues SET status='closed'")
        before = snapshot(dirs)
        command('copy-status',*dirs,code=2)
        assert before == snapshot(dirs)


    with pair() as dirs:
        old,new = dirs
        for d in dirs:
            sql(d,"INSERT INTO issues VALUES('zz','ignored',?,?,1,0)",(STAMP,STAMP))
        sql(old,"UPDATE issues SET status='closed'")
        # The second update fails. The first must roll back as well.
        sql(new,'CREATE UNIQUE INDEX conflict ON issues(status)')
        command('copy-status',*dirs,code=2)
        assert sql(new,'SELECT status FROM issues ORDER BY fingerprint') == [('open',),('ignored',)]
        (old / FILES[0]).unlink()
        command('copy-status',*dirs,code=2)
        assert not (old / FILES[0]).exists()


def live():
    args = Namespace(command=['./icebase','--config','examples/frostwire.toml'],target='command')
    keys = credentials()
    with server(args,keys,'compare') as a, server(args,keys,'compare') as b:
        dirs = [a.data,b.data]
        sid = secrets.token_hex(16)
        for c in (a,b):
            c.at(1577836800-START)
            c.report(CRASH)
            beat(c,sid)
        data = compare(dirs)
        assert data['without_nonce'] == [1,1] and data['tables']['session_hours']['equal'] == 1
        a.sql("UPDATE issues SET status='closed'")
        compare(dirs,1)
        command('copy-status',*dirs)
        for c in (a,b):
            c.at(1577844000-START)
            c.report(dict(CRASH,app_build='999'))
            beat(c,sid)
            assert c.sql('SELECT status FROM issues') == [('open',)]
        assert '0 status' in command('copy-status',*dirs)
        assert compare(dirs)['tables']['release_metrics']['equal'] == 1


def writers():
    """A server that writes all the time must never wait long for the comparison."""
    with pair() as dirs:
        for d in dirs:
            with closing(sqlite3.connect(d / FILES[0])) as db, db:
                db.executemany('INSERT INTO reports VALUES(NULL,?,?,?,?,?,?,?,?)',
                    ((*REPORT[:7],json.dumps({'test':'x'*4000, 'n':i})) for i in range(40000)))
        p = subprocess.Popen(['./icebase','compare',*dirs,'--json'], stdout=subprocess.PIPE, text=True)
        longest = writes = 0
        with closing(sqlite3.connect(dirs[0] / FILES[0], timeout=30)) as db:
            began = time.monotonic()
            while p.poll() is None:
                start = time.monotonic()
                with db:
                    db.execute('UPDATE issues SET viewed_count=viewed_count+1')
                longest = max(longest, time.monotonic()-start)
                writes += 1
                time.sleep(.01)
            total = time.monotonic()-began
        assert json.loads(p.stdout.read())['equal'] and p.returncode == 0
        size = (dirs[0] / FILES[0]).stat().st_size/1048576
        print(f'{size:.0f} MiB: {writes} writes during {total:.2f}s, longest wait {longest:.2f}s')
        assert writes > 3 and longest < max(.5, total/2), (writes, longest, total)


def large():
    with pair() as dirs:
        for d in dirs:
            with closing(sqlite3.connect(d / FILES[0])) as db, db:
                db.executemany('INSERT INTO reports VALUES(NULL,?,?,?,?,?,?,?,?)',
                    ((*REPORT[:7],json.dumps({'report_nonce':f'{i:032x}', 'test':'x'*256})) for i in range(99999)))
                db.execute('UPDATE issues SET occurrence_count=100000')
        start = time.monotonic()
        assert compare(dirs)['tables']['reports']['equal'] == 100000
        rss = resource.getrusage(resource.RUSAGE_CHILDREN).ru_maxrss
        print(f'100000 reports per side in {time.monotonic()-start:.2f}s, '
              f'peak RSS {rss/(1048576 if sys.platform=="darwin" else 1024):.2f} MiB')


if __name__ == '__main__':
    if '--large' in sys.argv:
        large()
    else:
        for check in (columns,reports,windows,boundaries,failures,status,writers,live):
            check()
            print('compare:',check.__name__,'passed')
