// 通用悬浮 UI surface 的 C ABI 写入侧：只更新线程安全注册表，渲染线程负责实际创建/更新。
#include "vrcp_internal.h"

#include <openvr.h>

#include <algorithm>
#include <cstring>

namespace {

vrcp::SurfaceEntry* FindSurfaceLocked(vrcp::EngineShared& s, const char* key) {
    if (key == nullptr || key[0] == '\0') return nullptr;
    auto it = s.surfaces.find(key);
    return it == s.surfaces.end() ? nullptr : it->second.get();
}

int32_t RequireSurface(const char* key, std::shared_ptr<vrcp::SurfaceEntry>& out, vrcp::EngineShared*& shared_out) {
    if (key == nullptr || key[0] == '\0') return VRCP_E_INVALID_ARG;
    vrcp::EngineShared& s = vrcp::Shared();
    std::lock_guard<std::mutex> lock(s.mutex);
    auto it = s.surfaces.find(key);
    if (it == s.surfaces.end() || !it->second->alive) return VRCP_E_NOT_FOUND;
    out = it->second;
    shared_out = &s;
    return VRCP_OK;
}

std::string FieldText(const char* value) {
    return value == nullptr ? std::string() : std::string(value);
}

}  // namespace

extern "C" {

int32_t vrcp_engine_get_native_context(vrcp_native_overlay_context* out) {
    if (out == nullptr) return VRCP_E_INVALID_ARG;
    vrcp::EngineShared& s = vrcp::Shared();
    std::lock_guard<std::mutex> lock(s.mutex);
    *out = s.native_context;
    out->abi_version = VRCP_NATIVE_OVERLAY_CONTEXT_VERSION;
    return VRCP_OK;
}

int32_t vrcp_surface_set_event_callback(vrcp_surface_event_callback callback, void* user_data) {
    vrcp::EngineShared& s = vrcp::Shared();
    std::lock_guard<std::mutex> lock(s.mutex);
    s.surface_event_callback = callback;
    s.surface_event_user = user_data;
    return VRCP_OK;
}

int32_t vrcp_surface_create(const vrcp_surface_desc* desc) {
    if (desc == nullptr || desc->key[0] == '\0') return VRCP_E_INVALID_ARG;
    vrcp::EngineShared& s = vrcp::Shared();
    std::lock_guard<std::mutex> lock(s.mutex);
    std::string key = vrcp::CopyField(desc->key, sizeof(desc->key));
    auto entry = std::make_shared<vrcp::SurfaceEntry>();
    entry->key = key;
    entry->title = vrcp::CopyField(desc->title, sizeof(desc->title));
    entry->width = desc->width > 0 ? desc->width : 640;
    entry->height = desc->height > 0 ? desc->height : 360;
    entry->visible = desc->visible != 0;
    entry->interactive = desc->interactive != 0;
    entry->click_through = desc->click_through != 0;
    entry->input_mode = desc->input_mode;
    entry->offset_x = desc->offset_x;
    entry->offset_y = desc->offset_y;
    entry->distance = desc->distance > 0.0 ? desc->distance : 1.35;
    entry->scale = desc->scale > 0.0 ? desc->scale : 1.0;
    entry->opacity = desc->opacity > 0.0 ? desc->opacity : 0.85;
    entry->meta_revision = 1;
    entry->model.revision = 1;
    s.surfaces[key] = entry;
    ++s.surfaces_revision;
    return VRCP_OK;
}

int32_t vrcp_surface_destroy(const char* key) {
    if (key == nullptr || key[0] == '\0') return VRCP_E_INVALID_ARG;
    vrcp::EngineShared& s = vrcp::Shared();
    std::lock_guard<std::mutex> lock(s.mutex);
    auto it = s.surfaces.find(key);
    if (it == s.surfaces.end()) return VRCP_E_NOT_FOUND;
    it->second->alive = false;
    s.surfaces.erase(it);
    ++s.surfaces_revision;
    return VRCP_OK;
}

int32_t vrcp_surface_set_document(const char* key, const char* rml, const char* rcss) {
    std::shared_ptr<vrcp::SurfaceEntry> entry;
    vrcp::EngineShared* s = nullptr;
    const int32_t rc = RequireSurface(key, entry, s);
    if (rc != VRCP_OK) return rc;
    std::lock_guard<std::mutex> lock(s->mutex);
    entry->rml = FieldText(rml);
    entry->rcss = FieldText(rcss);
    ++entry->meta_revision;
    ++s->surfaces_revision;
    return VRCP_OK;
}

int32_t vrcp_surface_view_model_begin(const char* key) {
    std::shared_ptr<vrcp::SurfaceEntry> entry;
    vrcp::EngineShared* s = nullptr;
    const int32_t rc = RequireSurface(key, entry, s);
    if (rc != VRCP_OK) return rc;
    std::lock_guard<std::mutex> lock(s->mutex);
    entry->building = vrcp::SurfaceModel{};
    entry->building_model = true;
    return VRCP_OK;
}

int32_t vrcp_surface_view_model_scalar(const char* key, const char* name, int32_t kind, const char* text) {
    std::shared_ptr<vrcp::SurfaceEntry> entry;
    vrcp::EngineShared* s = nullptr;
    const int32_t rc = RequireSurface(key, entry, s);
    if (rc != VRCP_OK) return rc;
    if (name == nullptr || name[0] == '\0') return VRCP_E_INVALID_ARG;
    std::lock_guard<std::mutex> lock(s->mutex);
    if (!entry->building_model) {
        entry->building = entry->model;
        entry->building_model = true;
    }
    entry->building.scalars[name] = vrcp::SurfaceScalar{kind, FieldText(text)};
    return VRCP_OK;
}

int32_t vrcp_surface_view_model_row_begin(const char* key, const char* list_name) {
    (void)list_name;
    std::shared_ptr<vrcp::SurfaceEntry> entry;
    vrcp::EngineShared* s = nullptr;
    const int32_t rc = RequireSurface(key, entry, s);
    if (rc != VRCP_OK) return rc;
    std::lock_guard<std::mutex> lock(s->mutex);
    if (!entry->building_model) {
        entry->building = entry->model;
        entry->building_model = true;
    }
    entry->building.rows.emplace_back();
    return VRCP_OK;
}

int32_t vrcp_surface_view_model_row_field(const char* key, const char* field, const char* value) {
    std::shared_ptr<vrcp::SurfaceEntry> entry;
    vrcp::EngineShared* s = nullptr;
    const int32_t rc = RequireSurface(key, entry, s);
    if (rc != VRCP_OK) return rc;
    if (field == nullptr) return VRCP_E_INVALID_ARG;
    std::lock_guard<std::mutex> lock(s->mutex);
    if (!entry->building_model || entry->building.rows.empty()) return VRCP_E_INVALID_ARG;
    vrcp::SurfaceRowModel& row = entry->building.rows.back();
    const std::string text = FieldText(value);
    if (std::strcmp(field, "key") == 0) row.key = text;
    else if (std::strcmp(field, "title") == 0) row.title = text;
    else if (std::strcmp(field, "meta") == 0) row.meta = text;
    else if (std::strcmp(field, "value") == 0) row.value = text;
    else if (std::strcmp(field, "state") == 0) row.state = text;
    else if (std::strcmp(field, "action") == 0) row.action = text;
    else if (std::strcmp(field, "arg") == 0) row.arg = text;
    return VRCP_OK;
}

int32_t vrcp_surface_view_model_end(const char* key) {
    std::shared_ptr<vrcp::SurfaceEntry> entry;
    vrcp::EngineShared* s = nullptr;
    const int32_t rc = RequireSurface(key, entry, s);
    if (rc != VRCP_OK) return rc;
    std::lock_guard<std::mutex> lock(s->mutex);
    if (!entry->building_model) return VRCP_OK;
    entry->building.revision = entry->model.revision + 1;
    entry->model = std::move(entry->building);
    entry->building = vrcp::SurfaceModel{};
    entry->building_model = false;
    return VRCP_OK;
}

int32_t vrcp_surface_resize(const char* key, int32_t width, int32_t height) {
    if (width <= 0 || height <= 0) return VRCP_E_INVALID_ARG;
    std::shared_ptr<vrcp::SurfaceEntry> entry;
    vrcp::EngineShared* s = nullptr;
    const int32_t rc = RequireSurface(key, entry, s);
    if (rc != VRCP_OK) return rc;
    std::lock_guard<std::mutex> lock(s->mutex);
    entry->width = width;
    entry->height = height;
    ++entry->meta_revision;
    ++s->surfaces_revision;
    return VRCP_OK;
}

int32_t vrcp_surface_set_transform(const char* key,
                                   double offset_x,
                                   double offset_y,
                                   double distance,
                                   double scale,
                                   double opacity) {
    std::shared_ptr<vrcp::SurfaceEntry> entry;
    vrcp::EngineShared* s = nullptr;
    const int32_t rc = RequireSurface(key, entry, s);
    if (rc != VRCP_OK) return rc;
    std::lock_guard<std::mutex> lock(s->mutex);
    entry->offset_x = offset_x;
    entry->offset_y = offset_y;
    entry->distance = distance > 0.0 ? distance : 1.35;
    entry->scale = scale > 0.0 ? scale : 1.0;
    entry->opacity = opacity > 0.0 ? opacity : 0.85;
    ++entry->meta_revision;
    ++s->surfaces_revision;
    return VRCP_OK;
}

int32_t vrcp_surface_set_visible(const char* key, int32_t visible) {
    std::shared_ptr<vrcp::SurfaceEntry> entry;
    vrcp::EngineShared* s = nullptr;
    const int32_t rc = RequireSurface(key, entry, s);
    if (rc != VRCP_OK) return rc;
    std::lock_guard<std::mutex> lock(s->mutex);
    entry->visible = visible != 0;
    ++entry->meta_revision;
    ++s->surfaces_revision;
    return VRCP_OK;
}

int32_t vrcp_surface_set_input(const char* key, int32_t input_mode, int32_t interactive, int32_t click_through) {
    std::shared_ptr<vrcp::SurfaceEntry> entry;
    vrcp::EngineShared* s = nullptr;
    const int32_t rc = RequireSurface(key, entry, s);
    if (rc != VRCP_OK) return rc;
    std::lock_guard<std::mutex> lock(s->mutex);
    entry->input_mode = input_mode;
    entry->interactive = interactive != 0;
    entry->click_through = click_through != 0;
    ++entry->meta_revision;
    ++s->surfaces_revision;
    return VRCP_OK;
}

int32_t vrcp_surface_simulate_touch(const char* key, float x, float y, int32_t state) {
    if (key == nullptr || key[0] == '\0') return VRCP_E_INVALID_ARG;
    vrcp::EngineShared& s = vrcp::Shared();
    std::lock_guard<std::mutex> lock(s.mutex);
    if (s.surfaces.find(key) == s.surfaces.end()) return VRCP_E_NOT_FOUND;
    s.touches.push_back(vrcp::PendingTouch{key, x, y, state});
    return VRCP_OK;
}

int32_t vrcp_haptic_pulse(int32_t hand, double duration_seconds) {
    // 通过当前 OpenVR 会话指针触发触觉；未连接或 mock 不支持时静默忽略。
    vrcp::EngineShared& s = vrcp::Shared();
    void* system_pointer = nullptr;
    {
        std::lock_guard<std::mutex> lock(s.mutex);
        if (s.native_context.abi_version != VRCP_NATIVE_OVERLAY_CONTEXT_VERSION) return VRCP_E_NOT_RUNNING;
        system_pointer = s.native_context.vr_system;
    }
    if (system_pointer == nullptr) return VRCP_E_NOT_RUNNING;
    vr::IVRSystem* system = static_cast<vr::IVRSystem*>(system_pointer);
    const vr::ETrackedControllerRole role = hand == 1 ? vr::TrackedControllerRole_RightHand : vr::TrackedControllerRole_LeftHand;
    const vr::TrackedDeviceIndex_t index = system->GetTrackedDeviceIndexForControllerRole(role);
    if (index == vr::k_unTrackedDeviceIndexInvalid || index >= vr::k_unMaxTrackedDeviceCount) return VRCP_E_NOT_FOUND;
    const double clamped = duration_seconds <= 0.0 ? 0.002 : std::min(duration_seconds, 0.004);
    system->TriggerHapticPulse(index, 0, static_cast<unsigned short>(clamped * 1000000.0));
    return VRCP_OK;
}

}  // extern "C"
