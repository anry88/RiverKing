# Учёт задач — 13 ноября 2026

По прямому решению владельца текущий трекер — Agent Tasklog, проект **RIV**
(`27872dee-2005-4b09-86aa-aae35c3c8537`). Для проектов и задач по умолчанию применять
`agent-tasklog-workflow`; Linear доступен только как архив по явному запросу.
Прежние указания ниже или в документах вести текущий учёт в Linear заменены этим
решением. Старый AND-ID искать по пометке происхождения в Tasklog. Месячные проекты
не создавать; самостоятельная работа получает отдельную задачу, а не запись в
комментарии. Чтение/оформление бэклога не означает начать все задачи в работу.

# RiverKing Agent Guide

AI-oriented repository guide for coding assistants and code-review tools.

## Documentation Split

- `README.md` is the human-facing product overview for clients, operators, and technical reviewers.
- `docs/product-overview.md` is the deeper product note covering game loops, engagement systems, and operating model.
- `docs/github-about.md` is the source of truth for GitHub About description, topics, and website.
- `docs/android-release.md` is the Android distribution and compliance checklist for the itch.io-first / Google Play-second rollout.
- `DOCUMENTATION.md` is the engineering architecture overview.
- `mobile/admin-app/README.md` is the internal Android admin app setup and scope note.
- `src/main/kotlin/**/README.md` files are the low-level code navigation layer for agents working inside a package.

## Repository Map

- `src/main/kotlin/app/`: Ktor bootstrap, API routes, sessions, Telegram auth, bot webhook, scheduler.
- `src/main/kotlin/service/`: gameplay systems, tournaments, special events, shop, referrals, clubs, achievements, quests, payments.
- `src/main/kotlin/db/`: Exposed tables, schema creation, seed and migration helpers.
- `src/main/kotlin/util/`: metrics, RNG helpers, profanity filtering, text sanitization, coin math.
- `src/main/resources/webapp/`: Telegram Mini App frontend and shipped game assets.
- `mobile/android-app/`: nested Android project with its own Gradle setup, mobile auth flows, and shared-backend client shell.
- `mobile/admin-app/`: nested internal Android admin project with saved server profiles, admin API access, tournaments, special events, discounts, and broadcasts.
- `gameplay-stub/`: standalone HTTP client for 50 persistent `bot` profiles; no backend/DB access; read its README before changing the roster or cycle.
- `src/test/kotlin/`: service and route tests.
- `docs/`: product-facing repository materials and showcase assets.

## Key Runtime Facts

