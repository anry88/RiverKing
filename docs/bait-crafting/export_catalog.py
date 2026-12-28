"""Build the immutable server seed from the RIV-28..30 data without network or DB access."""
import argparse
import json
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE / 'economy'))
from revision import compile_matrix, load_v2, read_rules
from compare import AFFINITY

OUTPUT = HERE.parents[1] / 'src/main/resources/bait-catalog-v1.json'
BIOMES = {
    'pond': 'Пруд', 'still': 'Стоячая вода', 'shallow': 'Мелководье',
    'wetland': 'Болото', 'vegetation': 'Заросли', 'river': 'Река', 'current': 'Течение',
    'lake': 'Озеро', 'deep': 'Глубина', 'reservoir': 'Водохранилище', 'mountain': 'Горная река',
    'cold': 'Холодная вода', 'delta': 'Дельта', 'estuary': 'Устье', 'brackish': 'Солоноватая вода',
    'coast': 'Побережье', 'marine': 'Море', 'tropical': 'Тропики', 'flooded_forest': 'Затопленный лес',
    'mangrove': 'Мангры', 'reef': 'Риф', 'fjord': 'Фьорд', 'ocean': 'Океан', 'pelagic': 'Толща воды',
    'island': 'Остров', 'floodplain': 'Пойма',
}
EN = {'still': 'Still water', 'shallow': 'Shallows', 'deep': 'Deep water', 'cold': 'Cold water',
      'mountain': 'Mountain river', 'brackish': 'Brackish water', 'marine': 'Sea',
      'tropical': 'Tropics', 'pelagic': 'Open water', 'mangrove': 'Mangroves'}


def export():
    matrix = compile_matrix()
    recipes = load_v2(matrix)
    rules = read_rules(matrix)
    source = json.loads((HERE / 'catalog.v1.json').read_text(encoding='utf-8'))
    baits = []
    for b in source['baits']:
        key = b['code']
        bait = {k: b[k] for k in ('code', 'tier', 'family', 'ru', 'en')}
        bait['allowed'] = matrix['baits'][key]['allowed']
        if key in recipes:
            bait['recipe'] = recipes[key]
        baits.append(bait)
    species = []
    for key, f in matrix['fish'].items():
        links = {}
        for role in ('preferred', 'alternatives', 'incidental'):
            for bait, strength in f[role].items():
                links[bait] = dict(role=role, strength=strength)
        for bait in f['attractiveButLocked']:
            links[bait] = dict(role='locked', strength=0.0)
        for bait, ids in rules.items():
            if key in ids:
                assert bait not in links
                links[bait] = dict(role='bycatch', strength=AFFINITY[f['rarity']])
        species.append(dict(code=key, seed=f['seed'], rarity=f['rarity'], category=f['keepnet'],
                            diet=f['profile'], links=links))
    diets = {k: {lang: d[lang] for lang in ('ru', 'en')} for k, d in matrix['profiles'].items()}
    pools = []
    for name, pool in matrix['locations'].items():
        tags = pool['biomes']
        pools.append(dict(seed=name, event=pool['unlockKg'] is None, tags=tags,
                          ru=', '.join(BIOMES[t] for t in tags),
                          en=', '.join(EN.get(t, t.replace('_', ' ').capitalize()) for t in tags)))
    return dict(version=1, baits=baits, diets=diets, species=species, pools=pools)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--check', action='store_true')
    data = json.dumps(export(), ensure_ascii=False, separators=(',', ':')) + '\n'
    if parser.parse_args().check:
        if data != OUTPUT.read_text(encoding='utf-8'):
            sys.exit('Seed differs from RIV-28..30. Check the source and bump the rules version.')
    else:
        OUTPUT.write_text(data, encoding='utf-8')
