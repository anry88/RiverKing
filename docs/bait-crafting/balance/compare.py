"""RIV-30. Offline bycatch scenarios for the RIV-29 seed. Never edits the matrix."""
import argparse
import csv
import json
import random
import sys
from collections import defaultdict
from math import fsum, sqrt
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / 'matrix'))
from build import RARITY, UPPER, check, compile_matrix

# Fade extra attraction as the original bite rate approaches 30%.
FADE = 0.30
AFFINITY = {'common': 0.42, 'uncommon': 0.30, 'rare': 0.20}
MODES = ('baseline', 'light', 'selective')


def read_rules(matrix):
    rules = defaultdict(set)
    with (HERE / 'bycatch.csv').open(encoding='utf-8', newline='') as fp:
        for row in csv.DictReader(fp):
            code, key = row['bait'], row['fish_id']
            f = matrix['fish'][key]
            check(f['seed'] == row['seed'], row)
            check(matrix['baits'][code]['tier'] == 'crafted', row)
            check(f['rarity'] in AFFINITY, row)
            check(key not in rules[code], row)
            check(code not in (f['preferred'] | f['alternatives'] | f['incidental']), row)
            rules[code].add(key)
    return rules


def cast(matrix, pool, code, rules, wait):
    """Return the original species probabilities and two disjoint additions."""
    fish = matrix['fish']
    bait = matrix['baits'][code]
    weights = {}
    for key, weight in pool['weights'].items():
        rarity = fish[key]['rarity']
        if rarity in bait['allowed']:
            a, b = RARITY[rarity]
            weights[key] = weight * (a + b * (wait - 5) / 25)
    total = fsum(weights.values())
    base = {}
    for key, weight in weights.items():
        f = fish[key]
        preferences = f['preferred'] | f['alternatives'] | f['incidental']
        if code in preferences:
            base[key] = weight / total * preferences[code]
    # Only existing trophy opportunities are in scope. Never activate a dead pool.
    if code not in rules or not any(fish[k]['rarity'] in UPPER for k in base):
        return base, {}, {}
    extra = {k: w / total for k, w in weights.items() if k in rules[code]}
    check(not (base.keys() & extra.keys()), 'Double-counted fish')
    light = {k: p * 0.20 for k, p in extra.items()}
    weighted = {k: p * AFFINITY[fish[k]['rarity']] for k, p in extra.items()}
    scale = max(0, 1 - fsum(base.values()) / FADE)
    selective = {k: p * scale for k, p in weighted.items() if scale > 0}
    return base, light, selective


def evaluate(matrix, pool, code, rules):
    fish = matrix['fish']
    probabilities = {mode: defaultdict(float) for mode in MODES}
    seconds = dict.fromkeys(MODES, 0.)
    for wait in range(5, 31):
        base, light, selective = cast(matrix, pool, code, rules, wait)
        for mode, extra in zip(MODES, ({}, light, selective)):
            outcomes = base | extra
            p = fsum(outcomes.values())
            check(0 <= p <= 1, (pool['ru'], code, wait))
            check(all(fish[k]['rarity'] not in UPPER for k in extra), 'Trophy bycatch')
            seconds[mode] += (wait * p + 30 * (1 - p)) / 26
            for key, chance in outcomes.items():
                probabilities[mode][key] += chance / 26
    result = dict(bait=code, location=pool['ru'], event=pool['unlockKg'] is None)
    for mode, values in probabilities.items():
        p = fsum(values.values())
        upper = fsum(v for k, v in values.items() if fish[k]['rarity'] in UPPER)
        # Inputs to later economy runs. These are bites, not landed keepnet units.
        groups = defaultdict(float)
        for key, value in values.items():
            groups[fish[key]['keepnet']] += value
        result[mode] = dict(bite=p, empty10=(1 - p)**10, upper10=1 - (1 - upper)**10,
                            wait10=10 * seconds[mode], fish=dict(values), groups=dict(groups))
    check(abs(result['baseline']['bite'] - pool['biteBaseline'][code]) < 1e-8, 'RIV-29 drift')
    result['primary'] = any(fish[k]['rarity'] in UPPER and
                            max(fish[k]['preferred'], key=fish[k]['preferred'].get) == code
                            for k in pool['weights'])
    return result


def monte_carlo(rows, series=10000, seed=30):
    """Paired draws: a single random number decides an old bite, extra bite or miss."""
    rng = random.Random(seed)
    worst = 0
    for row in rows:
        if row['baseline']['bite'] == row['selective']['bite']:
            continue
        old, new = (row[m]['bite'] for m in ('baseline', 'selective'))
        draws = [min(rng.random() for _ in range(10)) for _ in range(series)]
        for p in (old, new):
            expected = (1 - p)**10
            measured = sum(x >= p for x in draws) / series
            error = abs(measured - expected)
            check(error < 6 * sqrt(expected * (1 - expected) / series) + 2 / series,
                  ('MC drift', row['location'], row['bait']))
            worst = max(worst, error)
    return worst


def run():
    matrix = compile_matrix()
    rules = read_rules(matrix)
    rows = [evaluate(matrix, pool, code, rules) for pool in matrix['locations'].values()
            for code in matrix['baits']]
    return matrix, rows


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', type=Path)
    parser.add_argument('--simulate', action='store_true')
    args = parser.parse_args()
    matrix, rows = run()
    if args.output:
        args.output.write_text(json.dumps(rows, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    if args.simulate:
        print('Largest absolute error, paired MC:', monte_carlo(rows))
    for subset in ([r for r in rows if r['primary'] and not r['event']],
                   [r for r in rows if r['primary'] and r['event']]):
        print('Primary trophy pairs:', len(subset))
        for mode in MODES:
            print(mode, 'mean P(0 in 10)', fsum(r[mode]['empty10'] for r in subset) / len(subset))
