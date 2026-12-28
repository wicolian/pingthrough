#!/usr/bin/env bash
# Starts one emulator on a Linux x86_64 machine with KVM and waits until it is ready.
# Use: emulator.sh android-35
set -euo pipefail
image="system-images;$1;google_apis;x86_64"
export ANDROID_AVD_HOME="${ANDROID_AVD_HOME:-$HOME/.android/avd}"
mkdir -p "$ANDROID_AVD_HOME"

if [ ! -w /dev/kvm ]; then sudo chmod 666 /dev/kvm; fi
tools=$(ls -d "$ANDROID_HOME"/cmdline-tools/latest/bin)
set +o pipefail # "yes" ends with a broken pipe
for _ in 1 2 3; do # now and then the download arrives broken
  if yes | "$tools/sdkmanager" --install emulator platform-tools "$image" > /dev/null; then break; fi
  sleep 10
done
set -o pipefail
echo no | "$tools/avdmanager" create avd --force --name test --package "$image" --device pixel_7
# Older command-line tools write target=android-0 for Android 17. The emulator then picks a wrong graphics
# mode, and the screen system of the phone crashes every few seconds.
sed -i "s/^target=.*/target=$1/" "$ANDROID_AVD_HOME/test.ini"
grep -H target "$ANDROID_AVD_HOME/test.ini" "$ANDROID_AVD_HOME/test.avd/config.ini" || true
sed -i "s/^target=.*/target=$1/" "$ANDROID_AVD_HOME/test.avd/config.ini"
# Android 17 does not fit in the default size.
sed -i '/^disk.dataPartition.size/d' "$ANDROID_AVD_HOME/test.avd/config.ini"
echo disk.dataPartition.size=12G >> "$ANDROID_AVD_HOME/test.avd/config.ini"
nohup "$ANDROID_HOME/emulator/emulator" -avd test -no-window -no-audio -no-boot-anim -no-snapshot -no-metrics \
  -gpu swiftshader_indirect -memory 6144 -cores 4 > emulator.log 2>&1 &

adb="$ANDROID_HOME/platform-tools/adb"
for _ in $(seq 240); do
  if [ "$("$adb" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]; then
    # Newer images say that they are ready, and then stay busy or even restart. Wait for a calm minute.
    calm=0; last=
    for _ in $(seq 90); do
      now=$("$adb" shell pidof system_server 2>/dev/null | tr -d '\r' || true)
      load=$("$adb" shell cat /proc/loadavg 2>/dev/null | cut -d. -f1 || echo 99)
      if [ -n "$now" ] && [ "$now" = "$last" ] && [ "${load:-99}" -lt 8 ]; then calm=$((calm + 1)); else calm=0; fi
      last=$now
      [ $calm -ge 6 ] && break
      sleep 5
    done
    echo "system_server $last, load $load"
    "$adb" shell "logcat -d -b crash | tail -30" || true
    "$adb" shell "logcat -d -b system,main | grep -iE 'watchdog|lowmemory|am_crash|SYSTEM_SERVER' | tail -20" || true
    exit 0
  fi
  sleep 2
done
tail -50 emulator.log
exit 1
