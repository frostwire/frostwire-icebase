# Created by Angel Leon (@gubatron)
# Copyright (c) 2026 FrostWire LLC. SPDX-License-Identifier: MIT

import secrets
from client import digest, equal
from reports import CRASH, EVENT, MISSING, PANIC, STALL, STRICT, WATCH, frames

# Input frames, event and expected title. Frame lines start at zero.
APP = 'com.frostwire.Toy.run'
EDT = [
    ('', EVENT, 'EDT stall'),
    ('java.awt.EventDispatchThread.run ' + APP, EVENT, 'EDT stall'),
    ('com.frostwire.util.StrictEdtMode.sample ' + APP, EVENT, 'EDT stall'),
    ('java.awt.event.InvocationEvent.invoke ' + APP, 'stack-missed:'+EVENT,
     'stack-missed: EDT stall, stack not captured'),
    ('com.limegroup.X.access$5 org.limewire.Toy.lambda$refresh$2', 'dev:stack-missed:'+EVENT,
     'dev: stack-missed: EDT stall near Toy.refresh'),
    ('com.frostwire.Outer$Inner$2$$Lambda$4.lambda$new$1', EVENT, 'EDT stall in Inner.new'),
    ('com.frostwire.Toy.<init>', EVENT, 'EDT stall in Toy.new'),
    ('com.frostwire.Toy.<clinit>', EVENT, 'EDT stall in Toy.static'),
    ('demo.Brush.draw javax.swing.Panel.paint java.awt.EventQueue.run '+APP, EVENT,
     'EDT stall in Panel.paint (Brush.draw)'),
    ('java.util.concurrent.FutureTask.get sun.awt.shell.Box.call javax.swing.A$B.icon',
     EVENT, 'EDT stall in B.icon (ShellFolder)'),
    ('sun.awt.SunToolkit.awtLock javax.swing.A.paint java.awt.EventQueue.run '+APP,
     'render-queue:'+EVENT, 'render-queue: EDT stall in A.paint (awtLock)'),
    ('java.io.WinNTFileSystem.list '+APP, 'jdk-shellfolder:java.awt.event.MouseEvent#5',
     'jdk-shellfolder: MouseEvent#5 stall in Toy.run (file system)'),
    (APP, 'early-sample:'+EVENT, 'early-sample: EDT stall in Toy.run'),
    (APP, 'early-sample:render-queue:'+EVENT, 'early-sample: render-queue: EDT stall in Toy.run'),
    (APP, 'process-stall:early-sample:'+EVENT,
     'process-stall: the whole process stalled (late watchdog), EDT stacks are incidental'),
    (APP, 'starved:early-sample:'+EVENT,
     'starved: the computer kept the UI thread from running, EDT stacks are incidental'),
    (APP, 'idle-stall:'+EVENT,
     'idle-stall: the UI thread was paused on an idle computer, EDT stacks are incidental'),
]
PER_BUILD = 'process-stall:', 'starved:', 'idle-stall:'
WAITS = {
    'CountDownLatch.await': 'java.util.concurrent.CountDownLatch.await',
    'Future.get': 'java.util.concurrent.FutureTask.get',
    'CompletableFuture.get': 'java.util.concurrent.CompletableFuture.join',
    'Object.wait': 'java.lang.Object.wait0',
    'Thread.sleep': 'java.lang.Thread.sleep',
    'Thread.join': 'java.lang.Thread.join',
    'DNS lookup': 'java.net.InetAddress.resolve java.net.InetX.lookup',
    'socket connect': 'sun.nio.ch.NioSocketImpl.connect java.net.Socket.connect',
    'socket write': 'sun.nio.ch.NioSocketImpl.write java.net.Socket$SocketOutputStream.write',
    'socket read': ('sun.nio.ch.NioSocketImpl.read java.net.Socket$SocketInputStream.read '
                    'sun.nio.ch.SocketDispatcher.read sun.nio.ch.Net.poll'),
    'file write': 'sun.nio.ch.UnixFileDispatcherImpl.write sun.nio.ch.FileDispatcherImpl.write java.io.FileOutputStream.write',
    'file read': ('sun.nio.ch.UnixFileDispatcherImpl.read sun.nio.ch.FileDispatcherImpl.read '
                  'java.io.FileInputStream.read java.io.RandomAccessFile.read'),
    'file system': 'java.io.UnixFileSystem.stat sun.nio.fs.Box.open',
    'process': 'java.lang.ProcessImpl.waitFor java.lang.ProcessBuilder.start',
    'lock': 'java.util.concurrent.locks.ReentrantLock.lock java.util.concurrent.locks.ReentrantReadWriteLock.read',
}


def panic(function, **changes):
    stack = [dict(function='frostwire::reports::log'), dict(function=function)]
    return dict(PANIC, stack_frames=stack, **changes)


