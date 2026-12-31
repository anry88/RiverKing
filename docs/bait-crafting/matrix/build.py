"""Compile the proposed fish guide and check it against the repository. No DB access."""
import argparse
import csv
import json
import re
from itertools import product
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
KOTLIN = ROOT / 'src/main/kotlin'
EVENTS = ROOT / 'docs/events'
BANDS = ('preferred_1', 'preferred_2', 'alternative_1', 'alternative_2')
STRENGTH = (1.0, 0.78, 0.42, 0.24)
UPPER = {'epic', 'mythic', 'legendary'}
# FishingService.rarityModifier, expressed as intercept + slope * factor.
RARITY = dict(common=(1, -0.7), uncommon=(0.6, 0.3), rare=(0.39, 0.52),
              epic=(0.4, 0.6), mythic=(0.45, 0.75), legendary=(0.3, 0.6))


def check(condition, message):
    if not condition:
        raise ValueError(message)


def read(path):
    return json.loads(path.read_text(encoding='utf-8'))


def load_seed():
    text = (KOTLIN / 'db/Tables.kt').read_text(encoding='utf-8')
    images = (KOTLIN / 'app/CatchPresentation.kt').read_text(encoding='utf-8')
    ids = dict(re.findall(r'"([^"]+)" to "webapp/assets/fish/([^"]+)\.png"', images))
    translations = (KOTLIN / 'service/I18n.kt').read_text(encoding='utf-8')
    en = dict(re.findall(r'"([^"\n]+)" to "([^"\n]+)"', translations))
    ru = read(ROOT / 'shared/fish-catalog/fish-names-ru.json')
    rows = re.findall(r'upsertFish\("([^"]+)",\s*"(\w+)",\s*([\d.]+),\s*[\d.]+,\s*'
                      r'(false|true),\s*"(fresh|salt)"', text)
    check(len(rows) == text.count('upsertFish(') - 1, 'Unparsed fish seed')
    fish = {}
    for name, rarity, kg, predator, water in rows:
        check(name not in fish and rarity in RARITY and float(kg) > 0, name)
        # Fixed for a species, independent of individual catches, rods or location.
        mass = float(kg)
        size = 'small' if mass < 0.3 else 'medium' if mass < 2 else 'large'
        group = 'predator' if predator == 'true' else 'peaceful'
        fish[name] = dict(id=ids[name], seed=name, ru=ru.get(name, name), en=en[name],
                          rarity=rarity, water=water, group=group, meanKg=mass, size=size,
                          keepnet=f'{water}_{group}_{size}', locations=[])
    check(len({f['id'] for f in fish.values()}) == len(fish), 'Duplicate fish ID')
    symbols = dict(re.findall(r'val (\w+)\s*=\s*upsertFish\("([^"]+)"', text))
    locs = re.findall(r'val (\w+)\s*=\s*upsertLocation\("([^"]+)",\s*([\d.]+),', text)
    pools = {key: dict(ru=name, en=en[name], unlockKg=float(kg), weights={})
             for key, name, kg in locs}
    # setLFWeight is an upsert: repeated assignments replace, never sum.
    weights = re.findall(r'setLFWeight\((\w+),\s*(\w+),\s*([\d.]+)\)', text)
    check(len(weights) == text.count('setLFWeight(') - 3, 'Unparsed pool assignment')
    for loc, var, weight in weights:
        pools[loc]['weights'][symbols[var]] = float(weight)
    koi_block = text.split('val pondKoi = listOf(', 1)[1].split('val lotusGoldfish', 1)[0]
    koi = [symbols[v] for v in re.findall(r'\bfKoi\w+', koi_block)]
    koi += re.findall(r'upsertFish\("([^"]+)"', koi_block)
    share = float(re.search(r'val koiWeight = ([\d.]+) / pondKoi.size', text)[1])
    check('pondKoi.forEach { setLFWeight(pond, it, koiWeight) }' in text and
          len(set(koi)) == len(koi) == 30, 'Check koi membership and weight')
    pools['pond']['weights'].update(dict.fromkeys(koi, share / len(koi)))
    goldfish_block = text.split('val lotusGoldfish = listOf(', 1)[1].split('// --- Rods', 1)[0]
    goldfish = re.findall(r'upsertFish\("([^"]+)"', goldfish_block)
    share = float(re.search(r'val goldfishWeight = ([\d.]+) / lotusGoldfish.size', text)[1])
    check('lotusGoldfish.forEach { setLFWeight(lotusLake, it, goldfishWeight) }' in text and
          len(set(goldfish)) == len(goldfish) == 21, 'Check goldfish membership and weight')
    pools['lotusLake']['weights'].update(dict.fromkeys(goldfish, share / len(goldfish)))
    check(len(pools) == text.count('upsertLocation(') - 1, 'Unparsed location')
    return fish, sorted(pools.values(), key=lambda pool: pool['unlockKg'])


