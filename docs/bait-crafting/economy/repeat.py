"""Repeated craft with an empty keepnet, a fixed cast budget and pre-owned basics."""
import argparse
import json
import math
import random
from pathlib import Path

from economy import ordered_rows, check, compile_matrix, matches, rates, read_recipes, target_costs

EXAMPLES = [
    ('fish_boilies', 'Пруд', 'Любой карп кои'),
    ('leech', 'Болото', 'Угорь европейский'),
    ('halibut_pellets', 'Водохранилище', 'Сом европейский'),
    ('ragworm', 'Озеро', 'Осётр европейский'),
    ('ragworm', 'Дельта реки', 'Осётр европейский'),
]


def budget(recipe, route, hunt, batches, fish, trials, rng):
    # No choice of species within a category. Debit special first, then other
    # fish of the same water, and use surplus special only if necessary.
    capacity = recipe['output']
    a, s = rates(route, fish, recipe)
    b, t = rates(hunt, fish, recipe)
    check(s > 0, 'Unreachable component')
    counts = []
    for _ in range(trials):
        total = selected = casts = 0
        for _ in range(batches):
            while total < recipe['total'] or selected < recipe['required']:
                u = rng.random()
                total += u < a
                selected += u < s
                casts += 1
            total -= recipe['total']
            selected = min(total, selected - recipe['required'])
            check(0 <= selected <= total, 'Negative stock')
            for _ in range(capacity):
                u = rng.random()
                total += u < b
                selected += u < t
        counts.append(casts)
    counts.sort()
    average = sum(counts)/trials
    def seconds(r):
        return r['wait10']/10 + 2 + 6*r['bite']
    return dict(basics=average, p90=counts[math.ceil(.9*trials)-1],
                minutes=(average*seconds(route) + batches*capacity*seconds(hunt))/60)


def simulate(trials=2000):
    from economy import compare_recipes
    matrix = compile_matrix()
    rows = ordered_rows(matrix)
    recipes = read_recipes(matrix)
    summary = compare_recipes(matrix, rows, recipes)
    lookup = {(r['bait'], r['location']): r for r in rows}
    costs = {(r['bait'], r['location'], r['target']): r
             for r in target_costs(matrix, rows, recipes)}
    rng = random.Random(303)
    for key in EXAMPLES:
        b, place, _ = key
        example = costs[key]
        source = summary[b]['early']
        result = budget(recipes[b], lookup[source['bait'], source['location']],
                        lookup[b, place], example['casts50']//recipes[b]['output'],
                        matrix['fish'], trials, rng)
        yield dict(**example, **result, source=source['location'], basic=source['bait'])


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    args.output.write_text(json.dumps(list(simulate()), ensure_ascii=False, indent=2) + '\n',
                           encoding='utf-8')
