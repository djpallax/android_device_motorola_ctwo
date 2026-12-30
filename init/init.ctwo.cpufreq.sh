#!/vendor/bin/sh
# SPDX-License-Identifier: Apache-2.0

select_governor() {
    policy="/sys/devices/system/cpu/cpufreq/policy$1"
    remaining=5

    # WALT registers after the CPUFreq policies can first appear.
    while :; do
        governors=
        if IFS= read -r governors < "$policy/scaling_available_governors"; then
            case " $governors " in
                *" walt "*)
                    if printf '%s\n' walt > "$policy/scaling_governor"; then
                        return 0
                    fi
                    ;;
            esac
        fi

        [ "$remaining" -gt 0 ] || break
        /vendor/bin/toybox_vendor sleep 1 || break
        remaining=$((remaining - 1))
    done

    case " $governors " in
        *" schedutil "*) printf '%s\n' schedutil > "$policy/scaling_governor" ;;
        *) return 1 ;;
    esac
}

status=0
for cpu in 0 3 7; do
    select_governor "$cpu" || status=1
done
exit "$status"
