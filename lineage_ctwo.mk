#
# SPDX-FileCopyrightText: The LineageOS Project
# SPDX-License-Identifier: Apache-2.0
#

# The stock device supports only 64-bit applications.
$(call inherit-product, $(SRC_TARGET_DIR)/product/core_64_bit_only.mk)
$(call inherit-product, $(SRC_TARGET_DIR)/product/full_base_telephony.mk)

$(call inherit-product, device/motorola/ctwo/device.mk)

# Inherit common crDroid phone configuration.
$(call inherit-product, vendor/lineage/config/common_full_phone.mk)

# Device identifier.
PRODUCT_NAME := lineage_ctwo
PRODUCT_DEVICE := ctwo
PRODUCT_BRAND := motorola
PRODUCT_MODEL := motorola edge 50 ultra
PRODUCT_MANUFACTURER := motorola
PRODUCT_CHARACTERISTICS := nosdcard

# No stock fingerprint override: the build identifies itself as lineage_ctwo, signed with its own keys.

ifeq ($(TARGET_BUILD_VARIANT),userdebug)
PRODUCT_NOT_DEBUGGABLE_IN_USERDEBUG :=
PRODUCT_BUILD_PROP_OVERRIDES += BuildVariant=userdebug
endif
