# TODO

Bringing the app in line with the updated AI.md (template commit 9e1a0fe39883), PART 5 and PART 7. Form changes only; no feature is removed. Template contradictions are logged in ~/Projects/github/claudemgr/TODO.ANDROID.md.

- [ ] Spec defect, decision needed: AI.md makes MissingTranslation a lint error (PART 7, "No key-shaped text") but also says locale folders arrive as translations do. values-de, values-es and values-fr hold 112 of 3604 strings each (3549 missing in the last lint run), so the error cannot be enabled without translating about 3500 strings or deleting the three locales. It stays a warning. HardcodedText and ExtraTranslation are errors.
- [ ] Preferences (PART 5): list every key, type and default in IDEA.md `### Preferences` and add the wrapper test that asserts the defaults. Defaults are also written in the XML preference screens (106 `android:defaultValue`) and 95 call sites use the shared preferences directly, so the wrapper does not yet own every key once. The key naming scheme conflicts with "never rename a shipped key"; shipped keys stay.
- [ ] IDEA.md `### UI components`: the project-defined components and the screen kind of each of the 57 activities.
- [ ] Layouts by size class (PART 7): 33 screens are done and covered by ScreenLayoutBySizeClassTest (ContentWidth* views, ColumnsLayout, width and column tokens). Still to do: the two-column form on connection edit, network route, port forward, sync settings and import/export (their save buttons sit inside the form), editor and options side by side on the compose and run config editors, and the SFTP, container detail, stack detail, cluster command, port forwarding, keyboard customization, recordings, stats, main, terminal and settings screens and the dialogs.
- [ ] Forms, fields and filters (PART 7): input type, IME action and autofill hints per field kind; one filter surface per list.
- [ ] Cards, switches, buttons and text (PART 7): five button roles, switch rows for on/off choices, named icon-only controls, no key-shaped text.
- [ ] Spec-driven layout tests: each screen kind at compact, medium, expanded and large widths, dark and light, right-to-left, font scale 2.0.
