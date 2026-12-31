"""RIV-30 v2. Reprice recipes and rebalance trophies without changing bite times."""
import argparse
import csv
import json
import math
import random
from collections import defaultdict
from functools import lru_cache
from pathlib import Path

from economy import (UPPER, calculate, check, compile_matrix, draw, read_recipes,
                     seed_parameters)
from dynamic import encounter, read_rules

HERE = Path(__file__).resolve().parent
YIELD = {'small': 1, 'medium': 2, 'large': 3}
# Extra probability scale and half-saturation, before the local bycatch constraint.
BOOST = {'epic': (.032, .002), 'mythic': (.025, .0015), 'legendary': (.016, .001)}
DONOR_LIMIT = .30


def load_v2(matrix):
    recipes = {}
    with (HERE / 'recipes.v2.csv').open(encoding='utf-8', newline='') as f:
        for r in csv.DictReader(f):
            code = r.pop('bait')
            for key in ('output', 'coins', 'units', 'required'):
                r[key] = int(r[key])
            check(r['units'] > max(YIELD.values()) * r['output'] > 0, code)
            check(0 <= r['required'] <= r['units'] and r['coins'] > 0, code)
            check(r['water'] in ('fresh', 'salt') and r['group'] in ('peaceful', 'predator', 'any'), code)
            check(code not in recipes, code)
            recipes[code] = r
    check(recipes.keys() == read_recipes(matrix).keys(), 'Incomplete catalog')
    return recipes


def adjust(old, fish, bait):
    if not any(fish[k]['rarity'] in BOOST for k in old):
        return old
    donors = {k: p for k, p in old.items() if fish[k]['rarity'] in ('common', 'uncommon')}
    available = math.fsum(donors.values())
    if not available:
        return old
    bonus = {}
    for k, p in old.items():
        f = fish[k]
        if f['rarity'] not in BOOST:
            continue
        affinity = (f['preferred'] | f['alternatives'])[bait]
        scale, half = BOOST[f['rarity']]
        if f['profile'] == 'koi' or k.startswith('goldfish_'):
            scale, half = .010, .0015
        bonus[k] = p * scale / (p / affinity + half)
    requested = math.fsum(bonus.values())
    factor = min(1., DONOR_LIMIT * available / requested)
    new = dict(old)
    for k, p in bonus.items():
        new[k] += p * factor
    for k, p in donors.items():
        new[k] -= p * requested * factor / available
    check(min(new.values()) >= 0 and abs(math.fsum(new.values()) - math.fsum(old.values())) < 1e-12,
          'Invalid probability transfer')
    return new


def revised(matrix, rows):
    fish = matrix['fish']
    rules = read_rules(matrix)
    for row in rows:
        if row['basic']:
            yield row
            continue
        pool, code = matrix['locations'][row['location']], row['bait']
        values = defaultdict(float)
        incidental = 0.
        for t in range(5, 31):
            ps, idle = encounter(matrix, pool, code, rules, t)
            dist = adjust(ps, fish, code)
            for k, p in dist.items():
                values[k] += p/26
            common = [k for k in ps if fish[k]['rarity'] == 'common']
            if common:
                incidental += idle * dist[common[0]] / ps[common[0]] / 26
        ordered = dict(sorted(values.items()))
        upper = math.fsum(p for k, p in ordered.items() if fish[k]['rarity'] in UPPER)
        yield dict(row, fish=ordered, upper10=1-(1-upper)**10, incidental=incidental)


def outcomes(row, fish, rec, q=.8):
    """(units, qualifying units) per cast, excluding non-matching water."""
    dist = defaultdict(float)
    for k, p in row['fish'].items():
        f = fish[k]
        if f['water'] == rec['water']:
            v = YIELD[f['size']]
            dist[v, v if f['group'] == rec['group'] else 0] += p*q
    return dist


def effort(dist, total, required):
    @lru_cache(None)
    def step(n, k):
        if not n and not k:
            return 0.
        weight, future = 0., 0.
        for (v, a), p in dist.items():
            next_state = max(0, n-v), max(0, k-a)
            if next_state != (n, k):
                weight += p
                future += p * step(*next_state)
        return (1 + future) / weight if weight else math.inf
    return step(total, required)


def attempts(p, goal):
    return math.ceil(math.log1p(-goal)/math.log1p(-p))


def species_costs(matrix, before, after, recipes):
    fish = matrix['fish']
    for old, new in zip(before, after):
        if new['basic']:
            continue
        b = new['bait']
        rec = recipes[b]
        groups = defaultdict(list)
        for k in new['fish']:
            f = fish[k]
            if f['rarity'] in UPPER:
                groups[f['ru'], f['rarity']].append(k)
                if f['profile'] == 'koi':
                    groups['Любой карп кои', 'mythic'].append(k)
        for (name, rarity), keys in groups.items():
            a, p = [.8*math.fsum(row['fish'][k] for k in keys) for row in (old, new)]
            n50, n90 = attempts(p, .5), attempts(p, .9)
            batches = math.ceil(n50 / rec['output'])
            yield dict(bait=b, location=new['location'], event=new['event'],
                       name=name, rarity=rarity, old=a, p=p,
                       primary=fish[keys[0]]['preferred'].get(b)==1,
                       old50=attempts(a, .5), n50=n50, n90=n90,
                       batches=batches, gross=batches*rec['units'], coins=batches*rec['coins'])


