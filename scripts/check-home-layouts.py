#!/usr/bin/env python3
"""Static regression checks for all Android TV home-style layouts.

Run: python3 scripts/check-home-layouts.py
Does not need an Android SDK; still build and verify on a TV for final QA.
"""
from pathlib import Path
import sys
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1] / 'app/src/main/res'
ANDROID = '{http://schemas.android.com/apk/res/android}'
STYLES = ('minimal', 'youtube', 'netflix', 'sharp', 'broadcast', 'horizon', 'multiview', 'studio', 'matrix')
IDS = ('live', 'guide', 'recordings', 'watch', 'settings', 'sync', 'server_list',
       'm_clock', 'm_date', 'm_now', 'm_progress', 'guide_sub',
       'recordings_sub', 'watch_sub', 'settings_sub')
ACTIONS = ('live', 'guide', 'recordings', 'watch', 'settings', 'sync')
ICONS = ('ic_logo', 'ic_play_solid', 'ic_guide', 'ic_recordings', 'ic_tv', 'ic_settings', 'ic_sync')


def expand(path):
    node = ET.parse(path).getroot()
    def walk(parent):
        for child in list(parent):
            if child.tag == 'include':
                target = child.attrib['layout'].removeprefix('@layout/')
                replacement = ET.parse(ROOT / 'layout' / (target + '.xml')).getroot()
                walk(replacement)
                at = list(parent).index(child)
                parent.remove(child)
                parent.insert(at, replacement)
            else:
                walk(child)
    walk(node)
    return node


def check(style, strings):
    path = ROOT / 'layout' / f'activity_main_{style}.xml'
    direct = ET.parse(path).getroot()
    for fragment in ('home_header', 'home_servers', 'home_keys'):
        occurrences = sum(x.tag == 'include' and x.get('layout') == '@layout/'+fragment for x in direct.iter())
        assert occurrences == 1, f'{style}: shared {fragment} must be included once'
    root = expand(path)
    elements = list(root.iter())
    mapping = {}
    duplicates = []
    for el in elements:
        ident = (el.get(ANDROID + 'id') or '').replace('@+id/', '').replace('@id/', '')
        if ident:
            if ident in mapping:duplicates.append(ident)
            mapping[ident] = el
    assert not duplicates, f'{style}: duplicate IDs: {duplicates}'
    assert set(IDS).issubset(mapping), f'{style}: missing {set(IDS)-set(mapping)}'
    for ident in ACTIONS:
        item = mapping[ident]
        assert item.get(ANDROID+'clickable') == 'true', f'{style}: {ident} is not clickable'
        assert item.get(ANDROID+'focusable') == 'true', f'{style}: {ident} is not DPAD-focusable'
    for control in ('guide', 'recordings', 'watch', 'settings'):
        subtitle = mapping[control+'_sub']
        assert subtitle in list(mapping[control].iter()), f'{style}: {control} description is outside its tile'
        assert subtitle.get(ANDROID+'visibility') != 'gone', f'{style}: hidden {control} description'
    assert mapping['m_progress'].get(ANDROID+'layout_width') == 'match_parent', f'{style}: fixed progress width'
    assert mapping['m_now'].get(ANDROID+'maxLines') == '2', f'{style}: now text cannot wrap'
    assert mapping['live'].get(ANDROID+'background','').startswith('@drawable/'), f'{style}: no focused hero background'
    for ident in ('guide', 'recordings', 'watch', 'settings'):
        assert mapping[ident].get(ANDROID+'background','').startswith('@drawable/'), f'{style}: {ident} lacks focus indication'
    assert len([e for e in elements if e.tag == 'ScrollView' and mapping['server_list'] in e.iter()]) == 1, f'{style}: servers not in scroll area'
    for drawable in ICONS:
        assert sum(el.get(ANDROID+'src') == '@drawable/'+drawable for el in elements) == 1, f'{style}: {drawable} missing or duplicated'
    for el in elements:
        for attr,value in el.attrib.items():
            if value.startswith('@string/'):
                key = value[len('@string/'):]
                assert key in strings[0], f'{style}: undefined string {key}'
                if key.startswith('home_'):
                    assert key in strings[1], f'{style}: missing Polish translation {key}'
            if value.startswith('@drawable/'):
                name = value[len('@drawable/'):]
                assert (ROOT/'drawable'/(name+'.xml')).exists() or any((ROOT/'drawable'/f'{name}.{ext}').exists() for ext in ('png','webp')), f'{style}: missing drawable {name}'
            if attr == ANDROID+'text':
                assert value.startswith('@string/') or value in ('OK','0–9'), f'{style}: hard-coded text {value!r}'
    # Genuine server data is rendered dynamically, never invented in XML.
    assert len([e for e in elements if e.get(ANDROID+'id') == '@+id/server_list']) == 1
    if style == 'multiview':
        assert 'preview_grid' in mapping, 'multi-view has no preview slots'
        assert 'm_multiview_row' in mapping, 'cannot resize preview row on compact TVs'
        card = ET.parse(ROOT/'layout'/'home_preview_card.xml').getroot()
        assert any(e.tag == 'androidx.media3.ui.PlayerView' for e in card.iter()), 'missing video PlayerView'
        assert any((e.get('{http://schemas.android.com/apk/res-auto}surface_type') == 'texture_view') for e in card.iter()), 'preview should use a separate composition surface'
        assert any((e.get('{http://schemas.android.com/apk/res-auto}use_controller') == 'false') for e in card.iter()), 'preview has player controls'
        # No stacked action can grow to 2+ subtitle lines inside a 216dp strip.
        preview = mapping['preview_grid']
        parent = next(e for e in elements if preview in list(e))
        assert parent.get(ANDROID+'layout_height') == '216dp', 'preview/action rail has an unexpected height'
        rail = next(e for e in parent if e is not preview)
        assert int(rail.get(ANDROID+'layout_weight', '0')) >= 7, 'shortcuts have too little width'
        for button in ('guide', 'recordings', 'watch', 'settings'):
            tile = mapping[button]
            sub = mapping[button+'_sub']
            assert int(tile.get(ANDROID+'paddingTop', '99dp').removesuffix('dp')) <= 4, f'{button}: top padding clips labels'
            assert int(tile.get(ANDROID+'paddingBottom', '99dp').removesuffix('dp')) <= 4, f'{button}: bottom padding clips labels'
            assert sub.get(ANDROID+'maxLines') == '1', f'{button}: subtitle wraps into neighbouring tile'
            assert sub.get(ANDROID+'ellipsize') == 'end', f'{button}: no graceful text truncation'
            assert sub.get(ANDROID+'includeFontPadding') == 'false', f'{button}: too much text inset'
    return len(elements)


