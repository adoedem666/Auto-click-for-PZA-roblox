# PZAautomation (Android / LDPlayer 9)

Four things, nothing else. They run on their own; you don't touch LDPlayer while they run, and your PC keyboard and mouse aren't used. No root.

| Feature | What it does |
|---|---|
| **Auto hold** | Keeps a finger pressed on points **H1..H5**, like a real finger held down. Use 0 to 5 points (0 = not used). Option: keep holding inside the bunker, or let go when the red Exit Bunker button is visible. |
| **Auto Enter Bunker** | Watches a yellow box where the Enter Bunker button appears. When a **bright green** button is there, the pattern of the text inside it is compared with the samples you saved, so the green **Revive** button on the death screen is not tapped. If it's Enter Bunker, it taps the left part of the button (so the touch mark doesn't cover the text). While it stays visible, it taps again. Zombies (dull green) don't count. |
| **Auto tap** | Taps points **A1..A5** over and over (0 to 5 points). One after another (A1, A2, ...) or all at once. Default: every **200 ms**, **80 ms** press. Never pauses; an Enter Bunker tap always goes first. |
| **Jalan** (joystick) | Presses the movement joystick at **J**, slides the thumb to **J→** and keeps it there, so the character walks one direction non-stop. Distance from J to J→ sets the speed. For Roblox's dynamic joystick, put J where your thumb normally lands on the left side. |

Tapping and holding share one gesture engine, so the hold doesn't let go when something is tapped.

**Hold modes (automatic):** the hold first tries a chained press (the finger stays down while taps happen). Some devices (seen on a Xiaomi phone and in LDPlayer) cancel a chained press right away. If that happens 3 times in a row, the app switches to **long-press mode** and remembers it, so later sessions start in long-press mode right away (app › Lanjutan › **Mode tekan lama**; turn it off to detect again, e.g. on a new device). Long-press mode is one plain press of up to 30 s (10 s for the joystick), pressed again when it ends. In this mode auto taps are packed into the same long press (timed in advance), so held points and the joystick are only re-grabbed every few seconds with auto tap on (Android allows at most 20 touches per gesture; the joystick gets back to J→ within 30 ms after each re-grab); an Enter Bunker tap still cuts in right away. The Hold card shows "(tekan lama)" when this mode is on, and the log records the switch.

## Settings (easy to change)

On the floating panel, with **− / +** (saved instantly):

- **Lama tap** (tap length): default **120 ms**, so the tap registers even when FPS drops.
- **Tap: tiap / lama tekan** (auto tap interval / press), **one after another / all at once**, and **keep holding inside the bunker**. These sit under **Pengaturan**, folded by default so the panel stays short while playing.
- **Ulang tiap** (retry / cooldown): default **1000 ms**. After any Enter Bunker tap, the app waits at least this long before tapping again, even if the button flickers (Roblox darkens a pressed button, and on fast phones that looked like the button disappearing and coming back, so the next tap hit Exit Bunker). A retry on the same appearance also needs 2 fresh frames that still show Enter Bunker. A tap that was cut off (usually by your own moving finger) is retried after 100 ms instead. Enter Bunker taps go first: they interrupt Hold, Jalan and Auto tap, which continue right after.

The app shows the same settings with the same names. Under **Lanjutan** (advanced): minimum match with the Enter sample (default 75%), check interval (default 30 ms: the box is checked as soon as the screen shows a new frame, at most this often), green threshold (default 10% of the box), flipped image, and deleting the saved samples.

## Setup

1. Install the APK. The package name is new (`com.pzaautomation`), so the old **Bunker Helper** app is a separate app: uninstall it.
2. Open PZAautomation and turn on the accessibility service **"PZAautomation (ketuk otomatis)"** (button **Buka pengaturan Aksesibilitas**). If the switch is grey (Android 13+, app installed from an APK), use **Buka Info aplikasi (setelan terbatas)**: menu ⋮ > *Allow restricted settings*, then go back to Accessibility. If the app says the service is on but not running (can happen after installing an update), turn it off and on again.
3. Tap **Tampilkan panel di atas game** and open Roblox.
4. On the panel, tap **Atur posisi**: use − / + titik for the number of hold points, drag **H1..H5** (purple, held), **A1..A5** (blue, auto tap) and the joystick **J / J→** (teal) into place, and move or resize the **yellow box** over where the Enter Bunker button appears (a bit bigger than the button is fine). Tap **Selesai**.
5. Still in **Atur posisi**, save the button samples: when **Enter Bunker** is showing inside the yellow box, tap **Simpan Enter** (required). When you die and **Revive** shows, tap **Simpan Revive** (recommended). The box, markers and toolbar hide for a moment so they aren't in the sample. This is a one-time step; the samples stay saved (a ✓ shows on the button). Matching is not text reading, it's just a tiny pattern compare, so it adds no noticeable load.
6. Tap the **Hold**, **Jalan**, **Enter** and **Tap** cards to turn them on. The first time Enter Bunker is turned on, Android asks for screen capture once per session: allow it.

Card colours: green = running, orange = waiting, grey = off, plus an ON / OFF badge. Drag **⠿** to move the panel. **—** shrinks it to a small bar: tap **Hold / Jalan / Enter / Tap** on it to turn each on or off, the round **⌄** button opens the panel, drag **⠿** to move it. **✕** stops everything. The panel never runs past the top or bottom of the screen: when it's taller than the screen (landscape), the part under the title scrolls.

The app's **Cek kotak** row shows what the box sees (green % / red %, how much it looks like Enter / Revive) for checking the box position.

## Build

GitHub Actions builds the APK on every push (artifact **PZAautomation-apk**). Since 1.9 it's an optimized release build (R8, not debuggable), signed with the same key as before, so it installs over older versions and keeps settings. Locally: `gradle assembleRelease` (Java 17, Android SDK 35).

Markers whose saved spot is off-screen (for example when Atur posisi is opened in portrait) are shown at the nearest edge; their saved spot only changes if you drag them.
