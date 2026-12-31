"""Regression checks for the design data only. Run with python3 -B test_matrix.py."""
import unittest

from build import UPPER, compile_matrix, score_pool


class MatrixTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.data = compile_matrix()
        cls.fish = cls.data['fish']
        cls.places = cls.data['locations']

    def test_coverage_and_upserts(self):
        self.assertEqual((len(self.fish), len(self.places)), (309, 22))
        self.assertEqual(sum(len(p['weights']) for p in self.places.values()), 801)
        self.assertEqual(self.places['Пруд']['weights']['okun'], 0.4)
        self.assertEqual(sum(not any(self.places[l]['unlockKg'] is not None
                                     for l in f['locations']) for f in self.fish.values()), 47)
        koi = [f for f in self.fish.values() if f['profile'] == 'koi']
        self.assertEqual(len(koi), 30)
        self.assertAlmostEqual(sum(self.places['Пруд']['weights'][f['id']] for f in koi), 0.16)
        for f in koi:
            self.assertIn('sweet_corn', f['attractiveButLocked'])
            self.assertNotIn('sweet_corn', f['preferred'] | f['alternatives'] | f['incidental'])

    def test_preference_is_not_a_bite_or_a_rarity_override(self):
        self.assertEqual(next(iter(self.fish['sterlyad']['preferred'])), 'krill_boilies')
        ocean = self.places['Открытый океан']
        self.assertAlmostEqual(ocean['biteBaseline']['sweet_corn'], 0.05, delta=0.005)
        self.assertNotIn('sweet_corn', ocean['suggestions']['basic'])
        self.assertGreater(ocean['biteBaseline']['cut_fish'], ocean['biteBaseline']['sweet_corn'])
        for loc in self.places.values():
            self.assertEqual(len(loc['biteBaseline']), 28)
            self.assertTrue(all(0 <= v <= 1 for v in loc['biteBaseline'].values()))
            for tier, suggested in loc['suggestions'].items():
                for code in suggested:
                    self.assertEqual(self.data['baits'][code]['tier'], tier)
                    self.assertTrue(any(code in (self.fish[k]['preferred'] | self.fish[k]['alternatives'])
                                        for k in loc['weights']))

    def test_absolute_probability_and_empty_support(self):
        # Two equally weighted common fish. Only one takes corn, so the chance
        # of a bite is half even though the conditional species share is one.
        sample = {}
        for key, rarity in [('a', 'common'), ('b', 'common'), ('c', 'mythic')]:
            sample[key] = dict(rarity=rarity, preferred={'fish_boilies': 1},
                               alternatives={}, incidental={})
        sample['a']['preferred']['sweet_corn'] = 1
        baits = self.data['baits']
        pool = dict(ru='test', weights={'a': 1, 'b': 1, 'c': 10})
        score_pool(pool, sample, baits)
        self.assertEqual(pool['biteBaseline']['sweet_corn'], 0.5)
        self.assertEqual(pool['biteBaseline']['cut_fish'], 0)
        pool['weights'] = {'c': 1}
        score_pool(pool, sample, baits)
        self.assertEqual(pool['suggestions']['basic'], [])
        self.assertEqual(pool['biteBaseline']['sweet_corn'], 0)

    def test_first_access_requires_neither_an_event_nor_crafting(self):
        access = self.data['firstBasicAccess']
        self.assertEqual(len(access), 12)
        for category, source in access.items():
            loc = self.places[source['location']]
            f = self.fish[source['fish']]
            self.assertEqual(category, f['keepnet'])
            self.assertNotIn(f['rarity'], UPPER)
            self.assertIn(source['fish'], loc['weights'])
            self.assertEqual(loc['unlockKg'], source['kg'])
            self.assertEqual(self.data['baits'][source['bait']]['tier'], 'basic')
            self.assertIn(source['bait'], f['preferred'] | f['alternatives'])
        self.assertEqual(access['salt_peaceful_large']['kg'], 1500)


if __name__ == '__main__':
    unittest.main()
