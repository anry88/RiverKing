import unittest
from math import fsum

from compare import UPPER, cast, read_rules
from dynamic import calculate, compile_matrix, encounter


class DynamicRatesTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.matrix = compile_matrix()
        cls.rules = read_rules(cls.matrix)
        cls.rows = list(calculate(cls.matrix))

    def test_tiers_and_protected_species(self):
        self.assertEqual(len(self.rows), 616)
        for row in self.rows:
            code = row['bait']
            pool = self.matrix['locations'][row['location']]
            fish = self.matrix['fish']
            if row['basic']:
                self.assertEqual(row['upper10'], 0)
                self.assertGreaterEqual(row['bite'] + 1e-8, pool['biteBaseline'][code])
            for t in range(5, 31):
                base, _, additions = cast(self.matrix, pool, code, self.rules, t)
                ps, idle = encounter(self.matrix, pool, code, self.rules, t)
                self.assertLessEqual(idle, fsum(ps.values()))
                self.assertTrue(ps.keys() <= pool['weights'].keys())
                self.assertTrue(all(p >= 0 for p in ps.values()))
                def protected(outcomes):
                    return {k: p for k, p in outcomes.items() if fish[k]['rarity'] in UPPER | {'rare'}}
                self.assertEqual(protected(ps), protected(base | additions))

    def test_exclusive_trophies(self):
        fish = self.matrix['fish']
        covered = set()
        for row in self.rows:
            code = row['bait']
            pool = self.matrix['locations'][row['location']]
            targets = {k for k in pool['weights'] if fish[k]['rarity'] in UPPER and
                       code in (fish[k]['preferred'] | fish[k]['alternatives'])}
            actual = {k for k, p in row['fish'].items() if p > 0 and fish[k]['rarity'] in UPPER}
            self.assertEqual(actual, set() if row['basic'] else targets)
            if actual and not row['event']:
                covered.add(code)
        self.assertEqual(covered, {k for k, b in self.matrix['baits'].items() if b['tier'] == 'crafted'})

    def test_basic_coverage_and_weak_matches(self):
        basic = {(r['location'], r['bait']): r['bite'] for r in self.rows if r['basic']}
        self.assertEqual(len(basic), 88)
        for loc in self.matrix['locations']:
            best = max(v for (l, _), v in basic.items() if l == loc)
            self.assertTrue(.70 <= best <= .80, (loc, best))
        self.assertAlmostEqual(basic['Открытый океан', 'sweet_corn'], .05, delta=.005)
        self.assertTrue(.45 < basic['Горная река', 'cut_fish'] < .60)
        self.assertTrue(.03 < basic['Пруд', 'mussel_meat'] < .08)

    def test_previous_crafted_examples(self):
        actual = {(r['location'], r['bait']): r['bite'] for r in self.rows}
        for loc, code, expected in [('Дельта реки', 'ragworm', .768),
                                    ('Открытый океан', 'ragworm', .521),
                                    ('Русло Амазонки', 'ragworm', .036),
                                    ('Болото', 'leech', .820)]:
            self.assertAlmostEqual(actual[loc, code], expected, delta=.0005)


if __name__ == '__main__':
    unittest.main()