- Runtime stack: Kotlin + Ktor + Netty.
- Persistence: Exposed over a Hikari-backed JDBC pool. SQLite remains the local default, while production should use PostgreSQL. Ktor routes should run blocking Exposed work through the bounded DB dispatcher/helper in `db/DbExecution.kt`.
- Mini App auth: `POST /api/auth/telegram` verifies Telegram `initData` before creating an app session.
- Mobile auth: password, Google, and Telegram sign-in can create bearer tokens plus refresh sessions for the Android client, and an authenticated Android profile can link a Telegram account for shared progression across mobile and Telegram surfaces.
- Account deletion: `POST /api/account/delete` deletes the authenticated profile, and the backend also serves public compliance pages at `/privacy`, `/terms`, `/support`, and `/account/delete`.
- Play Billing: `POST /api/shop/{id}/play/complete` is expected to verify Google Play purchase tokens before granting Android `play` entitlements.
- Product surfaces: Telegram Mini App frontend, Telegram bot commands/admin flows, a nested Android player client project, and an internal Android admin app.
- Fishing contract: `/api/hook` reveals the hooked fish and returns `challenge.tapGoal`, `challenge.durationMs`, and `challenge.struggleIntensity`; Telegram Mini App and Android both use the always-on immersive fishing scene rather than a user-selectable Pro mode.
- Admin API: `mobile/admin-app` calls protected `/api/admin/*` endpoints with `ADMIN_API_TOKEN`; `/api/admin/catalog` supplies selectable metrics, fish, event fish, locations, tournament/event prizes, and discountable shop items for admin forms, while `/api/admin/cast-zones` and `/api/admin/locations/{id}/cast-zone` manage polygon cast zones for regular and event locations.
- Special events: `/api/events/current`, `/api/events/previous`, and `/api/events/{id}` expose club events with temporary event locations, club total-weight/count leaderboards, personal top-fish leaderboards, and `EVENT` prizes for Mini App/Android clients; the bot also exposes the active event standings through `/event`.
- Event creation: follow [docs/events/README.md](docs/events/README.md). Choose a specific real place, a short interface-friendly name, and a regionally plausible game fish pool. Exact taxonomy and co-occurrence are optional. Generate each location background as a hand-painted 2D illustration using [RiverKing's visual references](docs/web-art.md#fishing-scenes) and the real site's geography. Exclude photorealistic rendering and compare the result with a game reference at phone size before approval. Reuse catalog fish with their own names and artwork. Each species has one dedicated image. Obtain approval for new content before publication. Both dates use **00:00 UTC**, with explicit `Z` in manifests. Convert to the user's time zone only for display. Use explicit UTC times for new events.
- Android distribution contract: `direct` and `play` share one canonical `applicationId`, one monotonic `versionCode` line, and should be signed with the same release key so users can move from itch.io APK installs to Google Play without reinstalling.
- Unified mobile versioning: both `mobile/android-app/version.properties` and `mobile/admin-app/version.properties` track the same `RIVERKING_VERSION_CODE` / `RIVERKING_VERSION_NAME` pair. The backend version guard (`426 Upgrade Required` via `minSupportedVersionCode` and `requireVersionHeaders`) applies to both player and admin API routes, so both apps must stay in sync with the update policy.
- Android update policy: the backend serves `GET /api/mobile/update` from `src/main/resources/android-update-policy.json`, and all Android API calls — both player and admin — receive `426 Upgrade Required` when `minSupportedVersionCode` or `requireVersionHeaders` makes the installed build unusable.
- Scheduler: background jobs handle auto-fishing, stuck-cast cleanup, and prize/reward distribution.
- [RIV-34](docs/bait-crafting/crafting.md) uses only keepnet units and coins. Keep recipe versions and operation UUIDs stable on retries.
- [RIV-33](docs/bait-crafting/keepnet.md) credits keepnet units once per successful planned cast. Lock the player before changing balances. Never derive inventory from historical catches.
- For the optional server-timed fishing flow see [RIV-32](docs/bait-crafting/cast-plan.md). Keep the plan private except for the agreed bite flag and delay. Never return the fish before a successful hook.
- The experimental bait catalog is off by default. See [RIV-31](docs/bait-crafting/catalog-schema.md) before editing seed inputs, migrating tables, or using the server-only cast store.
- Quests: `GET /api/quests` now returns personal `daily` / `weekly` lists plus a `club` section; club quests are shared across the whole club and are rendered in the bot, Mini App, and Android client.
- Club chat: `/api/club/chat` stores messages and system events in `ClubChatMessages` and is rendered by the Mini App and Android club screens.
- Bot club management: `/club` lets Telegram users create or find clubs, leave with confirmation, and lets presidents/heirs manage members and club settings through inline bot callbacks.
- Android Assets: the mobile project bundles core gameplay assets locally as **WebP** files (converted from PNGs via `mobile/android-app/convert_assets.py`) to reduce traffic.
- Artwork style: follow [the RiverKing scene references](docs/web-art.md#fishing-scenes) and [fish references](docs/web-art.md#fish-illustrations). For every generation attach Heron Island artwork and an early reference from Pond, Swamp, Mountain River or Reservoir for the same asset type. Keep the calm painted look even for predators. Reject threatening grimaces, metallic scales and photographic textures. Compare at phone size before approval. Apply this to both standard and event artwork.
- Fish artwork: keep source files under `src/main/resources/webapp/assets/originals/fish/` and export one square, transparent gameplay PNG per species to `src/main/resources/webapp/assets/fish/`. Only the gameplay export is packaged. Add the species to `FISH_IMAGE_PATHS` in `CatchPresentation.kt`, regenerate the web and Android derivatives, and verify the Mini App, Android catalog, and Telegram `/cast` card all render the same species.
- Fish names: put the Russian noun first and the descriptive adjective after it in every new catalog entry and player-facing label, for example «Лосось атлантический» and «Скумбрия японская». Preserve established names such as «Морской конёк» and «Скат Фалькнера». Correct existing labels through the [shared fish dictionary](docs/fish-names.md), preserving fish IDs, catalog keys and image paths.
- For every new or renamed koi, including event fish, use the exact variety heading from the [JNPA catalog](https://jnpa.info/en/nishikigoi/varieties/). Preserve its spelling, capitalization and hyphens inside `Koi (…)` and use the corresponding Cyrillic transcription inside `Карп кои (…)`. Record the source link and stable asset key in the [koi name table](docs/fish-names.md#кои). Check for duplicates there. Use only catalogued names and keep fin traits in the artwork unless they appear in the heading.
- Observability: `/metrics` exposes Prometheus-style output from `Metrics.kt` and `UserMetrics.kt`.
- Analytics: TG Analytics can be enabled through `TG_ANALYTICS_*` config values.
- GitHub release automation creates or updates a draft `develop -> main` Android release PR after pushes to `develop`, validates the Android update policy, and GitHub Release notes are label-driven through `.github/release.yml`; use `android-force-update` when a release raises `minSupportedVersionCode`.

## First Pass For Any Agent

1. Before editing files, inspect the current branch, working tree, and upstream. Fetch the relevant remote, switch to `develop`, and bring local `develop` up to date with `origin/develop` before starting changes. If `develop` has diverged, rebase or merge according to the repository flow first; never knowingly implement work on a stale branch. Preserve unrelated local changes and untracked files during synchronization.
2. Read [README.md](README.md) for product positioning and public claims.
3. Read [AGENTS.md](AGENTS.md) and [DOCUMENTATION.md](DOCUMENTATION.md) for repo structure and runtime boundaries.
4. Read the package README closest to the area you are about to change:
   - [src/main/kotlin/app/README.md](src/main/kotlin/app/README.md)
   - [src/main/kotlin/service/README.md](src/main/kotlin/service/README.md)
   - [src/main/kotlin/db/README.md](src/main/kotlin/db/README.md)
   - [src/main/kotlin/util/README.md](src/main/kotlin/util/README.md)
5. If the task touches the Android player client, inspect `mobile/android-app/README.md` plus the relevant files under `mobile/android-app/app/src/main/`.
6. If the task touches the internal Android admin app, inspect `mobile/admin-app/README.md` plus the relevant files under `mobile/admin-app/app/src/main/`.
7. If the task touches Android release/distribution, also inspect `docs/android-release.md`.
8. If the task touches frontend behavior, inspect both `src/main/resources/webapp/scripts/app.jsx` and the relevant `tabs/*.js` file.
9. If the task touches bot behavior, inspect both `BotRoutes.kt` and `TelegramBot.kt`.

See [Bait & Crafting controls](docs/bait-crafting/clients.md) for the separate picker, guide, keepnet and workshop.

The [closed HDC test](docs/bait-crafting/staging.md) uses @PoGoVoteBot, a separate
PostgreSQL database and an explicit Telegram ID list. The separate HDC Android APK pairs through a private `/start hdc_android` code and uses the same allowlist. Keep gameplay-stub outside this deployment. Admin access is opt-in with a separate `BAIT_TEST_ADMIN_API_TOKEN`.

## Mandatory Git Workflow

Owner exception for RIV-27 and its Bait & Crafting subtasks only. Work and commit in
the separate `RiverKing-Bait-Crafting` worktree on `feature/bait-crafting`. Keep
the release worktree and `develop` untouched. Integration needs separate owner
approval. The general workflow below remains in effect for other work.

- All implementation work, commits, and pushes must happen on `develop`.
- Before committing or pushing, verify that `git branch --show-current` returns exactly `develop`. If it does not, stop and switch or move the work to `develop`.
- Push only with an explicit `git push origin develop`. Do not push the current branch implicitly.
- Never push `main`, never use a refspec targeting `main`, and never bypass branch protection or required pull requests.
- `main` may change only through the repository's `develop -> main` pull-request flow.
- If work was accidentally started on `main`, move it to an up-to-date `develop` branch before making further edits or publishing commits.

## Token Discipline

- Optimize token usage aggressively: think first, then act.
- Prefer the minimum necessary reads, searches, edits, and tool calls that can confidently solve the task.
- Avoid speculative rewrites, repetitive retries, and exploratory changes when the next correct step can be reasoned out in advance.

## Common Change Paths

### Webapp UI

You usually need to touch:

- `src/main/resources/webapp/scripts/app.jsx`
- one or more files under `src/main/resources/webapp/scripts/tabs/`
- shared components in `src/main/resources/webapp/scripts/components.js`

### API or session flow

You usually need to touch:

- `src/main/kotlin/app/ApiRoutes.kt`
- `src/main/kotlin/app/Sessions.kt`
- `src/main/kotlin/app/TgWebAppAuth.kt`
- `src/main/kotlin/app/AuthService.kt`
- a service under `src/main/kotlin/service/`

Whenever you change a server API contract, treat compatibility verification as mandatory for all client surfaces:

- Telegram bot commands and callbacks
- Telegram Mini App frontend
- Android mobile client

Prefer backward-compatible additions to JSON over renaming or repurposing existing fields, and verify every affected client path before finishing the change.

### Android client

You usually need to touch:

- `mobile/android-app/app/src/main/java/com/riverking/mobile/ui/`
- `mobile/android-app/app/src/main/java/com/riverking/mobile/auth/`
- `mobile/android-app/app/build.gradle.kts`
- `mobile/android-app/README.md`

### Android admin app

You usually need to touch:

- `mobile/admin-app/app/src/main/java/com/riverking/admin/ui/`
- `mobile/admin-app/app/src/main/java/com/riverking/admin/network/AdminApiClient.kt`
- `src/main/kotlin/app/AdminApiRoutes.kt`
- `mobile/admin-app/README.md`

### Game systems

You usually need to touch:

- `src/main/kotlin/service/FishingService.kt`
- a specialized service such as `TournamentService.kt`, `QuestService.kt`, `ClubQuestService.kt`, `ClubService.kt`, `AchievementService.kt`, or `ReferralService.kt`
- possibly `src/main/kotlin/db/Tables.kt`

### Bot or admin flows

You usually need to touch:

- `src/main/kotlin/app/BotRoutes.kt`
- `src/main/kotlin/app/TelegramBot.kt`
- relevant services and DB tables for persistence

### Persistence or schema

Read first:

- `src/main/kotlin/db/Tables.kt`
- [src/main/kotlin/db/README.md](src/main/kotlin/db/README.md)

Seed data and schema compatibility matter because the Mini App and bot both depend on the same tables and seeded content.

## Update Rules

- If you change the public product promise, update `README.md`.
- If you change repository positioning for GitHub/About, update `docs/github-about.md`.
- If you change the product scope or operating model, update `docs/product-overview.md`.
- If you change package structure or runtime surfaces, update `AGENTS.md` and the nearest package README.
- If you change a server API contract, verify compatibility across Telegram bot flows, the Telegram Mini App, and the Android client before closing the task. Prefer additive response changes over breaking field changes.
- If you change backend or Android code that can affect the Android client, explicitly check whether the new code remains compatible with the previous released Android version. If the old Android client cannot safely keep using the backend, update `src/main/resources/android-update-policy.json` in the same block of work: raise `minSupportedVersionCode`, set `requireVersionHeaders` when legacy clients without version headers must also be blocked, and write player-facing release notes. Do this immediately rather than leaving the decision to a later human release step.
- When `minSupportedVersionCode` or `latestVersionCode` is raised in `android-update-policy.json`, update **both** `mobile/android-app/version.properties` and `mobile/admin-app/version.properties` to match. Both mobile apps share one monotonic version line and are subject to the same backend version guard.
- If you change GitHub release automation or PR labeling rules, update `docs/android-release.md`, the relevant `.github/workflows/*.yml`, and `.github/release.yml` / `.github/labeler.yml` as needed so the documented release flow stays current.
- After each completed block of work, create a separate commit if there are changes to save so the history remains complete and incremental. Do not batch multiple finished tasks into one opaque commit.
- Keep public claims honest: do not describe flows, admin tooling, or analytics that the code does not actually support.
- Treat `docs/screenshots/` as showcase assets. Refresh them when the visible product surface changes in a meaningful way.
