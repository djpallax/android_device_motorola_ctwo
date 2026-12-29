// SPDX-License-Identifier: Apache-2.0

#include <errno.h>
#include <fcntl.h>
#include <linux/magic.h>
#include <log/log_read.h>
#include <log/logprint.h>
#include <sys/statfs.h>
#include <time.h>
#include <unistd.h>

#include <algorithm>
#include <chrono>
#include <deque>
#include <map>
#include <memory>
#include <set>
#include <string>
#include <string_view>
#include <thread>
#include <utility>

#include <android-base/file.h>
#include <android-base/properties.h>
#include <android-base/stringprintf.h>
#include <android-base/strings.h>
#include <android-base/unique_fd.h>

struct FrameworkCapture {
    struct DisplayLog {
        uint64_t timestamp;
        std::string line;
    };

    std::deque<DisplayLog> display;
    std::set<std::string> crash_targets;
    std::map<int32_t, std::set<std::string>> crash_reports;
    std::set<std::string> saved;
    std::set<std::string> critical_records;
    int last_read_error = 0;
};

static bool MentionsFrameworkService(std::string_view text) {
    return text.find("zygote") != std::string_view::npos ||
           text.find("app_process64") != std::string_view::npos ||
           text.find("system_server") != std::string_view::npos ||
           text.find("surfaceflinger") != std::string_view::npos ||
           text.find("composer-service") != std::string_view::npos ||
           text.find("vendor.qti.hardware.display.composer") != std::string_view::npos ||
           text.find("hal_graphics_composer") != std::string_view::npos ||
           text.find("hal_graphics_allocator") != std::string_view::npos ||
           text.find("adbd") != std::string_view::npos ||
           text.find("usbd") != std::string_view::npos ||
           text.find("usbgadget") != std::string_view::npos ||
           text.find("usb-ffs") != std::string_view::npos ||
           text.find("usb_gadget") != std::string_view::npos ||
           text.find("dwc3") != std::string_view::npos ||
           text.find("bootanim") != std::string_view::npos;
}

static constexpr bool IsAvcDenial(std::string_view message) {
    const auto avc = message.find("avc:");
    if (avc == std::string_view::npos) {
        return false;
    }
    message.remove_prefix(avc + 4);
    const auto decision = message.find_first_not_of(" \t");
    return decision != std::string_view::npos && message.substr(decision).starts_with("denied ");
}

static std::string LogLine(const AndroidLogEntry& entry, log_id_t buffer_id, std::string text) {
    std::replace(text.begin(), text.end(), '\n', ' ');
    std::replace(text.begin(), text.end(), '\r', ' ');
    return android::base::StringPrintf("%lld.%09ld buffer=%d pid=%d %s ",
                                       static_cast<long long>(entry.tv_sec), entry.tv_nsec,
                                       buffer_id, entry.pid, entry.tag) + text;
}

static bool IsDisplayLog(log_id_t buffer_id, const AndroidLogEntry& entry) {
    const std::string_view tag(entry.tag);
    if (buffer_id == LOG_ID_KERNEL) {
        const std::string_view message(entry.message, entry.messageLen);
        return tag == "msm_drm" || tag == "drm" || tag == "sde" ||
               message.starts_with("[drm:") || message.starts_with("msm_drm ") ||
               message.starts_with("sde ") || message.starts_with("dsi-display ");
    }
    return (entry.uid == 0 || entry.uid == 1000 || entry.uid == 1003) &&
           (tag == "SDM" || tag == "SDM_CORE" || tag == "HWC" || tag == "HWCSession" ||
            tag == "HWComposer" || tag == "libdisplayconfigqti" ||
            tag == "SurfaceFlinger" || tag == "Gralloc4" || tag == "Gralloc5" ||
            tag == "BootAnimation" || tag == "libEGL" || tag == "qdcm-ss" ||
            tag == "qti-display");
}

static constexpr std::string_view CrashTarget(std::string_view message) {
    if (!message.starts_with("Executable:") && !message.starts_with("Cmdline:") &&
        !message.starts_with("pid:")) {
        return {};
    }
    if (message.find("/vendor/bin/hw/vendor.qti.hardware.display.composer-service") !=
            std::string_view::npos) {
        return "composer";
    }
    if (message.find("/vendor/bin/hw/android.hardware.power-service.lineage-libperfmgr") !=
        std::string_view::npos) {
        return "power-hal";
    }
    if (message.find("/system/bin/surfaceflinger") != std::string_view::npos ||
        message.find(">>> surfaceflinger <<<") != std::string_view::npos) {
        return "surfaceflinger";
    }
    if (message.find(">>> zygote64 <<<") != std::string_view::npos ||
        message.starts_with("Cmdline: zygote64")) {
        return "zygote";
    }
    return {};
}

