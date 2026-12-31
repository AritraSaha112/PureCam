#!/usr/bin/env python3
"""Makes app/src/main/assets/deepsky.csv from OpenNGC (https://github.com/mattiaverga/OpenNGC, CC BY-SA 4.0).

usage: make_catalogue.py <OpenNGC folder> <output>
Keeps what a phone lens could possibly record. Large nebulae have no magnitude in OpenNGC; approximate total
magnitudes from common observing lists are filled in below.
"""
import csv, sys, os
KIND = {'G': 'GALAXY', 'GPair': 'GALAXY', 'GTrpl': 'GALAXY', 'GGroup': 'GALAXY', 'GCl': 'GLOBULAR', 'OCl': 'CLUSTER', '*Ass': 'CLUSTER',
        'PN': 'PLANETARY', 'HII': 'NEBULA', 'EmN': 'NEBULA', 'Neb': 'NEBULA', 'RfN': 'NEBULA', 'SNR': 'NEBULA', 'Cl+N': 'NEBULA', 'Other': 'CLUSTER'}
# name: magnitude, size', size', light mostly deep red (which a phone's infrared filter dims a lot), name
FIX = {
 'NGC1976': (4.0, 85, 60, 0, 'Orion Nebula'), 'NGC1982': (9.0, 20, 15, 0, "De Mairan's Nebula"), 'NGC2024': (7.5, 30, 30, 1, 'Flame Nebula'),
 'IC0434': (7.3, 60, 10, 1, 'Horsehead region'), 'NGC2237': (5.5, 80, 60, 1, 'Rosette Nebula'), 'NGC2264': (4.0, 40, 20, 0, 'Christmas Tree Cluster'),
 'NGC1499': (5.5, 145, 40, 1, 'California Nebula'), 'IC1805': (6.5, 150, 150, 1, 'Heart Nebula'), 'IC1848': (6.5, 150, 75, 1, 'Soul Nebula'),
 'NGC7000': (4.0, 120, 100, 1, 'North America Nebula'), 'IC5070': (8.0, 60, 50, 1, 'Pelican Nebula'), 'NGC6960': (7.0, 70, 6, 1, 'Western Veil Nebula'),
 'NGC6992': (7.0, 60, 8, 1, 'Eastern Veil Nebula'), 'NGC6523': (5.0, 90, 40, 0, 'Lagoon Nebula'), 'NGC6514': (6.3, 28, 28, 0, 'Trifid Nebula'),
 'NGC6611': (6.0, 35, 28, 1, 'Eagle Nebula'), 'NGC6618': (6.0, 46, 37, 0, 'Omega Nebula'), 'NGC3372': (1.0, 120, 120, 0, 'Carina Nebula'),
 'IC1396': (3.5, 170, 140, 1, 'Elephant Trunk region'), 'NGC2070': (5.0, 40, 25, 0, 'Tarantula Nebula'), 'IC2118': (7.0, 180, 60, 0, 'Witch Head Nebula'),
 'NGC1435': (13.0, 30, 30, 0, 'Merope Nebula'), 'C014': (3.7, 60, 30, 0, 'Double Cluster'), 'C041': (0.5, 330, 330, 0, 'Hyades'),
 'Mel111': (1.8, 270, 270, 0, 'Coma Star Cluster'), 'NGC2168': (5.1, 28, 28, 0, ''), 'IC2602': (1.9, 50, 50, 0, 'Southern Pleiades'),
 'NGC0292': (2.7, 316, 186, 0, 'Small Magellanic Cloud'), 'NGC7293': (7.3, 25, 20, 0, 'Helix Nebula'),
 'NGC6334': (6.5, 40, 30, 1, "Cat's Paw Nebula"), 'NGC6357': (6.5, 40, 30, 1, 'Lobster Nebula'), 'IC4604': (5.0, 60, 40, 0, 'Rho Ophiuchi Nebula'),
 'NGC7635': (10.0, 15, 8, 1, 'Bubble Nebula'), 'NGC0281': (7.4, 35, 30, 1, 'Pacman Nebula'), 'NGC1952': (8.4, 6, 4, 0, 'Crab Nebula'),
}
SKIP = {'NGC1435', 'NGC0869', 'NGC0884', 'NGC2239', 'NGC2238', 'NGC2246', 'NGC2244', 'NGC1980', 'NGC1981', 'NGC6995', 'NGC6533', 'NGC6526', 'NGC6530', 'NGC6603', 'IC2944', 'IC1434'}
GOOD = {'NGC0224': 'Andromeda Galaxy', 'NGC0598': 'Triangulum Galaxy', 'NGC5139': 'Omega Centauri', 'Mel022': 'Pleiades', 'NGC2632': 'Beehive Cluster',
        'NGC0104': '47 Tucanae', 'NGC6205': 'Hercules Cluster', 'NGC6475': "Ptolemy's Cluster", 'NGC6405': 'Butterfly Cluster', 'Cl399': 'Coathanger',
        'NGC5194': 'Whirlpool Galaxy', 'NGC3031': "Bode's Galaxy", 'NGC3034': 'Cigar Galaxy', 'NGC4594': 'Sombrero Galaxy', 'NGC5457': 'Pinwheel Galaxy',
        'NGC0253': 'Sculptor Galaxy', 'NGC5128': 'Centaurus A', 'NGC6853': 'Dumbbell Nebula', 'NGC6720': 'Ring Nebula', 'NGC6705': 'Wild Duck Cluster'}
