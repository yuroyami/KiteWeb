#!/usr/bin/env python3
"""Makes kiteweb-layout/embed/characters.txt from the files of the Unicode Character Database.

    python3 tools/generate_text_data.py <folder with LineBreak.txt, GraphemeBreakProperty.txt, ...>

Each line is `<start of the range in hex> <line class> <cluster class> <word class> <flags>`; a range goes to the start of the next one.
Flags: e = East Asian Width F, W or H, w = F or W, p = Extended_Pictographic, i = Pi, f = Pf, n = Cn, m = Mn or Mc,
u = upright in vertical text, t = turned when a font has no vertical form, d = Default_Ignorable_Code_Point,
c, l, x = Indic_Conjunct_Break Consonant, Linker, Extend.
"""
import os, re, sys
src = sys.argv[1]
N = 0x110000
def read(name, field=1, want=None, key=None):
    out = {}
    for line in open(os.path.join(src, name + '.txt'), encoding='utf-8'):
        missing = line.startswith('# @missing:')
        if missing: line = line[len('# @missing:'):]
        line = line.split('#')[0].strip()
        if not line: continue
        parts = [p.strip() for p in line.split(';')]
        if key is not None and (len(parts) <= key[0] or parts[key[0]] != key[1]): continue
        if len(parts) <= field: continue
        if want and parts[field] not in want: continue
        a, _, b = parts[0].partition('..')
        yield missing, int(a, 16), int(b or a, 16), parts[field]
def table(name, default, field=1, want=None, key=None):
    t = [default] * N
    rows = list(read(name, field, want, key))
    for m in (True, False):
        for missing, a, b, v in rows:
            if missing == m:
                for c in range(a, b + 1): t[c] = v
    return t
LONG = {'Unknown': 'XX', 'Prefix_Numeric': 'PR', 'Ideographic': 'ID', 'Neutral': 'N', 'Wide': 'W', 'Rotated': 'R', 'Upright': 'U', 'Unassigned': 'Cn', 'Other': 'XX'}
lb = [LONG.get(v, v) for v in table('LineBreak', 'XX')]
gc = [LONG.get(v, v) for v in table('DerivedGeneralCategory', 'Cn')]
ea = [LONG.get(v, v) for v in table('EastAsianWidth', 'N')]
vo = [LONG.get(v, v) for v in table('VerticalOrientation', 'R')]
gb = [LONG.get(v, v) for v in table('GraphemeBreakProperty', 'XX')]
wb = [LONG.get(v, v) for v in table('WordBreakProperty', 'XX')]
ep = [None] * N
for _, a, b, v in read('emoji-data', 1, {'Extended_Pictographic'}):
    for c in range(a, b + 1): ep[c] = 1
di = [None] * N
for _, a, b, v in read('DerivedCoreProperties', 1, {'Default_Ignorable_Code_Point'}):
    for c in range(a, b + 1): di[c] = 1
ic = [''] * N
for _, a, b, v in read('DerivedCoreProperties', 2, None, (1, 'InCB')):
    if v != 'None':
        for c in range(a, b + 1): ic[c] = {'Consonant': 'c', 'Linker': 'l', 'Extend': 'x'}[v]
SHORT = {'Prepend': 'PP', 'Control': 'CN', 'Extend': 'EX', 'SpacingMark': 'SM', 'Regional_Indicator': 'RI', 'ALetter': 'LE', 'Hebrew_Letter': 'HL', 'Katakana': 'KA', 'ExtendNumLet': 'EN', 'Numeric': 'NU', 'MidLetter': 'ML', 'MidNum': 'MN', 'MidNumLet': 'MB', 'Single_Quote': 'SQ', 'Double_Quote': 'DQ', 'Newline': 'NL', 'WSegSpace': 'WS', 'Format': 'FO'}
def word(c):
    f = ''
    if ea[c] in 'FWH' and ea[c]: f += 'e'
    if ea[c] in ('F', 'W'): f += 'w'
    if ep[c]: f += 'p'
    if gc[c] == 'Pi': f += 'i'
    if gc[c] == 'Pf': f += 'f'
    if gc[c] == 'Cn': f += 'n'
    if gc[c] in ('Mn', 'Mc'): f += 'm'
    if vo[c] in ('U', 'Tu'): f += 'u'
    if vo[c] == 'Tr': f += 't'
    if di[c]: f += 'd'
    f += ic[c]
    return f'{lb[c]} {SHORT.get(gb[c], gb[c])} {SHORT.get(wb[c], wb[c])} {f or "-"}'
out = ['# Made by tools/generate_text_data.py from the Unicode Character Database 17.0.0. Do not edit.']
last = None
for c in range(N):
    w = word(c)
    if w != last: out.append(f'{c:x} {w}'); last = w
open(os.path.join(os.path.dirname(__file__), '../kiteweb-layout/embed/characters.txt'), 'w').write('\n'.join(out) + '\n')
print(len(out), 'ranges')
