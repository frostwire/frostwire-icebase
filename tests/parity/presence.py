# Created by Angel Leon (@gubatron)
# Copyright (c) 2026 FrostWire LLC. SPDX-License-Identifier: MIT

import hmac
import re
import secrets
from client import UNKNOWN, contains, equal, snapshot, wire
from reports import without

PATH = '/presence.php'
DAY = 86400
HOUR = 3600
RELEASE = dict(platform='desktop', app_version='1.2', app_build='11', crash_reports=0)


def beat(c, sid=None, legacy=False, **changes):
    sid = sid or secrets.token_hex(16)
    c.forbidden.add(sid)
    body = {} if legacy else RELEASE | changes
    c.post(dict(body, session_id=sid), 200, PATH)
    return sid


def heartbeat(c):
    sid = secrets.token_hex(16)
    c.forbidden.add(sid)
    full = dict(RELEASE, session_id=sid, stall_reports=0)
    for method, media in [('GET', 'application/json'), ('POST', None), ('POST', 'text/plain'), ('HEAD', None)]:
        c.post(full, 405, PATH, 'method_not_allowed', method=method, media=media)
    for bad in ([], {}, [sid], b'null', b'{', b'"\xff"', dict(full, install_id=UNKNOWN),
                dict(session_id=sid, stall_reports=0)):
        c.post(bad, 400, PATH)
    for key in [*RELEASE, 'session_id']:
        c.post(without(full, key), 400, PATH)
    for field, bad in [('session_id', ['a'*31, 'a'*33, 'A'*32, 'g'*32, sid+'\n']),
                       ('platform', ['ios', 'Desktop']),
                       ('crash_reports', [-1, 1001, 1.0, '1', 2**63]),
                       ('stall_reports', [-1, 1001, 1.0, '1', 2**63])]:
        for value in bad + [None, True, [], {}]:
            c.post({**full, field: value}, 400, PATH)
    for key in ('app_build', 'app_version'):
        for value in ('', 'unknown', 'a'*33, 'a/b', 'a+1', 'a b', 1, None):
            c.post({**full, key: value}, 400, PATH)
    equal(c.metrics.exists(), False)
    c.post(wire(full).ljust(65537), 200, PATH, media='Application/JSON ; charset=utf-8')
    for depth in (2, 3):
        body = b'{"session_id":' + b'['*depth + b']'*depth + b',' + wire(full)[1:]
        c.post(body, 200 if depth == 2 else 400, PATH)
    beat(c, app_build='A_9-'*8, app_version='.'*32, crash_reports=1000, stall_reports=1000)
    equal(c.sql('SELECT count(*) FROM session_hours', metrics=True), [(2,)])


def live(c):
    c.login()

    def counts(product, short, long):
        contains(c.page('?product='+product), f'<strong>{short}</strong> active / 5 min',
                 f'<strong>{long}</strong> active / 30 min')
    sid = beat(c, legacy=True)
    beat(c, sid, legacy=True)
    beat(c, platform='android')
    counts('android', 2, 2)
    counts('desktop', 2, 2)
    counts('cli', 0, 0)
    c.at(300)
    beat(c, platform='cli')
    counts('desktop', 2, 2)
    c.at(301)
    beat(c, sid, legacy=True)
    counts('desktop', 1, 2)
    c.at(1800)
    counts('desktop', 0, 1)
    counts('cli', 0, 1)
    c.at(2100)
    counts('cli', 0, 0)
    c.at(2101)
    counts('desktop', 0, 0)


