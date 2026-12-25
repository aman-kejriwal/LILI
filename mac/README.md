# Lily for Mac

Say or type a command; Lily carries it out. Claude Code does the thinking, using its fastest model (Haiku, low effort).
Simple commands skip Claude and run at once: opening apps, volume, mute, next track, dark mode, new tab, scrolling, web searches.

    ./build.sh && open build/Lily.app

Needs Claude Code (signed in) and Apple's Command Line Tools.

- **Talk:** press Talk, or Control-Option-S in any app. A pause sends the command. The same key stops a task.
- **Permissions:** Accessibility (click and type), Screen Recording (screenshots), Microphone and Speech Recognition.
- After a rebuild macOS forgets Accessibility and Screen Recording, because the app has no developer certificate. Clear the old entries, then allow them again:
  `tccutil reset Accessibility com.lily.mac; tccutil reset ScreenCapture com.lily.mac`

## How it works

| Part | Job |
| --- | --- |
| `App/Engine.swift` | Keeps one `claude -p` process warm. The model and instructions are here. |
| `App/Instant.swift` | Recognises the simple commands that run without Claude. Anything it is unsure of goes to Claude. |
| `App/InstantRunner.swift` | Runs them, and hands over to Claude if a step fails. |
| `App/Policy.swift` | Which commands run at once and which show an Allow card. It is an allowlist. |
| `App/DeletePreview.swift` | Reads what a removal would take away, for the Allow card. |
| `App/Voice.swift` | Apple speech recognition and spoken replies. |
| `Helper/main.swift` | `lilyctl`, the command Claude uses to open apps, read windows and web pages, click and type. |

## Limits of the safety checks

At launch Lily asks whether to finish tasks without asking. If you allow it, Allow cards stop until you quit Lily, except for
anything that might delete or overwrite files: those always need a click, as do scripts and commands Lily doesn't recognise.
A delete bundled with other work is sent back to Claude to split up, so one card never covers both.
Before a removal is offered to you, Claude is shown the real contents of those files, and the card shows them too.

Shell commands outside a short safe list always ask. Clicks on labels such as Send, Buy or Delete, Return in chat apps, and typing
into terminals ask too. So do delete keys outside a text box and drags to the Trash. Unlabelled or unusually named buttons do not. Window text and
screenshots Claude looks at are sent to Anthropic.
