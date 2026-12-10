# Recoverable fishing requests (RIV-58/59)

The v2 routes share the existing fishing rules. They do not define new odds, an early fish reveal, or a new no-bite outcome. The legacy API keeps its old JSON and cannot complete or clear an active v2 cast.

| Request | Replay contract |
| --- | --- |
| `POST /api/fishing/v2/start` | JSON: `operationId` (UUID), `issuedAtMs` (client epoch ms), and optional `artHint`. A repeat with the identical command returns the same server-assigned `castId` and start result. Keep the client UUID and original timestamp together; never regenerate them for a retry. |
| `POST /api/fishing/v2/{castId}/hook` | Existing hook fields. A replay returns the stored hook result or rejects a conflicting body. |
| `POST /api/fishing/v2/{castId}/finish` | Existing finalize fields. A replay returns the stored result, rather than applying lure/catch/coin/quest/leaderboard changes again. |
| `GET /api/fishing/v2/{castId}` | Read-only private state (`waiting`, `hooked`, `escaped`, `finalized`, or `expired`); other accounts get 404. The hooked fish is absent before a successful hook. |

The user row serializes concurrent commands. The game update and its receipt commit in one PostgreSQL transaction. A fresh opt-in cast survives app-server restart; expired ones use the existing stale-cast restoration policy. The active window is two minutes from the last accepted phase. Receipts expire after 24 hours and are pruned hourly. A previously unseen start command must be recent (five minutes, with two minutes of tolerance for a fast client clock). A materially different command for the same recorded identity is rejected, not replayed.

On the web, `DURABLE_FISHING_WEB_ENABLED=true` opts the compiled client into v2. The open page keeps the original command across a network interruption. A second consecutive failure shows a quiet spinner and retries use the same command. After reopening, the same account can recover a pending finish from local storage, with session storage as a fallback where persistent storage is unavailable. The client reads the server state first, shows an existing receipt, or resends the original finish only if the same cast is still hooked. The stored entry contains the owner, cast ID, exact command and timestamp. Legacy mutations do not retry. Browser mutations use the existing Origin/CSRF guard.

Both Android channels use this same protocol when `/api/me` advertises `capabilities.recoverFishing`. Older backends omit the field and the app uses their existing cast endpoints. Direct Debug can still select the protocol explicitly against a test backend with `-PRIVERKING_DURABLE_FISHING_V2=true`. Before sending a finish, Android stores the owner ID, cast ID, exact finish parameters and time in the encrypted session store. After process restart it restores the profile and reads the cast state first. It displays a finalized receipt without another write, or resends the saved finish only for the same hooked cast. An interrupted profile request leaves the saved session and finish command in place.

Verification: use a disposable PostgreSQL database named `rk_riv58_qa` bound to loopback and an isolated synthetic player. Run `service.DurableFishingPostgresTest` with `RIV58_TEST_JDBC` and `RIV58_TEST_PASSWORD`. It exercises rollback, simultaneous identical finalizations, restart while waiting and after finalization, and cross-account denial. Also run `app.AuthRoutesTest.*durable fishing*` and `src/main/web-build/test-fishing-network.cjs` with the compiled client.
