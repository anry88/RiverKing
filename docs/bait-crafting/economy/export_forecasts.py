"""Refresh the server regression fixture from the RIV-30 model with the RIV-121 balance."""
from pathlib import Path
from math import fsum
from collections import defaultdict
from revision import compile_matrix, calculate, adjust, encounter, read_rules


def balanced_forecast(matrix, row, rules):
    """RIV-121: keep the RIV-30 reference study intact; apply current odds per wait."""
    code = row['bait']
    pool = matrix['locations'][row['location']]
    windows = []
    for wait in range(5, 31):
        ps, _ = encounter(matrix, pool, code, rules, wait)
        windows.append(ps if row['basic'] else adjust(ps, matrix['fish'], code))
    mean = fsum(fsum(ps.values()) for ps in windows) / len(windows)
    share = 0.
    if mean >= .65:
        share = .57
    elif mean >= .25:
        share = min(.05, (.65 - mean) / 2) / (1 - mean)
    result = defaultdict(float)
    for ps in windows:
        p = fsum(ps.values())
        if p:
            boosted = p + (1 - p) * share
            for fish, chance in ps.items():
                result[fish] += boosted * (chance / p) / len(windows)
    return result


matrix = compile_matrix()
lines = []
rules = read_rules(matrix)
for row in calculate(matrix):
    site = row['location']
    if row['event'] and row['bait'] == 'sweet_corn':
        weights = matrix['locations'][site]['weights']
        lines.append(f"{site}\t@event\t" + ','.join(f'{k}:{v}' for k, v in sorted(weights.items())))
    probabilities = ','.join(f'{k}:{v:.12f}' for k, v in sorted(balanced_forecast(matrix, row, rules).items()) if v > 0)
    lines.append(f"{site}\t{row['bait']}\t{probabilities}")
path = Path(__file__).resolve().parents[3] / 'src/test/resources/bait-forecasts.tsv'
path.write_text('\n'.join(lines) + '\n', encoding='utf-8')
