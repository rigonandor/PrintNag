# Print Nag

A small Android app that watches the notifications of the Bambu Handy app. When a message arrives that is not a
print success, it pings on the alarm channel every few seconds until you press Stop.

Everything runs on the phone. The app has no internet permission.

## Build (on GitHub, nothing to install)

1. Put these files in a GitHub repository, on the branch `main`.
2. Open the repository's **Actions** tab. The job "Build APK" starts by itself and takes a few minutes.
3. Open **Releases** and download `PrintNag.apk`.

## Install on the phone

1. Open `PrintNag.apk` and allow the install (your browser or Files app asks once for "install unknown apps").
2. Open Print Nag and press **1. Grant notification access**, then switch Print Nag on in the list.
   If the switch is greyed out: App info, three dots at the top right, **Allow restricted settings**, then try again.
3. Press **2. Allow running in the background**.
4. Press **Test alarm**. Stop it with the button in the app or on the notification.

## Settings

- **Ping every**: seconds between pings (2 to 3600).
- **Loudness**: share of the phone's alarm volume used while the alarm runs. The old volume comes back afterwards.
- **Sound**: a siren (default), a short ping, or 4 seconds of the phone's alarm tone.
- **Do Not Disturb**: switched off while the alarm runs, then put back.
- **Words**: messages with a problem word always alarm, messages with a success word never do.
  The list at the bottom shows each printer notification and what the app decided, so the words can be tuned.

The alarm uses the alarm volume, which silent and vibrate mode do not mute. It gives up after 2 hours.
