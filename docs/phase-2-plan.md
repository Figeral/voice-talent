# Phase 2 Implementation Plan: Public Showcase, Paid Voting (Tranzak) & Top-25 Qualification

## 1. Scope
1. **Public Showcase of the 40 Selected Candidates** (`status = selected`)
2. **Paid Public Voting** via **Tranzak Mobile Money** (`100 FCFA / vote`, minimum **10 votes = 1,000 XAF**)
3. **60% Public / 40% Jury Scoring & Top-25 Selection** (advancing 25 of 40 candidates to the next round)

---

## 2. Data Model Additions

### 2.1 `VotePayment` (`vote_payments` table)
Tracks each Mobile Money vote purchase & confirmation:
- `id` (UUID PK)
- `applicationId` (UUID, FK → `applications.id`)
- `voteCount` (int, `>= 10`)
- `unitPriceXaf` (int, `100`)
- `amountXaf` (int, `voteCount * 100`)
- `payerPhone` (String, normalized `2376XXXXXXXX` for Tranzak)
- `mchTransactionRef` (String, unique, e.g. `VT-VOTE-<shortId>`)
- `tranzakRequestId` (String, nullable until Tranzak responds, indexed/unique)
- `status` (`PENDING`, `SUCCESS`, `FAILED`)
- `failureReason` (String, nullable)
- `createdAt`, `confirmedAt` (Instant)
- `@Version` (long, optimistic lock / idempotency guard)

### 2.2 Candidate Round / Qualification Tracking
- Option A: Add `RegistrationStatus.qualified_round_2` (or `phase2_qualified`) **or** add a `competitionRound` / `qualifiedForNextRound` boolean on `CandidateApplication` so `status = selected` remains intact for dossier tracking while round progression is tracked cleanly.
- Recommendation: Add `qualifiedRound2` (`boolean`, default `false`) + `round2QualifiedAt` (`Instant`) on `CandidateApplication` (keeps `/suivre-mon-dossier` status enum backward-compatible while supporting Top-25 advancement).

---

## 3. Public Endpoints

### 3.1 Candidate Showcase
- **`GET /api/candidates`**
  - Returns the 40 `selected` candidates (never exposing private fields like `phone`, `email`, `birthDate`, `contactName`, `contactPhone`, `district`).
  - Public fields: `id`, `dossierNo`, `displayName` (`stageName` or `firstName`), `musicGenre`, `songTitle`, `musicBackground`, `socialLinks`, `photoUrl` (signed), `presentationUrl` (signed), `confirmedVotes`.
  - Optional query params: `genre`, `q`, `sort` (`votes` | `dossier`).
- **`GET /api/candidates/{id}`**
  - Returns a single `selected` candidate's public profile + `confirmedVotes`.

### 3.2 Public Voting & Payment Status
- **`POST /api/votes`**
  - Request: `{ "candidateId": "<uuid>", "voteCount": 10, "payerPhone": "6 71 23 45 67" }`
  - Validations:
    1. Voting window is open (`app.voting.enabled=true` and `opensAt <= now <= closesAt`).
    2. Target candidate exists and has `status == selected`.
    3. `voteCount >= 10` (configurable `app.voting.min-votes=10`, `app.voting.unit-price-xaf=100`).
    4. `payerPhone` is a valid Cameroon mobile number (normalized to `2376XXXXXXXX`).
  - Server computes `amountXaf = voteCount * 100`, creates `VotePayment` (`PENDING`), calls Tranzak `create-mobile-wallet-charge`, stores `tranzakRequestId`, and returns `201 Created`:
    `{ "paymentId": "<uuid>", "mchTransactionRef": "...", "status": "PENDING", "amountXaf": 1000, "voteCount": 10 }`.
- **`GET /api/votes/{paymentId}`**
  - Allows the frontend to poll payment status (`PENDING` → `SUCCESS` / `FAILED`) after the user approves the MoMo/OM prompt on their phone.

