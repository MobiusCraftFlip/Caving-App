# Calls and SMS from aeroplane mode

Underground, the phone stays in aeroplane mode. Searching for signal in a cave drains the
battery quickly. Calls and texts are still needed, typically near the entrance or for a call-out.

## Why it's "guided manual"

A normal app **can't** switch aeroplane mode; that needs system privileges. So the app:

1. tells the user to turn aeroplane mode off from Quick Settings (which works on the lock
   screen on most phones; the checklist covers Samsung's setting that blocks it),
2. watches for signal,
3. sends queued texts automatically the moment there is service,
4. reminds the user to turn aeroplane mode back on.

## RadioStatus

`comms/RadioStatus.kt` exposes two cold flows. They only listen while something collects them:

| Flow | Source |
|---|---|
| `airplaneMode()` | `ContentObserver` on `Settings.Global.AIRPLANE_MODE_ON` |
| `state()` | the above, combined with `TelephonyCallback` (API 31+) or `PhoneStateListener` for service state and signal bars |

`RadioState(airplane, inService, bars)`:

| `inService` | Meaning |
|---|---|
| `true` | Registered on a network |
| `false` | Searching / no service (or aeroplane mode on) |
| `null` | Can't tell: `READ_PHONE_STATE` not granted, or no telephony |

`canSend` = not in aeroplane mode **and** `inService != false`. When signal can't be detected,
the app still tries to send rather than waiting forever.

## The Call & SMS screen

- **Recipient**: type to search all phone contacts (`PhoneContacts.search`, name or number,
  duplicates removed), or type a number directly. With an empty search box, starred contacts are
  listed.
- **Status card**: "Aeroplane mode is ON" → "Searching for signal…" → "Signal found ▮▮▮▯".
- **Call**: enabled when `canSend`. Uses `ACTION_CALL` (direct, and the in-call screen shows over
  the lock screen), or `ACTION_DIAL` if `CALL_PHONE` was denied.
- **Emergency call**: emergency numbers (from the system's list plus a built-in set:
  999, 112, 911…) are never placed directly. A dialog explains that emergency calls work even in
  aeroplane mode and opens the dialler with 112. The lock screen's own **Emergency call** button
  is the most reliable route.
- **Send / Queue SMS**: adds the message to the queue. The button text says whether it will go
  now or when signal is found.
- **Messages**: the queue with status, **Retry** (failed or stuck sending), **Remove**, and
  **Clear sent**.

## The SMS queue

Stored in `Prefs` as one JSON array (`sms_queue`), so it survives the app being killed, the
phone being restarted, and leaving or re-entering cave mode.

```
            enqueueSms
                │
                ▼
            ┌────────┐  claimForSending   ┌─────────┐  sent OK   ┌──────┐ delivered ┌───────────┐
            │ QUEUED │ ─────────────────▶ │ SENDING │ ─────────▶ │ SENT │ ────────▶ │ DELIVERED │
            └────────┘                    └─────────┘            └──────┘           └───────────┘
                ▲                              │ send() threw / radio error
          Retry │                              ▼
                │                         ┌────────┐  signal regained and attempts < 3
                └──────────────────────── │ FAILED │ ──────────────▶ (claimed again → SENDING)
                                          └────────┘
```

- **`claimForSending`** marks messages SENDING and increments `attempts` in one DataStore edit,
  so a message is never picked up twice.
- **Ids** are unique even when two messages are queued in the same millisecond. They key the
  queue and the result `PendingIntent`s.
- **`SmsResultReceiver`** (registered in the manifest, so it works with the activity gone)
  applies the "sent" and "delivered" reports. A late "sent" can't overwrite a message already
  marked delivered or failed.

### SmsQueueProcessor

Runs in `CaveModeActivity.lifecycleScope` for the whole of cave mode:

1. Watches the queue. **Only while something is waiting to send** does it subscribe to
   `RadioStatus.state()`; otherwise there are no radio listeners at all.
2. When `canSend` becomes true, it claims QUEUED messages and hands them to `SmsSender.send`.
   On regaining signal it also retries FAILED messages with fewer than 3 attempts.
3. Long texts are split with `divideMessage` and sent as multipart.

### Known limits

- A message is marked SENDING before `send()`. If the app is killed between the two, it stays
  "Sending…" until **Retry** is tapped.
- For multipart texts, the first part's "delivered" report marks the whole message delivered.
- **Retry** on a SENDING message can send it twice if the original was actually in flight.
- The emergency dialog opens `ACTION_DIAL tel:112`. On some phones the dialler needs an unlock,
  so the text points to the lock screen's **Emergency call** button, which always works.
