#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0

import argparse
from pathlib import Path


def add_markers(source):
    qsee = "exec u:r:vendor_modprobe:s0 -- /vendor/bin/qseecom-start.sh"
    tee_state = (
        "${vendor.sys.listeners.registered:-unset},"
        "status=${vendor.sm8635.qseecom.status:-unset},"
        "daemon=${init.svc.vendor.qseecomd:-unset},"
        "keymint=${init.svc.vendor.keymint-qti:-unset},"
        "gatekeeper=${init.svc.vendor.gatekeeper_default:-unset}"
    )
    operations = {
        ("on post-fs", "exec_start gki.modprobe"): (
            "gki-modprobe", "${vendor.sm8635.gki_modules.status:-unset}",
        ),
        ("on post-fs", "start vendor.modprobe"): ("vendor-modprobe-start", None),
        ("on post-fs", qsee + " --wait-for-modules"): (
            "vendor-modules-wait",
            "${vendor.all.modules.ready:-unset},loader=${vendor.sm8635.vendor_modules.status:-unset}",
        ),
        ("on post-fs", "wait /dev/smcinvoke"): ("smcinvoke-wait", None),
        ("on post-fs", "wait /dev/dma_heap/qcom,qseecom"): ("qseecom-heap-wait", None),
        ("on post-fs", "wait /dev/dma_heap/qcom,qseecom-ta"): ("qseecom-ta-heap-wait", None),
        ("on post-fs", qsee): ("qseecom-start", tee_state),
        (
            "on property:vendor.qseecom.start_deferred=1 && property:vendor.sys.listeners.registered=true",
            qsee + " --start-deferred-clients",
        ): ("qseecom-deferred-clients", tee_state),
        ("on late-fs", "mount_all /vendor/etc/fstab.qcom --late"): ("late-mount", tee_state),
    }
    prefix = "    exec -- /system_ext/bin/ctwo_boot_trace"
    suffix = "${ro.boot.slot_suffix}"
    found = set()
    output = []
    action = None

    for line in source.splitlines():
        if line.startswith(("on ", "service ", "import ")):
            action = line
        command = line.strip()
        operation = (action, command)
        if operation in operations:
            if operation in found:
                raise ValueError(f"duplicate traced operation: {operation}")
            stage, value = operations[operation]
            status = f"={value}" if value else ""
            before_status = status if stage == "late-mount" else ""
            output.append(f"{prefix} before-{stage}{before_status} {suffix}")
            if command == qsee or command == qsee + " --start-deferred-clients":
                output.append(line.replace(qsee, qsee + " --trace", 1))
            else:
                output.append(line)
            output.append(f"{prefix} after-{stage}{status} {suffix}")
            if command == qsee:
                output.append(
                    "    exec_background -- /system_ext/bin/ctwo_boot_trace "
                    f"qseecom-errors=${{vendor.sys.listeners.registered:-unset}} {suffix}"
                )
            found.add(operation)
        else:
            output.append(line)

    if found != operations.keys():
        raise ValueError(f"missing traced operations: {operations.keys() - found}")
    return "\n".join(output) + "\n"


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("source", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    args.output.write_text(add_markers(args.source.read_text()))
