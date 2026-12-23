# PZAautomation (Android phone, also works in LDPlayer 9)

Plays the bunker loop for you by touching the screen: hold the bunker skill, stay at the edge of the map, get into every bunker the moment it can be entered. No root.

| Feature | What it does |
|---|---|
| **Enter** | Watches the yellow box and taps the green **Enter Bunker** button the moment it appears. Before Tap, and without making Hold or Walk let go. |
| **Hold** | Keeps a finger pressed on your hold points (**H1..H5**), for example on the bunker skill, so the next bunker drops by itself. |
| **Walk** | Pushes the joystick from **J** to **J→** and keeps it there, for example to stay against the edge of the map when zombies push you. Farther apart is faster. |
| **Tap** | Taps your tap points (**T1..T5**) again and again, one by one or all together. |

All four can run at the same time.

## First time

1. Install the APK. It installs over an older PZAautomation and keeps your settings.
2. Open the app and turn on **PZAautomation (auto touch)** in Accessibility. If the switch is grey (Android 13 and newer), use **Open App info**, then the ⋮ menu > *Allow restricted settings*. If the app says it is on but not running, turn it off and on again.
3. Tap **Show the panel over the game** and open Roblox.
4. On the panel tap **Set positions**. The panel becomes a thin bar at the top. Drag **H** to the bunker skill, **J** to the joystick and **J→** to where the thumb should go. Put the **yellow box** around the whole Enter Bunker button, only a little bigger. Tap **H**, **T** or **J** in the bar to add or remove points, and **?** for these steps.
5. While **Enter Bunker** is showing in the box, tap **Save Enter** (needed). When you die and **Revive** is showing, tap **Save Revive** (recommended). Then tap **Done**.
6. Turn on Hold, Walk and Enter. Android asks for screen capture the first time you turn Enter on. The panel hides while it asks.

Keep the panel off the yellow box while playing, otherwise the app can't see the button.

## Panel

Green = running, orange = on but it can't work right now (the card says why), grey = off. **⠿** drags the panel, **—** shrinks it to a small bar, the round **⌄** button opens it again, **✕** stops everything.

## Settings

| Setting | What it does | Default |
|---|---|---|
| Enter: tap length | How long it presses the button | 120 ms |
| Enter: retry after | If the **same** button is still there after a tap, tap again after this. A new bunker is always tapped at once. Too short can hit Exit. | 1000 ms |
| Tap: every | Time from the start of one tap to the start of the next | 200 ms |
| Tap: press length | How long each tap presses. Over 100 ms can make Enter wait. | 80 ms |
| Tap points | One by one, or all together (right after each other while Hold or Walk is on) | one by one |
| Keep holding inside the bunker | On: the skill stays pressed, so the next bunker is ready sooner | on |
| Look at the box every | Shortest time between two looks at the yellow box | 30 ms |
| Sample match | How much a button must look like your Enter sample | 75 % |
| Green needed | How much of the yellow box must be bright green | 10 % |
| Long press mode (backup) | Only for phones that keep letting go of Hold / Walk without being touched | off |

## How it works

**Enter** doesn't read text. It looks for a bright green button in a small screen capture and compares the pattern of the text inside with the samples you saved. Red in the box means the Exit button, so you are inside. After that, the next Enter button is a new bunker and is tapped without waiting. Nothing is saved as a picture or sent anywhere.

**Hold and Walk** are one endless press, sent to Android in short joined pieces. Up to 1.13 Android cut that press again and again. The cause was in the app, not in the phones: taps started at the very first moment of a piece, and pieces in which no finger moved count as cancelled. `TouchEngine` explains the rules it follows now. The old workaround, Long press mode, is still there as a backup, but it never turns on by itself anymore. In that mode Hold and Walk let go very briefly at every Enter tap.

**Touching the screen yourself** takes the app's fingers off the game. Hold and Walk press again after half a second. If you are still dragging by then, they take over and your drag ends. Android up to version 15 tells the app when this happens. Android 16 can do it without telling, which stopped everything for good in 1.14. That's why the panel and the small bar now notice your touches (only that you touched, not where). As a second safety, an Enter tap that did nothing makes the app press everything again. While you touch the app's own panel, it makes no new Hold, Walk or Tap touches, so its buttons work.

## Build

GitHub Actions builds the APK on every push (artifact **PZAautomation-apk**): an optimized release build, always signed with the same key. Locally: `gradle assembleRelease` (Java 17, Android SDK 35).
