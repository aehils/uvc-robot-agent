# Deferred product and access decisions

Updated 9 November 2026. This is the review register for deliberately postponed decisions. An entry is not an instruction to implement it later: each item must be reconsidered and may be left out permanently.

## Decided 2026-11-10 (the user): nothing below is deferred any more

| Item | Decision | Follow-up |
|---|---|---|
| D01 pairing enforcement | **Kept, required by default.** The phone says so up front (Right Now, Pair now) and can forget a pairing. Wrong tries stay unlimited; each caller has its own 0.2 s gap and all callers together get 10 tries a second | None |
| D01 revocation | The robot's engineering view already forgets every paired phone; a phone can forget its own | None |
| D01 adb over Wi-Fi (root shell on port 5555) | **Off at delivery.** USB adb stays for updates and support | Packaging visit step (`ROBOT_PACKAGING_10MIN.md`) |
| D01 the navigation computer's web API (no login: any device on the Wi-Fi can switch the lamps directly) | **Look into locking it** so only the head unit can reach it. We own the robot | Investigation, after delivery prep |
| D01 authenticated transport (plain HTTP: a listener could copy a token) | **Add encryption later**: HTTPS on the phone link, with a robot certificate the phone trusts at pairing | Build later |
| D02 PIN before Wi-Fi setup | **Closed: no PIN, permanently.** Changing networks stays easy at the robot | The dormant PIN utility (`PinGate`, `agent pin`) was removed 2026-12-09 |

Also decided 2026-11-10: the robot works the same with or without a phone (R25's wait and R27's no-phone charge removed); everything is enabled once installed (pairing, going to charge, routines); UV needs no development unlock.

---

History, as written before 2026-11-10:

## D01 — Authentication and stricter access controls

**Status:** Deferred by the user. **Review outcome:** Undecided.

Current direction: prioritise a functioning, recoverable companion system. Avoid login, ownership and controller-takeover friction in this phase. Keep current identity checks and operating interlocks. This entry does not imply that all existing pairing/token behavior has been removed.

**Update 2026-11-10 (the user):** pairing is kept and required by default. The phone says so up front (Right Now, Pair now) and can forget a pairing. Still deferred: revocation from the robot, authenticated transport, restrictions on the navigation computer's web API.

Review later: phone authentication, revocation, authenticated transport and restrictions on the vendor control interface. Assess each separately against its practical benefit, added operator steps and recovery behavior. Keep STOP/OFF straightforward to reach.

Decide later:
- [ ] Add specific controls with a documented benefit and usable recovery path.
- [ ] Leave stricter controls out for the intended deployment.
- [ ] Obtain more deployment evidence before deciding.

Origin: the user's explicit postponement of authentication/access-control work; see the original resolution plan, section 6.

## D02 — Local PIN before Wi-Fi setup

**Current decision:** Remove the PIN gate from the robot's Wi-Fi screen. **Future review:** Deferred. **Review outcome:** Undecided.

Reason: this gate adds a separate credential to a basic connection/recovery task. In the previous implementation a missing PIN prevented Wi-Fi setup altogether. The user authorised its removal so it would not obstruct the current experience.

Current behavior: Manage Wi-Fi opens network selection directly. There is no setup-PIN prompt, wrong-PIN screen or PIN lockout in this workflow. The actual Wi-Fi password is still required where the network requires one. Existing UV-run restrictions on network changes and the display-first/navigation-second joining sequence remain.

The reusable PIN storage/checking utility and laptop command were kept as dormant infrastructure until 2026-12-09, when they were removed (D02 closed). A `files/setup_pin` left on a robot from before is ignored.

Revisit only if deployment shows a real need to restrict who changes the robot's network. Compare a PIN with lighter alternatives and an unrestricted recovery path. Evaluate how staff obtain/reset credentials, how a missing credential is handled and whether extra steps solve an observed problem.

Decide later:
- [ ] Keep the PIN removed permanently.
- [ ] Use a different, less intrusive protection.
- [ ] Restore a PIN with a clear reason and usable setup/recovery design.

Related implementation: the robot agent's `WifiScreen.kt`. Gallery IDs R27–R30 and R48 are retired historical references, not current steps.

## Other unresolved work

The original resolution plan supplied with the review remains the source for reliability work, shared-control coordination, hardware evidence and other proposed improvements. Those proposals are not automatically classified as user-approved future features. Add a review entry here when a specific product decision is deliberately postponed.

## Resolved: UV development enablement

The user explicitly requested removal of the development-only UV unlock gate. Startup, periodic processing and reboot handling no longer consult or clear a lamp-unlock file. This is a decided change, not a deferred proposal. Do not restore a laptop unlock requirement without a new product decision. Other operating checks remain.
