# `db` package

- [RIV-39](../../../../docs/bait-crafting/cutover.md) runs BaitCutover offline on a restored PostgreSQL database. Keep all writers stopped until acceptance. Application startup never converts balances.

- [RIV-33](../../../../docs/bait-crafting/keepnet.md) stores catch credits in KeepnetCatchCredits and current units in KeepnetInventory. Keep cast IDs unique even after receipt cleanup.
- For [RIV-32](../../../../docs/bait-crafting/cast-plan.md), update BaitActiveCasts, inventory, user state and durable receipts together under the player lock. An empty cast is never refunded.
- **BaitTables.kt, BaitCatalog.kt and BaitCastStore.kt** define the isolated versioned bait schema, validate the seed, resolve stable pool links and store unrevealed cast results. See [RIV-31](../../../../docs/bait-crafting/catalog-schema.md) for the flag, generation, migration tests and rollback.

The data layer defines Exposed tables and handles connection initialization.

- **`Tables.kt`** — contains table definitions (`Users`, `AuthIdentities`, `PasswordCredentials`, `AuthSessions`, `BrowserSessions`, `Lures`, `Rods`, `Locations`, `Catches`, `Tournaments`, `SpecialEvents`, `SpecialEventFish`, `SpecialEventUserProgress`, `SpecialEventClubProgress`, `SpecialEventCatches`, `SpecialEventPrizes`, `Payments`, `Achievements`, `QuestProgress`, `Clubs`, `ClubMembers`, `ClubChatMessages`, `ClubWeeklyContributions`, `ClubWeeklyRewards`, `ClubQuestProgress`, `ClubQuestRewardRecipients`, etc.). `Locations.cast_zone_json` stores optional polygon cast zones for regular and event locations. `Users.tg_id` is now a nullable legacy link for Telegram, while auth providers live in the dedicated auth tables.
- **`DB`** (inside `Tables.kt`) provides `init(env: Env)`, which opens the SQLite/PostgreSQL Hikari connection pool, applies schema creation and SQLite-specific migrations, seeds reference data, and backfills Telegram identities. Database access belongs to the server; the gameplay bot module is an HTTP client.
- **`DbExecution.kt`** provides the bounded coroutine dispatcher and helper functions used by Ktor routes for blocking Exposed work, keeping JDBC waits off Ktor request threads.
- The Pond has 49 fish. Its 30 koi share a total pool weight of 0.16. Keep existing seed names stable, as they identify historical catches. Update labels through the [shared dictionary](../../../../docs/fish-names.md).
- The reference fish seed includes thirteen South American species for November 2026. They are not added to regular location pools; the dated event is configured separately from `docs/events/2026-11-south-america/event.json` through the admin API.
- The seed also includes seven marine fish for December 2026. The admin API configures their event pool from `docs/events/2026-12-japan/tasaki-kannon/event.json`.

Use these models when adding new columns: services depend on the column names and types defined here.
