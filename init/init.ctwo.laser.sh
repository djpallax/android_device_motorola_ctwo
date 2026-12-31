#!/vendor/bin/sh
# SPDX-License-Identifier: Apache-2.0

# Load the factory calibration of the VL53L1 autofocus rangefinder, as the stock
# init.mmi.laser.sh does. Persist is only read.
calibration=/mnt/vendor/persist/camera/vl53l1_cali.bin

notice() {
    echo "init.ctwo.laser: $1" > /dev/kmsg
}

# The rangefinder attributes hang from its input device.
node=
for candidate in /sys/devices/virtual/input/input*; do
    if [ -e "$candidate/smudge_correction_mode" ]; then
        node=$candidate
        break
    fi
done
if [ -z "$node" ]; then
    notice "rangefinder not found"
    exit 1
fi

if [ ! -f "$calibration" ]; then
    notice "no factory calibration"
elif /vendor/bin/toybox_vendor cat "$calibration" > "$node/calibration_data"; then
    notice "factory calibration loaded"
else
    notice "factory calibration rejected"
fi

# Compensate a dirty cover glass, except in factory mode.
if [ "$(getprop ro.bootmode)" = mot-factory ]; then
    echo 0 > "$node/smudge_correction_mode"
else
    echo 1 > "$node/smudge_correction_mode"
fi
notice "smudge correction $(/vendor/bin/toybox_vendor cat "$node/smudge_correction_mode")"
