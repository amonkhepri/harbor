# MX-071 encrypted room interoperability attempt

2026-12-12, card `t_b388d671`, product base `ea1512f6f874aca7ed574920bc51b6043f9ff57f`.

## Result

**Not proven.** This attempt did not reach Matrix login, room membership,
encrypted send or receive, or restart verification. No device or key error was
observed or classified. No simulated test is presented as network proof.

## Sanitized observations

- The local disposable homeserver's client versions endpoint returned HTTP 200.
  This proves endpoint availability, not account access or encryption.
- The Android SDK lists the authorized `Pixel_7` and `Medium_Phone_API_36.1`
  AVDs. No physical phone was connected or used.
- Started `Pixel_7` on emulator-5560 with `-no-snapshot-save -no-window
  -no-audio`; the emulator reported a cold boot. ADB initially reported it
  offline, then connected. After more than two minutes, `sys.boot_completed`
  was still empty and `service check package` reported `Service package: not
  found`. The emulator was stopped without clearing its data. Consequently the
  installed app and any existing session could not be inspected in this run.
- The nominated disposable account fixture exists, but this run's explicit
  prohibition on reading credentials prevents using that file to authenticate.
  No alternative authenticated session was established. The independent client
  was not started and no room or event was created in this attempt.

## Next proof required

Provide a usable booted disposable AVD and an authorized authentication
mechanism that does not require the implementer to read credentials. Then test
Harbor and an independent client in a private encrypted disposable room: each
must decrypt the other's real event, and the checks must be repeated after a
Harbor restart without clearing its state. Record any device/key failure by
category without keys or credentials. The earlier 2026-12-10 Element-side
encrypted send is historical evidence only; it does not establish Harbor
receive or bidirectional decryption at this base.