static constexpr bool IsCrashDetail(std::string_view message) {
    const auto first = message.find_first_not_of(" \t");
    if (first == std::string_view::npos) {
        return false;
    }
    const std::string_view text = message.substr(first);
    const auto digit = [](char value) { return value >= '0' && value <= '9'; };
    const bool frame = text.size() >= 4 && text.front() == '#' && digit(text[1]) && digit(text[2]);
    const bool registers = (text.size() >= 3 && text.front() == 'x' && digit(text[1]) &&
                            (digit(text[2]) || text[2] == ' ')) ||
                           text.starts_with("lr ") || text.starts_with("sp ") ||
                           text.starts_with("pc ") || text.starts_with("pst ") ||
                           text.starts_with("vg ") || text.starts_with("esr ") ||
                           text.starts_with("esr:");
    return frame || registers || text.starts_with("signal ") || text.starts_with("Abort message:") ||
           text.starts_with("Cause:") || text.starts_with("backtrace:") ||
           (digit(text.front()) && text.find(" total frames") != std::string_view::npos) ||
           text.starts_with("NOTE:") || text.starts_with("tagged_addr_ctrl:") ||
           text.starts_with("pac_enabled_keys:");
}

static bool AppendCrashRecord(int fd, const std::string& prefix, const AndroidLogEntry& entry,
                              uint64_t timestamp, FrameworkCapture& capture) {
    const std::string_view message(entry.message, entry.messageLen);
    const std::string_view target = CrashTarget(message);
    auto report = capture.crash_reports.find(entry.pid);
    if (report == capture.crash_reports.end()) {
        if (target.empty() || !capture.crash_targets.emplace(target).second) {
            return false;
        }
        report = capture.crash_reports.try_emplace(entry.pid).first;
        for (const auto& log : capture.display) {
            if (log.timestamp <= timestamp && timestamp - log.timestamp <= 15000000000ULL) {
                if (!android::base::WriteStringToFd(
                            prefix + "display-before-crash reporter=" + std::to_string(entry.pid) +
                                    " " + log.line + "\n", fd)) {
                    return false;
                }
            }
        }
    }
    if ((target.empty() && !IsCrashDetail(message)) || report->second.size() >= 320) {
        return false;
    }
    std::string line = LogLine(entry, LOG_ID_CRASH, std::string(message));
    if (!report->second.insert(line).second) {
        return false;
    }
    return android::base::WriteStringToFd(prefix + "display-crash " + line + "\n", fd);
}

static bool IsFrameworkRecord(log_id_t buffer_id, const AndroidLogEntry& entry) {
    const std::string_view tag(entry.tag);
    const std::string_view message(entry.message, entry.messageLen);
    const bool target = MentionsFrameworkService(message) || MentionsFrameworkService(tag);

    if (IsAvcDenial(message)) {
        return target;
    }
    if (tag == "init" || (buffer_id == LOG_ID_KERNEL && message.starts_with("init: "))) {
        return target;
    }
    if (buffer_id == LOG_ID_KERNEL) {
        return message.find("dwc3") != std::string_view::npos ||
               message.find("configfs-gadget") != std::string_view::npos;
    }
    if (entry.uid < 0 || entry.uid >= 10000) {
        return false;
    }
    if (tag == "usbd" || tag == "adbd" || tag == "UsbGadgetCommon" ||
        tag == "android.hardware.usb.gadget-service.qti") {
        return true;
    }
    if (tag == "linker" || tag == "linker64" || tag == "libc") {
        return target || (entry.priority >= ANDROID_LOG_ERROR &&
                          (message.find("cannot locate symbol") != std::string_view::npos ||
                           message.find("not accessible for the namespace") != std::string_view::npos));
    }
    return entry.priority >= ANDROID_LOG_ERROR &&
           (tag == "vold" || tag == "apexd" || tag == "odsign" || tag == "netbpfload" ||
            tag == "Zygote" || tag == "SystemServer" || tag == "AndroidRuntime" ||
            tag == "SurfaceFlinger" || tag == "HWComposer" || tag == "BootAnimation" ||
            tag == "libEGL" || tag == "libnativeloader" || tag == "Gralloc4" || tag == "Gralloc5");
}

