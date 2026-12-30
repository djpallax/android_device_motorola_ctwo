# SPDX-License-Identifier: Apache-2.0

LOCAL_PATH := $(call my-dir)

ifeq ($(TARGET_DEVICE),ctwo)

# AVB metadata extracted from stock A171SUVH.42-20-3 pvmfw.img.
$(call add-radio-file-sha1-checked,avb/ctwo-stock-pvmfw.avb,08d112e67b2224529502805e855b1ec0cd36bc0d)
$(PRODUCT_OUT)/vbmeta.img: $(LOCAL_PATH)/avb/ctwo-stock-pvmfw.avb

endif
