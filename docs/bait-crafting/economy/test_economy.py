import math
import unittest
from economy import (UPPER, calculate, compare_recipes, compile_matrix, effort, landing,
                     matches, read_recipes, reward, seed_parameters, target_costs)


class EconomyTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.m = compile_matrix()
        cls.rows = list(calculate(cls.m))
        cls.recipes = read_recipes(cls.m)

    def test_reachability_and_loss(self):
        self.assertEqual(len(self.recipes), 24)
        result = compare_recipes(self.m, self.rows, self.recipes)
        for code, r in self.recipes.items():
            self.assertGreater(r['total'], r['output'])
            self.assertLessEqual(result[code]['early']['kg'], result[code]['first_kg'])
            self.assertTrue(any(matches(f, r) and f['rarity'] not in UPPER
                                for f in self.m['fish'].values()))
            self.assertLess(result[code]['fish_return'], r['total'])

    def test_collection(self):
        self.assertEqual(effort(6, 3, .5, .5), 12)
        self.assertEqual(effort(6, 6, .5, .25), 24)
        self.assertAlmostEqual(effort(2, 1, 1., .5), 2.5)
        self.assertTrue(math.isinf(effort(6, 2, .5, 0)))

    def test_cost_and_equipment(self):
        params, tiers = seed_parameters(self.m)
        self.assertEqual(len(params), 309)
        self.assertEqual(tiers['Озеро лотосов'], (3.5, 1.95))
        self.assertEqual(tiers['Открытый океан'], (13, 4.2))
        f = dict(rarity='common', water='salt', group='predator')
        self.assertAlmostEqual(landing(f, 13, 'storm'), .87*.88*.90)
        self.assertAlmostEqual(landing(f, 13, 'spark'), .74*.88*.90)
        self.assertEqual(landing(f, 13, 'auto'), 1)
        self.assertEqual([reward(f, 1., 0, n) for n in (0, 400, 800)], [3, 1, 1])

    def test_minimum_batch_budget(self):
        for r in target_costs(self.m, self.rows, self.recipes):
            batch = self.recipes[r['bait']]['output']
            n = r['casts50']//batch
            self.assertGreaterEqual(1-(1-r['p5'])**n, .5-1e-10)
            self.assertLess(1-(1-r['p5'])**(n-1), .5)
            self.assertEqual(r['gross50'], n*self.recipes[r['bait']]['total'])


if __name__ == '__main__':
    unittest.main()