def load_events(fish):
    archive = EVENTS / '2026-11-south-america/previous-event-pools.json'
    rows = read(archive) + [read(path) for path in sorted(EVENTS.rglob('event.json'))]
    events = {}
    for row in rows:
        name = row.get('nameRu') or row['name_ru']
        pool = dict(ru=name, en=row.get('nameEn') or row['name_en'], unlockKg=None, weights={})
        for item in row['fish']:
            seed = item['name']
            check(fish[seed]['rarity'] == item['rarity'], (name, seed, 'rarity drift'))
            check(seed not in pool['weights'], (name, seed, 'duplicate'))
            pool['weights'][seed] = item['weight']
        # The November manifest also has a copy inside the location directory.
        check(events.setdefault(name, pool) == pool, (name, 'different event copies'))
    return list(events.values())


def apply_preferences(fish, baits, profiles):
    seen = set()
    with (HERE / 'fish.csv').open(encoding='utf-8', newline='') as stream:
        for row in csv.DictReader(stream):
            name = row['seed']
            f = fish[name]
            check(name not in seen and row['id'] == f['id'], (name, 'identity'))
            seen.add(name)
            chosen = [row[key] for key in BANDS]
            locked = row['attractive_but_locked'].split()
            check(len(set(chosen + locked)) == len(chosen + locked), (name, 'duplicate bait'))
            for code in chosen:
                check(f['rarity'] in baits[code]['allowed'], (name, code, 'rarity'))
            for code in locked:
                check(baits[code]['tier'] == 'basic' and f['rarity'] in UPPER, (name, code))
            if f['rarity'] not in UPPER:
                check(any(baits[c]['tier'] == 'basic' for c in chosen), (name, 'no basic'))
            # RIV-30 hypothesis: suspended crumbs can attract a few marine plankton feeders.
            # This is incidental bycatch, never a species recommendation.
            incidental = {}
            if row['profile'] in {'shoal', 'herring'} and f['rarity'] not in UPPER:
                check('sweet_corn' not in chosen, name)
                incidental['sweet_corn'] = 0.10
            profile = profiles[row['profile']]
            f.update(profile=row['profile'], dietTags=profile['tags'],
                     preferred=dict(zip(chosen[:2], STRENGTH[:2])),
                     alternatives=dict(zip(chosen[2:], STRENGTH[2:])),
                     attractiveButLocked=locked, incidental=incidental)
    check(seen == set(fish), set(fish) - seen)


def score_pool(pool, fish, baits):
    # RIV-30 baseline only: p_base=1, no lure bonus, equal weight for each second.
    rows = [(fish[name], w) for name, w in pool['weights'].items()]
    scores = {}
    recommended = set()
    for code, bait in baits.items():
        eligible = []
        for f, weight in rows:
            if f['rarity'] not in bait['allowed']:
                continue
            attraction = f['preferred'].get(code, f['alternatives'].get(code, f['incidental'].get(code, 0)))
            if code in f['preferred'] or code in f['alternatives']:
                recommended.add(code)
            eligible.append((weight, RARITY[f['rarity']], attraction))
        samples = []
        for t in range(26):
            total = hit = 0
            for weight, (intercept, slope), attraction in eligible:
                base = weight * (intercept + slope * t / 25)
                total += base
                hit += base * attraction
            samples.append(hit / total if total else 0)
        scores[code] = round(sum(samples) / len(samples), 8)
    pool['biteBaseline'] = scores
    pool['suggestions'] = {}
    for tier in ('basic', 'crafted'):
        ranked = sorted(
            (c for c in scores if c in recommended and baits[c]['tier'] == tier and scores[c] > 0),
            key=scores.get, reverse=True,
        )
        pool['suggestions'][tier] = ranked[:3]