def main():
    strings=[]
    for lang in ('values', 'values-pl'):
        root = ET.parse(ROOT/lang/'strings.xml').getroot()
        strings.append({e.attrib['name'] for e in root if e.tag == 'string'})
    for style in STYLES:
        count = check(style, strings)
        print(f'OK {style:10s} {count:3d} views, dynamic IDs, focus, icons, i18n')
    picker = (ROOT.parent / 'java/io/simplytv/ui/SettingsActivity.kt').read_text(encoding='utf-8')
    assert 'private fun showHomeStylePicker()' in picker
    dialog = picker.split('private fun showHomeStylePicker()', 1)[1].split('private fun dp(', 1)[0]
    assert 'addView(list, LinearLayout.LayoutParams(' in dialog
    assert '            0,' in dialog and '                1f,' in dialog, 'style list should use weighted scrolling space'
    assert 'addView(footer,' in dialog, 'Cancel should be outside the scrollable list'
    assert 'setText(R.string.cancel)' in dialog and 'cancel.nextFocusUpId = list.id' in dialog
    assert 'display.heightPixels * 0.82f' in dialog, 'picker is not bounded to screen height'
    home = (ROOT.parent / 'java/io/simplytv/ui/MainActivity.kt').read_text(encoding='utf-8')
    assert 'fitMultiviewOnSmallScreens()' in home
    assert 'R.id.m_multiview_row' in home and 'screenHeightDp < 570f' in home
    assert 'R.id.guide_sub, R.id.recordings_sub, R.id.watch_sub, R.id.settings_sub' in home
    print('OK compact Multi-view: previews scale to short screens, subtitles yield at low height')
    print('OK style chooser: constrained scrollable list, pinned Cancel footer, DPAD focus')
    print(f'{len(STYLES)} additional home styles passed layout consistency checks.')


if __name__ == '__main__':
    try:main()
    except (AssertionError, ET.ParseError) as ex:
        print('FAIL:', ex, file=sys.stderr)
        sys.exit(1)
