# Touchline

Offline Android mini-games in one app. Select a game on the home screen to play solo, share one phone or connect two nearby phones.

## Street Football

The first game in the Touchline collection. Street Football is a two-player, top-down football duel built around bank shots, strong saves and instant rematches. A match ends at three goals or after the selected length of active play. A tied match goes to golden goal. Choose 45 seconds, 90 seconds, or type a custom length from 15 to 600 seconds. The host chooses the duration for both phones. A ball trapped against the boards for five seconds returns to midfield. The countdown clears if the ball breaks free.

## Four in a Row

Take turns dropping discs into a 7 × 6 grid. Four matching discs in a straight line win, and a full grid with no winner is a draw. The first player alternates on rematches. The two-phone version shares Nearby pairing and recovery with Street Football and uses a distinct discovery service so each lobby lists hosts for the selected game. The host validates each move against the current board and turn. The guest draws one local drop immediately, then reconciles it with the confirmed move history. Results are saved by game. Select Four in a Row on both phones before choosing Host nearby or Join nearby.

## Pulse Courier

A solo arcade score chase. Tap one of three lanes and guide the courier through the incoming gates. Green diamonds score and build a streak, blue openings offer a safe detour, and coral bars cause a crash. Five consecutive signals earn a shield that absorbs one collision. The track speeds up as you clear gates. The best completed score is saved on the phone. Pause any time, or restart from the results screen.

## Build

Use Android Studio or a terminal with JDK 17 or 21 and Android SDK Platform 36. The project emits Java 17 bytecode and supports Android 8.0 and later. Set `ANDROID_HOME` or use Android Studio to configure your SDK.

```sh
./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
```

Install `app/build/outputs/apk/debug/app-debug.apk` on both phones for testing. Two-phone mode uses Google Play services on both devices. Enable Bluetooth and Wi-Fi, choose **Host game** and **Join game**, and verify the pairing code on both phones. Use **Play on this phone** to play from opposite ends.

## Source layout

| Path | Responsibility |
| --- | --- |
| `core` | Pure Kotlin football rules at 120 Hz and guest-side prediction and a validated, versioned binary match protocol |
| `app/.../MainActivity.kt` | Compose menu, instructions, nearby lobby, settings and history |
| `app/.../MatchScene.kt` | libGDX rendering, match HUD and effects |
| `app/.../MatchTouch.kt` | Per-player multitouch controls and shot charging |
| `app/.../MatchController.kt` | Shared match lifecycle, host snapshots, guest input and rematches |
| `app/.../TurnActivity.kt`, `TurnSession.kt` | Tic-Tac-Toe, Dots and Boxes and Reversi: one screen and one Nearby session for every turn-based game |
| `core/.../TurnGame.kt` | Rules for those three games as immutable positions rebuilt by replaying a move list |
| `app/.../NearbyLink.kt` | Host discovery, pairing, disconnect recovery and message transport |
| `core/.../FourPosition.kt` and `app/.../FourSession.kt` | Four in a Row rules and authoritative, turn-based multiplayer |
| `core/.../CourierRun.kt` and `app/.../CourierActivity.kt` | Pulse Courier track generation, scoring and solo play screen |
| `app/.../MatchFeedback.kt` | Short sound effects and material-specific impact vibration |
| `app/.../FootballApp.kt` | Room history and DataStore preferences |

The host runs both players' movement and the ball. The guest runs the same movement and kick math immediately and replays local steps the host has not simulated yet when a new snapshot arrives. Only the host awards goals and wins. Real-time updates use compact Protobuf payloads and the transport keeps only the latest pending update during congestion. Host snapshots and guest input use monotonic send deadlines with no catch-up bursts after a slow frame. Guest movement start, stop and kick release can send before the next deadline. The in-match LINK number is the measured application round-trip time in milliseconds. Install the same build on both phones for testing. A brief disconnect pauses play and gives players 30 seconds to reconnect to the same peer. Verify the new pairing code on both phones to resume. Finished results use a match ID as their database key.

