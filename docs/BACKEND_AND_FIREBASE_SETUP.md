# COSMO GAME STORE — Firebase, App Links, and Backend Integration Guide

## 1. Android App Links (`/.well-known/assetlinks.json`)

Deploy `docs/assetlinks.json` to your Cloudflare Pages / web host at:

`https://cosmo-game-store-adult.pages.dev/.well-known/assetlinks.json`

Requirements:
- Served over **HTTPS** with `Content-Type: application/json` and HTTP `200 OK` (no redirects).
- Included debug signing fingerprint (`debug.keystore.base64`):
  - `package_name`: `com.aistudio.cosmogamestore.vkpqzm`
  - `sha256_cert_fingerprints`: `5E:CB:51:51:37:58:2D:1D:4F:E5:E9:C4:64:48:DF:B2:BA:0D:D1:5F:FA:48:1D:71:49:FA:D4:84:52:8B:4D:7C`
- For Play Store / release builds, append your **Play App Signing** / upload release SHA-256 certificate fingerprint to the same `sha256_cert_fingerprints` array.

Verification on device:
```bash
adb shell pm get-app-links com.aistudio.cosmogamestore.vkpqzm
```

---

## 2. Firebase Console Configuration (FCM)

Because Firebase Cloud Messaging (`firebase-messaging`) requires project-level credentials from Firebase Console:

1. Open [Firebase Console](https://console.firebase.google.com/) and create/select your Firebase project.
2. Add an Android app with package name **`com.aistudio.cosmogamestore.vkpqzm`**.
3. Register both your debug SHA-1 (`CD:2C:E8:71:26:96:20:1B:D2:60:9B:77:F7:CC:42:0B:51:67:BE:30`) and release SHA-1.
4. Download `google-services.json` and place it at `app/google-services.json`.
   - Do **NOT** commit private server credentials or service account keys to this repository.
   - Ensure **Firebase Cloud Messaging API (V1)** is enabled in Google Cloud / Firebase Console.

---

## 3. Secure Backend Integration Specification (New Game Uploads)

> **Security Rule:** Firebase Admin service account keys / OAuth credentials must stay strictly on your backend server (never in the Android app or public Cloudflare Pages frontend).

### A. Device Token Registration Endpoint (Optional/Recommended for Per-Device Management)

The Android app (`NewGamePushManager`) also subscribes/unsubscribes directly to the FCM topic `new_games` when `google-services.json` is configured, and can sync tokens to your backend once you provide a real HTTPS endpoint in `COSMO_PUSH_REGISTER_URL` (via `.env` / AI Studio Secrets):

- **Method:** `POST`
- **Content-Type:** `application/json`
- **Request Body sent by Android app:**
  ```json
  {
    "token": "<FCM_REGISTRATION_TOKEN>",
    "package_name": "com.aistudio.cosmogamestore.vkpqzm",
    "platform": "android",
    "topic": "new_games",
    "new_game_notifications_enabled": true
  }
  ```

### B. Required Server-Side Upload Event Hook (Firebase Admin SDK / FCM HTTP v1)

When your Cosmo Game Store upload backend finishes publishing a new game (for example, inside your game upload API/webhook):

1. Send a **data-only** FCM message (recommended so Android respects the in-app notification toggle, deduplication, official logo, and custom click routing cleanly) or `notification` + `data` message to topic `new_games` (or registered tokens where `new_game_notifications_enabled == true`):

```json
{
  "message": {
    "topic": "new_games",
    "data": {
      "title": "COSMO GAME STORE",
      "body": "New Game Available: Cyber Drift 2099",
      "game_id": "132",
      "game_name": "Cyber Drift 2099",
      "deep_link": "https://cosmo-game-store-adult.pages.dev/app?id=132"
    },
    "android": {
      "priority": "high",
      "ttl": "86400s"
    }
  }
}
```

### C. Information Needed From Your Existing Website/Upload Backend

No backend upload endpoint exists inside this Android repository. To finalize live end-to-end token sync and trigger testing, provide:
1. Your real HTTPS endpoint URL for saving Android FCM tokens (`COSMO_PUSH_REGISTER_URL`), plus any required client auth mechanism.
2. Details of your Cosmo Game Store upload service (e.g., Cloudflare Worker / Node.js / CMS webhook) where the Firebase Admin SDK / FCM HTTP v1 trigger should be connected.
