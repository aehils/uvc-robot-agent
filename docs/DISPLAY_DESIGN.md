# Robot display design

The robot is a welcoming presence, with a sign-like display whenever people need to act. Everyday screens balance a restrained expression on the left with a clear typographic message on the right. A dark optical surface, a fine rim and small light-blue features give the robot presence without a literal cartoon face. There are no decorative frames, diagnostic footers, redundant status labels, or on-screen stop buttons. The robot's physical emergency stop remains the stop control.

## Shared header and menu

Every public page has UVC ROBOT, a battery icon and percentage, and Menu. Battery is green with a lightning bolt while charging, white at normal levels when not charging, and orange within 15 percentage points of the return-to-charge threshold or below. Charging takes colour priority, including at low percentages. The threshold uses the configured value, defaulting to 25%, with the existing 20% floor. Unknown battery data uses a neutral empty outline and dash. Charging uses a lightning bolt rather than a text label. Display colours do not change charging control logic.

Menu contains robot identity, phone connection, base connection, UV lock state and faults. Detailed status opens the existing operator screen when no live warning is active. Live warnings still replace setup and preview. Opening a new public page dismisses the menu. The header remains dark navy across hazard states for consistent contrast.

## Journey and expression

| Situation | Display |
| --- | --- |
| Starting | Restrained expression / Getting ready / Checking the connection |
| Ready | Restrained expression / READY FOR DISINFECTION / no supporting body text |
| Run complete | Restrained expression / Run complete / UV is off |
| Fault | Neutral expression / A little help, please / Please contact the operator; diagnostic details in Menu |
| Pairing | Phone instructions and grouped code |
| Countdown or resume | Warning symbol, countdown, leave-room and close-door instructions |
| Active UV | Danger symbol, UV LIGHT ON, STAY OUT, eye and skin hazard |
| Movement detected | UV PAUSED, movement detected, leave-room guidance |
| Moving or routine | Caution symbol, current motion state, keep-clear instruction |
| Charge departure | Caution symbol, departure timer, keep-clear instruction and physical stop guidance |
| Emergency stop | Red body, physical stop pictogram, stopped state and release guidance |
| Interrupted run | UV OFF and interruption reason |

Personification is strongest in everyday interactions. Hazard screens retain direct safety instructions and recognisable symbols. No new sounds or voice behaviours are introduced. Lamp interlocks, state priorities, automatic charge thresholds, and existing speech remain unchanged. The app never asserts that the room is safe to enter.

## Design basis and checks

HSE signage guidance informs legible instructions, colour plus shape and explicit warning words: https://www.hse.gov.uk/pubns/books/l64.htm . W3C contrast guidance provides a readability baseline: https://www.w3.org/WAI/WCAG21/Understanding/contrast-minimum.html . This is not a claim of signage certification; icons are custom drawn.

Paparazzi captures all public states, pairing, resume, charging travel, battery warning boundaries and unknown data, service tools and Wi-Fi setup at mdpi and hdpi. The four-row contact sheet includes all sample states. The Android debug build is checked. Actual viewing distance, glare, physical emergency stop operation and voice audibility require validation on the robot.

The everyday face has a brief blink approximately every 6.2 seconds and a subtle eight-second lighting cycle. Typography, layout, battery readings and hazard instructions remain steady. The existing two-second breathing UV border remains. Compose animation clocks honour the platform animation duration scale.

## Current operator and service structure (latest)

Robot settings presents Status and Connections. Diagnostics, hardware tests and the activity log are secondary Service tools. Wi-Fi setup opens without a local PIN; see [deferred decisions](DEFERRED_DECISIONS.md). Connection progress uses a summary and compact component statuses; network/IP details are disclosed on request. The low-battery header retains its amber outline/text and uses a red fill. E-stop uses only the pressed-state hexagon and text in the shared header.

## UV enablement — current behavior

The development-only UV unlock gate has been removed by explicit user request. UV commands do not require a laptop unlock after install or reboot. The old lamp-unlock file is not consulted, and boot handling no longer clears a lamp enablement flag. Existing countdowns, E-stop, motion, sensor, telemetry and activity checks remain. Charge and routine development gates are separate and unchanged.