static bool IsCriticalFrameworkRecord(const AndroidLogEntry& entry, std::string_view tag,
                                      std::string_view message) {
    if (entry.uid < 0 || entry.uid >= 10000) {
        return false;
    }
    return ((tag == "AndroidRuntime" || tag == "Zygote") && entry.priority >= ANDROID_LOG_ERROR) ||
           tag == "powerhal-libperfmgr" || tag == "libperfmgr" ||
           message.find("vendor.power-hal-aidl") != std::string_view::npos ||
           message.find("android.hardware.power-service.lineage-libperfmgr") != std::string_view::npos ||
           message.find("android.hardware.power.IPower/default") != std::string_view::npos ||
           message.find("hal_power_default") != std::string_view::npos;
}

static bool IsQseecomError(const AndroidLogEntry& entry) {
    const std::string_view tag(entry.tag);
    const std::string_view message(entry.message, entry.messageLen);
    const bool process = tag == "init" || tag == "linker" || tag == "libc";
    return entry.priority >= ANDROID_LOG_ERROR &&
           (tag == "QSEECOMD: " || tag == "CListenerCBO" || tag == "ListenerMngr" ||
            tag == "DrmLibRpmb" || tag == "DrmLibGPT" ||
            (process && message.find("qseecomd") != std::string_view::npos));
}

static void AppendStartupErrors(int fd, const std::string& prefix,
                                FrameworkCapture* framework = nullptr, bool crash_only = false) {
    const unsigned int limit = framework ? 4096 : 1024;
    std::unique_ptr<logger_list, decltype(&android_logger_list_free)> reader(
            android_logger_list_alloc(ANDROID_LOG_NONBLOCK, limit, 0),
            android_logger_list_free);
    if (!reader) {
        return;
    }
    android_logger_open(reader.get(), LOG_ID_CRASH);
    if (!crash_only) {
        android_logger_open(reader.get(), LOG_ID_MAIN);
        android_logger_open(reader.get(), LOG_ID_SYSTEM);
    }
    if (framework && !crash_only) {
        android_logger_open(reader.get(), LOG_ID_KERNEL);
    }

    unsigned int saved = 0;
    bool crash_saved = false;
    log_msg buffer;
    for (unsigned int read = 0; read < limit; ++read) {
        const int result = android_logger_list_read(reader.get(), &buffer);
        if (result <= 0) {
            if (framework && result < 0 && result != -EAGAIN &&
                result != framework->last_read_error) {
                framework->last_read_error = result;
                android::base::WriteStringToFd(
                        prefix + "framework-log-read-error " + std::to_string(result) + "\n", fd);
                fdatasync(fd);
            }
            break;
        }
        AndroidLogEntry entry;
        if (android_log_processLogBuffer(&buffer.entry, &entry) < 0) {
            continue;
        }
        const auto buffer_id = buffer.id();
        if (crash_only && std::string_view(entry.tag) != "AndroidRuntime") {
            continue;
        }
        if (framework && buffer_id == LOG_ID_CRASH && std::string_view(entry.tag) == "DEBUG") {
            crash_saved |= AppendCrashRecord(fd, prefix, entry, buffer.nsec(), *framework);
            continue;
        }
        if (framework && IsDisplayLog(buffer_id, entry)) {
            std::string text(entry.message, std::min<size_t>(entry.messageLen, 1024));
            std::string record = LogLine(entry, buffer_id, std::move(text));
            auto& display = framework->display;
            if (display.empty() || buffer.nsec() >= display.back().timestamp) {
                const bool duplicate = std::any_of(display.rbegin(), display.rend(), [&](const auto& log) {
                    return log.timestamp == buffer.nsec() && log.line == record;
                });
                if (!duplicate) {
                    if (display.size() == 96) {
                        display.pop_front();
                    }
                    display.push_back({buffer.nsec(), std::move(record)});
                }
            }
        }
        const std::string_view tag(entry.tag);
        const std::string_view message(entry.message, entry.messageLen);
        const bool critical = framework && IsCriticalFrameworkRecord(entry, tag, message);
        if (!framework && saved >= 24) {
            break;
        }
        if (!critical && (saved >= 24 || (framework ? !IsFrameworkRecord(buffer_id, entry)
                                                   : !IsQseecomError(entry)))) {
            continue;
        }
        std::string text(message.substr(0, critical ? std::string_view::npos : 512));
        std::replace(text.begin(), text.end(), '\n', ' ');
        std::replace(text.begin(), text.end(), '\r', ' ');
        std::string line;
        if (framework) {
            line = "framework-log " + LogLine(entry, buffer_id, text);
            auto& records = critical ? framework->critical_records : framework->saved;
            if ((!critical && records.size() >= 128) || !records.insert(line).second) {
                continue;
            }
        } else {
            line = "qseecom-error " + std::to_string(entry.pid) + " " + entry.tag + " " + text;
        }
        if (!android::base::WriteStringToFd(prefix + line + "\n", fd)) {
            return;
        }
        ++saved;
    }
    if (!framework && saved == 0) {
        android::base::WriteStringToFd(prefix + "qseecom-error none-captured\n", fd);
    } else if (framework && (saved != 0 || crash_saved)) {
        fdatasync(fd);
    }
}

