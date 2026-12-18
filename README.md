# Print Nag

A small Android app that sounds a repeating alarm when a Bambu Lab print goes wrong, until you press Stop.

It has two sources:

1. **The printers themselves, on the home network.** Each printer publishes its status locally
   (MQTT over TLS, port 8883). The app listens and alarms when a print pauses, fails or reports an error.
   This does not depend on Bambu Handy or on the cloud, and it works with the printers in cloud mode.
2. **Bambu Handy's notifications**, as a backup. A message that is not a print success sets off the alarm.

The app only listens. It sends the printers one harmless "send me your status" request and nothing else.
Nothing leaves the home network.

## Build (on GitHub, nothing to install)

Every push to `main` builds the app. The finished `PrintNag.apk` is on the **Releases** page.

## Install on the phone

1. Open `PrintNag.apk` and allow the install. If Play Protect blocks it, pause Play Protect scanning,
   install, and switch scanning on again.
2. Open Print Nag. Press **1. Grant notification access** and switch Print Nag on.
3. Press **2. Allow running in the background**.
4. Press **Test alarm**.

## Add the printers

1. On the home Wi-Fi, press **Find printers on this Wi-Fi**. The app listens for 10 seconds and fills in
   the name, IP address and serial number of each printer it hears.
2. Type each printer's **access code**. It is on the printer's screen, in the network settings.
3. Press **Save and connect**. Each printer's line should turn to "Connected".

If a printer is not found, type its IP address and serial number by hand. Give the printers a fixed IP
address in the router, so the saved address stays right.

## What sets off the alarm

- The print state changes to paused or failed (a print you cancel yourself does not count).
- The printer reports an error code, or a new warning (HMS code) that is more than a notice.
- Bambu Handy posts a message that is not a success message (can be switched to problem words only).

## Good to know

- The alarm plays on the alarm volume, which silent mode does not mute, and Do Not Disturb is switched
  off while it runs.
- While at least one printer is reachable, the app keeps the phone's processor awake so that it can
  listen. That costs some battery at home. Away from home it lets the phone sleep.
- The printer's certificate is self-signed, so the app does not check it. The connection is used only
  for the printer addresses you entered.
- The access codes are stored on the phone, in the app's private storage, and are not included in backups.
