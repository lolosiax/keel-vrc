// 原生桌面窗口冒烟程序：只经 vrcp_engine.h 的 C ABI 启动 UI、推样例数据并打印按钮动作。
// 不进入插件包；用于在没有 VRChat / VR 的环境里验证 RmlUi 渲染、中文、列表、滚动与点击。
#include "vrcp_engine.h"

#include <windows.h>

#include <cstdio>
#include <cstring>
#include <string>

namespace {

vrcp_instance_row MakeRow(const char* key, const char* title, const char* meta, const char* friends, const char* owner) {
    vrcp_instance_row row = {};
    std::snprintf(row.key, sizeof(row.key), "%s", key);
    std::snprintf(row.title, sizeof(row.title), "%s", title);
    std::snprintf(row.meta, sizeof(row.meta), "%s", meta);
    std::snprintf(row.friends, sizeof(row.friends), "%s", friends);
    std::snprintf(row.primary_action, sizeof(row.primary_action), "%s", "join");
    std::snprintf(row.primary_label, sizeof(row.primary_label), "%s", "加入");
    std::snprintf(row.secondary_action, sizeof(row.secondary_action), "%s", "request-invite");
    std::snprintf(row.secondary_label, sizeof(row.secondary_label), "%s", "求邀");
    std::snprintf(row.secondary_arg, sizeof(row.secondary_arg), "%s", owner);
    return row;
}

void PushSample(int version) {
    vrcp_ui_set_account("演示模式 · Lolosia");
    vrcp_ui_set_status(version == 0 ? "界面预览数据（未连接 VRChat API）" : "已刷新预览数据");
    vrcp_ui_set_summary("在线 9 · 实例 7");
    vrcp_ui_set_notice("");
    vrcp_ui_set_loading(0);
    vrcp_ui_set_footer("桌面预览窗口 · RmlUi 6.3 · 由 vrcp_engine.dll 渲染（替代 OpenVR 悬浮窗）");

    const vrcp_instance_row rows[] = {
        MakeRow("wrld_78a02de7-2d5a-4cc9-8a5f-7f7d5f6d4c11:12345~region(jp)",
                "The Black Cat", "Public · JP · 12 / 20 人", "好友：星野、Mio、Kano、Rin", "usr_demo_0001"),
        MakeRow("wrld_1c0d0f42-4c5f-4f5c-9a05-1234567890ab:98765~hidden(usr_abc)~region(us)",
                "星穹铁道 · 匹诺康尼夜游会", "Friends+ · US · 7 / 32 人", "好友：Lolosia、阿澄、小铃", "usr_demo_0002"),
        MakeRow("wrld_99887766-5544-3322-1100-aabbccddeeff:4242~private(usr_xyz)~canRequestInvite",
                "女仆咖啡厅「月见亭」", "Invite+ · JP · 3 / 16 人", "好友：Mai、Yuki", "usr_demo_0003"),
        MakeRow("wrld_abcdef01-2345-6789-abcd-ef0123456789:77777~friends(usr_def)~region(eu)",
                "Japanese Shrine at Night", "Friends · EU · 5 / 24 人", "好友：Sora、Hana、Nao", "usr_demo_0004"),
        MakeRow("wrld_22223333-4444-5555-6666-777788889999:10001~group(grp_demo)~groupAccessType(public)~region(us)",
                "VRChat 中文社区 · 周常聚会", "Group Public · US · 18 / 40 人", "好友：七海、白羽、千夜、铃兰、栞", "usr_demo_0005"),
        MakeRow("wrld_44445555-6666-7777-8888-9999aaaabbbb:5555~region(jp)",
                "Furality Aqua · 水下舞台", "Public · JP · 26 / 64 人", "好友：Kuma、Rei、Towa", "usr_demo_0006"),
        MakeRow("wrld_66667777-8888-9999-aaaa-bbbbccccdddd:8080~region(us)",
                "Midnight Rooftop Chill", "Public · US · 4 / 20 人", "好友：Hoshino", "usr_demo_0007"),
        MakeRow("private", "私人房间", "Private · 仅受邀请可见", "好友：Yoru、Ame", "usr_demo_0008"),
        MakeRow("traveling", "旅行中", "Traveling · 正在切换世界", "好友：Nagi", "usr_demo_0009"),
    };
    vrcp_ui_set_instances(rows, static_cast<int32_t>(sizeof(rows) / sizeof(rows[0])));
}

void OnAction(void*, const char* action, const char* arg) {
    std::printf("[action] action=%s arg=%s\n", action == nullptr ? "" : action, arg == nullptr ? "" : arg);
    std::fflush(stdout);
    if (action != nullptr && std::strcmp(action, "refresh") == 0) {
        static int counter = 0;
        ++counter;
        PushSample(counter);
    }
}

std::string ArgValue(int argc, char** argv, const char* name, const char* fallback) {
    for (int i = 1; i + 1 < argc; ++i) {
        if (std::strcmp(argv[i], name) == 0) return argv[i + 1];
    }
    return fallback;
}

}  // namespace

int main(int argc, char** argv) {
    SetConsoleOutputCP(CP_UTF8);
    const std::string ui_dir = ArgValue(argc, argv, "--ui", "F:/Develop/Kotlin/vrc-panel/native/ui");
    const std::string data_dir = ArgValue(argc, argv, "--data", "vrc-panel/native/build/demo-data");
    const int auto_close_ms = std::atoi(ArgValue(argc, argv, "--auto-close", "0").c_str());

    vrcp_config config = {};
    const std::string openvr_dll = ArgValue(argc, argv, "--openvr-dll", "");
    std::snprintf(config.data_dir, sizeof(config.data_dir), "%s", data_dir.c_str());
    std::snprintf(config.openvr_dll, sizeof(config.openvr_dll), "%s", openvr_dll.c_str());
    std::snprintf(config.ui_dir, sizeof(config.ui_dir), "%s", ui_dir.c_str());
    config.overlay_enabled = 1;
    config.wheel_enabled = 1;

    vrcp_ui_set_action_callback(&OnAction, nullptr);
    PushSample(0);
    const int32_t code = vrcp_engine_start(&config);
    if (code != VRCP_OK) {
        std::printf("vrcp_engine_start failed code=%d error=%s\n", code, vrcp_engine_last_error());
        return 1;
    }
    std::printf("engine started, window should be visible\n");
    std::fflush(stdout);

    const ULONGLONG start = GetTickCount64();
    while (vrcp_engine_is_running()) {
        MsgWaitForMultipleObjects(0, nullptr, FALSE, 100, QS_ALLINPUT);
        MSG msg = {};
        while (PeekMessageW(&msg, nullptr, 0, 0, PM_REMOVE)) {
            TranslateMessage(&msg);
            DispatchMessageW(&msg);
        }
        if (auto_close_ms > 0 && static_cast<int>(GetTickCount64() - start) >= auto_close_ms) {
            std::printf("auto close after %d ms\n", auto_close_ms);
            vrcp_engine_stop();
            break;
        }
    }
    vrcp_engine_stop();
    std::printf("engine stopped\n");
    return 0;
}
