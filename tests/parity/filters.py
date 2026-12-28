# Created by Angel Leon (@gubatron)
# Copyright (c) 2026 FrostWire LLC. SPDX-License-Identifier: MIT

from reports import CRASH, STRICT, frames

CURSOR = 'sun.awt.GlobalCursorManager._updateCursor sun.awt.GlobalCursorManager$NativeUpdater.run'
COMPONENT = 'java.awt.Component.dispatchEventImpl java.awt.Container.dispatchEventImpl'
DISPATCH = 'java.awt.Component.dispatchEvent'
WINDOW = 'java.awt.Window.dispatchEventImpl ' + DISPATCH
MOUSE = ('java.awt.LightweightDispatcher.processMouseEvent java.awt.LightweightDispatcher.dispatchEvent '
         'java.awt.Container.dispatchEventImpl ' + WINDOW)
INPUT = 'sun.awt.im.InputContext.dispatchEvent sun.awt.im.InputMethodContext.dispatchEvent'
FOCUS = f'{INPUT} {COMPONENT} {DISPATCH} java.awt.KeyboardFocusManager.redispatchEvent'
KEYBOARD = ('java.awt.DefaultKeyboardFocusManager.typeAheadAssertions '
            'java.awt.DefaultKeyboardFocusManager.dispatchEvent')

EXACT = [
    'sun.awt.windows.WGlobalCursorManager.findHeavyweightUnderCursor ' + CURSOR,
    'sun.awt.windows.WGlobalCursorManager.setCursor ' + CURSOR,
    'sun.awt.windows.WComponentPeer.beginValidate java.awt.Container.validate ' + WINDOW,
    'sun.awt.windows.WToolkit.showTouchKeyboard sun.awt.windows.WToolkit.showOrHideTouchKeyboard '
    f'{COMPONENT} {DISPATCH} java.awt.LightweightDispatcher.retargetMouseEvent {MOUSE}',
    'sun.awt.windows.WInputMethod.openCandidateWindow sun.awt.windows.WInputMethod$1.run',
]
TAILS = [
    'sun.awt.windows.WInputMethod.getNativeLocale sun.awt.windows.WInputMethod.getLocale '
    'sun.awt.windows.WInputMethod.deactivate sun.awt.im.InputContext.deactivateInputMethod '
    f'sun.awt.im.InputContext.focusLost {FOCUS} {KEYBOARD} {COMPONENT} {DISPATCH}',
    'sun.awt.windows.WInputMethod.handleNativeIMEEvent sun.awt.windows.WInputMethod.dispatchEvent '
    f'{FOCUS} java.awt.DefaultKeyboardFocusManager.dispatchKeyEvent '
    f'java.awt.DefaultKeyboardFocusManager.preDispatchKeyEvent {KEYBOARD} {COMPONENT} {WINDOW}',
    'sun.lwawt.macosx.CInputMethodDescriptor.nativeGetAvailableLocales '
    'sun.lwawt.macosx.CInputMethodDescriptor.getAvailableLocalesInternal '
    'sun.lwawt.macosx.CInputMethod.setLocale sun.lwawt.macosx.CInputMethod.setLocale '
    'sun.awt.im.InputContext.getInputMethodInstance sun.awt.im.InputContext.getInputMethod '
    f'{INPUT} {COMPONENT} {DISPATCH} java.awt.LightweightDispatcher.retargetMouseEvent '
    'java.awt.LightweightDispatcher.retargetMouseEnterExit java.awt.LightweightDispatcher.trackMouseEnterExit '
    + MOUSE,
]


def dropped(c):
    c.report(dict(STRICT, stack_frames=frames('javax.swing.Panel.paint')))
    c.report(STRICT)
    for segment in EXACT + TAILS:
        for prefix, suffix, drop in [
            ('', '', True), ('', ' java.awt.EventQueue.run com.frostwire.Toy.run', True),
            ('java.A.a javax.B.b sun.C.c jdk.D.d ', '', segment in TAILS),
            ('com.frostwire.Toy.run ', '', False), ('', ' javax.swing.Panel.layout', False)]:
            c.report(dict(STRICT, stack_frames=frames(prefix + segment + suffix)), dropped=drop)
            c.count()
        stack = frames(segment)
        c.report(dict(STRICT, stack_frames=stack[:-1]))
        c.report(dict(STRICT, stack_frames=stack[1:]))
        c.report(dict(STRICT, stack_frames=stack+frames('com.frostwire.Toy.run')))
        c.report(dict(STRICT, platform='android', stack_frames=stack))
        c.report(dict(CRASH, stack_frames=stack))
    c.count()


CASES = [dropped]