def compare_routes(matrix, rows, recipes):
    fish, locations = matrix['fish'], matrix['locations']
    for code, r in recipes.items():
        first = min(pool['unlockKg'] for pool in locations.values()
                    if pool['unlockKg'] is not None and any(
                        fish[k]['rarity'] in UPPER and fish[k]['preferred'].get(code) == 1
                        for k in pool['weights']))
        routes = []
        for row in rows:
            if row['basic'] and not row['event'] and locations[row['location']]['unlockKg'] <= first:
                dist = outcomes(row, fish, r)
                n = effort(dist, r['units'], r['required'])
                if math.isfinite(n):
                    routes.append(dict(bait=row['bait'], location=row['location'], casts=n,
                                       minutes=n * seconds(row)/60))
        check(routes, ('No regular route by first primary location', code))
        yield code, min(routes, key=lambda x: x['casts'])


def seconds(row):
    return row['wait10']/10 + 2 + 6*row['bite']


def starter(matrix, rows, recipes, trials=20000):
    params, tiers = seed_parameters(matrix)
    fish = matrix['fish']
    rng = random.Random(301)
    # Keep previous seed order so the two versions use the exact same starter rolls.
    pond = {r['bait']: dict(r, fish=dict(sorted(r['fish'].items())))
            for r in rows if r['location'] == 'Пруд' and r['basic']}
    counts = defaultdict(int)
    for _ in range(trials):
        landed = coins = units = 0
        groups = defaultdict(int)
        for b in ['sweet_corn', 'earthworm', 'sweet_corn'] * 5:
            k, gain, _ = draw(rng, pond[b], fish, params, tiers, coins,
                              'auto' if landed < 6 else 'spark')
            if k:
                landed += 1
                coins += gain
                v = YIELD[fish[k]['size']]
                units += v
                groups[fish[k]['group']] += v
        available = [b for b, r in recipes.items() if r['water'] == 'fresh'
                     and units >= r['units'] and groups[r['group']] >= r['required']
                     and coins >= r['coins']]
        for b in available:
            counts[b] += 1
        counts['any'] += bool(available)
        counts['units'] += units
    return {k: v / trials for k, v in counts.items()}


def sample(dist, rng):
    u = rng.random()
    for gain, p in dist:
        u -= p
        if u < 0:
            return gain
    return 0, 0


def budget(recipe, source, hunt, batches, fish, trials=2000):
    # Each fish grants units to its own category. Retain unspent units.
    rng = random.Random(304)
    prep, use = [sorted(outcomes(r, fish, recipe).items()) for r in (source, hunt)]
    check(any(v > 0 and (a > 0 or not recipe['required']) for (v, a), p in prep if p > 0),
          'Unreachable source')
    draws = []
    for _ in range(trials):
        stock = qualifying = casts = 0
        for _ in range(batches):
            while stock < recipe['units'] or qualifying < recipe['required']:
                v, a = sample(prep, rng)
                stock += v
                qualifying += a
                casts += 1
            stock -= recipe['units']
            qualifying = min(stock, qualifying - recipe['required'])
            check(0 <= qualifying <= stock, 'Double debit')
            for _ in range(recipe['output']):
                v, a = sample(use, rng)
                stock += v
                qualifying += a
        draws.append(casts)
    average = sum(draws)/trials
    return dict(basics=average, minutes=(average*seconds(source) +
                recipe['output']*batches*seconds(hunt))/60)


EXAMPLES = [
    ('fish_boilies', 'Пруд', 'Любой карп кои'),
    ('leech', 'Болото', 'Угорь европейский'),
    ('halibut_pellets', 'Водохранилище', 'Сом европейский'),
    ('ragworm', 'Озеро', 'Осётр европейский'),
    ('ragworm', 'Дельта реки', 'Осётр европейский'),
    ('octopus_tentacles', 'Мангровые заросли', 'Мурена гигантская'),
    ('ballyhoo', 'Открытый океан', 'Марлин синий'),
    ('mackerel_chunks', 'Открытый океан', 'Тунец синеперый'),
]


def run():
    matrix = compile_matrix()
    recipes = load_v2(matrix)
    old = list(calculate(matrix))
    new = list(revised(matrix, old))
    targets = list(species_costs(matrix, old, new, recipes))
    routes = dict(compare_routes(matrix, new, recipes))
    lookup = {(r['bait'], r['location']): r for r in new}
    for x in targets:
        b = x['bait']
        if (b, x['location'], x['name']) in EXAMPLES:
            src = routes[b]
            x.update(budget(recipes[b], lookup[src['bait'], src['location']],
                            lookup[b, x['location']], x['batches'], matrix['fish']))
    check(sum('minutes' in t for t in targets) == len(EXAMPLES), 'Missing examples')
    return dict(recipes=recipes, routes=routes, targets=targets,
                starter=starter(matrix, new, recipes))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    args.output.write_text(json.dumps(run(), ensure_ascii=False, indent=2, allow_nan=False) + '\n',
                           encoding='utf-8')
