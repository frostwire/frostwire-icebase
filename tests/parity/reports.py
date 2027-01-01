# Created by Angel Leon (@gubatron)
# Copyright (c) 2026 FrostWire LLC. SPDX-License-Identifier: MIT

import secrets
from client import equal, wire, UNKNOWN

NONCE = secrets.token_hex(16)
BASE = dict(schema_version=1, app_version='1.2', app_build='11', report_nonce=NONCE)
JAVA = dict(BASE, platform='desktop', os_version='6', runtime_version='21', memory_bucket='gte_2g')
CRASH = dict(JAVA, report_type='crash', exception_class='demo.Failure', stack_frames=[])
EVENT = 'java.awt.event.InvocationEvent#42'
STRICT = dict(JAVA, report_type='strictmode', violation_class=EVENT, violation_count=1)
WATCH = dict(JAVA, report_type='watchdog', missed_heartbeats=2)
CLI = dict(BASE, platform='cli', process='engine', os_name='linux', os_arch='x86_64')
PANIC = dict(CLI, report_type='crash', panic_kind='slice', panic_file='src/toy.rs',
             panic_line=7, stack_frames=[])
STALL = dict(CLI, report_type='stall', operation='toy.tick', stalled_ms=20)
OOM = dict(CRASH, exception_class='dev:x2:java.lang.OutOfMemoryError')
MISSING = dict(CRASH, exception_class='java.lang.NoClassDefFoundError')
FRAME = {'class': 'demo.Box', 'method': 'run', 'line': 4}


def frames(names):
    return [{'class': n.rsplit('.', 1)[0], 'method': n.rsplit('.', 1)[1], 'line': i}
            for i, n in enumerate(names.split())]


def transport(c):
    for method in ('GET', 'PUT', 'DELETE', 'HEAD', 'OPTIONS', 'PATCH'):
        c.post(CRASH, 405, error='method_not_allowed', method=method)
    for media in (None, 'text/plain', 'application/jsonp', 'application/problem+json'):
        c.post(CRASH, 415, error='unsupported_media_type', media=media)
    for bad in (b'', b'{', b'[]', b'{}', b'true', b'null', b'1', b'"x"', b'\xef\xbb\xbf{}',
                wire(CRASH) + b'{}', wire(CRASH).replace(b'Failure', b'\xff'),
                wire(CRASH).replace(b'Failure', b'\\ud800')):
        c.post(bad, 400)
    big = wire(CRASH).ljust(65537)
    c.post(big, 413, error='request_too_large')
    c.post(big, 413, error='request_too_large', method='PUT', media=None)
    c.post(big, 413, error='request_too_large', chunked=True)
    c.post(big[:-1], media='Application/JSON ; anything')
    # A duplicate key discards the deep value after parsing, isolating the parser depth.
    c.forbidden.add(NONCE)
    for depth in (6, 7):
        c.post(b'{"schema_version":' + b'[' * depth + b']' * depth + b',' + wire(CRASH)[1:],
               202 if depth == 6 else 400)
    c.post(wire(CRASH)[:-1] + b',"schema_version":1e0}', 400)
    c.post(wire(CRASH)[:-1] + b',"schema_version":1e999}', 400)
    equal(c.sql('SELECT payload_json FROM reports'), [(wire(without(CRASH, 'report_nonce')).decode(),)] * 2)


def without(obj, key):
    return {k: v for k, v in obj.items() if k != key}


def values(c, base, field, good, bad):
    for value in good:
        c.report({**base, field: value})
    for value in [*bad, None, True, [], {}]:
        c.report({**base, field: value}, False)


def integer(c, base, key, low, high):
    values(c, base, key, [low, high], [low - 1, high + 1, 1.0, '1', 2**63])


