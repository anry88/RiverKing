"""Refresh the server regression fixture from the approved RIV-30 model."""
from pathlib import Path
from revision import compile_matrix, calculate, revised

matrix = compile_matrix()
lines = []
for row in revised(matrix, list(calculate(matrix))):
    site = row['location']
    if row['event'] and row['bait'] == 'sweet_corn':
        weights = matrix['locations'][site]['weights']
        lines.append(f"{site}\t@event\t" + ','.join(f'{k}:{v}' for k, v in sorted(weights.items())))
    probabilities = ','.join(f'{k}:{v:.12f}' for k, v in sorted(row['fish'].items()) if v > 0)
    lines.append(f"{site}\t{row['bait']}\t{probabilities}")
path = Path(__file__).resolve().parents[3] / 'src/test/resources/bait-forecasts.tsv'
path.write_text('\n'.join(lines) + '\n', encoding='utf-8')
