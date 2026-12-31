# `service` package

Services encapsulate business logic and database access through Exposed. Below are the key classes and the main functions most frequently called by routes and background tasks.

## FishingBook

`BaitGuideDescriptions.kt` contains localized bait descriptions for the guide, separate from the immutable balance seed. The guide lists catchable rarity tiers across all its waters. Only the tackle picker uses the player's current location.

[Shared client pages](../../../../docs/bait-crafting/clients.md) serve the bilingual guide, bait picker, whole fish counts and workshop independently. Derive forecasts from BaitGuide and prices from CraftingService. Keep cast outcomes private until the waiting period ends.

## CraftingService

[The workshop](../../../../docs/bait-crafting/crafting.md) calculates batch costs for preview and execution. CraftingInputs applies existing leftovers first and selects whole fish across both eligible groups to minimize new leftovers. Lock Users before changing lure quantities or coins. Keep BaitCraftLog and BaitCraftInputs in the same transaction as all three inventory changes.

## FishingService
The default guide lists legacy lures only. With `BAIT_FISHING_ENABLED`, BaitResolver supplies probabilities to both FishingService and BaitGuide. See [RIV-32](../../../../docs/bait-crafting/cast-plan.md) for timers, recovery and outcomes. With the experimental bait catalog enabled, SpecialEventService validates event species against the server matrix and binds the event biome. See [RIV-31](../../../../docs/bait-crafting/catalog-schema.md).
Manages the player lifecycle and fishing process.
- The player and admin APIs use `CastZoneCodec.forRegularLocation` for ordinary fishing scenes. Igapó has a default polygon in full-image coordinates. A saved admin polygon takes precedence. Clearing it restores the default.
- **Initialization and profile:** `createUser`, `ensureUserById`, and `ensureUserByTgId` manage shared player records; `setNickname`, `setLanguage`, `userLanguage`, and `displayName` update profile data.
- **KeepnetService** credits [keepnet resources](../../../../docs/bait-crafting/keepnet.md) inside `FishingService.cast` using the plan’s rules version and the species profile.
- **Inventory:** `listLures` and `listRods` return available lures and rods; `currentLureId`/`currentRodId` are read/updated inside `startCast` and `buyPackage`.
- **Fishing:** `startCast`, `hook`, `catch` manage the cast→hook→catch flow; `hook` now stores the pending catch and returns the hooked fish plus tap goal, duration, and struggle intensity for both clients; `resetStaleCasting`, `resetCasting`, and `restoreCastingLuresOnStartup` clear stuck states without interrupting fresh active casts.
- **Fishing balance:** regular and event fish pools use rarity weight boosts of `rare ×1.3`, `epic ×2`, `mythic ×3`, and `legendary ×3` before normalization, including auto-fishing. Base escape risk increases by `2` percentage points per regular location tier, capped at `50%`; matching rods halve that risk. Bot casts add `10` percentage points, or `5` with a matching rod. These server-side parameters preserve the existing fishing API and Android compatibility.
- **Locations and progress:** `locations`, `unlockLocation`, `totalCaughtKg`, `todayCaughtKg`, and `recent` build stats and unlock zones; `locations` can prepend the active special-event location with lock metadata for users outside clubs; `userLanguage` drives localization.
- **Daily rewards** use `dailyRewardSchedule`, `canClaimDaily` and `giveDailyBaits`. New profiles and daily claims follow the same [catalog mapping](../../../../docs/bait-crafting/rewards.md) as shop packages.
- **Shop and monetization** use `listShop`, `findPack`, `buyPackage` and `buyPackageWithCoins`. Keep package IDs stable for purchases, discounts and pending prizes.
- **Rods and recommendations:** `listRods`, `setRod`, `recommendRod` suggest rods for the current location and lure.

