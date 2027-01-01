# Created by Angel Leon (@gubatron)
# Copyright (c) 2026 FrostWire LLC. SPDX-License-Identifier: MIT

from client import contains, equal
from reports import COMMON, CPU, CRASH, FRAME, GC, OOM, PANIC, STALL, STRICT, WATCH
from titles import panic


def copies(c):
    native = {'class': 'java.lang.Object', 'method': 'wait', 'line': -2}
    stack = [native, FRAME, dict(FRAME, line=-1)]
    trace = ('\tat java.lang.Object.wait(Native Method)\n\tat demo.Box.run(Box.java:4)\n'
             '\tat demo.Box.run(Unknown Source)')
    fp = c.report(dict(CRASH, stack_frames=stack, cause_class='demo.Cause', cause_frames=[native]))
    first = c.stamp
    c.at(1)
    c.report(dict(CRASH, stack_frames=stack, app_build='9'))
    facts = (f'Failure in Object.wait\nEvent: demo.Failure\n#{fp[:12]} (Open)\n\n'
             f'Occurrences: 2\nBuild 9: 1\nBuild 11: 1\nFirst seen: {first}\nLast seen: {c.stamp}\n')
    equal(c.tool('get_issue', fingerprint=fp, report=2), facts)
    equal(c.tool('get_issue', fingerprint=fp[:12], report=1),
          facts+f'\nReport 2 of 2\n1.2 (11)\ndesktop / crash / {first}\nOS version: 6\n\n'
          f'Stack trace:\ndemo.Failure\n{trace}\nCaused by: demo.Cause\n\tat java.lang.Object.wait(Native Method)\n')
    equal(c.sql('SELECT viewed_count FROM issues'), [(0,)])

    def copy(report):
        return c.tool('get_issue', fingerprint=c.report(report))
    contains(copy(dict(STRICT, stack_frames=stack, cause_class='demo.Lock', cause_frames=[FRAME])),
             f'{trace}\nWaiting for a lock: demo.Lock, held at\n\tat demo.Box.run(Box.java:4)')
    rich = dict(STRICT, **CPU, **GC, **COMMON, stack_frames=stack, os_name='Linux', os_arch='arm',
                jre_version='21', java_vendor='Toy', jlibtorrent_version='5', telluride_build='7',
                cpu_count='4', max_memory_mb='8')
    contains(copy(rich), """OS: Linux
OS version: 6
Architecture: arm
JRE: 21
Java vendor: Toy
jlibtorrent: 5
Telluride: 7
CPUs: 4
Max memory (MB): 8
Uptime (s): 5
Warm-up finished: no
Warm-up time (ms): 12
Performance mode: lite
Performance mode chosen automatically: yes
Heap used (MB): 8
Text warm-up failure: test
GC window (ms): 10
GCs in window: 1
GC time in window (ms): 0
EDT CPU in window (ms): 1
Process CPU in window (ms): 2
System CPU load (%): 50
Free physical memory (MB): 20
Busiest threads in window: Pool 2 ms
Threads: 7
Peak threads: 9
Thread stacks reserved (MB): 10
Largest thread groups: Pool x3 (4 MB allocated), Main x1

Stack trace:
StrictMode violation: java.awt.event.InvocationEvent#42
Occurrences: 1
"""+trace+'\n')
    contains(copy(dict(rich, warmup_done=True)), 'Warm-up finished: yes')
    contains(copy(STRICT), 'EDT stack not captured by this client.')
    contains(copy(WATCH), 'Stack trace:\nWatchdog report\nMissed heartbeats: 2\n')
    contains(copy(dict(OOM, oom_kind='heap', local_index_torrents=0, local_index_files_json_bytes=0)),
             'Out of memory in: heap\nLocal index torrents: 0\nLocal index file lists (bytes): 0\n')
    contains(copy(PANIC), 'panic (slice) at src/toy.rs:7\n\tno function names on this system')
    contains(copy(panic('frostwire::x::run::{{closure}}', libtorrent_version='1', i2p_version='2')),
             'Process: engine\nlibtorrent: 1\nfrostwire-i2p: 2',
             'panic (slice) at src/toy.rs:7\n\tat frostwire::reports::log\n\tat frostwire::x::run::{{closure}}')
    contains(copy(STALL), 'Stuck: toy.tick\nFor: 20 ms when reported\nThread stacks are not captured by fw.')


CASES = [copies]
