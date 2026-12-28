# Pingthrough for iPhone

A small app for your own iPhone and your own server. You build it yourself. It is not in a store.

It needs iOS 17 or later. You need a Mac with Xcode 26 or later (tested with 27.3), and any Apple ID. A free one is enough.

## What it does

- **Connects** to your server with the QR code or the link from `pingthrough add iphone`. The link stays in the iPhone's Keychain.
- **Shows questions** from your agents, full size: yes or no, or a few choices. Nothing is chosen in advance. No answer means no.
- **Copies authenticator accounts** to your server from screenshots, the camera, a pasted or dropped picture, or the Share sheet. The picture is read on the phone and does not leave it. Then the app offers to delete the screenshots, because they hold your keys.
- **Sends texts** through the action **Send to my server** in Apple's Shortcuts app. **Pause** and **Resume** are actions too.
- **Pauses.** "Paused. Nothing leaves this phone." is true for the whole app and its actions. One function sends everything, and it checks this first.

## What it cannot do

- **It cannot read your texts or the notifications of other apps.** iOS lets no app do that. Codes come only through your own automation in Shortcuts. The app shows the steps.
- **It cannot call you when it is closed.** Notifications need a paid Apple membership. It shows questions while it is open. For the locked phone, use the web page of your server on your Home Screen. The app opens it for you.
- **With a free Apple ID it stops after 7 days.** Install it again before that. Your link stays.

## Put it on your iPhone

1. **Get the code.** `git clone https://github.com/wicolian/pingthrough`
2. **Add your Apple ID to Xcode.** Xcode, Settings, Apple Accounts, **+**. Then choose your name, **Manage Certificates**, **+**, **Apple Development**.
3. **Write your own settings.** Git ignores this file. The id must be yours alone, so change `com.example`:

   ```sh
   cd pingthrough/ios/App
   team=$(security find-certificate -c "Apple Development" -p | openssl x509 -noout -subject -nameopt sep_multiline | sed -n 's/ *OU=//p')
   printf 'DEVELOPMENT_TEAM = %s\nPINGTHROUGH_ID = com.example.pingthrough\n' "$team" > Config/Local.xcconfig
   ```

4. **Connect the iPhone** with a cable and tap **Trust**. Open `Pingthrough.xcodeproj`, choose your iPhone at the top and press Run (⌘R).
5. **The first time only, on the iPhone:**
   - Settings, Privacy & Security, **Developer Mode**: on. The phone restarts.
   - Settings, General, **VPN & Device Management**: choose your Apple ID and tap **Trust**.
   - Press Run once more.
6. **Connect it.** Run `pingthrough add iphone` on your server and scan the QR code with the app.

Every 7 days: open the project and press Run again. The first page behind the icon at the top right says until when your install works. After the first time it also goes over Wi-Fi, if you turned on **Connect via network** for the phone in Xcode (Window, Devices and Simulators).

A free Apple ID allows 3 such apps on one iPhone at a time.

## Without a Mac next to you: xtool

[xtool](https://xtool.sh) can put a built app on an iPhone from Linux, so a small server at home can renew it each week. **We have read how it works, but not tried it.**

Build the file once on a Mac:

```sh
xcodebuild -project Pingthrough.xcodeproj -scheme Pingthrough -configuration Release -destination generic/platform=iOS -derivedDataPath build CODE_SIGNING_ALLOWED=NO
mkdir -p build/Payload && cp -R build/Build/Products/Release-iphoneos/Pingthrough.app build/Payload/
(cd build && zip -qr Pingthrough.ipa Payload)
```

Then on Linux: `xtool auth`, and each week `xtool install Pingthrough.ipa`.

Know this first:

- **The sign-in is the risk.** With a free Apple ID, xtool asks for your password and a code, and talks to Apple the way Xcode does, through interfaces that Apple does not publish. It also uses a server of a third party to look like a Mac. Its own guide advises a second Apple ID that you use for nothing else. Do the same. An API key avoids this, but needs the paid membership.
- It breaks when Apple changes something. The last time was in December 2026.
- xtool signs the app in its own way, so the **Share sheet part does not see your link**. Copying accounts inside the app works.
- The first time needs a cable. The usual Linux service for iPhones (`usbmuxd`) does not do Wi-Fi.
- Version 1 builds only Swift packages, so it cannot build this project. A beta of version 2 says it can build Xcode projects.

## Work on it

`Shared` is in the app and in the Share sheet part, `App` is only in the app, `Share` is the Share sheet part. The pictures, the font and the logos come from [`design/`](../../design). No packages.

```sh
xcodebuild test -project Pingthrough.xcodeproj -scheme Pingthrough -destination "platform=iOS Simulator,name=iPhone 17"
```

In the simulator the debug build also takes a server on the same Mac: `python3 pingthrough.py serve --listen 127.0.0.1:8795` and a link that starts with `http://atlas.localhost:8795/`. Every other link must be `https`.

If the app ever gets notifications, they have one place: `Model.refresh()` asks the server for everything that is new.
