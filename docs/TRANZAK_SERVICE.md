# Tranzak Payment Service Implementation

This document describes how the **Tranzak** mobile money payment integration is implemented in `ubuntux-back`, covering configuration, outbound API calls, payment initiation, webhook handling, and background status synchronization.

---

## 1. Architecture Overview

Tranzak handles Cameroon Mobile Money (`XAF`, MTN / Orange Money) charges. Payment confirmation uses a **dual-path design**:
1. **Primary (Push):** Tranzak sends an asynchronous HTTP `POST` webhook to `/api/payments/webhook/tranzak/`.
2. **Fallback (Pull):** A Celery Beat worker polls Tranzak every **30 seconds** for any `MobileMoneyPayment` still in `PENDING` status.

```mermaid
sequenceDiagram
    participant Client
    participant Backend as Django API
    participant Tranzak as Tranzak API (dsapi.tranzak.me)
    participant Worker as Celery Beat (30s)

    Client->>Backend: Submit MOBILE_MONEY payment
    Backend->>Tranzak: POST /auth/token (appId, appKey)
    Tranzak-->>Backend: Bearer token + expiresIn
    Backend->>Tranzak: POST /xp021/v1/request/create-mobile-wallet-charge
    Tranzak-->>Backend: { requestId, ... }
    Backend->>Backend: Save MobileMoneyPayment (reference=requestId, status=PENDING)
    Backend-->>Client: 200 OK (Transaction stays INITIATED)

    alt Webhook Delivery (Primary)
        Tranzak->>Backend: POST /api/payments/webhook/tranzak/ (authKey + resource)
        Backend->>Backend: Verify authKey, update Payment & Transaction -> PENDING
        Backend-->>Tranzak: 200 OK
    else Background Sync Fallback (Every 30s)
        Worker->>Tranzak: GET /xp021/v1/request/details?requestId=...
        Tranzak-->>Worker: Live status
        Worker->>Backend: Update Payment & Transaction -> PENDING
    end
```

---

## 2. Configuration & Environment Variables

Configured in `ubuntux_back/settings.py` (lines 493–498) and `.env`:

| Variable | Default / Example | Purpose |
| :--- | :--- | :--- |
| `TRANZAK_BASE_URL` | `https://dsapi.tranzak.me` (prod) / `https://sandbox.dsapi.tranzak.me` (sandbox) | Base URL for all outbound Tranzak API calls. Falls back to `TRANZAK_SANDBOX_URL` or `https://api.tranzak.me`. |
| `TRANZAK_SANDBOX_URL` | `https://api.sandbox.tranzak.me` | Fallback URL if `TRANZAK_BASE_URL` is unset. |
| `TRANZAK_APP_ID` | `apwr...` | Application ID from the Tranzak Developer Portal (`biz.tranzak.net`). |
| `TRANZAK_APP_KEY` | `PROD_...` / `SAND_...` | Secret application key used to mint Bearer tokens. |
| `TRANZAK_CALLBACK_URL` | `https://{DOMAIN}/api/payments/webhook/tranzak/` | Reference callback URL defined in settings (registered in the Tranzak portal). |
| `TRANZAK_WEBHOOK_AUTH_KEY` | `<portal-generated-key>` | Shared secret read directly via `os.environ.get("TRANZAK_WEBHOOK_AUTH_KEY")` in the webhook view to authenticate incoming callbacks. |

---

## 3. Core API Client (`TranzakAPI`)

**File:** `payments/services/tranzak.py`  
**Logger:** `tranzak_api`

All HTTP requests use `requests` with a **10-second timeout** and convert `ConnectionError`, `Timeout`, `SSLError`, `HTTPError`, `RequestException`, and `success: false` API responses into DRF `ValidationError` exceptions.

### 3.1 Authentication (`_get_access_token`)
- **Endpoint:** `POST {TRANZAK_BASE_URL}/auth/token`
- **Payload:**
  ```json
  {
    "appId": "<TRANZAK_APP_ID>",
    "appKey": "<TRANZAK_APP_KEY>"
  }
  ```
- **Caching:** Stores `self.token` and `self.token_expiry = time.time() + data["data"]["expiresIn"]` in memory on the `TranzakAPI` instance and reuses the token until **600 seconds (10 minutes)** before expiry.

### 3.2 Create Mobile Wallet Charge (`create_mobile_wallet_charge`)
- **Endpoint:** `POST {TRANZAK_BASE_URL}/xp021/v1/request/create-mobile-wallet-charge`
- **Headers:** `Authorization: Bearer <token>`, `Content-Type: application/json`
- **Payload:**
  ```json
  {
    "mobileWalletNumber": "2376XXXXXXXX",
    "mchTransactionRef": "<custom_id>-<6-char-uuid>",
    "amount": 5000,
    "currencyCode": "XAF",
    "description": "Payment for transaction <custom_id>",
    "payerNote": ""
  }
  ```
- **Returns:** `data["data"]` (contains `requestId`, which is persisted as `MobileMoneyPayment.reference`).

### 3.3 Transfer to Mobile Wallet (`transfer_to_mobile_wallet`)
- **Endpoint:** `POST {TRANZAK_BASE_URL}/xp021/v1/transfer/to-mobile-wallet`
- **Headers:** `Authorization: Bearer <token>`, `Content-Type: application/json`
- **Payload:**
  ```json
  {
    "amount": "5000",
    "currencyCode": "XAF",
    "description": "",
    "customTransactionRef": "<ref>",
    "payeeAccountId": "<payee_account_id>",
    "payeeAccountName": "<payee_account_name>",
    "payeeNote": ""
  }
  ```
- **Returns:** `data["data"]`
- *Note:* Implemented in `TranzakAPI`, currently not invoked elsewhere in the codebase.

