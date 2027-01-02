# Created by Angel Leon (@gubatron)
# Copyright (c) 2026 FrostWire LLC. SPDX-License-Identifier: MIT

import hashlib
import http.client
import json
import re
import sqlite3
import time
import zlib
from contextlib import closing
from http.cookies import SimpleCookie
from urllib.parse import urlencode

HOST = '127.0.0.1'
AGENT = 'SyntheticParityProbe'
UNKNOWN = 'UnlistedDiagnosticValue'
START = 1956528000  # 2032-01-01 UTC
JSON = 'application/json'


def wire(value):
    return json.dumps(value, separators=(',', ':')).encode()


def digest(text):
    return hashlib.sha256(text.encode()).hexdigest()


def equal(actual, expected, note=''):
    if actual != expected:
        raise AssertionError(f'{note} expected {str(expected)[:400]!r}, got {str(actual)[:400]!r}')


def contains(text, *parts):
    for part in parts:
        if part not in text:
            raise AssertionError(f'missing {part!r}')


def snapshot(name, text, size, checksum):
    # Only the default inbox order control is new in these dashboard snapshots.
    if name in ('empty', 'detail', 'hourly', 'weekly', 'monthly', 'engine'):
        base = '?' + ('product=cli&' if name == 'engine' else '') + 'status=open&build='
        control = (' <span class="filter-label">Sort</span> '
                   f'<a class="active" href="{base}">Newest</a>'
                   f'<a class="" href="{base}&sort=reports">Most reports</a>')
        text = text.replace(control, '', 1)
    data = text.encode()
    # The original names its page in links and forms, Icebase leaves the name out.
    data = data.replace(b'"?"', b'"admin.php"').replace(b'"?', b'"admin.php?')
    equal((len(data), zlib.crc32(data)), (size, checksum), name)