def compile_matrix():
    catalog = read(HERE.parent / 'catalog.v1.json')
    baits = {b['code']: dict(tier=b['tier'], ru=b['ru']['name'], en=b['en']['name'],
                             allowed=catalog['rarities'][b['tier']]) for b in catalog['baits']}
    check(len(baits) == len(catalog['baits']) == 28, 'Bait count or keys')
    check(sum(b['tier'] == 'basic' for b in baits.values()) == 4, 'Basic bait count')
    check(set(catalog['rarities']['basic']) == RARITY.keys() - UPPER and
          set(catalog['rarities']['crafted']) == RARITY.keys(), 'Tier contract')
    check(all(0 < v <= 1 for v in STRENGTH) and all(a > b for a, b in zip(STRENGTH, STRENGTH[1:])),
          'Invalid strength')
    diets = read(HERE / 'diets.json')
    sources = {**catalog['sources'], **diets['references']}
    for k, p in diets['profiles'].items():
        check(p['tags'] and p['ru'] and p['en'] and p['sources'] and
              all(sources[s].startswith('https://') for s in p['sources']), k)
    fish, regular = load_seed()
    apply_preferences(fish, baits, diets['profiles'])
    biomes = read(HERE / 'biomes.json')
    locations = {}
    for pool in regular + load_events(fish):
        loc = pool['ru']
        check(loc not in locations and biomes[loc], loc)
        locations[loc] = pool
        pool['biomes'] = biomes[loc]
        for name, weight in pool['weights'].items():
            check(0 < weight < float('inf'), (loc, name))
            fish[name]['locations'].append(loc)
        score_pool(pool, fish, baits)
        check(all(pool['suggestions'].values()), (loc, 'no suggestions for one of the tiers'))
    check(locations.keys() == biomes.keys(), 'Unmatched biomes')
    for f in fish.values():
        check(f['locations'], f['seed'])
        f['biomes'] = sorted({tag for loc in f['locations'] for tag in biomes[loc]})
    for b in catalog['baits']:
        for loc, names in b['examples'].items():
            for name in names:
                f = fish[name]
                check(loc in f['locations'] and b['code'] in (f['preferred'] | f['alternatives']),
                      (b['code'], loc, name, 'stale catalog example'))
        if b['tier'] == 'crafted':
            check(any(f['rarity'] in UPPER and next(iter(f['preferred'])) == b['code']
                      and any(locations[l]['unlockKg'] is not None for l in f['locations'])
                      for f in fish.values()), (b['code'], 'no leading permanent target'))
    for old, code in catalog['migration'].items():
        if old.endswith('+'):
            targets = {f['rarity'] for f in fish.values()
                       if code in (f['preferred'] | f['alternatives'])
                       and any(locations[l]['unlockKg'] is not None for l in f['locations'])}
            check(UPPER <= targets, (old, 'lost upper rarity', UPPER - targets))
    # First access to each resource without event access or crafting prerequisites.
    unlocks = {}
    for pool in sorted(regular, key=lambda p: p['unlockKg']):
        for name in pool['weights']:
            f = fish[name]
            for code in f['preferred'] | f['alternatives']:
                if baits[code]['tier'] == 'basic':
                    unlocks.setdefault(f['keepnet'], dict(kg=pool['unlockKg'], location=pool['ru'],
                                                         fish=f['id'], bait=code))
    required = {'_'.join(x) for x in product(('fresh','salt'), ('peaceful','predator'),
                                            ('small','medium','large'))}
    check(unlocks.keys() == required, ('Missing ingredients', required - unlocks.keys()))
    for pool in locations.values():
        pool['weights'] = {fish[name]['id']: w for name, w in pool['weights'].items()}
    return dict(version='1.0.0-draft.1', baitCatalog=catalog['version'], sources=sources,
                status='proposal', baseline=dict(pBase=1, waitSeconds=[5, 30], bonus=0,
                                                 calibrated=False, metric='bite_per_cast'),
                profiles=diets['profiles'], baits=baits, firstBasicAccess=unlocks,
                locations=locations, fish={f['id']:f for f in fish.values()})


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', type=Path, help='Write the compiled JSON outside the source files')
    args = parser.parse_args()
    result = compile_matrix()
    print({key: len(result[key]) for key in ('fish', 'profiles', 'baits', 'locations', 'firstBasicAccess')})
    if args.output:
        args.output.write_text(json.dumps(result, ensure_ascii=False, indent=2)+'\n', encoding='utf-8')
