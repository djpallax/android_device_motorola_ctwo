# SPDX-License-Identifier: Apache-2.0

LOCAL_PATH := $(call my-dir)

ifeq ($(TARGET_DEVICE),ctwo)

# AVB metadata extracted from stock A171SUVH.42-20-1 pvmfw.img.
$(call add-radio-file-sha1-checked,avb/ctwo-stock-pvmfw.avb,92d419367325c0c910ae6a87766dc019fdca2118)
$(PRODUCT_OUT)/vbmeta.img: $(LOCAL_PATH)/avb/ctwo-stock-pvmfw.avb

endif
