# Gameplay bot HTTP client

Independent Gradle application that controls 50 persistent player accounts exclusively through the RiverKing server HTTP API. The module has no backend project dependency, game services, SQL/JDBC drivers, database credentials or Telegram/admin token at runtime.

Server integration tests consume the thin `testApiElements` / `test-api` JAR. The normal executable `jar` still bundles the HTTP client's runtime dependencies for deployment. Do not put that executable JAR on the server test classpath: its embedded libraries lack their original manifest metadata and break Kotlin serialization compilation.

When the profile advertises `serverBites`, bots [check crafting every cycle](../docs/bait-crafting/bots.md) and randomly select stocked bait rated green or yellow for their current location. The server waits for the plan and can return `NO_BITE` or `CANCELLED` in addition to caught and escaped. See [RIV-32](../docs/bait-crafting/cast-plan.md).

## Server boundary and authorization

The backend owns `service/GameplayBotAccounts.kt`: 25 Russian and 25 English conversational nicknames, `registration_source=bot`, and stable `AuthIdentities(provider=gameplay-stub, subject=v1-01…v1-50)` entries. The protected operator endpoint `POST /api/admin/gameplay-bots/sessions` creates missing profiles or reuses existing ones with all progression intact, then issues ordinary access/refresh sessions. Only the deploy operator calls it; the client receives just those sessions in `accounts.json`.

The client applies the varied nickname catalog in `BotNicknames.kt` through `/api/nickname`: 25 Russian and 25 English handles, short phrases, nicknames and emoji combinations. This setup pass updates all existing profiles before fishing starts and saves successful changes, so restarts do not repeat the renames. Profile IDs, languages and progression stay intact. For example: `🎣 Лёха`, `поплавОК`, `Не клюёт 😅`, `mikey.exe`, `404 Fish Not Found`, `🦆 QuackAttack`.

`POST /api/bot/cast` requires an authenticated player with both the server-owned `gameplay-stub` identity and registration source `bot`. Anonymous callers, ordinary player sessions, admin tokens and spoofed client headers do not grant access. The server executes the Telegram `/cast` behavior: consumes bait, waits 5–30 seconds, applies the normal hook/escape rules and finalizes the catch. The client does not call hook/finalize endpoints or simulate taps. Existing Android, Mini App and Telegram contracts remain unchanged.

All HTTP requests pass through the main server metrics. Casts increment `cast_total`, `hook_total`, `fish_caught_total`, `catch_weight_kg` and `bot_cast_total` and `bot_cast_outcome_total`. New paths appear in `api_call_total` and request status/duration metrics. Registration gauges show source `bot`.

## Cycle

Strictly one account at a time in the existing alternating Russian/English roster order: finish the full cycle, including the server's 5–30-second cast wait, then immediately move to the next eligible account. After the roster ends, return to its beginning. Failed cycles also move on without an additional pause. Operators can configure an optional pause with `STUB_ACCOUNT_PAUSE_SECONDS`. All 50 existing profiles are reused.

`BotSchedule.kt` assigns fixed shifts by stable slot order, alternating Russian and English profiles before partitioning:

| Positions in alternating roster | Accounts | Daily window (server time) |
| --- | --- | --- |
| 1–5 | 5 | 24/7 |
| 6–20 | 15 | 09:00–17:00 |
| 21–35 | 15 | 17:00–01:00 |
| 36–50 | 15 | 01:00–09:00 |

Start times are inclusive and end times exclusive. All three shifts are eight hours, with no gaps or overlaps: exactly 20 accounts are eligible at any time (five permanent and fifteen on shift). Membership survives restarts and reordered session files. The worker checks the current time before every account; inactive accounts make no cycle HTTP calls and incur no pause. An already started cycle finishes after its window closes. `--once` visits eligible accounts once. Group membership is logged at startup; cycle logs include the group and the heartbeat includes the active-account count and a separate no-bite count.

`STUB_SCHEDULE_TIME_ZONE` explicitly defaults to UTC; if the game server's time zone changes, update this setting to match it.

1. Read `/api/club`; if absent, search and join an eligible existing club.
2. Claim prizes, referral rewards, daily bait and available achievements through ordinary player endpoints; load quests (their rewards are automatic).
3. Read `/api/me` and move to the next location in server order (active event first, then regular locations). Missing/locked next location wraps to the first accessible location. Expired/locked events fall back through the updated server list.
4. For `serverBites`, the first active cycle loads `/api/crafting/recipes` and refreshes it hourly for the entire worker. Share only public recipe rules and location forecasts. Cache forecasts for one hour per language from `/api/guide` and `/api/guide/event-locations`, matching by location ID after travel. Read this player's categories from the workshop response or `/api/keepnet/inventory`. Check eligible green or yellow batches locally and submit at most one `/api/crafting/execute` order of up to 1–3 batches per profile. Buy a basic coin pack only if no suitable recipe is feasible and no suitable basic bait remains. Require a matching pack item. Choose randomly from stocked baits with a `good` or `moderate` forecast, including freshly crafted bait. Skip the cast if none qualify. Use `/api/lure/{id}` to change the selection. On older servers only, keep the legacy location compatibility check via `/api/guide`. Both modes use the existing six coin packs, largest affordable first.
5. Make one `POST /api/bot/cast` request and wait for the server result. Busy profiles and profiles with no usable stock after crafting and shopping skip the attempt. Catches contribute to normal tournament and club-event standings.

The client refreshes expired access tokens through `/api/auth/refresh` and atomically saves rotated sessions. Mutation requests are not retried after ambiguous transport failures. It reads the server compatibility policy and supplies the required API version header. A file lock in the persistent state directory prevents concurrent clients using the same state.

## Configuration and run

| Variable | Default | Meaning |
| --- | --- | --- |
| `STUB_SERVER_URL` | required | Game server URL |
| `STUB_ACCOUNT_PAUSE_SECONDS` | `0` | Pause after each completed/failed cycle, 0–3600 seconds; 0 disables the pause |
| `STUB_SCHEDULE_TIME_ZONE` | `UTC` | IANA time zone for daily shifts; must match the game server's time zone |
| `STUB_STATE_DIR` | `/data/gameplay-stub` | `accounts.json`, process lock and heartbeat |

Keep `accounts.json` private: it contains player sessions. No admin token is needed by the running client. If refresh sessions expire, stop the client, remove/securely archive the old session file and provision new sessions via the deployment script; this reuses the same 50 profiles.

```bash
./gradlew :gameplay-stub:test
STUB_SERVER_URL=https://riverking.tg-games.com STUB_STATE_DIR=/path/to/state ./gradlew :gameplay-stub:run
# --once processes the roster once; --health checks the heartbeat.
```
