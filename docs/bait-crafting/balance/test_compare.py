import unittest
from math import fsum

from compare import AFFINITY, MODES, UPPER, cast, read_rules, run


class TestBycatch(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.matrix, cls.rows = run()
        cls.rules = read_rules(cls.matrix)

    def test_seed_and_unchanged_locations(self):
        self.assertEqual(len(self.rows), 28 * (15 + 7))
        for row in self.rows:
            loc = self.matrix['locations'][row['location']]
            code = row['bait']
            base = row['baseline']
            self.assertAlmostEqual(base['bite'], loc['biteBaseline'][code], places=7)
            for mode in MODES[1:]:
                new = row[mode]
                if not base['upper10'] or self.matrix['baits'][code]['tier'] == 'basic':
                    self.assertEqual(new, base)
                self.assertEqual(new['upper10'], base['upper10'])
                self.assertLessEqual(new['empty10'], base['empty10'])
                self.assertLessEqual(new['wait10'], base['wait10'] + 1e-10)
                self.assertAlmostEqual(fsum(new['groups'].values()), new['bite'])

    def test_additions_only_take_from_misses(self):
        reached = set()
        for row in self.rows:
            code = row['bait']
            loc = self.matrix['locations'][row['location']]
            for wait in range(5, 31):
                base, light, selective = cast(self.matrix, loc, code, self.rules, wait)
                for extra in (light, selective):
                    self.assertTrue(base.keys().isdisjoint(extra))
                    self.assertLessEqual(fsum(base.values()) + fsum(extra.values()), 1)
                    for k, p in extra.items():
                        self.assertIn(k, loc['weights'])
                        self.assertIn(k, self.rules[code])
                        self.assertIn(self.matrix['fish'][k]['rarity'], AFFINITY)
                        self.assertNotIn(self.matrix['fish'][k]['rarity'], UPPER)
                        self.assertGreater(p, 0)
                reached.update((code, k) for k in selective)
        self.assertEqual(reached, {(b, k) for b, keys in self.rules.items() for k in keys})

    def test_igapo_and_specialization(self):
        r = next(r for r in self.rows if r['bait'] == 'leech' and r['location'].startswith('Игапо'))
        self.assertGreater(r['baseline']['empty10'], .9)
        self.assertLess(r['selective']['empty10'], .35)
        self.assertGreater(r['selective']['upper10'], 0)
        for row in self.rows:
            for k, p in row['baseline']['fish'].items():
                self.assertEqual(row['selective']['fish'][k], p)
        primary = [r for r in self.rows if r['primary'] and not r['event']]
        self.assertEqual(len(primary), 82)
        self.assertTrue(all(r['selective']['empty10'] < .5 for r in primary))


if __name__ == '__main__':
    unittest.main()