### 3.4 Check Transaction Status (`check_transaction_status`)
- **Endpoint:** `GET {TRANZAK_BASE_URL}/xp021/v1/request/details?requestId=<request_id>`
- **Headers:** `Authorization: Bearer <token>`
- **Returns:** Raw status string `data["data"]["status"]` (e.g., `SUCCESSFUL`, `FAILED`, `PENDING`).

---

## 4. Payment Initiation Flow

**File:** `transactions/serializers.py` (lines 384–440)  
**Model:** `MobileMoneyPayment` in `payments/models.py`

When a transaction is updated with `payment_type == "MOBILE_MONEY"`:
1. **Phone Normalization:** Strips `+` and spaces. If the number is 9 digits starting with `6`, prefixes `237` (Cameroon country code).
2. **External Reference:** Generates `f"{instance.custom_id}-{uuid.uuid4().hex[:6]}"` as `mch_transaction_ref`.
3. **Charge Request:** Calls `TranzakAPI().create_mobile_wallet_charge(...)`.
4. **Persistence:** Extracts `requestId` from the response, saves a `MobileMoneyPayment` with:
   - `reference = requestId`
   - `status = "PENDING"`
   - `transaction = instance`
5. **Transaction State:** Unlike `MANUAL_DEPOSIT`, the parent `Transaction` remains in `INITIATED` until the user approves the mobile money prompt and confirmation arrives via webhook or background sync.

---

## 5. Webhook Handler

**Route:** `POST /api/payments/webhook/tranzak/` (`payments/urls.py`, name: `tranzak-webhook`)  
**View:** `TranzakWebhookView` in `payments/views.py` (lines 229–412)  
**Auth/Permissions:** `authentication_classes = []`, `permission_classes = [permissions.AllowAny]`

### 5.1 `authKey` Verification
Reads `TRANZAK_WEBHOOK_AUTH_KEY` from `os.environ`. If set and **not** equal to the placeholder `'your_generated_auth_key_here'`, it extracts the incoming key in this priority order:
1. Root JSON field: `data.get("authKey")`
2. Nested links field: `data.get("links", {}).get("authKey")`
3. `Authorization` HTTP header (stripping `Bearer ` if present)

If the extracted key does not match `expected_auth_key`, the view writes headers and payload to `/tmp/tranzak_webhook_debug.log` and returns `403 Forbidden`.

### 5.2 Payload Parsing & Status Mapping
Tranzak wraps payment fields inside `data["resource"]` (the view falls back to root `data` if `resource` is absent):
- **Lookup key:** `requestId` or `mchTransactionRef` → matched against `MobileMoneyPayment.objects.get(reference=...)`.
  - If not found, returns `200 OK` (`{"error": "Payment not found"}`) so Tranzak stops retrying.
- **Status normalization:**
  - `SUCCESSFUL`, `SUCCESS`, `COMPLETED` → `SUCCESS`
  - `FAILED`, `FAILURE`, `REJECTED` → `FAILED`
  - `PENDING`, `PROCESSING`, `INITIATED` → `PENDING` (acknowledged with `200 OK`, no state change)

### 5.3 Side Effects on State Transition
- **On `SUCCESS`:**
  1. Sets `payment.status = "SUCCESS"` and saves.
  2. Transitions parent `transaction.status` to `"PENDING"` (awaiting validator approval) and logs a `TransactionStatus` entry.
  3. Invalidates Redis/Django caches: `transaction_detail_{id}`, `transactions_list_*`, `user_dashboard_{sender_id}`.
  4. Sends in-app notifications to the sender (`info`) and all active `VALIDATOR` accounts for `transaction.recipient_country` (`warning`).
- **On `FAILED`:**
  1. Sets `payment.status = "FAILED"` and saves.
  2. Logs a `TransactionStatus` entry keeping the current transaction status.
  3. Invalidates the same cache keys.

---

## 6. Background Sync Worker (Fallback)

**Task:** `payments.tasks.sync_pending_payments_worker` (`payments/tasks.py`)  
**Schedule:** Every **30 seconds** via Celery Beat (`ubuntux_back/celery.py`, key `sync-pending-payments-every-30s`)

1. Queries all `MobileMoneyPayment` rows where `status="PENDING"` and `reference` is not null.
2. Instantiates a single `TranzakAPI()` client (reusing its Bearer token across the batch).
3. Calls `check_transaction_status(payment.reference)` for each payment.
4. Applies the same status normalization, `Transaction` transition to `PENDING`, `TransactionStatus` logging, cache invalidation, and sender/validator notifications as the webhook handler.

---

## 7. Operational Notes & Hardening Recommendations

1. **Set a Real `TRANZAK_WEBHOOK_AUTH_KEY`:** Leaving it as `your_generated_auth_key_here` disables webhook authentication entirely (`payments/views.py:252`).
2. **Remove Secret Leakage on `403`:** `payments/views.py:285-290` currently returns `"expected": expected_auth_key` in the JSON error response and logs it to the application log and `/tmp/tranzak_webhook_debug.log`. Remove those fields and use `hmac.compare_digest` for constant-time comparison.
3. **Webhook Idempotency:** If Tranzak retries a `SUCCESS` webhook (or races with the 30s Celery worker), `TranzakWebhookView` will re-create `TransactionStatus` history entries and re-send notifications. Guard transitions with `if payment.status == status_val: return Response(...)` inside a `transaction.atomic()` block with `select_for_update()`.
4. **Shared Token Caching:** `TranzakAPI` caches its Bearer token on `self`, so each new request creates a fresh `TranzakAPI()` instance and calls `/auth/token` again. Storing the token in Django's `cache` (e.g., Redis) avoids redundant auth calls under load.