def required(c, base):
    c.report(base)
    for field in base:
        c.report(without(base, field), False)
        c.report({**base, field: None}, False)
    values(c, base, 'schema_version', [], [0, 2, 1.0, '1'])
    values(c, base, 'report_nonce', [], ['a'*31, 'a'*33, 'F'*32, 'g'*32, NONCE+'\n'])
    values(c, base, 'report_type', [], ['bad'])
    for key in ('message', 'download_url', 'ip', 'user_agent', 'install_id', '0'):
        c.report({**base, key: UNKNOWN}, False)


def java(c):
    for platform in ('desktop', 'android'):
        for base in (CRASH, STRICT, WATCH):
            required(c, dict(base, platform=platform))
    values(c, CRASH, 'platform', [], ['ios', 'Desktop'])
    values(c, WATCH, 'memory_bucket', 'lt_128m 128_512m 512m_2g gte_2g'.split(), ['low'])
    limits = dict(app_version=32, app_build=32, os_name=64, os_version=64, os_arch=32,
                  runtime_version=64, jre_version=64, java_vendor=64, jlibtorrent_version=64,
                  telluride_build=32, cpu_count=8, max_memory_mb=16, text_warmup_failure=800,
                  exception_class=200, cause_class=200, violation_class=200)
    for key, size in limits.items():
        base = STRICT if key == 'violation_class' else CRASH
        if key == 'cause_class':
            base = dict(base, cause_frames=[])
        values(c, base, key, [' ', '~'*size], ['', 1, 'x'*(size+1), 'é', '\n', '\x00', '\x7f'])
    for base in (CRASH, STRICT, WATCH):
        for key in ('i2p_version', 'libtorrent_version', 'operation', 'stalled_ms', 'panic_kind',
                    'panic_file', 'panic_line', 'process'):
            c.report({**base, key: 'x'}, False)
    integer(c, WATCH, 'missed_heartbeats', 1, 100)
    integer(c, STRICT, 'violation_count', 1, 1000)
    c.count()


def stacks(c):
    for base, key in [(CRASH, 'stack_frames'), (STRICT, 'stack_frames'),
                      (dict(CRASH, cause_class='demo.Cause'), 'cause_frames')]:
        def send(value, ok=False):
            c.report({**base, key: value}, ok)
        for value in ([], {}, [FRAME]*64, {'custom': FRAME}, {'0': FRAME}):
            send(value, True)
        for value in (None, 'trace', [FRAME]*65, [None], [{}], [dict(FRAME, file=UNKNOWN)]):
            send(value)
        for field, good, bad in [
            ('class', ['_.$0.', '$A', 'A'*1000], ['1A', 'x/y', '.A', 'x-y']),
            ('method', ['<init>', '<clinit>', '$_a1', 'a'*1000], ['<x>', 'a.b', '1a', 'a/b']),
            ('line', [-2, -1, 0, 2**63-1], [-3, 1.0, True, '1', 2**63])]:
            send([without(FRAME, field)])
            for v in good:
                send([{**FRAME, field: v}], True)
            for v in [*bad, None, '']:
                send([{**FRAME, field: v}])
    c.report(dict(CRASH, cause_frames=[]), False)
    c.report(dict(CRASH, cause_class='X'), False)
    c.report(dict(STRICT, cause_class='demo.Lock', cause_frames=[FRAME]))
    c.report(dict(STRICT, cause_class='demo.Lock'), False)
    c.report(dict(STRICT, cause_class='demo.Lock', cause_frames=[dict(FRAME, file=UNKNOWN)]), False)
    c.report(dict(WATCH, cause_class='demo.Lock', cause_frames=[FRAME]), False)
    c.count()


GC = dict(gc_count=1, gc_window_ms=10, gc_time_ms=0)
CPU = dict(edt_cpu_ms=1, process_cpu_ms=2, system_cpu_pct=50, phys_free_mb=20,
           cpu_threads=[dict(name='Pool', cpu_ms=2)])