Sounds are original, bundled WAV files. `tools/make_audio.py` reproduces them with Python 3. The score font is Barlow Condensed Bold under the SIL Open Font License, bundled as a bitmap atlas with the full notice. `tools/make_font.py` regenerates the atlas from the original [Barlow Condensed font](https://github.com/google/fonts/tree/main/ofl/barlowcondensed) using Pillow.

## Physical-device checks

- On one phone, move both players at once and use both kick buttons. Change direction while holding Kick with a separate finger.
- Test short and charged kicks, post and wall rebounds, saves, goals and rematches with sound and haptics on and off.
- On two phones, disable mobile data and test Nearby in airplane mode with Bluetooth and Wi-Fi manually re-enabled. Watch the guest’s movement and kicks, swap host roles, and compare Bluetooth-only play with both radios enabled.
- Disable the radios during a match and enable them again. Confirm the new code and check that the score, clock and positions resume.
- Background either app, then resume. Check that both players return to the same match state.

## Multiplayer latency benchmark

Use a debug APK and two unlocked USB-debuggable Android phones. Accept the app’s nearby-device permissions before starting. Use the same phones, refresh settings, 90-second match and scripted workload for each build. Keep both phones approximately one meter apart and swap host and guest for each radio condition.

1. Record both phones’ radio state. For the same-phone control, use `--host` alone. For Bluetooth only, enable Bluetooth and disable Wi-Fi and mobile data on both phones. For Wi-Fi, keep Bluetooth available for discovery, disable mobile data and connect both phones to an isolated local network. If the network still has internet access, label the run as local Wi-Fi with internet isolation unverified.
2. Run the command below. Change `--label` and repeat with the serial numbers reversed, then repeat for the second build and radio condition. When reinstalling an earlier debug build, use `adb -s SERIAL install -r -d PATH_TO_BASELINE_DEBUG_APK` first.
3. Save Google Play services transport logs for each device and test window with `adb -s SERIAL logcat -d -s NearbyConnections:I`. Record the initial `ConnectionSetup` medium and any endpoint read-loop switches. Wi-Fi enabled alone leaves the active medium unverified. The SDK exposes bandwidth quality through its public callback.
4. Run the report command. Keep the role CSVs with the results, device models, Android versions, APK versions and radio logs. Repeat several runs per condition before drawing conclusions about tail latency, especially for round trips and successful kicks.

```sh
adb devices -l
python3 tools/latency_benchmark.py --host HOST_SERIAL --guest GUEST_SERIAL \
  --label before_bt_A_hosts --apk app/build/outputs/apk/debug/app-debug.apk \
  --seconds 19 --out /tmp/street-football-latency
python3 tools/latency_report.py /tmp/street-football-latency/*.csv \
  > /tmp/street-football-latency/summary.csv
```

If device UI automation is unavailable, start tracing on each phone with the command below. Choose Host nearby on one phone, Join nearby on the other and verify the matching code on both phones. Play the same sequence of direction changes and kick releases on each build. A kick sample is recorded when the ball responds, so include several successful contacts. Press Home on each phone to seal the trace. Export each phone’s CSV to its own filename. Starting another trace overwrites the app’s previous trace file when that session is exported.

```sh
adb -s SERIAL shell am start -S -n studio.touchline.football/.MainActivity \
  --es latency_trace before_bt_A_hosts
# After the match, press Home and wait for the trace to be written.
adb -s SERIAL exec-out run-as studio.touchline.football cat cache/latency.csv \
  > before_bt_A_hosts-ROLE.csv
```

All durations use a single phone’s monotonic clock. Steering and kick timing start in the app’s touch callback and end after CPU draw submission. The kick uses release time, excluding the button hold. Snapshot gap is measured between receives, and snapshot-to-submit starts at local receipt. The RTT sample includes both devices’ application scheduling. Reconciliation distances are in game world units. The report includes sample counts and nearest-rank P50, P95 and P99. Debug tracing is opt-in and uses bounded memory. Production APKs omit trace capture.
