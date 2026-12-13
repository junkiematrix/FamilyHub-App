# FamilyHub — Family Safety & Telemetry App

A production-ready Android application for real-time family safety monitoring built with **Kotlin, Jetpack Compose, Material 3 Expressive design, and Firebase**.

---

## 📦 Download APK (Version 1.0.0)

- **Direct APK Download**: [FamilyHub-v1.0.0.apk](https://github.com/junkiematrix/FamilyHub-App/releases/download/v1.0.0/FamilyHub-v1.0.0.apk)
- **All Releases**: [GitHub Releases (v1.0.0)](https://github.com/junkiematrix/FamilyHub-App/releases/tag/v1.0.0)

> On Android, tap the direct download link above, open the downloaded `.apk` file, and allow installation from your browser if prompted.

---

## 🚀 Quick Start

### Prerequisites
- Android Studio Ladybug (2024.2.1) or newer
- Android SDK 35
- Java 17
- A Firebase project with FCM enabled
- Google Maps API key (included in `local.properties`)

### 1. Download Inter Font Files

The app uses the **Inter** typeface. Download from Google Fonts:
```
https://fonts.google.com/specimen/Inter
```

Place the following files in `app/src/main/res/font/`:
| File | Weight |
|------|--------|
| `inter_regular.ttf` | 400 |
| `inter_medium.ttf` | 500 |
| `inter_semibold.ttf` | 600 |
| `inter_bold.ttf` | 700 |
| `inter_extrabold.ttf` | 800 |

### 2. Set FCM Server Key

In production, FCM sends should go via your backend (Cloud Functions). For the demo:

1. Go to Firebase Console → Project Settings → Cloud Messaging
2. Copy the **Server Key** (Legacy API)
3. In `FcmSender.kt`, set: `FcmSender.init("YOUR_SERVER_KEY")`

> ⚠️ **Never commit server keys to version control.** Use `BuildConfig` or secure backend.

### 3. Build & Install

```bash
# Debug APK
./gradlew assembleDebug

# Install directly to connected device
./gradlew installDebug

# Release APK (requires signing config)
./gradlew assembleRelease
```

---

## 📱 App Flow

### Pairing
1. **Receiver** opens app → "I'm Being Watched" → gets a 6-digit code
2. **Requester** opens app → "I'm Watching" → enters code
3. Both devices are now paired via FCM tokens

### Location Sharing
1. Requester taps "Request Location"
2. Receiver sees approval bottom sheet → selects duration (2/5/15/30 min) → taps "Allow"
3. Receiver's foreground service starts sending GPS every 15 seconds
4. Requester sees live map with countdown timer

### Refresh (Silent Push)
When timer expires, Requester taps **Refresh** button on map:
- A **silent FCM push** is sent to Receiver (no screen wake-up)
- Receiver's service restarts automatically
- Map resumes with a fresh timer

### On-Demand Telemetry
Tap any card on the dashboard → one FCM round-trip → card updates:
- 🌤️ Weather & local time
- 🔋 Battery percentage + charging type
- 🔔 Sound mode (Ringer/Vibrate/Silent)
- 🔒 Lock state + Wi-Fi info
- 🚶 Activity + speed badge

### Fall Detection
- Receiver's service runs `SensorManager` on `TYPE_ACCELEROMETER`
- G-force > 2.5g → triggers FCM push to Requester
- Requester dashboard: **red pulsing banner** + emergency notification

---

## 🧪 Testing

### ADB Mock Fall (Test 3)
```bash
adb shell am broadcast -a com.familyhub.app.MOCK_FALL -e peakG 3.5 --include-stopped-packages
```

### Unit Tests
```bash
./gradlew test
```

---

## 📂 Project Structure

```
app/src/main/java/com/familyhub/app/
├── FamilyHubApp.kt          # Application class (Hilt)
├── MainActivity.kt           # Entry point, permissions, navigation
├── data/
│   ├── local/AppPreferences.kt   # DataStore
│   └── model/Models.kt           # All data classes & enums
├── di/AppModule.kt           # Hilt DI bindings
├── fcm/
│   ├── FamilyHubFcmService.kt    # FCM message handler
│   ├── FcmSender.kt              # Outbound FCM utility
│   └── FallEventBroadcaster.kt   # Local broadcast
├── navigation/NavGraph.kt    # Compose navigation
├── repository/
│   ├── LocationRepository.kt
│   ├── TelemetryRepository.kt
│   ├── WeatherRepository.kt
│   └── FallDetectionRepository.kt
├── service/
│   ├── ReceiverForegroundService.kt
│   └── BootReceiver.kt
├── ui/
│   ├── approval/ApprovalScreen.kt
│   ├── dashboard/
│   │   ├── DashboardScreen.kt
│   │   ├── MapSection.kt
│   │   ├── TelemetryCards.kt
│   │   └── FallAlertBanner.kt
│   ├── onboarding/RoleSelectionScreen.kt
│   └── theme/ (Color, Typography, Shape, Theme)
└── viewmodel/
    ├── DashboardViewModel.kt
    ├── ApprovalViewModel.kt
    └── OnboardingViewModel.kt
```

---

## 🎨 Design System

| Token | Value |
|-------|-------|
| Primary | Deep Indigo `#4A3AFF` |
| Secondary | Soft Lavender |
| Tertiary | Warm Amber |
| Corner Radius (cards) | 24–28dp |
| Corner Radius (buttons) | 16dp |
| Typography | Inter, Display → Label scale |
| Dynamic Color | Enabled on Android 12+ |

---

## ⚠️ Permissions Required

| Permission | Reason |
|-----------|--------|
| `ACCESS_FINE_LOCATION` | GPS tracking |
| `ACCESS_BACKGROUND_LOCATION` | Background location updates |
| `FOREGROUND_SERVICE` | Persistent service |
| `ACTIVITY_RECOGNITION` | Activity detection |
| `POST_NOTIFICATIONS` | Emergency alerts |
| `RECEIVE_BOOT_COMPLETED` | Service persistence |
