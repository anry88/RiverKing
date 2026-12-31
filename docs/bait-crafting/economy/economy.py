"""RIV-30 draft. Evaluate recipes offline. No database access."""
import argparse
import csv
import json
import math
import random
import re
import sys
from collections import Counter
from functools import lru_cache
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / 'balance'))
from dynamic import UPPER, calculate, check, compile_matrix
from build import KOTLIN

RODS = {'spark': None, 'dew': ('fresh', 'peaceful'), 'stream': ('fresh', 'predator'),
        'abyss': ('salt', 'peaceful'), 'storm': ('salt', 'predator')}
COEFFICIENT = dict(common=1, uncommon=2, rare=4, epic=7, mythic=9.5, legendary=12)


def read_recipes(matrix):
    recipes = {}
    with (HERE / 'recipes.csv').open(encoding='utf-8', newline='') as fp:
        for r in csv.DictReader(fp):
            code = r.pop('bait')
            for field in ('output', 'coins', 'total', 'required'):
                r[field] = int(r[field])
            check(code not in recipes and r['total'] > r['output'] > 0, code)
            check(0 < r['required'] <= r['total'] and r['coins'] > 0, code)
            check(r['water'] in ('fresh', 'salt') and r['group'] in ('peaceful', 'predator', 'any')
                  and r['size'] in ('small', 'medium', 'large', 'any'), code)
            recipes[code] = r
    check(set(recipes) == {b for b, v in matrix['baits'].items() if v['tier'] == 'crafted'}, 'Catalog')
    return recipes


def matches(fish, recipe):
    return all(recipe[k] in ('any', fish[k]) for k in ('water', 'group', 'size'))


def rates(row, fish, recipe, success=.8):
    """Required fish are a subset of total, never a second debit."""
    eligible = special = 0.
    for k, prob in row['fish'].items():
        f = fish[k]
        if f['water'] == recipe['water']:
            eligible += success * prob
            if matches(f, recipe):
                special += success * prob
    return eligible, special


def effort(total, required, eligible, special):
    # Mean time to collect enough fish of both types on a fixed route.
    @lru_cache(None)
    def step(n, k):
        if k == 0:
            return n / eligible
        if n <= k:
            return k / special
        return (1 + special * step(n-1, k-1) + (eligible-special) * step(n-1, k)) / eligible
    return step(total, required) if special > 0 else math.inf


def landing(f, tier, mode):
    if mode == 'auto':
        return 1.
    if mode == 'reference':
        return .8
    rod = RODS.get(mode)
    bonus = rod == (f['water'], f['group'])
    escape = .02 * tier * (.5 if bonus else 1)
    if mode == 'bot':
        return 1 - escape - .10  # Unmatched rod, zero reaction, no auto.
    return (1 - escape) * (1 - .6 / 5) * .90  # 0.6 s reaction, 90% challenge.


def seed_parameters(matrix):
    src = (KOTLIN / 'db/Tables.kt').read_text(encoding='utf-8')
    params = dict(re.findall(r'upsertFish\("([^"]+)",\s*"\w+",\s*[\d.]+,\s*([\d.]+),', src))
    mult = dict(re.findall(r'upsertLocation\("([^"]+)",\s*[\d.]+,\s*([\d.]+)\)', src))
    params_by_id = {}
    for key, f in matrix['fish'].items():
        mean, var = f['meanKg'], float(params[f['seed']])
        sigma = math.sqrt(math.log(1 + var / mean**2))
        params_by_id[key] = (math.log(mean) - sigma**2/2, sigma)
    order = sorted((v['unlockKg'], l) for l, v in matrix['locations'].items()
                   if v['unlockKg'] is not None)
    check(set(mult) == {l for _, l in order}, 'Location seed drift')
    tiers = {}
    next_tier = 0
    for _, location in order:
        intermediate = next_tier > 0 and location == 'Озеро лотосов'
        tiers[location] = (next_tier - .5 if intermediate else next_tier, float(mult[location]))
        if not intermediate:
            next_tier += 1
    return params_by_id, tiers


