from collections import Counter
import random
import unittest

from wallets import Model, Profile, STOCK, craft, run, share


def fixture(n=5):
    return dict(profiles=n, landed=n*200, active_days=n*28, auto_days=n*21, wallets=n*50000,
                gross=n*5000, fish=n*1000, sea=n*50, ocean_open=n, delta_open=n,
                **{key: 0 for key in STOCK})


class WalletTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.model = Model()

    def test_share_and_fees(self):
        for n in (1, 5, 45):
            self.assertEqual(sum(share(12345, n, i) for i in range(n)), 12345)
        p = Profile(self.model, 'bot', fixture(), 0, random.Random(301), 'frequent')
        p.bag['fresh', 'peaceful'] = 10
        b = p.select('Пруд')
        self.assertEqual(b, 'fish_boilies')
        self.assertEqual(p.inv[b], 3)
        self.assertEqual(p.balance, p.start - 6)
        self.assertEqual(sum(p.bag.values()), 0)
        p.finish()

    def test_fee_only(self):
        expensive = Model(250)
        for key, recipe in self.model.recipes.items():
            self.assertEqual(expensive.recipes[key], dict(recipe, coins=(5*recipe['coins']+1)//2))
        self.assertEqual(self.model.recipes['halibut_pellets']['coins'], 18)
        self.assertEqual(expensive.recipes['halibut_pellets']['coins'], 45)
        p = Profile(expensive, 'bot', fixture(), 0, random.Random(301), 'frequent')
        p.bag['fresh', 'peaceful'] = 10
        self.assertEqual(p.select('Пруд'), 'fish_boilies')
        self.assertEqual(p.balance, p.start - 15)
        p.finish()

    def test_inventory(self):
        bag = Counter({('fresh', 'peaceful'): 30, ('salt', 'predator'): 14, ('salt', 'peaceful'): 16})
        before = bag.copy()
        r = self.model.recipes['mackerel_chunks']
        self.assertFalse(craft(bag, r))
        self.assertEqual(bag, before)
        bag['salt', 'predator'] += 1
        self.assertTrue(craft(bag, r))
        self.assertEqual(bag['fresh', 'peaceful'], 30)
        self.assertEqual(bag['salt', 'peaceful'], 1)

    def test_pack_and_cap(self):
        p = Profile(self.model, 'bot', fixture(), 0, random.Random(301), 'no_workshop')
        p.select('Открытый океан')
        self.assertEqual(p.stats['shop'], 3300)
        self.assertEqual(p.stats['bought'], 120)
        self.assertEqual(p.stats['craft'], 0)
        p.finish()

    def test_full_roster(self):
        groups = {'bot': fixture(45), 'bot-heavy': fixture(5)}
        result = run(self.model, groups, 'regular', 301)
        all_bots = result['all-bots']
        self.assertEqual(all_bots['granted'], 50*32*28)
        self.assertEqual(all_bots['wallet'], 50*50000 + all_bots['delta'])
        self.assertGreater(all_bots['craft'], 0)
        self.assertTrue(90000 < all_bots['casts'] < 125000)
        self.assertEqual(all_bots['landed'], result['bot']['landed'] + result['bot-heavy']['landed'])


if __name__ == '__main__':
    unittest.main()
