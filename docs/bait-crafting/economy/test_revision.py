import math
import unittest
from collections import defaultdict

from revision import (BOOST, YIELD, adjust, attempts, calculate, compare_routes, compile_matrix,
                      encounter, load_v2, read_rules, revised, species_costs)


class RevisionTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.matrix = compile_matrix()
        cls.old = list(calculate(cls.matrix))
        cls.new = list(revised(cls.matrix, cls.old))
        cls.recipes = load_v2(cls.matrix)
        cls.targets = list(species_costs(cls.matrix, cls.old, cls.new, cls.recipes))

    def test_flexible_ingredients_and_no_farming(self):
        self.assertEqual(len(self.recipes), 24)
        self.assertEqual(YIELD, {'small': 1, 'medium': 2, 'large': 3})
        self.assertEqual(self.recipes['ragworm']['units'], 15)
        self.assertEqual(self.recipes['ragworm']['output'], 4)
        routes = dict(compare_routes(self.matrix, self.new, self.recipes))
        for code, r in self.recipes.items():
            self.assertGreater(r['units'], r['output']*max(YIELD.values()))
            self.assertTrue(math.isfinite(routes[code]['casts']))
            for size in YIELD:
                self.assertTrue(any(f['size'] == size and f['water'] == r['water'] and
                                    r['group'] in ('any', f['group']) and f['rarity'] not in BOOST
                                    for f in self.matrix['fish'].values()))

    def test_approved_batches(self):
        expected = {
            'leech': (3, 12),
            'halibut_pellets': (3, 18),
            'live_minnow': (4, 40),
            'krill_boilies': (4, 48),
            'amphipod': (4, 80),
            'ragworm': (4, 72),
            'fermented_fish_bait': (5, 130),
            'marine_shrimp': (5, 180),
            'octopus_tentacles': (5, 190),
            'mackerel_chunks': (5, 300),
            'eel_strips': (5, 300),
        }
        for code, batch in expected.items():
            recipe = self.recipes[code]
            self.assertEqual((recipe['output'], recipe['coins']), batch, code)

    def test_no_new_fish_and_same_timing(self):
        rules = read_rules(self.matrix)
        fish = self.matrix['fish']
        self.assertEqual(len(self.new), 616)
        for a, b in zip(self.old, self.new):
            self.assertEqual(a['fish'].keys(), b['fish'].keys())
            self.assertAlmostEqual(math.fsum(b['fish'].values()), a['bite'])
            if a['basic']:
                self.assertEqual(a, b)
                self.assertEqual(b['upper10'], 0)
            pool = self.matrix['locations'][a['location']]
            for t in range(5, 31):
                ps, _ = encounter(self.matrix, pool, a['bait'], rules, t)
                adjusted = adjust(ps, fish, a['bait'])
                self.assertAlmostEqual(math.fsum(adjusted.values()), math.fsum(ps.values()))
                self.assertEqual(adjusted.keys(), ps.keys())
                for k, v in ps.items():
                    if fish[k]['rarity'] in BOOST:
                        self.assertGreaterEqual(adjusted[k], v)

    def test_trophy_order_and_costs(self):
        groups = defaultdict(list)
        for x in self.targets:
            groups[x['name'], x['location']].append(x)
            for goal in (.5, .9):
                n = attempts(x['p'], goal)
                self.assertLess(1-(1-x['p'])**(n-1), goal)
                self.assertGreaterEqual(1-(1-x['p'])**n, goal-1e-12)
        for key, group in groups.items():
            primary = next(x for x in group if x['primary'])
            self.assertGreaterEqual(primary['p'], max(t['p'] for t in group), key)
        sturgeon = next(x for x in groups['Осётр европейский', 'Дельта реки'] if x['primary'])
        self.assertEqual((sturgeon['old50'], sturgeon['n50']), (628, 85))
        self.assertEqual(sturgeon['batches']*4, 88)


if __name__ == '__main__':
    unittest.main()