## TournamentService, SpecialEventService, PrizeService, RatingPrizeService
- **TournamentService** stores tournament parameters: `createTournament`, `updateTournament`, paged/sorted `listTournaments`, `currentTournament`, `upcomingTournaments`, `pastTournaments`. Leaderboards are built via `leaderboard`, which aggregates catches in the required metric.
- **SpecialEventService** manages temporary club events: non-overlapping event CRUD, event fish pools/manual weights, active event locations, club total-weight and total-count leaderboards, personal rarest/largest fish leaderboards, progress subtraction on club exit, and event prize distribution.
- Event creation and rescheduling follow [the UTC scheduling rules](../../../../docs/events/README.md): both date boundaries are 00:00 UTC. Admin API timestamps are epoch milliseconds; manifests use explicit UTC offsets rather than timezone-less historical SQL values.
- **PrizeService** issues and records rewards: `pendingPrizes`, `grantPrizes`, `userPrizes`, and `applyPrize` (used by the scheduler and API), including `PrizeSource.EVENT` prizes when an event service is wired in.
- **RatingPrizeService** helps compute rating prizes after tournaments and prepares `PrizeSpec` for delivery.

## Shop and payments
- **StarsPaymentService** creates invoices for Telegram Stars payments (`createInvoice`), validates amounts (`validatePayment`), and records completed payments (`completePayment`).
- **PayService** records purchase history. `grantOnce` serializes delivery per player and commits the payment, package and referral together. See [RIV-39](../../../../docs/bait-crafting/cutover.md).
- **PlayPurchaseVerifier / PlayPurchaseService** verify Android `play` purchase tokens against Google Play, reject pending/cancelled/mismatched purchases, and only then grant entitlement plus record the payment.

## Additional services
- **I18n** — catalog of localized names for fish, locations, rods, and lures; functions like `fish(code, lang)` and `location(code, lang)` are used by the API for readable responses.
- **AndroidUpdateService** — loads `src/main/resources/android-update-policy.json`, compares Android client version headers against `latestVersionCode` / `minSupportedVersionCode`, honors the explicit `requireVersionHeaders` fatal rollout switch, and returns store/APK install targets for optional or mandatory upgrades.
- **ReferralService** — creates and applies referral tokens: `generateLink`, `currentLink`, `invited`, `applyToken`; `onPurchase` awards the referrer after purchases.
- **PrizeService** (supporting types) — `UserPrize` and `PrizeSpec` DTOs are reused by `/api/tournament*` routes.
- **ClubService** — manages fishing clubs: `createClub`, `joinClub`, `searchClubs`, `clubDetails`, `clubChat`, `sendChatMessage`, weekly contribution tracking (from daily rating rewards), chat system events, and weekly club reward distribution. `clubDetails` now returns both current/previous weekly rating views and current/previous weekly club-quest views for the club page.
- **ClubQuestService** — manages shared weekly club quests: assigns `2` quests from the club pool each week, tracks pooled catch progress for the whole club, persists per-member quest contribution snapshots for each week, and splits completion rewards across the active roster at completion time.
- **AchievementService** — tracks the full achievement catalog and player progress: rarity ladders, koi collection, location completion, traveler/trophy milestones, tournament prize placements, special-event prize placements, and daily-rating stars. Rewards and claim status are persisted in `AchievementProgress` and surfaced through the API and bot. The koi tiers require 1, 6, 15 and 30 distinct varieties. Pond tiers require 1, 18, 35 and 49 distinct fish. Bronze always unlocks on the first qualifying catch. When these collections expand, the higher of the earned and recalculated levels applies, including unclaimed rewards.
- **QuestService** — assigns daily/weekly personal quests, filters fish-specific quests by actually unlocked fish via `LocationFishWeights`, tracks progress based on catches, awards coin rewards on completion, and powers the `daily` / `weekly` parts of `/api/quests` plus the `/quests` bot command.

## Gameplay bot server support

- **GameplayBotAccounts** owns the fixed bilingual 50-profile roster, source `bot` and stable technical identities. Only protected server provisioning uses it; existing profiles and progression are retained.
- **BotCastService** executes the server-side `/cast` wait/hook/catch sequence and emits the normal catch metrics plus `bot_cast_total`. Access is restricted in the HTTP route to authenticated provisioned bots. The separate client module does not depend on this package.
