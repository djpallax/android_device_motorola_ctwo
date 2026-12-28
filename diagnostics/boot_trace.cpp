// SPDX-License-Identifier: Apache-2.0

#include <fcntl.h>
#include <linux/magic.h>
#include <sys/statfs.h>
#include <unistd.h>

#include <string>
#include <string_view>

#include <android-base/file.h>
#include <android-base/strings.h>
#include <android-base/unique_fd.h>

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

    const bool first_marker = std::string_view(argv[1]) == "early-init";
    const int flags =
            O_WRONLY | O_CREAT | O_NOFOLLOW | O_CLOEXEC | (first_marker ? O_TRUNC : O_APPEND);
    android::base::unique_fd trace(open("/metadata/ctwo-boot-trace", flags, 0600));
    if (trace.get() < 0) {
        return 1;
    }

    const std::string marker =
            android::base::Trim(boot_id) + " " + argv[2] + " " + argv[1] + "\n";
    return android::base::WriteStringToFd(marker, trace.get()) && syncfs(trace.get()) == 0 ? 0 : 1;
}
