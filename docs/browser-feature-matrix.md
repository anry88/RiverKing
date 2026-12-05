# Browser feature matrix

Source of truth for which RiverKing surfaces a website profile can use. The
server, not the client, decides availability. `GET /api/me` returns the same
information in `capabilities`, so UI code should render from that block instead
of guessing from headers, user agents, or client-side flags.

## Credentials and shared profile

| Surface | Credential | Shop payment methods |
| --- | --- | --- |
| Telegram Mini App | `AppSession` cookie | coins, Telegram Stars |
| Android app | Bearer access token + refresh session | coins, Google Play Billing |
| Website / desktop browser | host-only `rksid` browser session | coins only |

All three credentials resolve to the same `Users.id`. A profile created on the
website can sign in on Android with the same login and password, and a profile
created on Android can sign in on the website. Progress, inventory, clubs, and
referrals are shared.

Website auth endpoints:

- `POST /api/browser/auth/password/register`
- `POST /api/browser/auth/password/login`
- `POST /api/browser/auth/google` (Google Identity Services idToken)
- `POST /api/browser/auth/google-oidc/start` + `GET /api/browser/auth/google-oidc/callback` (official Google web OIDC: server-side code exchange, PKCE S256, one-time state, nonce, RS256 signature + claims validation, verified `sub`; existing `provider="google"` Android identity opens same profile; email match alone does not link; `GOOGLE_OIDC_ENABLED` + `GOOGLE_OIDC_CLIENT_ID`/`GOOGLE_OIDC_CLIENT_SECRET`; `google_oidc_disabled` when off)
- `POST /api/browser/auth/telegram/start` → official Telegram Login OIDC (Authorization Code + PKCE S256, one-time state, server-side RS256 ID-token validation against Telegram JWKS; verified `sub` mapped to the same profile; new Telegram users go through normal onboarding)
- `POST /api/browser/auth/telegram/link/start` → OIDC linking to the current profile; callback `GET /api/browser/auth/telegram/callback` is one-time and bound to the initiating browser + profile; conflicting Telegram ID returns `telegram_already_bound` + `oidc_conflict=1` (no auto-merge; offer sign-in to the linked profile)
- `GET /api/browser/session` (restore / inspect the current session)
- `POST /api/browser/logout`, `POST /api/browser/logout-all`

Password login is throttled per normalized login by `LoginAttemptLimiter`.
After `AUTH_LOGIN_MAX_ATTEMPTS` failures inside `AUTH_LOGIN_WINDOW_MINUTES` the
endpoint answers `429` with `Retry-After` and `{"error":"too_many_attempts"}`.
A successful login clears the counter. The browser and Android password routes
share this budget, so switching surfaces does not reset it.

## Feature availability

Legend: ✅ available, ➖ not applicable / hidden, 🔒 requires a linked Telegram
identity.

| Feature | Profile without Telegram | Profile with linked Telegram | Server enforcement |
| --- | --- | --- | --- |
| Onboarding / nickname | ✅ `needsNickname` until `POST /api/nickname` | ✅ | `POST /api/nickname` validates and sanitizes the nickname |
| Fishing loop | ✅ | ✅ | `/api/start-cast`, `/api/hook`, `/api/cast` |
| Locations, guide, ratings | ✅ | ✅ | shared profile endpoints |
| Shop for coins | ✅ | ✅ | `/api/shop/{id}/coins` |
| Shop for Telegram Stars | ➖ | ➖ on browser, ✅ in Mini App | `POST /api/shop/{id}` rejects browser sessions with `403 payment_method_unavailable` |
| Google Play Billing | ➖ | ➖ on browser, ✅ in Android | `POST /api/shop/{id}/play/complete` rejects browser sessions |
| Tournaments | ✅ | ✅ | `/api/tournament*` |
| Special events | ✅ | ✅ | event locations unlock by club membership, not Telegram |
| Clubs and club chat | ✅ | ✅ | `/api/club*` |
| Quests | ✅ | ✅ | `/api/quests` |
| Achievements | ✅ | ✅ | `/api/achievements*` |
| Referrals | ✅ | ✅ | `GET/POST /api/referrals`; the link is shared, the channel decides the invite copy |
| Link Telegram | ✅ `capabilities.linkTelegram` | ➖ already linked | `POST /api/auth/telegram/link/start` + status polling, or `POST /api/browser/auth/telegram/link/start` (Telegram Login OIDC) |
| Telegram notifications | ➖ | ✅ | bot-delivered only |
| Share catch card to Telegram | ➖ | ✅ | `POST /api/catches/{id}/send` returns `403 telegram_only` without `Users.tgId` |
| Telegram bot commands | ➖ | ✅ | bot webhook requires a Telegram identity |
| Account deletion | ✅ | ✅ | `POST /api/account/delete` deletes only the authenticated profile, its sessions, and its own progression |

The `capabilities` object in `GET /api/me` mirrors these rules:

```json
{
  "play": true,
  "clubs": true,
  "tournaments": true,
  "events": true,
  "quests": true,
  "achievements": true,
  "referrals": true,
  "linkTelegram": true,
  "telegramNotifications": false,
  "shareCatchToTelegram": false,
  "shop": ["coins"]
}
```

`shop` contains `coins` for every authenticated profile, adds
`telegram_stars` only for a Telegram Mini App session, and adds `play` only for
an Android bearer session. A browser session always receives `["coins"]`, even
when the profile has a linked Telegram identity.

## Session behaviour expected by the website

- Reloading the page calls `GET /api/browser/session`; a live `rksid` cookie
  restores the profile without re-entering the password.
- The idle deadline slides on activity up to the absolute deadline. When either
  deadline passes, the server returns `401 browser_session_required` on game
  calls and the UI must ask for a fresh sign-in.
- Every state-changing browser call needs the `Origin` allow-list match and the
  `X-CSRF-Token` returned by `/api/browser/session`.
- Signing in rotates the pre-login cookie, so an anonymous cookie cannot be
  reused after authentication.
- Loss of network during a confirmed catch does not lose the catch: the result
  is finalized server-side by `/api/cast`, and a reload reads it from the same
  profile.