def reward(f, weight, tier, today):
    raw = (1.5 * COEFFICIENT[f['rarity']] * min(1.8*math.log1p(weight), 8)
           * (1 + .05*tier) * (1.15 if f['water'] == 'salt' else 1))
    return max(1, math.ceil(raw) // (4 if today >= 800 else 2 if today >= 400 else 1))


def draw(rng, row, fish, params, tiers, today, mode):
    roll = rng.random()
    for k, p in row['fish'].items():
        roll -= p
        if roll < 0:
            tier, mult = tiers.get(row['location'], (0, 1.))
            if rng.random() >= landing(fish[k], tier, mode):
                return None, 0, 'lost'
            kg = max(.05, round(rng.lognormvariate(*params[k]), 2)) * mult
            return k, reward(fish[k], kg, tier, today), 'landed'
    return None, 0, 'no_bite'


def starter(matrix, recipes, rows, params, tiers, trials):
    # No rewards or paid products, one starter pack, no spending until the first craft.
    pond = {r['bait']: r for r in rows if r['location'] == 'Пруд'}
    pack = ['sweet_corn', 'earthworm', 'sweet_corn'] * 5
    fresh = {b: r for b, r in recipes.items() if r['water'] == 'fresh'}
    rng = random.Random(301)
    results = Counter()
    for _ in range(trials):
        bag, coins = [], 0
        for b in pack:
            k, gain, _ = draw(rng, pond[b], matrix['fish'], params, tiers, coins,
                              'auto' if len(bag) < 6 else 'spark')
            if k:
                bag.append(matrix['fish'][k])
                coins += gain
        available = []
        for b, recipe in fresh.items():
            if (len(bag) >= recipe['total'] and
                    sum(matches(f, recipe) for f in bag) >= recipe['required']):
                results[b + '_fish'] += 1
                if coins >= recipe['coins']:
                    results[b] += 1
                    available.append(b)
        results['any'] += bool(available)
        results['fish'] += len(bag)
        results['coins'] += coins
    return {k: v/trials for k, v in results.items()}


def compare_recipes(matrix, rows, recipes):
    fish, locations = matrix['fish'], matrix['locations']
    regular = [r for r in rows if not r['event']]
    basic = [r for r in regular if r['basic']]
    summary = {}
    for b, recipe in recipes.items():
        targets = [r for r in regular if r['bait'] == b and any(
            fish[k]['rarity'] in UPPER and fish[k]['preferred'].get(b) == 1
            for k in r['fish'])]
        first = min(locations[r['location']]['unlockKg'] for r in targets)
        routes = []
        for r in basic:
            a, s = rates(r, fish, recipe)
            n = effort(recipe['total'], recipe['required'], a, s)
            if math.isfinite(n):
                routes.append(dict(location=r['location'], bait=r['bait'], casts=n,
                                   kg=locations[r['location']]['unlockKg'],
                                   minutes=n*(r['wait10']/10 + 2 + 6*r['bite'])/60))
        routes.sort(key=lambda r: r['casts'])
        early = [r for r in routes if r['kg'] <= first]
        check(early, ('Cannot craft by first primary target', b))
        best = max(targets, key=lambda r: r['upper10'])
        n = recipe['output']
        trophy = sum(p for k, p in best['fish'].items() if fish[k]['rarity'] in UPPER)
        main = sum(p for k, p in best['fish'].items()
                   if fish[k]['rarity'] in UPPER and fish[k]['preferred'].get(b) == 1)
        summary[b] = dict(recipe=recipe, early=early[0], fastest=routes[0], target=best['location'],
                          fish_return=n*best['bite']*.8, usable=n*rates(best, fish, recipe)[0],
                          target_chance=1-(1-.8*main)**n, epic_plus=1-(1-.8*trophy)**n,
                          target_casts=1/(.8*main), first_kg=first)
    return summary


def target_costs(matrix, rows, recipes):
    # Gross workshop budget from an empty stock, ignoring all returned fish.
    fish = matrix['fish']
    for row in rows:
        if row['basic']:
            continue
        b = row['bait']
        rec = recipes[b]
        n = rec['output']
        targets = {k: p for k, p in row['fish'].items() if fish[k]['rarity'] in UPPER}
        if not targets:
            continue
        groups = [(fish[k]['ru'], p) for k, p in targets.items()]
        koi = sum(p for k, p in targets.items() if 'кои' in fish[k]['ru'])
        if koi:
            groups.append(('Любой карп кои', koi))
        groups.append(('Любая Epic+', sum(targets.values())))
        for name, p in groups:
            batches = math.ceil(math.log(.5) / (n * math.log1p(-.8*p)))
            yield dict(bait=b, location=row['location'], target=name, p5=1-(1-.8*p)**n,
                       casts50=n*batches, coins50=rec['coins']*batches,
                       gross50=rec['total']*batches, mean_casts=1/(.8*p))


def sessions(matrix, rows, params, tiers, trials):
    """100-cast sessions starting with an unused daily catch coin cap."""
    rng = random.Random(302)
    fish = matrix['fish']
    for row in rows:
        tier = tiers.get(row['location'], (0, 1.))[0]
        modes = {mode: math.fsum(p*landing(fish[k], tier, mode)
                                 for k, p in row['fish'].items())
                 for mode in ('reference', 'auto', 'bot', *RODS)}
        seconds = row['wait10']/10 + 2 + row['bite']*6
        result = dict(bait=row['bait'], location=row['location'], event=row['event'],
                      bite=row['bite'], no_bite=1-row['bite'], lost=row['bite']*.2,
                      seconds=seconds, fish_hour=modes['reference']*3600/seconds, **modes)
        total = Counter()
        for _ in range(trials):
            today = 0
            for _ in range(100):
                k, gain, state = draw(rng, row, fish, params, tiers, today, 'reference')
                today += gain
                total[state] += 1
            total['coins'] += today
        check(sum(total[k] for k in ('no_bite', 'lost', 'landed')) == 100*trials, 'Missing outcome')
        for key, p in [('landed', modes['reference']), ('no_bite', 1-row['bite'])]:
            size = 100*trials
            check(abs(total[key]-size*p) < 7*math.sqrt(size*p*(1-p))+4, 'Unexpected MC drift')
        result.update(mc_coins100=total['coins']/trials, mc_landed100=total['landed']/trials,
                      mc_no_bite100=total['no_bite']/trials, mc_lost100=total['lost']/trials)
        yield result


def ordered_rows(matrix):
    # Bycatch rules are sets. Stable species order keeps seeded draws reproducible.
    rows = list(calculate(matrix))
    for row in rows:
        row['fish'] = dict(sorted(row['fish'].items()))
    return rows


def run(trials=50, starts=20000):
    matrix = compile_matrix()
    fish = matrix['fish']
    rows = ordered_rows(matrix)
    recipes = read_recipes(matrix)
    params, tiers = seed_parameters(matrix)
    check(len({f['keepnet'] for f in fish.values()}) == 12, 'Category drift')
    check(all(f['water'] == 'fresh' for f in fish.values() if 'Пруд' in f['locations']), 'Starter')
    return dict(recipes=compare_recipes(matrix, rows, recipes),
                starter=starter(matrix, recipes, rows, params, tiers, starts),
                targets=list(target_costs(matrix, rows, recipes)),
                sessions=list(sessions(matrix, rows, params, tiers, trials)),
                trials=trials, starts=starts)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    args.output.write_text(json.dumps(run(), ensure_ascii=False, indent=2, allow_nan=False) + '\n',
                           encoding='utf-8')
