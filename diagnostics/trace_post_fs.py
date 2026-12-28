#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0

import argparse
from pathlib import Path


def add_markers(source):
    qsee = "exec u:r:vendor_modprobe:s0 -- /vendor/bin/qseecom-start.sh"
    operations = {
        "exec_start gki.modprobe": ("gki-modprobe", "${vendor.sm8635.gki_modules.status:-unset}"),
        "start vendor.modprobe": ("vendor-modprobe-start", None),
        qsee + " --wait-for-modules": (
            "vendor-modules-wait",
            "${vendor.all.modules.ready:-unset},loader=${vendor.sm8635.vendor_modules.status:-unset}",
        ),
        "wait /dev/smcinvoke": ("smcinvoke-wait", None),
        "wait /dev/dma_heap/qcom,qseecom": ("qseecom-heap-wait", None),
        "wait /dev/dma_heap/qcom,qseecom-ta": ("qseecom-ta-heap-wait", None),
        qsee: ("qseecom-start", "${vendor.sys.listeners.registered:-unset}"),
    }
    prefix = "    exec -- /system_ext/bin/ctwo_boot_trace"
    suffix = "${ro.boot.slot_suffix}"
    found = set()
    output = []
    post_fs = False

    for line in source.splitlines():
        if line.startswith(("on ", "service ", "import ")):
            post_fs = line == "on post-fs"
        command = line.strip()
        if post_fs and command in operations:
            if command in found:
                raise ValueError(f"duplicate post-fs operation: {command}")
            stage, value = operations[command]
            status = f"={value}" if value else ""
            output.append(f"{prefix} before-{stage} {suffix}")
            output.append(line)
            output.append(f"{prefix} after-{stage}{status} {suffix}")
            found.add(command)
        else:
            output.append(line)

    if found != operations.keys():
        raise ValueError(f"missing post-fs operations: {operations.keys() - found}")
    return "\n".join(output) + "\n"


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("source", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    args.output.write_text(add_markers(args.source.read_text()))
