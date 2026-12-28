"""RIV-30. Offline dynamic bite rates for both bait tiers."""
import argparse
import json
from collections import defaultdict
from math import fsum
from pathlib import Path

from compare import AFFINITY, RARITY, UPPER, cast, check, compile_matrix, read_rules

# The first factor sets the saturation level for regular encounters.
# The second is the interest at which half that level is reached.
CURVES = {'basic': (0.79, 0.016), 'crafted': (0.90, 0.030)}
INCIDENTAL = 0.08


def encounter(matrix, pool, code, rules, wait):
    fish = matrix['fish']
    bait = matrix['baits'][code]
    ceiling, half = CURVES[bait['tier']]
    base, _, additions = cast(matrix, pool, code, rules, wait)
    weights = {}
    for k, density in pool['weights'].items():
        rarity = fish[k]['rarity']
        if rarity in bait['allowed']:
            a, b = RARITY[rarity]
            weights[k] = density * (a + b * (wait - 5) / 25)
    total = fsum(weights.values())
    if not total:
        return {}, 0.
    # Keep Rare and higher at the previous selective scenario's probabilities.
    fixed = {k: p for k, p in (base | additions).items()
             if fish[k]['rarity'] not in ('common', 'uncommon')}
    explicit = {k: p for k, p in base.items()
                if k not in fixed and code in fish[k]['incidental']}
    interested = {k: p for k, p in base.items() if k not in fixed and k not in explicit}
    for k in rules.get(code, ()):
        rarity = fish[k]['rarity']
        if k in weights and rarity in ('common', 'uncommon'):
            interested[k] = weights[k] / total * AFFINITY[rarity]
    # Explicit incidental candidates (corn in the ocean) replace generic ones.
    incidental = explicit or {k: w / total * INCIDENTAL for k, w in weights.items()
                              if fish[k]['rarity'] == 'common' and k not in interested}
    s = fsum(interested.values())
    remaining = 1 - fsum(fixed.values())
    regular = ceiling * s / (s + half)
    direct = {k: remaining * ceiling * w / (s + half) for k, w in interested.items()}
    other = {k: remaining * (1 - regular) * w for k, w in incidental.items()}
    probabilities = fixed | direct | other
    check(len(probabilities) == len(fixed) + len(direct) + len(other), 'Duplicate outcome')
    check(0 <= fsum(probabilities.values()) <= 1, 'Invalid bite rate')
    return probabilities, fsum(other.values())


def calculate(matrix):
    rules = read_rules(matrix)
    for loc, pool in matrix['locations'].items():
        for code, bait in matrix['baits'].items():
            fish = defaultdict(float)
            accidental = seconds = 0.
            for wait in range(5, 31):
                distribution, idle = encounter(matrix, pool, code, rules, wait)
                bite = fsum(distribution.values())
                seconds += (wait * bite + 30 * (1 - bite)) / 26
                accidental += idle / 26
                for k, p in distribution.items():
                    fish[k] += p / 26
            p = fsum(fish.values())
            trophy = fsum(v for k, v in fish.items() if matrix['fish'][k]['rarity'] in UPPER)
            yield dict(location=loc, event=pool['unlockKg'] is None, bait=code,
                       basic=bait['tier'] == 'basic', bite=p, incidental=accidental,
                       empty10=(1 - p)**10, upper10=1 - (1 - trophy)**10,
                       wait10=10 * seconds, fish=dict(fish))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    rows = list(calculate(compile_matrix()))
    args.output.write_text(json.dumps(rows, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