def sessions(c):
    sid = beat(c)
    mac = hmac.digest(c.key, sid.encode(), 'sha256').hex()

    def check(*flags):
        equal(c.sql('SELECT * FROM session_hours', metrics=True),
              [(c.stamp[:13], mac, 'desktop', '1.2', '11', *flags)])
    check(0, 0, 0)
    beat(c, sid, stall_reports=0)
    check(0, 1, 0)
    beat(c, sid, stall_reports=1)
    check(0, 1, 1)
    beat(c, sid, platform='cli', app_build='20', crash_reports=2)
    beat(c, sid, stall_reports=0, crash_reports=1)
    check(1, 1, 1)
    # Distinguish a skipped write from an idempotent upsert.
    c.sql("CREATE TRIGGER fail BEFORE INSERT ON session_hours BEGIN SELECT RAISE(ABORT,'test'); END",
          metrics=True)
    beat(c, sid, stall_reports=3)
    c.post(dict(RELEASE, session_id=sid, stall_reports=3, crash_reports=1),
           503, PATH, 'temporarily_unavailable')
    beat(c, sid, stall_reports=3, crash_reports=1)
    lost = secrets.token_hex(16)
    c.post(dict(RELEASE, session_id=lost), 503, PATH, 'temporarily_unavailable')
    beat(c, lost)
    equal(c.sql('SELECT count(*) FROM session_hours', metrics=True), [(1,)])
    c.sql('DROP TRIGGER fail', metrics=True)
    beat(c, legacy=True)
    equal(c.sql("SELECT platform,app_version,crashed,stall_known,stalled FROM session_hours "
                "WHERE app_build='unknown'", metrics=True), [('desktop', 'unknown', 0, 0, 0)])


def rollup(c):
    a = beat(c, stall_reports=0)
    b = beat(c, stall_reports=0)
    beat(c, a, crash_reports=1, stall_reports=1)
    beat(c)
    beat(c, app_build='10')
    beat(c, legacy=True)
    first = c.tool('release_metrics')
    top, second, other = first['releases']
    equal(top['latest'], dict(sessions=3, share_percent=60, crash_free_percent=66.67,
                              edt_stall_free_percent=50))
    equal((second['release'], other['latest']['share_percent']), ('1.2 (10)', 20))
    equal(other['crash_free_percent'], None)
    c.at(HOUR+299)
    beat(c, a, crash_reports=1, stall_reports=0)
    beat(c, b, stall_reports=1)
    beat(c, app_build='10')
    before = c.tool('release_metrics')
    equal(list(before['sessions_per_hour'].values()), [0]*22+[5, 3])
    equal((before['crash_free_percent'], before['edt_stall_free_percent']), (71.43, 50))

    def markers():
        return c.sql('SELECT * FROM rolled_up ORDER BY period,bucket', metrics=True)
    equal(markers(), [])
    c.at(HOUR+300)
    equal(c.tool('release_metrics'), before)
    equal(markers(), [('hour', '2032-01-01T00')])
    equal(c.sql("SELECT * FROM release_metrics WHERE app_build='11'", metrics=True),
          [('hour', '2032-01-01T00', 'desktop', '1.2', '11', 3, 1, 2, 1)])
    # Late activity still contributes to the unsettled day.
    c.at(600)
    beat(c, app_build='10')
    c.at(HOUR+301)
    equal(c.tool('release_metrics'), before)
    daily = c.tool('release_metrics', range='7d')
    equal(list(daily['sessions_per_day'].values()), [0]*6+[7])
    equal(daily['edt_stall_free_percent'], 0)
    c.at(DAY+299)
    c.tool('release_metrics')
    equal(len(markers()), 2)
    c.at(DAY+300)
    day = c.tool('release_metrics', range='7d')
    equal(markers()[0], ('day', '2032-01-01'))
    equal(day['releases'][0]['one_day_before']['share_percent'], 42.86)
    equal(day['releases'][0]['latest']['share_percent'], None)
    equal(c.sql("SELECT * FROM release_metrics WHERE period='day' AND app_build='11'", metrics=True),
          [('day', '2032-01-01', 'desktop', '1.2', '11', 3, 1, 2, 2)])
    for offset, rows in [(299, 9), (300, 0)]:
        c.at(2*DAY+offset)
        stats = c.tool('release_metrics', range='30d')
        equal(c.sql('SELECT count(*) FROM session_hours', metrics=True), [(rows,)])
        equal(list(stats['sessions_per_day'].values()), [0]*27+[7, 0, 0])
        equal(stats['crash_free_percent'], 83.33)
    equal(len(markers()), 3)
    equal(c.sql('SELECT sum(sessions) FROM release_metrics WHERE period="hour"', metrics=True), [(8,)])


