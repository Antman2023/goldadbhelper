#!/usr/bin/env python3
"""Compile unchanged MainActivity lifecycle fragments with deterministic in-memory UI doubles.
This is source-fragment regression coverage, not Android Activity/runtime verification.
"""
from pathlib import Path
import sys
from xml.etree import ElementTree
root = Path(__file__).resolve().parents[3]
android_source = root / 'app/src/main'
android_ui = android_source / 'java/io/github/devicebridge/android'
main_activity = (android_ui / 'MainActivity.java').read_text()

def block(source, marker):
    start = source.index(marker)
    opened = source.index('{', start)
    depth, state, escaped = 0, 'code', False
    i = opened
    while i < len(source):
        c = source[i]
        next_c = source[i + 1] if i + 1 < len(source) else ''
        if state in ('string', 'char'):
            if escaped: escaped = False
            elif c == '\\': escaped = True
            elif c == ('"' if state == 'string' else "'"): state = 'code'
        elif state == 'line':
            if c == '\n': state = 'code'
        elif state == 'comment':
            if c == '*' and next_c == '/': state = 'code'; i += 1
        elif c == '/' and next_c == '/': state = 'line'; i += 1
        elif c == '/' and next_c == '*': state = 'comment'; i += 1
        elif c == '"': state = 'string'
        elif c == "'": state = 'char'
        elif c == '{': depth += 1
        elif c == '}':
            depth -= 1
            if depth == 0: return source[start:i + 1]
        i += 1
    raise ValueError('Unclosed source block: ' + marker)

assert 'if(page>=0)cancelScopedWork();' in block(main_activity, 'private void disposeModules()')
assert 'cancelScopedWork();' in block(main_activity, '@Override protected void onDestroy()')
markers = ['private static final class ModulePage', 'private void invalidateFileModule()',
           'private interface ScopedJob<T>', 'private void cancelScopedWork()',
           'private void finishScopedWork(', 'private <T> void workScoped(',
           'private static final class Reconnect', 'private static String connectionFailure(', 'private void connected(',
           'private static boolean connectionLost(', 'private void onSessionLost(',
           'private void offerReconnect(', 'private void resolveReconnect(',
           '@Override boolean hasPendingAppearanceChange()', '@Override boolean canRecreateForAppearance()',
           '@Override protected void onResume()', '@Override protected void onPause()']
template = (root / 'tests/navigation/lifecycle/Nav02LifecycleTests.java.template').read_text()
assert template.count('/* PRODUCTION_FRAGMENTS */') == 1
out = Path(sys.argv[1]); out.mkdir(parents=True, exist_ok=True)
(out / 'Nav02LifecycleTests.java').write_text(template.replace('/* PRODUCTION_FRAGMENTS */', '\n'.join(block(main_activity, m) for m in markers)))
print('Extracted unchanged MainActivity lifecycle blocks; dispose/destroy call-site contracts verified.')

screen = (android_ui / 'ScreenActivity.java').read_text()
settings = (android_ui / 'RemoteSettingsView.java').read_text()
android = '{http://schemas.android.com/apk/res/android}'
manifest = ElementTree.parse(android_source / 'AndroidManifest.xml')
activity = next(node for node in manifest.findall('./application/activity')
                if node.get(android + 'name') == 'io.github.devicebridge.android.ScreenActivity')
assert 'uiMode' in activity.attrib[android + 'configChanges'].split('|'), 'Remote activity must handle theme changes'
screen_markers = ['private static final class FloatingPosition',
                  '@Override public void onConfigurationChanged(', '@Override boolean canRecreateForAppearance()',
                  'private void updateChromeAppearance()', 'private void updateStatusColor()',
                  '@Override public void onStatus(', 'private void setStatusText(', 'private void frameDisplayed(',
                  'private void showFrameStatus()', '@Override public void onSurfaceTextureUpdated(',
                  'private boolean canControl()', 'private boolean screenshotBusy()', 'private void updateControlAvailability()']
template = (root / 'tests/navigation/lifecycle/ScreenAppearanceTests.java.template').read_text()
template = template.replace('/* SCREEN_FRAGMENTS */', '\n'.join(block(screen, marker) for marker in screen_markers))
template = template.replace('/* SETTINGS_FRAGMENT */', block(settings, 'void applyAppearance()'))
(out / 'ScreenAppearanceTests.java').write_text(template)
