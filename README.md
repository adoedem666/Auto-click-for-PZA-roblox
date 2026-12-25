# PZAautomation (Android phone, also works in LDPlayer 9)

Plays the bunker loop for you by touching the screen: hold the bunker skill, stay at the edge of the map, get into every bunker the moment it can be entered. No root.

| Feature | What it does |
|---|---|
| **Enter** | Watches one spot on the **Enter Bunker** button (**E**) and taps it once, the moment it shows the color you picked. When the color is gone and comes back, it taps again. Before Tap, and without making Hold or Walk let go. |
| **Hold** | Keeps a finger pressed on your hold points (**H1..H5**), for example on the bunker skill, so the next bunker drops by itself. |
| **Walk** | Pushes the joystick from **J** to **J→** and keeps it there, for example to stay against the edge of the map when zombies push you. Farther apart is faster. |
| **Tap** | Taps your tap points (**T1..T5**) again and again, one by one or all together. |

All four can run at the same time.

## First time

1. Install the APK. It installs over an older PZAautomation and keeps your settings.
2. Open the app and turn on **PZAautomation (auto touch)** in Accessibility. If the switch is grey (Android 13 and newer), use **Open App info**, then the ⋮ menu > *Allow restricted settings*. If the app says it is on but not running, turn it off and on again.
3. Tap **Show the panel over the game** and open Roblox.
4. On the panel tap **Set positions**. Drag **H** to the bunker skill, **J** to the joystick and **J→** to where the thumb should go.
5. Drag **E** onto the Enter Bunker button. Its little window must be on plain green, not on a letter. While **Enter Bunker** is showing, tap **Pick color**. Then tap **Done**.
6. Turn on Hold, Walk and Enter. Android asks for screen capture the first time you turn Enter on. The panel hides until you answer. **A single app > Roblox** is best, because then the panel is never in the picture.

**Revive:** Revive has the same green in the same place as Enter Bunker, so E alone can't tell them apart. Turn on **R** in Set positions and put it on the plain grey of the **Give up** button, which only shows together with Revive (R starts there, and the grey is already set). While R sees that grey, Enter is never tapped. Hold, Walk and Tap keep running.

Keep the panel off E and R while playing: taps on E would land on the panel, and R could not see Give up.

The Set positions window can be folded with **—**, so you can see the game while you drag the markers.

## Panel

Green = running, orange = on but it can't work right now (the card says why), grey = off. **⠿** drags the panel, **—** shrinks it to a small bar, the round **⌄** button opens it again, **✕** stops everything.

## Settings

| Setting | What it does | Default |
|---|---|---|
| Enter: tap length | How long it presses the button | 120 ms |
| Enter: retry after | If the color is **still there** after a tap, the tap probably missed: tap again after this. Too short can hit Exit. A new bunker is always tapped at once. | 600 ms |
| Tap: every | Time from the start of one tap to the start of the next | 200 ms |
| Tap: press length | How long each tap presses. Over 100 ms can make Enter wait. | 80 ms |
| Tap points | One by one, or all together (right after each other while Hold or Walk is on) | one by one |
| Look at the spot every | Shortest time between two looks at the spot under E | 30 ms |
| Long press mode (backup) | Only for phones that keep letting go of Hold / Walk without being touched | off |

## How it works

**Enter** looks at a tiny spot (about 10 dp) under E in a small screen capture. It counts as your color when at least 60 % of the spot is close to the picked color (each of red, green and blue at most 40 away). It then taps once and waits until the color is gone: at least two pictures in a row and at least 0.1 s without it, not counting the first 0.2 s after the tap, because the pressed button moves and effects can cover it. It doesn't matter if the button turned into Exit or disappeared. The next time the color shows up, it is a new bunker. No picture is saved or sent anywhere.

Up to 1.15 Enter compared the text on the button with saved samples. In high waves that cost up to 0.3 s, because the text only matched a moment after the button appeared.

**Hold and Walk** are one endless press, sent to Android in short joined pieces. Up to 1.13 Android cut that press again and again. The cause was in the app, not in the phones: taps started at the very first moment of a piece, and pieces in which no finger moved count as cancelled. `TouchEngine` explains the rules it follows now. The old workaround, Long press mode, is still there as a backup, but it never turns on by itself anymore. In that mode Hold and Walk let go very briefly at every Enter tap.

**Touching the screen yourself:** in one window Android allows either your finger or the app's. When you touch the game, it takes all the app's fingers away at once. The game only notices the first one and keeps the others pressed, for good. So while Hold, Walk or Tap is on, an invisible layer over the game catches your touches (Android 13 and newer). It has small holes where the app itself presses (E, H, T and J). The panel lies above it and keeps working. Turn Hold, Walk and Tap off to play by hand or to tap Revive. The layer also goes away in other apps and when the screen turns off, and it can be turned off under Advanced (**Block my touches**). To know when another app opens, the service gets the name of the app that is opened, nothing else.

## Build

GitHub Actions builds the APK on every push (artifact **PZAautomation-apk**): an optimized release build, always signed with the same key. Locally: `gradle assembleRelease` (Java 17, Android SDK 35).