static int WatchFramework(int fd, const std::string& prefix) {
    constexpr const char* properties[] = {
        "vold.post_fs_data_done", "apexd.status", "odsign.key.done", "odsign.verification.done",
        "odsign.verification.success",
        "init.svc.zygote", "init.svc.surfaceflinger", "init.svc.bootanim", "sys.boot_completed",
        "init.svc.adbd", "init.svc.usbd",
        "persist.sys.usb.config", "sys.usb.config", "sys.usb.configfs", "sys.usb.controller",
        "sys.usb.ffs.ready", "sys.usb.state",
    };
    std::string last_state;
    FrameworkCapture capture;
    const auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(90);
    while (std::chrono::steady_clock::now() < deadline) {
        struct statfs data {};
        const bool data_mounted = statfs("/data", &data) == 0 && data.f_type == F2FS_SUPER_MAGIC;
        std::string state = data_mounted ? "data=f2fs" : "data=unconfirmed";
        for (const char* property : properties) {
            state += " ";
            state += property;
            state += "=" + android::base::GetProperty(property, "unset");
        }
        if (state != last_state) {
            if (!android::base::WriteStringToFd(prefix + "framework-state " + state + "\n", fd) ||
                fdatasync(fd) != 0) {
                return 1;
            }
            last_state = std::move(state);
        }
        AppendStartupErrors(fd, prefix, &capture);
        if (android::base::GetProperty("sys.boot_completed", "") == "1") {
            break;
        }
        std::this_thread::sleep_for(std::chrono::seconds(1));
    }
    return android::base::WriteStringToFd(
                   prefix + "framework-log-end count=" + std::to_string(capture.saved.size() + capture.critical_records.size()) +
                           "\n", fd) &&
                   fdatasync(fd) == 0 ? 0 : 1;
}

int main(int argc, char** argv) {
    if (argc != 3) {
        return 1;
    }

    struct statfs metadata {};
    if (statfs("/metadata", &metadata) != 0 || metadata.f_type != F2FS_SUPER_MAGIC) {
        return 1;
    }

    std::string boot_id;
    if (!android::base::ReadFileToString("/proc/sys/kernel/random/boot_id", &boot_id)) {
        return 1;
    }

    const std::string_view stage(argv[1]);
    if (stage == "qseecom-errors=true") {
        return 0;
    }

    const bool first_marker = stage == "early-init";
    const int flags =
            O_WRONLY | O_CREAT | O_NOFOLLOW | O_CLOEXEC | (first_marker ? O_TRUNC : O_APPEND);
    android::base::unique_fd trace(open("/metadata/ctwo-boot-trace", flags, 0600));
    if (trace.get() < 0) {
        return 1;
    }

    const std::string prefix = android::base::Trim(boot_id) + " " + argv[2] + " ";
    if (stage == "watch-framework") {
        return WatchFramework(trace.get(), prefix);
    } else if (stage == "framework-crash") {
        struct timespec uptime {};
        if (clock_gettime(CLOCK_BOOTTIME, &uptime) != 0 || uptime.tv_sec >= 100) {
            return 0;
        }
        if (!android::base::WriteStringToFd(prefix + "framework-crash-snapshot\n", trace.get())) {
            return 1;
        }
        FrameworkCapture capture;
        AppendStartupErrors(trace.get(), prefix, &capture, true);
    } else if (stage.starts_with("qseecom-errors=")) {
        AppendStartupErrors(trace.get(), prefix);
    } else if (!android::base::WriteStringToFd(prefix + argv[1] + "\n", trace.get())) {
        return 1;
    }
    return syncfs(trace.get()) == 0 ? 0 : 1;
}