f = lambda s: float(s) if s else None
def sexa(s):
    a = s.lstrip('+-').split(':'); v = float(a[0]) + float(a[1]) / 60 + float(a[2]) / 3600
    return -v if s.startswith('-') else v
out = []
for part in ('NGC.csv', 'addendum.csv'):
    for r in csv.DictReader(open(os.path.join(sys.argv[1], 'database_files', part), encoding='utf-8'), delimiter=';'):
        n = r['Name']
        if r['Type'] not in KIND or n in SKIP or not r['RA']: continue
        fix = FIX.get(n)
        messier = 'M%d' % int(r['M']) if r['M'] else ''
        if r['Type'] == 'Other' and not (fix or messier): continue
        b, v = f(r['B-Mag']), f(r['V-Mag'])
        if n[:3] in ('ESO', 'PGC', 'UGC', 'MWS') and not fix: continue
        if KIND[r['Type']] == 'NEBULA' and r['Type'] != 'Cl+N' and not fix and not messier: continue  # the magnitude given is that of the star inside
        mag = fix[0] if fix else v if v is not None else b - 0.7 if b is not None else None
        a = fix[1] if fix else f(r['MajAx']); c = fix[2] if fix else (f(r['MinAx']) or a)
        if mag is None or a is None: continue
        if not (messier or fix or (mag <= 9.0 and a >= 3)): continue
        common = (fix and fix[4]) or GOOD.get(n) or r['Common names'].split(',')[0]
        kind = 'CLUSTER' if n in ('NGC2264',) or (r['Type'] == 'Cl+N' and not fix) else KIND[r['Type']]
        nice = n if not n[:2] in ('NG', 'IC') else ('NGC ' if n[0] == 'N' else 'IC ') + n.lstrip('NGCI').lstrip('0')
        nice = {'Mel022': 'Mel 22', 'C014': 'C 14', 'C041': 'C 41', 'Cl399': 'Cr 399', 'ESO056-115': 'LMC', 'Mel111': 'Mel 111'}.get(n, nice)
        out.append((mag, [messier or nice, nice if messier else '', common, kind, '%.4f' % (sexa(r['RA']) * 15), '%.4f' % sexa(r['Dec']),
                    r['Const'].replace('Se1', 'Ser').replace('Se2', 'Ser'), '%g' % a, '%g' % c, '%.1f' % mag, '1' if fix and fix[3] else '0']))
out.sort(key=lambda x: x[0])
with open(sys.argv[2], 'w', encoding='utf-8', newline='\n') as o:
    o.write('# From OpenNGC by Mattia Verga, CC BY-SA 4.0, https://github.com/mattiaverga/OpenNGC - selected and adapted for PureCam\n')
    o.write('# id;other;name;kind;ra;dec;constellation;major;minor;magnitude;red\n')
    for _, r in out: o.write(';'.join(r) + '\n')
print(len(out), 'objects')
