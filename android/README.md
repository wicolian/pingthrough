# pingthrough for Android

Sends the sign-in codes your phone gets to your own server, so your own AI agents can use them. For your own phone and your own server.

It works on Android 8 and later. It is tested on Android 14, 15, 16 and 17.

## What it does, and what it never does

- It sends a message only if it finds a sign-in code in it. It sends the whole message, because your agent has to know which site the code is for.
- Messages about banks, cards, payments, tax, national identity or trading stay on the phone. The filter runs before anything is sent, and it holds back too much rather than too little. The server checks again.
- If you want more, you can pick apps whose whole notifications are sent. That works only after you run `pingthrough keep all` on your server.
- While it is on, a notification says "Sending to" and the name of your server, with a Pause button. No notification, no sending.
- It talks to one address: the server you paired. No analytics, no updates, no commands from outside.
- It does not save or log messages. The list in the app shows the time, the app and the result.
- It skips notifications from a work profile.
- `https` only.
- It uses the camera only when you tap a button for it, to read a QR code. No picture is kept.

## Install

1. Download the APK from the [latest release](https://github.com/wicolian/pingthrough/releases/latest) on the phone and open it. Android asks whether your browser may install apps. Allow it.
2. On your server, run `pingthrough add phone`. It shows a QR code and a link.
3. In the app, tap **Open camera** and point it at the QR code. Or open the link on the phone and tap **Open in the app** there, or tap **Paste a link instead**. The app shows the name of the server. Tap **Connect** only if it is yours.
4. The app then asks for one thing at a time. The next part has the exact taps.
5. At the last step, tap **Send a test**. When it says **It got through**, tap **Done**.

From a computer instead: `adb install pingthrough-VERSION.apk`. Then Android does not restrict the app, and you can skip the "restricted settings" steps below.

## The exact taps

These are the names on a phone with plain Android, such as a Pixel. Other brands move things around.

### Android 14

1. **Let it show when it is on**: tap **Allow the notification**, then **Allow**.
2. **Let new texts through**: tap **Allow texts**, then **Allow**.
3. **Let codes from other apps through**: tap **Open settings**, then the switch **Allow notification access**. Android says "Restricted setting". Tap **OK**.
4. Go back to pingthrough. It now says what to do. Tap **App info**. Tap the three dots at the top right, then **Allow restricted settings**.
5. Go back, tap **Open settings** again, then the switch, then **Allow**.

### Android 15, 16 and 17

1. **Let it show when it is on**: tap **Allow the notification**, then **Allow**.
2. **Let new texts through**: tap **Allow texts**. Android says "App was denied access to SMS". Tap **OK** (**Close** on newer versions).
3. pingthrough now says what to do. Tap **App info**. Tap the three dots at the top right, then **Allow restricted settings**.
4. Go back to pingthrough and tap **Allow texts**, then **Allow**.
5. **Let codes from other apps through**: tap **Open settings**, then the switch **Allow notification access**, then **Allow**.

The three dots appear only after Android has refused once, so do the steps in this order.

On every version, the app then asks to **run while the phone sleeps**. You can tap **Skip**. Plain Android does not need it. Some brands stop apps in the background, and then it helps. What you skipped is in the settings (the icon at the top right), so you can allow it later.

## Authenticator codes

Your agents can also make the codes of an authenticator app, without the phone. Bring the accounts over once:

1. In Google Authenticator: menu, **Transfer accounts**, **Export accounts**. Pick only what your agents need.
2. Take a screenshot of each QR code. If Android does not let you, turn off **Privacy screen** in the settings of Google Authenticator first.
3. Share the screenshots to pingthrough from your photo app. Or open pingthrough, the icon at the top right, **Authenticator codes**, **Add**, and choose them, paste one, or use the camera.

The app reads the QR codes on the phone, sends the accounts to your server at once, and says what happened to each one. Then it offers to delete the screenshots, because they hold your keys. Do that.

- Accounts about money or identity are taken out on the phone. They never leave it.
- While the app is paused, nothing is sent. It waits until you turn it on.
- An export can be several QR codes. The app says which part it has, for example "2 of 3 read".
- Links that start with `otpauth://` or `otpauth-migration://` open in the app too. Any web page can open such a link, so the app first shows the names of the accounts. It sends them only after you tap **Add to** your server.
- A picture shared to the app is sent without that question, also when another app on the phone shares it by itself. The worst case is an account in your list that you did not want: it cannot read or replace one that is there, and the app shows what was added.
- The keys are kept in memory until your server has them, never in a file or a log.

## What your agents say and ask

If your server can send messages to phones, they come here too. An older server does not, and then the app shows only your codes.

- **Messages** are in the list at home. Tap one to read all of it. Links open only after a tap, and only on public `https` addresses. A button in a message only tells your server that you tapped it.
- **Questions** fill the screen, with the time that is left. Nothing is answered before you tap, and no answer means no. You cannot answer from the notification or the lock screen, because there you might not see the whole question.
- **Alarms** are the only red screen. They ring until somebody taps **I have it**. **Quiet for an hour** stops the ringing on this phone only. An alarm also shows above the lock screen, with its text.
- **Who may ring this phone?** is in the settings: **Always**, **Daytime** (not from 22:00 to 7:00) or **Silent**. Urgent messages ring at night too, unless you choose Silent.

While you pause the app, no codes are sent, but messages and questions still come. Messages are kept in memory only.

## When Android hides a code

From Android 15, the system can hide a code from apps that read notifications. They get "Sensitive notification content hidden" instead. pingthrough then says **Android hid a code**. Tap **Show me how** there, or read on.

| Where the code comes from | Android 14 | Android 15 | Android 16 | Android 17 |
|---|---|---|---|---|
| Text message | works | works | works | works |
| Text message made for one website (WebOTP, it ends in `@example.com #123456`) | works | works | works | needs the fix below |
| Notification of a mail or chat app | works | can need the fix below | works | works |

Newer system parts hide only the notifications of the text message app. Google can change this with an update.

**The fix, with a computer.** Turn on USB debugging, connect the phone, run this, then open pingthrough once:

    adb shell appops set io.github.wicolian.pingthrough RECEIVE_SENSITIVE_NOTIFICATIONS allow

This is only for pingthrough, and it stays after a restart. To undo it, run the same command with `default` in place of `allow`.

**The fix, without a computer.** Settings, Notifications, turn off **Enhanced notifications**. This also turns off suggested replies, and every app with notification access can then see codes. The first way is better.

## Why the app targets Android 16

Android 17 holds back every text message with a code for three hours from apps that target Android 17 ([source](https://developer.android.com/about/versions/17/behavior-changes-17)). So this app targets Android 16. The WebOTP messages in the table are held back from all apps ([source](https://developer.android.com/about/versions/17/behavior-changes-all)).

## What does not work

- After a restart, nothing is sent until you unlock the phone once.
- If the phone or the server is offline, the app tries for two minutes and then drops the code. By then most codes are dead.
- Chat messages sent as RCS are not text messages. They count as notifications of the Messages app, so from Android 15 they can be hidden.
- If you force stop the app, it stays off until you open it.
- With Google's [Advanced Protection](https://support.google.com/android/answer/16339980) on, a phone does not install apps from outside a store.
- From 2027, Google plans to ask for [registered developers](https://developer.android.com/developer-verification/guides/faq) worldwide. For apps that are not registered, there is a setting with a one-day wait. Installing with `adb` stays possible.
- A server with a certificate that the phone does not trust.

## Build and test

    cd android
    ./gradlew testDebugUnitTest assembleDebug

Every push runs [the workflow](../.github/workflows/android.yml): unit tests for the filter and the code finder, then `e2e/e2e.py` on emulators with Android 14, 15, 16 and 17. That test installs the app the way a download is installed, taps through the permissions above, and sends real text messages and notifications to a small test server. It checks that codes arrive with the screen off and after a restart, and that bank messages never do. It also imports a made-up export from an authenticator app, and answers a question, takes an alarm and changes who may ring. One more job takes pictures of every screen by day, at night, with large text and on a small phone.

The look is in [`design/`](../design/README.md). `pictures.py` copies its pictures into the app.

A tag such as `v1.2.3` adds the APK to the release. Without the secrets `ANDROID_KEYSTORE_BASE64` and `ANDROID_KEYSTORE_PASSWORD`, the file name ends in `-debug-signed.apk`. Android updates an app only if the new version has the same signature.
