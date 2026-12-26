# Auto Dialer (Android)

Calls a list of numbers one by one, automatically.

## Features
- Add numbers by **pasting**, from a **CSV file** (save Excel sheets as CSV), or by picking a **contact**
- **Auto hang-up** if not answered within 5–60 sec
- **Rounds:** run the list 1–10 times; answered, skipped and wrong numbers aren't called again
- When a call is **picked up**: it stays connected, speaker turns on, beeps and vibrates
- **Likely blocked** warning when a call is dropped very quickly (a guess, not proof)
- Works as your **default phone app** (required), with a basic call screen
- **Start / Pause / Resume / Stop / Skip**
- Adjustable **delay between calls** (0–60 sec)
- Auto-detects when a call ends and dials the next one
- Auto-marks **Answered** / **No answer** / **Busy**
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
6. On first launch, allow **Phone** and **Notifications**, then tap **Set as default phone app**.
   To go back later: Settings → Apps → Default apps → Phone app.

To get an installable APK instead: **Build → Build App Bundle(s)/APK(s) → Build APK(s)**, copy
`app/build/outputs/apk/debug/app-debug.apk` to the phone and open it.

## Tips
- **Dual SIM:** set a default SIM for calls (Settings → SIM → Calls). If it's on "Ask every time",
  the SIM chooser appears for every call and stops the automation.
- Keep the app open (it can be behind the call screen). If you swipe it away from recent apps, calling stops.
- "Answered" is based on talk time, so a call picked up by voicemail may also count as Answered.
- The hang-up timer starts when dialing starts, so it includes a few seconds before ringing.
- In India, follow TRAI telemarketing rules (no promotional calls to DND numbers).
