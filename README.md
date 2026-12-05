# Hands-Free Tablet

An Android app that lets someone control a whole tablet or phone with their face. A pointer follows
the head (or, roughly, the eyes), and taps are made by a long blink, a wink, a mouth or eyebrow
movement, or by holding still. It is for people who cannot use their hands.

It is built on Google's open-source [Project Gameface](https://github.com/google/project-gameface)
for Android (Apache 2.0), which Google has archived. This is not a Google product.

- Free. No accounts, no ads, no analytics.
- The camera picture is read on the device only. The app has no internet permission, so nothing can be sent anywhere.
- Test builds can be downloaded from https://facetiles.co.uk/app.html (Android, arm64).

Status: a test version (0.10). It has been tuned on one tablet with one user. Expect rough edges.

## What is different from Gameface

Gameface steers the pointer like a joystick and has no protection against accidental taps.
This version adds:

- **Guided calibration**: "face each edge" measures comfortable head or eye movement in each direction, so the pointer goes where you face. It has a Cancel button.
- **Set centre**, and a double blink to re-centre.
- **Long-blink tap** judged from the eyelids, plus wink tap, hold-still tap and an eyes mode.
- **Tap safeguards**: the head must be still, a firmer blink is needed when looking down, and a wink straight after a blink is ignored.
- **Try each tap type and pick** during calibration.
- **Sticky hover**: the pointer rests briefly on anything pressable, with an outline. This is why the accessibility service asks to read window content; it is used only to find button outlines.
- An on-screen **Back / Home / scroll / pause** bar, edge scrolling, a ring that shows a tap counting down, a bigger pointer that fades, and a helper's Pause button.
- One simple settings screen. Gameface's own mouth and eyebrow gestures are still there under "Extra face gestures (optional)".
- The pointer is held still while the eyes are shut or the face is lost.
- Private broadcasts, so it does not clash with Gameface if both are installed.

Changed files are marked "Modified 2026 for FaceTiles Pointer" (the app's earlier name); `SimpleConfig.java`
is new. The Java package is still `com.google.projectgameface`; the app id is `uk.co.facetiles.pointer`.

## Build

Needs JDK 17 or newer and the Android SDK (set `sdk.dir` in `local.properties`).

    gradle assembleDebug

Smaller download build (arm64 only, native library compressed, about 16 MB):

    gradle assembleRelease -Parm64Download

Release builds are signed with a key kept outside this repository. Without that key file they fall
back to your own Android debug key, so a build you make cannot update a copy installed from the
download page; uninstall that first.

Note for Android 14+: the app's internal broadcasts are only delivered if they name the package
(`setPackage`); without it the on switch does nothing.

## Licence

Apache License 2.0, the same as Project Gameface. See `LICENSE`. Original work copyright Google LLC;
changes copyright the FaceTiles project.

## Safety

This is an access aid, not a medical device. Whoever sets it up should stay with the user until the
taps are reliable, and use the Pause button when helping.