def vectors():
    # Exact SHA-256 inputs keep the table readable and avoid storing opaque IDs.
    yield WATCH, 'watchdog|desktop|', 'Watchdog report'
    yield CRASH, 'crash|desktop|demo.Failure', 'Failure'
    yield dict(CRASH, exception_class='<>'), 'crash|desktop|<>', 'Untitled report'
    yield dict(CRASH, exception_class='a'*101), 'crash|desktop|'+'a'*101, 'a'*97+'...'
    yield dict(MISSING, missing_class='toy/Part'), 'crash|desktop|java.lang.NoClassDefFoundError', 'NoClassDefFoundError (toy.Part)'
    yield dict(CRASH, exception_class='dev:demo.Error: closed',
               stack_frames=frames('com.frostwire.util.StrictEdtMode.test '+APP)), (
        'crash|desktop|dev:demo.Error: closed|com.frostwire.util.StrictEdtMode::test:0|com.frostwire.Toy::run:1'
    ), 'dev: Error: closed in Toy.run'
    yield dict(CRASH, stack_frames=frames('java.util.Arrays.copyOf')), (
        'crash|desktop|demo.Failure|java.util.Arrays::copyOf:0'), 'Failure in Arrays.copyOf'
    yield dict(STRICT, platform='android', violation_class='demo.Read', stack_frames=frames(APP)), (
        'strictmode|android|demo.Read|com.frostwire.Toy::run:0'), 'Read in Toy.run'
    yield STALL, 'stall|cli|engine|toy.tick', 'stall in toy.tick (engine)'
    yield dict(STALL, process='command'), 'stall|cli|command|toy.tick', 'stall in toy.tick (command)'
    yield dict(CRASH, stack_frames=frames('demo.Helper.work '+APP)), (
        'crash|desktop|demo.Failure|demo.Helper::work:0|com.frostwire.Toy::run:1'), 'Failure in Toy.run'
    yield dict(STRICT, stack_frames=[{'class': 'demo.Box', 'method': 'run', 'line': -2}]), (
        'strictmode|desktop|java.awt.event.InvocationEvent#42|demo.Box::run:-2'), 'EDT stall in Box.run'
    yield PANIC, 'crash|cli|slice|src/toy.rs:7', 'slice (toy.rs:7)'
    yield panic('frostwire::A::run::{closure#0}', panic_line=8), (
        'crash|cli|slice|src/toy.rs:8'), 'slice in A::run (toy.rs:8)'
    library = 'toy-1/src/a.rs'
    for name in ('run', 'go'):
        fn = 'frostwire::A::'+name+'::{{closure}}'
        yield panic(fn, panic_file=library), f'crash|cli|slice|{library}:7|{fn}', f'slice in A::{name} (toy-1 a.rs:7)'
    yield dict(PANIC, panic_file=library), f'crash|cli|slice|{library}:7|', 'slice (toy-1 a.rs:7)'
    waits = [(f'{name} {APP}', EVENT, f'EDT stall in Toy.run ({label})')
             for label, names in WAITS.items() for name in names.split()]
    for stack, event, title in EDT + waits:
        report = dict(STRICT, violation_class=event, stack_frames=frames(stack))
        key = 'strictmode|desktop|' + event
        for i, name in enumerate(stack.split()):
            cls, method = name.rsplit('.', 1)
            key += f'|{cls}::{method}:{i}'
        for tag in PER_BUILD:
            if event.startswith(tag):
                key = f'strictmode|desktop|{tag}|11'
        yield report, key, title


def titles(c):
    expected = {}
    for report, key, title in vectors():
        fingerprint = digest(key)
        equal(c.report(report), fingerprint, key)
        raw = report.get('exception_class', report.get('violation_class', title))
        if raw == '<>' or len(raw) > 100:
            raw = title
        expected[fingerprint[:12]] = (title, raw)
    actual = {}
    for status in ('open', 'ignored'):
        for item in c.tool('list_issues', status=status, limit=200)['issues']:
            key = item['id']
            actual[key] = item['title'], item['raw_title']
            equal(actual[key], expected[key], key)
    equal(actual, expected)


def grouping(c):
    for a, b in [(PANIC, panic('frostwire::x', os_name='windows', process='command')),
                 (STALL, dict(STALL, stalled_ms=1)),
                 (WATCH, dict(WATCH, missed_heartbeats=10)),
                 (STRICT, dict(STRICT, report_nonce=secrets.token_hex(16), violation_count=8)),
                 (dict(STRICT, violation_class='process-stall:render-queue:X'),
                  dict(STRICT, violation_class='process-stall:Y', stack_frames=frames(APP))),
                 (dict(MISSING, missing_class='X'), dict(MISSING, missing_class='Y'))]:
        fp = c.report(a)
        equal(c.report(b), fp)
        equal(c.sql('SELECT status,occurrence_count FROM issues WHERE fingerprint=?', (fp,)), [('open', 2)])
    equal(c.tool('get_issue', fingerprint=fp).splitlines()[0], 'NoClassDefFoundError (X)')
    for event in ('render-queue:X', 'early-sample:render-queue:X'):
        base = dict(STRICT, violation_class=event)
        fp = c.report(base)
        equal(c.report(dict(base, app_build='20')), fp)
        equal(c.sql('SELECT status FROM issues WHERE fingerprint=?', (fp,)), [('ignored',)])
    for tag in PER_BUILD:
        for build in ('11', '12'):
            equal(c.report(dict(STRICT, violation_class=tag+'Z', app_build=build)),
                  digest(f'strictmode|desktop|{tag}|{build}'))


CASES = [titles, grouping]
