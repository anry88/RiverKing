"""RIV-30. Offline sensitivity test against group totals, never a bank statement."""
import argparse
import csv
import json
import random
import statistics
from collections import Counter, defaultdict
from pathlib import Path

from economy import UPPER, calculate, check, compile_matrix, draw, seed_parameters
from revision import YIELD, load_v2, revised

STOCK = dict(corn='sweet_corn', worm='earthworm', mussel='mussel_meat', cut='cut_fish',
             boilies='fish_boilies', live='live_minnow', scallop='scallop_meat', squid='squid_strips')
BAITS = tuple(STOCK.values())
PACKS = [(1875, 0, 60, 60), (3300, 2, 40, 80), (825, 0, 25, 25),
         (1500, 2, 15, 35), (360, 0, 10, 10), (675, 2, 6, 14)]
FRESH = [(8, 4), (10, 6), (12, 6), (12, 8), (12, 8, 0, 0, 1),
         (12, 10), (12, 12, 0, 0, 1, 1)]
SALT = [(6, 6, 0, 4), (8, 8, 0, 5), (8, 8, 0, 6), (8, 10, 0, 6),
        (8, 10, 2, 6), (8, 10, 2, 8), (8, 10, 2, 8, 1, 1, 1, 1)]
SCENARIOS = {
    'no_workshop': (0., True, True, False),
    'regular': (.25, True, True, False),
    'frequent': (1., True, True, False),
    'no_legacy': (.25, False, True, False),
    'no_grants': (.25, False, False, False),
    'ocean': (1., True, True, True),
}


def load_totals(path):
    with path.open(encoding='utf-8-sig') as fp:
        rows = {r['cohort']: {k: int(v) for k, v in r.items() if k not in ('cohort','since','until')}
                for r in csv.DictReader(fp)}
    check(rows['bot-heavy']['profiles'] == 5 and rows['bot']['profiles'] == 45, 'Bot roster')
    for g in rows.values():
        check(g['profiles'] >= 4 and g['gross'] == g['fish'] + g['ranking'] + g['quests'] + g['contests'],
              'Invalid cohort totals')
    return rows


def share(n, count, slot):
    return n//count + int(slot < n % count)


def craft(bag, recipe):
    """Consume qualifying units first and spend other fish before surplus."""
    water, group = recipe['water'], recipe['group']
    total, need = recipe['units'], recipe['required']
    preferred = (water, 'peaceful' if group == 'any' else group)
    other = (water, 'predator' if preferred[1] == 'peaceful' else 'peaceful')
    if bag[preferred] < need or bag[preferred] + bag[other] < total:
        return False
    take = min(total-need, bag[other])
    bag[other] -= take
    bag[preferred] -= total-take
    return True


