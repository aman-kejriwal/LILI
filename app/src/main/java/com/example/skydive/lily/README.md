# Lily for Android

Say or type a request; Lily carries it out in your apps. Runs entirely on the phone, without the Mac.
The key you paste decides who does the thinking: Gemini 3.5 Flash-Lite or Claude Haiku 5.5, both at low effort. Simple commands
skip the model: opening apps, volume, timers, flashlight, scrolling, music, web searches and one-step sums.

**Set up:** open the Lily icon, paste a key, and turn on "Skydive phone control" in Accessibility.

- [Gemini key](https://aistudio.google.com/apikey): has a free tier with daily limits, and Google may use free-tier content to improve its products.
- [Claude Console key](https://platform.claude.com/settings/keys): billed separately from a Claude subscription.

To open Lily with the assistant gesture, choose her under Settings > Apps > Default apps > Digital assistant app.

| File | Job |
| --- | --- |
| `LilyAgent.kt` | State, voice, Allow cards and settings. |
| `LilyBrain.kt` | The instructions, and which model a key is for. |
| `ClaudeBrain.kt`, `GeminiBrain.kt` | The conversation with each model. |
| `LilyTools.kt` | What the model can do on the phone. |
| `PhoneScreen.kt` | Lists what is on screen as numbered items, and finds them again. |
| `LilyPolicy.kt` | Which presses run at once and which show an Allow card. |
| `LilyInstant.kt` | The simple commands that run without the model. |
| `LilyDates.kt` | Exact dates, and finding words on a long page. |
| `LilySum.kt` | Exact sums. |
| `LilyVoice.kt` | Hearing and speaking. |
| `LilyOverlay.kt` | The strip and Allow cards over other apps. |
| `LilyActivity.kt` | The panel for talking, setup and settings. |

## Limits of the safety checks

Presses are judged by the button's English name or its internal id. Send, Buy, Allow and similar ask; Delete, unlabelled buttons and
unidentified taps always ask, even with "Finish tasks without asking". A risky button with an unusual or non-English name does not.
Enter asks except in search boxes. Password fields are refused. Screen text and screenshots Lily looks at are sent to Google or Anthropic.

## Tests

`./gradlew testDebugUnitTest` covers the rules. `LilyOnDeviceTest` drives real apps on an emulator with scripted stand-ins for both models, at no cost.

`app/src/debug` holds test hooks for a real phone over adb: `LilyTestReceiver` runs a typed request and logs each step, and `LilyEarActivity` logs what she hears.
They are in debug builds only. The receiver logs what the model typed and replied, so it can log message text and phone numbers.
