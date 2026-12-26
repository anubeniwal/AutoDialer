# Auto Dialer (Android)

Calls a list of numbers one by one, automatically.

## Features
- Add numbers by **pasting**, from a **CSV file** (save Excel sheets as CSV), or by picking a **contact**
- **Start / Pause / Resume / Stop / Skip**
- Adjustable **delay between calls** (0–60 sec)
- Auto-detects when a call ends and dials the next one
- Auto-marks **Answered** / **No answer** using the call log (talk time > 0 = answered)
- Manually mark: Answered, No answer, Busy, Call back, Wrong number, Skipped…
- **Notes** and name for each number; attempts and talk time are tracked
- **Redial unanswered**, **Reset all**, **Export results to CSV**
- List is saved on the phone, so it's still there after closing the app

## How to run it on your phone
1. Install **Android Studio** (free): https://developer.android.com/studio
2. Unzip this folder, then in Android Studio choose **File → Open** and select the `AutoDialer` folder.
   Wait for "Gradle sync" to finish (first time takes a few minutes; accept any update prompts).
3. On your phone: **Settings → About phone →** tap **Build number** 7 times to unlock Developer options.
   Then **Settings → Developer options → USB debugging = ON**.
4. Connect the phone by USB, allow the "Allow USB debugging?" popup.
5. In Android Studio pick your phone at the top and press the green **Run ▶** button.
6. On first launch, allow **Phone** and **Call logs** permissions.

To get an installable APK instead: **Build → Build App Bundle(s)/APK(s) → Build APK(s)**, copy
`app/build/outputs/apk/debug/app-debug.apk` to the phone and open it.

## Tips
- **Dual SIM:** set a default SIM for calls (Settings → SIM → Calls). If it's on "Ask every time",
  the SIM chooser appears for every call and stops the automation.
- Keep the app open (it can be behind the call screen). If you swipe it away from recent apps, calling stops.
- "Answered" is based on talk time, so a call picked up by voicemail may also count as Answered.
- Busy can't be detected reliably on Android, so mark it manually if needed.
- Play Store: Google restricts the Call log permission, so publishing needs extra review.
  For personal use, installing directly (above) is fine.
- In India, follow TRAI telemarketing rules (no promotional calls to DND numbers).