COMMON = dict(thread_count=7, thread_peak=9, thread_stack_mb=10,
              thread_groups=[dict(name='Pool', count=3, alloc_mb=4), dict(name='Main', count=1)],
              uptime_s=5, warmup_done=False, warmup_ms=12, performance_mode='lite',
              performance_mode_auto=True, text_warmup_failure='test', heap_used_mb=8)
INDEX = dict(local_index_torrents=100_000_000, local_index_files_json_bytes=2**40)


def combinations(c):
    exclusive = [(CRASH, dict(exception_class='X', cause_class='Y', cause_frames=[],
                              oom_kind='heap', missing_class='A', **INDEX)),
                 (STRICT, dict(violation_class='X', violation_count=1, **GC, **CPU)),
                 (WATCH, dict(missed_heartbeats=1))]
    for base, _ in exclusive:
        for platform in ('desktop', 'android'):
            c.report(dict(base, platform=platform, **COMMON))
        for other, fields in exclusive:
            if base != other:
                for key, value in fields.items():
                    c.report({**base, key: value}, False)
    c.report(dict(WATCH, stack_frames=[]), False)
    c.report(OOM | COMMON)
    c.report(dict(CRASH, exception_class='java.lang.OutOfMemoryError', **INDEX))
    for field, maximum in INDEX.items():
        integer(c, OOM, field, 0, maximum)
        for base in (CRASH, dict(OOM, platform='android')):
            c.report({**base, field: 0}, False)
    c.report(dict(OOM, **INDEX))
    kinds = 'heap gc_overhead metaspace compressed_class native_thread direct_buffer array_size other'
    values(c, OOM, 'oom_kind', kinds.split(), ['free text'])
    c.report(dict(OOM, platform='android', oom_kind='heap'))
    c.report(dict(CRASH, oom_kind='heap'), False)
    for tag in ('Z:', 'a'*33+':', '1:', 'bad_tag:'):
        c.report(dict(OOM, exception_class=tag+'java.lang.OutOfMemoryError', oom_kind='heap'), False)
    values(c, MISSING, 'missing_class', ['A'*200, '_a/B.$C1'], ['A'*201, '/tmp/X', 'a..b',
           'a//b', '1x', 'a.1', 'a b', 'a-b', 'a/', ''])
    c.report(dict(CRASH, missing_class='A'), False)
    c.report(dict(CRASH, exception_class='a'*32+':dev:java.lang.ClassNotFoundException',
                  missing_class='a.b$C'))
    for fields in (dict(warmup_done=True, warmup_ms=0),
                   dict(performance_mode='full', performance_mode_auto=False), GC):
        base = STRICT if fields == GC else WATCH
        c.report(base | fields)
        for key in fields:
            c.report(base | without(fields, key), False)
    for field in ('warmup_done', 'performance_mode_auto'):
        for value in (0, 1, 'true', None):
            c.report({**WATCH, **COMMON, field: value}, False)
    values(c, WATCH | COMMON, 'performance_mode', [], ['auto', 'Lite'])
    for key, high in dict(heap_used_mb=2**20, thread_count=10**6, thread_peak=10**6,
                          thread_stack_mb=2**20, uptime_s=315360000).items():
        integer(c, WATCH, key, 0, high)
    integer(c, WATCH | COMMON, 'warmup_ms', 0, 86400000)
    integer(c, STRICT | GC, 'gc_count', 0, 10**6)
    integer(c, STRICT | GC, 'gc_window_ms', 1, 3600000)
    integer(c, STRICT | GC, 'gc_time_ms', 0, 10)
    for key, high in dict(edt_cpu_ms=3600000, process_cpu_ms=3600000*4096,
                          system_cpu_pct=100, phys_free_mb=2**40).items():
        integer(c, STRICT, key, 0, high)
    c.count()


