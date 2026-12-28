# SPDX-License-Identifier: Apache-2.0

# The normal ramdisk already contains the recovery modules and their dependencies.
CTWO_EARLY_TRACE_MODULES := \
    qcom_logbuf_vendor_hooks.ko \
    qcom_logbuf_boot_log.ko \
    qcom-dload-mode.ko

BOARD_VENDOR_RAMDISK_KERNEL_MODULES_LOAD += $(CTWO_EARLY_TRACE_MODULES)
BOARD_VENDOR_KERNEL_MODULES_LOAD := \
    $(filter-out $(CTWO_EARLY_TRACE_MODULES),$(BOARD_VENDOR_KERNEL_MODULES_LOAD))
