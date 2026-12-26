# Shared format fixtures

Desktop and web decode these to prove they read what Android writes. The
values they must find are the assertions in
`compat/SharedFixturesTest.kt`. All passwords here are test values.

- `sync-v3.tabssh`: sync file, password `Fixture-Password-1!`
- `backup-v4.tabssh`: backup archive, password `Fixture-Password-1!`; its
  `secrets.json` was added by hand, as a JVM test has no Keystore
- `pairing-v1.qr`: QR pairing text, code `123456`, expires in 2100;
  Android has no pairing sender, so it was encoded by the test and checked
  with Android's decoder

Do not regenerate a fixture to make a change pass. A format change adds a
new file beside the old one.