class Client:
    def __init__(self, data, port, password, password_hash, token, key):
        self.data, self.port = data, port
        self.password, self.password_hash = password, password_hash
        self.token, self.key = token, key
        self.auth = {'Authorization': 'Bearer ' + token}
        self.clock = data.parent / 'clock'
        self.at(0)
        self.reports = data / 'icebase.sqlite3'
        self.metrics = data / 'release-metrics.sqlite3'
        self.connection = http.client.HTTPConnection(HOST, port, timeout=8)
        self.cookies = {}
        self.requests = self.saved = 0
        self.forbidden = {HOST, AGENT, UNKNOWN, 'report_nonce', 'session_id', password, token}

    def at(self, offset):
        self.now = START + offset
        self.clock.write_text(str(self.now))
        self.stamp = time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime(self.now))

    def sql(self, statement, args=(), metrics=False):
        path = self.metrics if metrics else self.reports
        with closing(sqlite3.connect(path)) as db, db:
            return db.execute(statement, args).fetchall()

    def privacy(self):
        for path in [*self.data.rglob('*'), self.data.parent / 'live.db']:
            if path.is_file():
                data = path.read_bytes()
                for value in self.forbidden:
                    if value.encode() in data:
                        raise AssertionError(f'private value in {path.name}')

    def request(self, path, body=None, status=200, method='POST', media=JSON, headers=None,
                chunked=False):
        self.requests += 1
        if isinstance(body, dict):
            for field in ('session_id', 'report_nonce'):
                if isinstance(body.get(field), str) and len(body[field]) == 32:
                    self.forbidden.add(body[field])
        fields = {'User-Agent': AGENT, 'X-Forwarded-For': HOST, **(headers or {})}
        if media:
            fields['Content-Type'] = media
        if body is not None and not isinstance(body, bytes):
            body = wire(body)
        conn = self.connection
        try:
            if chunked:
                body = iter([body])
            conn.request(method, path, body, fields, encode_chunked=chunked)
            response = conn.getresponse()
            self.headers = response.headers
            data = response.read()
        except (OSError, http.client.HTTPException):
            conn.close()
            raise
        equal(response.status, status, f'{method} {path} request {self.requests} {data[:100]!r}')
        if path.split('?')[0] in ('/', '/presence.php', '/mcp.php'):
            equal(response.getheader('Cache-Control'), 'no-store')
            if data or method == 'HEAD':
                equal(response.getheader('Content-Type'), JSON)
        return data

    def post(self, body, status=202, path='/', error=None, **kwargs):
        data = self.request(path, body, status, **kwargs)
        if error is None and status == 400:
            error = 'invalid_report' if path == '/' else 'invalid_presence'
        expected = wire({'error': error} if error else {'accepted': True})
        equal(data, b'' if kwargs.get('method') == 'HEAD' else expected)

    def report(self, report, valid=True, dropped=False, **kwargs):
        try:
            self.post(report, 202 if valid else 400, **kwargs)
            if not valid or dropped:
                return
            self.saved += 1
            payload = dict(report)
            self.forbidden.add(payload.pop('report_nonce'))
            for field in ('stack_frames', 'cause_frames', 'cpu_threads', 'thread_groups'):
                value = payload.get(field)
                if isinstance(value, dict) and list(value) == list(map(str, range(len(value)))):
                    payload[field] = list(value.values())
            row, = self.sql('SELECT id, received_at, report_type, platform, app_version, app_build, '
                            'payload_json, issue_fingerprint FROM reports ORDER BY id DESC LIMIT 1')
            equal(row[:-1], (self.saved, self.stamp, report['report_type'], report['platform'],
                             report['app_version'], report['app_build'], wire(payload).decode()))
            return row[-1]
        except AssertionError as exc:
            raise AssertionError(f'{str(report)[:600]} {exc}') from exc

    def count(self):
        equal(self.sql('SELECT count(*) FROM reports'), [(self.saved,)])

    def rpc(self, method, params=None, ident=1):
        message = dict(jsonrpc='2.0', id=ident, method=method, params=params)
        data = self.request('/mcp.php', message, headers=self.auth)
        result = json.loads(data)['result']
        equal(data, wire(dict(jsonrpc='2.0', id=ident, result=result)))
        return result

    def tool(self, name, error=None, **args):
        result = self.rpc('tools/call', dict(name=name, arguments=args))
        text = result['content'][0]['text']
        expected = dict(content=[dict(type='text', text=text)], isError=error is not None)
        equal(wire(result), wire(expected))
        if error is not None:
            equal(text, error)
        elif name in ('release_metrics', 'list_issues'):
            obj = json.loads(text)
            equal(text, json.dumps(obj, indent=4))
            if name == 'list_issues':
                equal(list(obj), ['total', 'returned', 'issues'])
                for item in obj['issues']:
                    equal(list(item), ['id', 'title', 'raw_title', 'status', 'occurrences',
                                       'first_seen', 'last_seen', 'builds', 'platforms', 'os'])
            else:
                product, span = args.get('product', 'desktop'), args.get('range', '24h')
                period, count, seconds = {'24h': ('hour', 24, 3600), '7d': ('day', 7, 86400),
                                          '30d': ('day', 30, 86400)}[span]
                axis = 'sessions_per_' + period
                equal(list(obj), ['product', 'range', 'period', 'latest_bucket', 'crash_free_percent',
                                  'edt_stall_free_percent', axis, 'releases'])
                fmt = '%Y-%m-%dT%H' if period == 'hour' else '%Y-%m-%d'
                buckets = [time.strftime(fmt, time.gmtime(self.now - i * seconds))
                           for i in reversed(range(count))]
                equal(list(obj[axis]), buckets)
                equal((obj['product'], obj['range'], obj['period'], obj['latest_bucket']),
                      (product, span, period, buckets[-1]))
                for release in obj['releases']:
                    rates = ['crash_free_percent', 'edt_stall_free_percent']
                    equal(list(release), ['release', 'sessions', *rates, 'latest', 'one_day_before'])
                    equal(list(release['latest']), ['sessions', 'share_percent', *rates])
                    equal(list(release['one_day_before']), ['share_percent', *rates])
            return obj
        return text

    def page(self, query='', form=None, status=200, location=None):
        headers = {'Cookie': '; '.join(f'{k}={v}' for k, v in self.cookies.items())}
        body = None if form is None else urlencode(form).encode()
        data = self.request('/admin.php' + query, body, status, 'GET' if form is None else 'POST',
                            'application/x-www-form-urlencoded', headers).decode()
        self.sent = SimpleCookie()
        for cookie in self.headers.get_all('Set-Cookie', []):
            self.sent.load(cookie)
        for name, cookie in self.sent.items():
            if cookie['max-age'] == '0':
                self.cookies.pop(name, None)
            else:
                self.cookies[name] = cookie.value
        # The PHP server names its page, Icebase links to "?" so that /admin and /admin.php both work.
        there = self.headers.get('Location')
        equal(there and there.removeprefix('admin.php').rstrip('?'), location and location.removeprefix('admin.php').rstrip('?'))
        if location:
            equal(data, '')
        elif status in (200, 401):
            equal(self.headers['Content-Type'], 'text/html; charset=UTF-8')
            tokens = re.findall(r'name="csrf_token" value="([0-9a-f]{64})"', data)
            equal(len(set(tokens)), 1, 'CSRF fields')
            self.csrf = tokens[0]
        return data

    def login(self, remember='0'):
        self.page()
        self.page(form=dict(action='login', username='admin', password=self.password,
                            csrf_token=self.csrf, remember=remember), status=303, location='admin.php')
