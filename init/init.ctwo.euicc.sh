#!/vendor/bin/sh
# SPDX-License-Identifier: Apache-2.0

set -eu

load_hardware_utags() {
    reload=/proc/hw/reload
    case "$(cat "$reload")" in
        2)
            # The UTAG driver loads the hardware partition into procfs on request.
            printf '1\n' > "$reload"
            ;;
        0) ;;
        *) return 1 ;;
    esac
    [ "$(cat "$reload")" = 0 ] || return 1
}

invalid_hardware() {
    printf 'ctwo: %s\n' "$1" >&2
    exit 1
}

read_hardware_tag() {
    local tag=/proc/hw/$1
    local value

    [ -e "$tag" ] || return 0
    value=$(cat "$tag/ascii") || return 1
    value=$(printf '%s\n' "$value" | sed 's/^[[:space:]]*//; s/[[:space:]]*$//')
    case "$value" in
        ''|*[!A-Za-z0-9_-]*) return 1 ;;
    esac
    printf '%s\n' "$value"
}

publish_hardware_property() {
    local key=$1 value=$2
    local configured

    configured=$(getprop "$key")
    case "$configured" in
        '') setprop "$key" "$value" ;;
        "$value") ;;
        *) invalid_hardware "conflicting $key" ;;
    esac
    [ "$(getprop "$key")" = "$value" ] || invalid_hardware "could not publish $key"
}

select_hardware_sku() {
    local boot_sku dualsim uwb sku nfc barometer tag value

    boot_sku=$(getprop ro.boot.product.hardware.sku)
    case "$boot_sku" in
        ''|ne|neu|dne|dneu) ;;
        *) invalid_hardware "unsupported bootloader SKU" ;;
    esac

    dualsim=$(read_hardware_tag dualsim) || invalid_hardware "invalid dualsim tag"
    uwb=$(read_hardware_tag uwb) || invalid_hardware "invalid UWB tag"
    dualsim=$(printf '%s' "$dualsim" | tr '[:upper:]' '[:lower:]')
    uwb=$(printf '%s' "$uwb" | tr '[:upper:]' '[:lower:]')
    # A missing tag may be inferred from a recognized bootloader SKU.
    # A present tag must be valid and agree with it.
    if [ -z "$dualsim" ]; then
        case "$boot_sku" in
            ne|neu) dualsim=false ;;
            dne|dneu) dualsim=true ;;
        esac
    fi
    if [ -z "$uwb" ]; then
        case "$boot_sku" in
            ne|dne) uwb=false ;;
            neu|dneu) uwb=qorvo ;;
        esac
    fi
    case "$dualsim/$uwb" in
        false/false) sku=ne ;;
        false/qorvo) sku=neu ;;
        true/false) sku=dne ;;
        true/qorvo) sku=dneu ;;
        *) invalid_hardware "missing or invalid dualsim/UWB tags" ;;
    esac
    [ -z "$boot_sku" ] || [ "$boot_sku" = "$sku" ] ||
        invalid_hardware "bootloader SKU disagrees with factory tags"

    nfc=$(read_hardware_tag nfc) || invalid_hardware "invalid NFC tag"
    barometer=$(read_hardware_tag barometer) || invalid_hardware "invalid barometer tag"
    nfc=$(printf '%s' "${nfc:-ese_st}" | tr '[:upper:]' '[:lower:]')
    barometer=$(printf '%s' "${barometer:-false}" | tr '[:upper:]' '[:lower:]')
    [ "$nfc" = ese_st ] || invalid_hardware "unsupported NFC tag"
    case "$barometer" in
        true|false) ;;
        *) invalid_hardware "unsupported barometer tag" ;;
    esac

    publish_hardware_property ro.vendor.hw.dualsim "$dualsim"
    publish_hardware_property ro.vendor.hw.uwb "$uwb"
    publish_hardware_property ro.vendor.hw.nfc "$nfc"
    publish_hardware_property ro.vendor.hw.barometer "$barometer"
    publish_hardware_property ro.vendor.hw.product_sku "$sku"

    for tag in ecompass fps; do
        if value=$(read_hardware_tag "$tag"); then
            [ -z "$value" ] || publish_hardware_property "ro.vendor.hw.$tag" "$value"
        else
            printf 'ctwo: ignoring invalid optional %s tag\n' "$tag" >&2
        fi
    done
}

verify_thales_profile() {
    felica=$(getprop ro.vendor.hw.felica)
    case "$felica" in
        true|false) ;;
        *) return 1 ;;
    esac

    sku=$(getprop ro.vendor.hw.product_sku)
    [ -n "$sku" ] && [ "$(getprop ro.boot.product.hardware.sku)" = "$sku" ] ||
        invalid_hardware "effective ODM SKU does not match the hardware selection"

    profiles=/vendor/etc/ctwo-thales
    cmp -s "$profiles/$felica/manifest.xml" "$profiles/active/manifest.xml" &&
        cmp -s "$profiles/$felica/permissions.xml" "$profiles/active/permissions.xml" &&
        cmp -s "$profiles/$felica/nfc.conf" "$profiles/active/nfc.conf" &&
        cmp -s "$profiles/$felica/nfc.conf" /vendor/etc/libnfc-nci.conf &&
        cmp -s "$profiles/$felica/manifest.xml" /vendor/etc/vintf/manifest/ctwo_thales.xml
}

case "${1:-}" in
    --select-thales)
        load_hardware_utags
        select_hardware_sku
        # STOCK17 defaults to non-FeliCa only when the loaded descriptor
        # has no radio tag. A present but unusable tag is a read failure.
        region=$(read_hardware_tag radio) || invalid_hardware "invalid radio tag"
        region=$(printf '%s' "$region" | tr '[:lower:]' '[:upper:]')
        felica=false
        [ "$region" != JPN ] || felica=true

        publish_hardware_property ro.vendor.hw.felica "$felica"
        exit 0
        ;;
    --verify-thales)
        verify_thales_profile
        exit 0
        ;;
    --start-thales)
        verify_thales_profile
        if [ "$felica" = false ]; then
            setprop ctl.start vendor.keymint-strongbox
            setprop ctl.start vendor.weaver_hal_service
            setprop ro.vendor.ctwo.thales.active true
        fi
        exit 0
        ;;
esac

load_hardware_utags
# The stock hardware descriptor defaults to false when esim is absent.
esim=$(read_hardware_tag esim) || invalid_hardware "invalid eSIM tag"
esim=$(printf '%s' "${esim:-false}" | tr '[:upper:]' '[:lower:]')

case "$esim" in
    true|false) publish_hardware_property ro.vendor.hw.esim "$esim" ;;
    *) exit 1 ;;
esac