def ranking(c):
    for build in ('11', '8', '13', '12'):
        beat(c, app_build=build)
    beat(c, app_build='8', app_version='1.10', crash_reports=2)
    beat(c, legacy=True)
    beat(c, platform='android', crash_reports=1)
    for crashes, stalls in [(0, 0), (1, 0), (0, 1), (0, 0)]:
        beat(c, platform='cli', crash_reports=crashes, stall_reports=stalls)
    result = c.tool('release_metrics')
    equal([r['release'] for r in result['releases']],
          ['1.10 (8)', '1.2 (13)', '1.2 (12)', 'All other versions'])
    equal(result['releases'][-1]['crash_free_percent'], 100)
    equal(result['edt_stall_free_percent'], None)
    equal(c.tool('release_metrics', top=1)['releases'][1]['sessions'], 4)
    equal(c.tool('release_metrics', product='android')['crash_free_percent'], 0)
    cli = c.tool('release_metrics', product='cli')
    equal((cli['crash_free_percent'], cli['edt_stall_free_percent']), (75, 75))
    equal(cli['releases'][0]['release'], '1.2')
    c.at(DAY)
    beat(c, app_build='8')
    latest = c.tool('release_metrics')
    equal(latest['releases'][0]['one_day_before'],
          dict(share_percent=33.33, crash_free_percent=50, edt_stall_free_percent=None))
    equal(latest['releases'][0]['sessions'], 1)


def charts(c):
    c.login()
    for _ in range(4):
        beat(c)
    page = c.page()
    contains(page, 'No session has reported its stall count yet', 'class="release-headline">–')
    equal('release-stall-free-title' in page, False)
    for n in range(2):
        beat(c, app_build='12', app_version='1.3', stall_reports=n)
        beat(c, platform='cli', stall_reports=n)
    for query, label in [('', 'hourly'), ('?metrics=7d', 'weekly'), ('?metrics=30d', 'monthly'),
                         ('?product=cli', 'engine')]:
        html = c.page(query)
        equal(html.count('release-chart-svg'), 3)
        if label == 'engine':
            contains(html, 'FROSTWIRE CLI (FW)', 'one run of the engine', 'Stall-free sessions',
                     'product=cli&metrics=7d', 'fw 0.1.3 and later')
            equal('EDT' in html or '(11)' in html, False)
        else:
            contains(html, 'EDT stall-free sessions', 'class="release-headline">50.00%', '1.2 (11)')
            chart = html.split('aria-labelledby="release-stall-free-title">')[1].split('</svg>')[0]
            equal(re.findall('<path class="series (.*?)"', chart), ['series-2'])
        expected = {'hourly': (17544, 706510650), 'weekly': (12755, 3560015591),
                    'monthly': (18052, 3182739894), 'engine': (16123, 3553297936)}
        snapshot(label, html.replace(c.csrf, 'CSRF'), *expected[label])
    for crashed, floor in [(3, 96), (4, 92), (8, 80), (50, 20)]:
        c.sql("INSERT OR REPLACE INTO release_metrics VALUES('hour',?,'android','1','1',100,?,0,0)",
              (c.stamp[:13], crashed), True)
        chart = c.page('?product=android').split('aria-labelledby="release-crash-free-title">')[1]
        contains(chart, f'text-anchor="end">{floor}%</text>')


def settlement(c):
    c.login()
    beat(c)
    c.at(HOUR + 300)
    beat(c)
    equal(c.sql('SELECT * FROM rolled_up', metrics=True), [('hour', '2032-01-01T00')])
    c.at(2 * HOUR + 60)
    beat(c)
    c.at(2 * HOUR + 300)
    beat(c)
    equal(c.sql('SELECT count(*) FROM rolled_up', metrics=True), [(1,)])
    c.page()
    equal(c.sql('SELECT count(*) FROM rolled_up', metrics=True), [(2,)])


CASES = [heartbeat, live, sessions, rollup, ranking, charts, settlement]
