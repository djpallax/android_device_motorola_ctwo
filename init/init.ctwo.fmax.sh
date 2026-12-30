#!/vendor/bin/sh
# Smart FMAX profiles: 0 normal, 1 saver, 2 extreme. No arbitrary limits from userspace.
set -f
node=/proc/sys/walt/sched_fmax_cap
cpu=/sys/devices/system/cpu/cpufreq
normal='1708800 2707200 2147483647'
saver='1708800 2361600 2457600'
extreme='1478400 1920000 2150400'

report() {
    /vendor/bin/log -t CtwoFmax "$1"
}
stop_fmax() {
    report "$1"
    exit 0
}
read_cap() {
    # proc_dointvec may include a fourth, unused slot. Never write that slot.
    # A sysctl may return EOF after a short read. Use one buffered read.
    values=$(cat "$node") || return 1
    set -- $values
    case "$#" in
        3) ;;
        4) [ "$4" = 2147483647 ] || return 1 ;;
        *) return 1 ;;
    esac
    current="$1 $2 $3"
}
read_cap || stop_fmax "unavailable or unexpected topology"
wanted=${1:-invalid}
case "$wanted" in
    2) target=$extreme ;;
    1) target=$saver ;;
    0) target=$normal ;;
    *) stop_fmax "unknown mode" ;;
esac
case "$current" in
    "$normal"|"$saver"|"$extreme") ;;
    *) stop_fmax "foreign cap preserved: $current" ;;
esac
[ "$current" != "$target" ] || stop_fmax "unchanged: $current"
if [ "$wanted" != 0 ]; then
    for policy in 0 3 7; do
        governor=$(cat "$cpu/policy$policy/scaling_governor") &&
            [ "$governor" = walt ] || stop_fmax "unexpected governor on $policy"
    done
fi
before=$current
read_cap && [ "$current" = "$before" ] || stop_fmax "cap changed concurrently"
printf '%s\n' "$target" > "$node" || stop_fmax "write failed: $target"
read_cap && [ "$current" = "$target" ] || stop_fmax "readback mismatch: $target"
stop_fmax "verified: $before -> $current"
