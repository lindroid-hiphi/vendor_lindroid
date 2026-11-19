# LXC Tools
PRODUCT_PACKAGES += \
    lxc_attach \
    lxc_autostart \
    lxc_cgroup \
    lxc_checkpoint \
    lxc_config \
    lxc_console \
    lxc_copy \
    lxc_create \
    lxc_destroy \
    lxc_device \
    lxc_execute \
    lxc_freeze \
    lxc_info \
    lxc_ls \
    lxc_monitor \
    lxc_multicall \
    lxc_snapshot \
    lxc_start \
    lxc_stop \
    lxc_top \
    lxc_unfreeze \
    lxc_unshare

# Misc lindroid stuff
PRODUCT_PACKAGES += \
    libhwc2_compat_layer \
    libui_compat_layer \
    LindroidUI \
    perspectived \
    init.lindroid.rc \
    lxc-lindroid \
    lindroid-default.conf \
    lindroid-mount-lxc.sh

# IDC to ignore lindroid inputs on android side
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/configs/disabled.idc:$(TARGET_COPY_OUT_SYSTEM)/usr/idc/Vendor_000a_Product_000a.idc \
    $(LOCAL_PATH)/configs/disabled.idc:$(TARGET_COPY_OUT_SYSTEM)/usr/idc/Vendor_000a_Product_000b.idc \
    $(LOCAL_PATH)/configs/disabled.idc:$(TARGET_COPY_OUT_SYSTEM)/usr/idc/Vendor_000a_Product_000c.idc \
    $(LOCAL_PATH)/configs/disabled.idc:$(TARGET_COPY_OUT_SYSTEM)/usr/idc/Vendor_000a_Product_000d.idc

SYSTEM_EXT_PRIVATE_SEPOLICY_DIRS += \
       vendor/lindroid/sepolicy