class Model:
    def __init__(self, fee_percent=100):
        m = compile_matrix()
        self.fish = m['fish']
        self.params, self.tiers = seed_parameters(m)
        self.recipes = load_v2(m)
        check(isinstance(fee_percent, int) and fee_percent > 0, 'Invalid fee percentage')
        for recipe in self.recipes.values():
            recipe['coins'] = max(1, (recipe['coins'] * fee_percent + 50) // 100)
        self.locs = list(self.tiers)
        self.pools = {}
        self.basic, self.primary, self.options = defaultdict(list), defaultdict(list), defaultdict(list)
        for r in revised(m, list(calculate(m))):
            if r['event']:
                continue
            l, b = r['location'], r['bait']
            r['fish'] = dict(sorted(r['fish'].items()))
            self.pools[l, b] = r
            if r['basic'] and r['bite'] >= .70:
                self.basic[l].append(b)
            elif not r['basic'] and r['upper10'] > 0 and r['bite'] >= .50:
                self.options[l].append(b)
                if any(self.fish[k]['rarity'] in UPPER and self.fish[k]['preferred'].get(b) == 1
                       for k in r['fish']):
                    self.primary[l].append(b)
        check(all(self.basic[l] and self.primary[l] for l in self.locs), 'Missing route')


class Profile:
    """Equal shares of anonymous cohort totals. No link to individual profiles."""
    def __init__(self, model, group, g, slot, rng, scenario):
        self.model, self.g, self.group, self.rng = model, g, group, rng
        take = lambda k: share(g[k], g['profiles'], slot)
        self.rate, legacy, self.grants, ocean = SCENARIOS[scenario]
        self.bot = group.startswith('bot')
        self.salt = slot < g['delta_open']
        self.ocean = ocean and slot < g['ocean_open']
        self.days = take('active_days')
        self.count = take('landed')
        self.auto = take('auto_days')
        self.balance = take('wallets')
        self.prizes = take('gross')-take('fish')
        self.inv = Counter({b: take(k) if legacy else 0 for k, b in STOCK.items()})
        self.bag = Counter()
        self.start = self.balance
        self.initial_stock = sum(self.inv.values())
        self.streak = 6 if self.days == 28 else 0
        self.index = slot
        self.stats = Counter()
        self.open = model.locs[:15 if slot < g['ocean_open'] else 10 if self.salt else 1]
        self.fresh = [l for l in self.open if l not in ('Прибрежье моря', 'Мангровые заросли', 'Коралловые отмели', 'Фьорд', 'Открытый океан')]
        self.sea = [l for l in self.open if l not in self.fresh]

    def begin(self, day):
        self.today = 0
        self.auto_now = day < self.auto
        bonus = share(self.prizes, 28, day % 28)
        self.balance += bonus
        self.stats['prizes'] += bonus
        i = day % 28
        active = ((i+1)*self.days//28 > i*self.days//28)
        if not active:
            self.streak = 0
            return 0
        if self.grants:
            for b, n in zip(BAITS, (SALT if self.salt else FRESH)[min(self.streak,6)]):
                self.inv[b] += n
                self.stats['granted'] += n
        self.streak += 1
        return share(self.count, self.days, (i+1)*self.days//28-1)

    def location(self):
        if self.ocean:
            return self.model.locs[-1]
        if self.bot:
            self.index = (self.index+1) % len(self.open)
            return self.open[self.index]
        water = self.sea if self.sea and self.rng.random() < self.g['sea']/self.g['landed'] else self.fresh
        return self.rng.choice(water)

    def select(self, loc):
        m, inv, rng = self.model, self.inv, self.rng
        # Use migrated, daily or previously crafted baits before spending again.
        available = [b for b in m.options[loc] if inv[b]]
        if available:
            return rng.choice(available)
        if self.rate and rng.random() < self.rate:
            options = list(m.primary[loc])
            rng.shuffle(options)
            for b in options:
                r = m.recipes[b]
                cost = r['coins']
                if cost <= self.balance and craft(self.bag, r):
                    self.balance -= cost
                    self.stats['craft'] += cost
                    self.stats['produced'] += r['output']
                    inv[b] += r['output']
                    return b
        choices = m.basic[loc]
        available = [b for b in choices if inv[b]]
        if not available:
            for price, i, a, z in PACKS:
                x, y = BAITS[i:i+2]
                if price <= self.balance and (x in choices or y in choices):
                    self.balance -= price
                    self.stats['shop'] += price
                    self.stats['bought'] += a+z
                    inv[x] += a
                    inv[y] += z
                    available = [b for b in choices if inv[b]]
                    break
        if not available:
            available = [b for b in BAITS[:4] if inv[b]]
        return rng.choice(available) if available else None

    def cast(self):
        loc = self.location()
        b = self.select(loc)
        if not b:
            self.stats['skips'] += 1
            return 2.
        self.inv[b] -= 1
        row = self.model.pools[loc, b]
        mode = 'auto' if self.auto_now else 'bot' if self.bot else 'reference'
        key, coins, state = draw(self.rng, row, self.model.fish, self.model.params,
                                 self.model.tiers, self.today, mode)
        self.stats['casts'] += 1
        self.stats['boosted'] += int(not row['basic'])
        self.stats[state] += 1
        if key:
            f = self.model.fish[key]
            self.bag[f['water'], f['group']] += YIELD[f['size']]
            self.balance += coins
            self.today += coins
            self.stats['fish'] += coins
        return row['wait10']/10 + 2.

    def finish(self):
        s = self.stats
        check(self.balance == self.start + s['fish'] + s['prizes'] - s['craft'] - s['shop'], 'Cash flow')
        check(min(self.inv.values()) >= 0 and self.balance >= 0, 'Overdraft')
        check(s['casts'] == s['lost'] + s['no_bite'] + s['landed'], 'Casts')
        check(sum(self.inv.values()) == self.initial_stock + s['granted'] + s['produced']
              + s['bought'] - s['casts'], 'Inventory flow')
        s['wallet'] = self.balance
        s['stock'] = sum(self.inv.values())
        s['delta'] = self.balance - self.start
        return s


def run(model, groups, scenario, seed, periods=1):
    rng = random.Random(seed)
    people = {k: [Profile(model,k,g,i,rng,scenario) for i in range(g['profiles'])]
              for k,g in sorted(groups.items())}
    for day in range(28*periods):
        for agents in people.values():
            for p in agents:
                count = p.begin(day)
                if not p.bot:
                    for _ in range(count):
                        p.cast()
        # One shared client. Five permanent accounts plus one group of 15 per shift.
        for shift in range(3):
            lineup = people['bot-heavy'] + people['bot'][15*shift:15*(shift+1)]
            offset = (day*3+shift) % len(lineup)
            lineup = lineup[offset:] + lineup[:offset]
            elapsed = 0.
            while elapsed < 8*3600:
                for p in lineup:
                    elapsed += p.cast()
                    if elapsed >= 8*3600:
                        break
    totals = {}
    for key, agents in people.items():
        values = Counter()
        for p in agents:
            values.update(p.finish())
        totals[key] = values
    totals['all-bots'] = totals['bot'].copy()
    totals['all-bots'].update(totals['bot-heavy'])
    for name, cohorts in [('fishers', ['veteran-active', 'active']),
                          ('people', ['veteran-active', 'active', 'light', 'new'])]:
        if all(k in totals for k in cohorts):
            totals[name] = Counter()
            for k in cohorts:
                totals[name].update(totals[k])
    return totals


def simulate(groups, repeats, fee_percent=100):
    model = Model(fee_percent)
    result = {}
    for scenario in SCENARIOS:
        runs = [run(model,groups,scenario,3010+i) for i in range(repeats)]
        result[scenario] = {k: {field: statistics.mean(r[k][field] for r in runs)
                             for field in ('casts','landed','no_bite','lost','boosted','produced',
                                           'craft','shop','bought','granted','prizes','fish','wallet',
                                           'delta','stock','skips')} for k in runs[0]}
        for key, group in result[scenario].items():
            group['min_delta'] = min(r[key]['delta'] for r in runs)
            group['max_delta'] = max(r[key]['delta'] for r in runs)
    return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('groups', type=Path)
    parser.add_argument('output', type=Path)
    parser.add_argument('--repeats', type=int, default=10)
    parser.add_argument('--fee-percent', type=int, default=100,
                        help='Percentage of the v2 coin fee, rounded per batch')
    args = parser.parse_args()
    result = simulate(load_totals(args.groups), args.repeats, args.fee_percent)
    args.output.write_text(json.dumps(result, sort_keys=True, indent=2)+'\n', encoding='utf-8')