### 3.3 Tranzak Webhook (Push)
- **`POST /api/payments/webhook/tranzak`** (permitted in `SecurityConfig`)
  - Authenticates `authKey` (`data.authKey`, `data.links.authKey`, or `Authorization` header) using constant-time `MessageDigest.isEqual` against `TRANZAK_WEBHOOK_AUTH_KEY` (no secret values logged or returned on `403`).
  - Parses `resource` (with root fallback), matches `VotePayment` by `requestId` or `mchTransactionRef`.
  - Inside a transaction with pessimistic lock: if already `SUCCESS` or `FAILED`, returns `200 OK` immediately (idempotent).
  - Maps `SUCCESSFUL` / `SUCCESS` / `COMPLETED` → `SUCCESS` (sets `confirmedAt`); `FAILED` / `FAILURE` / `REJECTED` → `FAILED`; `PENDING` / `PROCESSING` / `INITIATED` → no-op `200 OK`.

---

## 4. Tranzak Client & Background Sync (Pull Fallback)

### 4.1 `TranzakClient` (`@Service`)
- Uses Spring `RestClient` with 10s connect/read timeouts.
- **Thread-safe singleton token caching**: caches Bearer token + `expiresAt`, refreshing only within 10 minutes of expiry (`POST /auth/token`).
- Methods:
  - `createMobileWalletCharge(phone237, mchTransactionRef, amountXaf, description)` → `POST /xp021/v1/request/create-mobile-wallet-charge`
  - `checkTransactionStatus(requestId)` → `GET /xp021/v1/request/details?requestId=...`

### 4.2 `VotePaymentSyncScheduler` (`@EnableScheduling`)
- `@Scheduled(fixedDelay = 30_000)` polls all `VotePayment` rows in `PENDING` status (e.g. older than 10s, younger than 24h) via `checkTransactionStatus(tranzakRequestId)`.
- Uses the same transactional, locked state-transition method as the webhook so webhook + scheduler never race or double-count.

---

## 5. Scoring (60% Public / 40% Jury) & Top-25 Advancement

### 5.1 Score Formula
For each of the 40 `selected` candidates:
- `confirmedVotes` = `SUM(voteCount)` where `status = SUCCESS`
- `publicScore` = `maxVotes > 0 ? (confirmedVotes / (double) maxVotes) * 100.0 : 0.0`
- `juryScore` = average of `ApplicationReview.score` (`0–100`) for that candidate (`0.0` if no reviews yet)
- `finalScore` = `0.60 * publicScore + 0.40 * juryScore`

### 5.2 Ranking & Tie-Breaker
Sort descending by:
1. `finalScore`
2. `juryScore` (tie-breaker 1 per `/concours`)
3. `confirmedVotes` (tie-breaker 2 per `/concours`)
4. `dossierNo` ascending (deterministic fallback)

Top `25` (`rank <= 25`) qualify for the next round.

### 5.3 Admin Endpoints (`/api/admin/phase2/**`, `ADMIN` Basic Auth)
- **`GET /api/admin/phase2/standings`** — live leaderboard of all 40 candidates (`rank`, `confirmedVotes`, `publicScore`, `juryScore`, `finalScore`, `qualifiedPreview`, `qualifiedRound2`).
- **`POST /api/admin/phase2/advance`** — explicitly locks in the top 25 candidates (`qualifiedRound2 = true`) and logs `ApplicationStatusHistory` entries.

---

## 6. Configuration & Environment Variables

New properties in `application.properties`, `compose.yaml`, and `.env.example`:
- `VOTING_ENABLED` (`true`/`false`), `VOTING_OPENS_AT`, `VOTING_CLOSES_AT`, `VOTING_MIN_VOTES` (`10`), `VOTING_UNIT_PRICE_XAF` (`100`), `PHASE2_QUALIFYING_COUNT` (`25`)
- `TRANZAK_BASE_URL` (`https://dsapi.tranzak.me` or `https://sandbox.dsapi.tranzak.me`)
- `TRANZAK_APP_ID`, `TRANZAK_APP_KEY`, `TRANZAK_WEBHOOK_AUTH_KEY`
