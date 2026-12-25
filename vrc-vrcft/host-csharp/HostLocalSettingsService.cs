using Newtonsoft.Json;
using VRCFaceTracking.Core.Contracts.Services;
using VRCFaceTracking.Core.Helpers;
using VRCFaceTracking.Core.Services;

namespace VrcftHost;

/// <summary>
/// 与官方 VRCFT 相同的 LocalSettings.json 读写（%APPDATA%\VRCFaceTracking\VRCFaceTracking\ApplicationData\LocalSettings.json）。
///
/// 官方 WinUI 应用在非 MSIX 安装时走文件存储；本宿主始终走文件，键值与序列化格式保持一致。
/// </summary>
internal sealed class HostLocalSettingsService : ILocalSettingsService
{
    private const string FolderName = "VRCFaceTracking/ApplicationData";
    private const string FileName = "LocalSettings.json";

    private readonly string _folder;
    private readonly IFileService _files = new FileService();
    private readonly object _gate = new();
    private Dictionary<string, object> _settings = new();
    private bool _loaded;

    // OSC 端口只在宿主进程内存里覆盖，不写回 LocalSettings.json，避免改动默认客户端的端口设置
    private readonly int? _overrideOutPort;
    private readonly int? _overrideInPort;
    private readonly string _overrideAddress;

    public HostLocalSettingsService(int? overrideOutPort = null, int? overrideInPort = null, string overrideAddress = null)
    {
        _folder = Path.Combine(VRCFaceTracking.Utils.PersistentDataDirectory, FolderName);
        _overrideOutPort = overrideOutPort;
        _overrideInPort = overrideInPort;
        _overrideAddress = overrideAddress;
    }

    private bool TryReadOverride<T>(string key, out T value)
    {
        if (key == "OSCOutPort" && _overrideOutPort.HasValue)
        {
            value = (T)(object)_overrideOutPort.Value;
            return true;
        }
        if (key == "OSCInPort" && _overrideInPort.HasValue)
        {
            value = (T)(object)_overrideInPort.Value;
            return true;
        }
        if (key == "OSCAddress" && !string.IsNullOrEmpty(_overrideAddress))
        {
            value = (T)(object)_overrideAddress;
            return true;
        }
        value = default;
        return false;
    }

    private bool IsOverriddenKey(string key) =>
        (key == "OSCOutPort" && _overrideOutPort.HasValue)
        || (key == "OSCInPort" && _overrideInPort.HasValue)
        || (key == "OSCAddress" && !string.IsNullOrEmpty(_overrideAddress));

    public async Task PreloadAsync()
    {
        await EnsureLoadedAsync();
    }

    private Task EnsureLoadedAsync()
    {
        lock (_gate)
        {
            if (_loaded) return Task.CompletedTask;
            _loaded = true;
        }
        return Task.Run(() =>
        {
            var loaded = _files.Read<Dictionary<string, object>>(_folder, FileName);
            if (loaded == null) return;
            lock (_gate)
            {
                _settings = loaded;
            }
        });
    }

    public async Task<T> ReadSettingAsync<T>(string key, T defaultValue = default, bool forceLocal = false)
    {
        if (TryReadOverride(key, out T overridden)) return overridden;
        await EnsureLoadedAsync();
        string raw = null;
        lock (_gate)
        {
            if (_settings.TryGetValue(key, out var value))
            {
                raw = value as string ?? JsonConvert.SerializeObject(value);
            }
        }
        if (raw == null) return defaultValue;
        try
        {
            return await Json.ToObjectAsync<T>(raw);
        }
        catch
        {
            return defaultValue;
        }
    }

    public async Task SaveSettingAsync<T>(string key, T value, bool forceLocal = false)
    {
        if (IsOverriddenKey(key)) return;
        await EnsureLoadedAsync();
        var serialized = await Json.StringifyAsync(value);
        lock (_gate)
        {
            _settings[key] = serialized;
        }
        await Task.Run(() =>
        {
            lock (_gate)
            {
                _files.Save(_folder, FileName, _settings);
            }
        });
    }
}
