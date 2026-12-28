// SPDX-License-Identifier: Apache-2.0

#include <fcntl.h>
#include <linux/magic.h>
#include <log/log_read.h>
#include <log/logprint.h>
#include <sys/statfs.h>
#include <unistd.h>

#include <algorithm>
#include <memory>
#include <string>
#include <string_view>

#include <android-base/file.h>
#include <android-base/strings.h>
#include <android-base/unique_fd.h>

static void AppendQseecomErrors(int fd, const std::string& prefix) {
    std::unique_ptr<logger_list, decltype(&android_logger_list_free)> reader(
            android_logger_list_alloc(ANDROID_LOG_NONBLOCK, 1024, 0), android_logger_list_free);
    if (!reader) {
        return;
    }
    for (const auto buffer : {LOG_ID_MAIN, LOG_ID_SYSTEM, LOG_ID_CRASH}) {
        android_logger_open(reader.get(), buffer);
    }

    unsigned int saved = 0;
    log_msg buffer;
    for (unsigned int read = 0; read < 1024 && saved < 24; ++read) {
        if (android_logger_list_read(reader.get(), &buffer) <= 0) {
            break;
        }
        AndroidLogEntry entry;
        if (android_log_processLogBuffer(&buffer.entry, &entry) < 0 ||
            entry.priority < ANDROID_LOG_ERROR) {
            continue;
        }
        const std::string_view tag(entry.tag);
        const std::string_view message(entry.message, entry.messageLen);
        const bool listener = tag == "QSEECOMD: " || tag == "CListenerCBO" ||
                              tag == "ListenerMngr" || tag == "DrmLibRpmb" || tag == "DrmLibGPT";
        const bool process = (tag == "init" || tag == "linker" || tag == "libc") &&
                             message.find("qseecomd") != std::string_view::npos;
        if (!listener && !process) {
            continue;
        }
        std::string text(message.substr(0, 512));
        std::replace(text.begin(), text.end(), '\n', ' ');
        std::replace(text.begin(), text.end(), '\r', ' ');
        if (!android::base::WriteStringToFd(prefix + "qseecom-error " + std::to_string(entry.pid) +
                                                   " " + std::string(tag) + " " + text + "\n", fd)) {
            return;
        }
        ++saved;
    }
    if (saved == 0) {
        android::base::WriteStringToFd(prefix + "qseecom-error none-captured\n", fd);
    }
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
    if (stage.starts_with("qseecom-errors=")) {
        AppendQseecomErrors(trace.get(), prefix);
    } else if (!android::base::WriteStringToFd(prefix + argv[1] + "\n", trace.get())) {
        return 1;
    }
    return syncfs(trace.get()) == 0 ? 0 : 1;
}