def groups(c):
    for field, number, limit, low, high in [('thread_groups', 'count', 8, 1, 10**6),
                                             ('cpu_threads', 'cpu_ms', 5, 0, 3600000*4096)]:
        def send(groups, ok=False):
            c.report({**STRICT, field: groups}, ok)
        item = {'name': 'A_.$-z', number: low}
        for group in ([], {}, [item]*limit, {'0': item}, [dict(item, name='a'*40)],
                      [{**item, number: high}]):
            send(group, True)
        for group in (None, False, {'1': item}, [item]*(limit+1), [None], [{}],
                      [dict(item, extra=1)], [without(item, 'name')], [without(item, number)]):
            send(group)
        for name in ('', 'a'*41, 'a1', 'a b', 'a/b', '!', 1, None):
            send([dict(item, name=name)])
        for n in (low-1, high+1, '1', True, 1.0, None):
            send([{**item, number: n}])
        send([dict(reversed(list(item.items())))], field == 'thread_groups')
        for n in (0, 2**63-1, -1, 2**63, 1.0, True, '1', None):
            send([dict(item, alloc_mb=n)], field == 'thread_groups' and type(n) is int and n >= 0 and n < 2**63)
    c.count()


def cli(c):
    for base in (PANIC, STALL):
        required(c, base)
        for other in (PANIC, STALL, CRASH, STRICT, WATCH, COMMON, INDEX,
                      dict(jre_version='1', panic_message=UNKNOWN)):
            for field in other.keys() - base.keys() - {'os_version', 'uptime_s'}:
                c.report({**base, field: other[field]}, False)
    c.report(dict(STALL, os_version='1', cpu_count=4, libtorrent_version='1', i2p_version='1', uptime_s=0))
    for key in ('app_version', 'os_version', 'libtorrent_version', 'i2p_version'):
        values(c, PANIC, key, ['A_+.-9', 'a'*32], ['', 'a'*33, 1, 'a b', 'a/'])
    values(c, PANIC, 'app_build', ['0', '0'*9], ['1'*10, '1.2', 'a', 1, ''])
    values(c, PANIC, 'os_arch', ['1_', 'x'*32], ['X', 'x-1', '', 'x'*33])
    values(c, PANIC, 'os_name', 'windows macos linux other'.split(), ['Linux', 'custom'])
    values(c, PANIC, 'process', ['engine', 'command'], ['daemon'])
    integer(c, PANIC, 'cpu_count', 1, 65536)
    integer(c, PANIC, 'uptime_s', 0, 315360000)
    integer(c, STALL, 'stalled_ms', 1, 86400000)
    values(c, STALL, 'operation', ['x', 'a.9_-', 'a'*48], ['', 'a'*49, 'X', '1a', 'a b', 'a/b'])
    kinds = ('unwrap_none unwrap_err index_out_of_bounds slice char_boundary overflow divide_by_zero '
             'borrow assertion unreachable thread other')
    values(c, PANIC, 'panic_kind', kinds.split(), ['panic'])
    integer(c, PANIC, 'panic_line', 0, 10000000)
    values(c, PANIC, 'panic_file', ['a'*157+'.rs', 'd/'*12+'_a+0-1.rs', 'X.rs'],
           ['a'*158+'.rs', 'd/'*13+'x.rs', 'a..b.rs', '../x.rs', '/a.rs', r'C:\x.rs',
            '-a.rs', '.a/b.rs', 'a//b.rs', 'a.c', 'a b.rs', 1])
    fn = dict(function='abc')
    for value in ([], {}, [fn]*64, [dict(function='X'*300)],
                  [dict(function="<x::y> &*()[]{}#;='$.+-,:_0")]):
        c.report(dict(PANIC, stack_frames=value))
    for value in (None, {'1': fn}, [fn]*65, [dict(fn, line=1)], [None], [{}]):
        c.report(dict(PANIC, stack_frames=value), False)
    for value in ('X'*301, '', 'a/b', 'a?', 'a\n', 'ü', 1, None):
        c.report(dict(PANIC, stack_frames=[dict(function=value)]), False)
    c.count()


CASES = [transport, java, stacks, combinations, groups, cli]
