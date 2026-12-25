using Microsoft.Extensions.Logging;
using Newtonsoft.Json;
using Newtonsoft.Json.Serialization;
using VRCFaceTracking.Core.Library;

namespace VrcftHost;

/// <summary>
/// 周期性把运行状态原子写入 host-status.json（已加载模块、眼/面追踪是否激活），
/// 供插件直接展示结构化状态，不再从日志文本与参数名里猜测。
/// </summary>
internal sealed class HostStatusWriter
{
    private static readonly JsonSerializerSettings JsonSettings = new()
    {
        ContractResolver = new CamelCasePropertyNamesContractResolver(),
    };

    private readonly string _path;
    private readonly UnifiedLibManager _libManager;
    private readonly ILogger _logger;

    private HostStatusWriter(string path, UnifiedLibManager libManager, ILogger logger)
    {
        _path = path;
        _libManager = libManager;
        _logger = logger;
    }

    public static void Start(string path, UnifiedLibManager libManager, ILogger logger)
    {
        if (string.IsNullOrWhiteSpace(path)) return;
        var writer = new HostStatusWriter(path, libManager, logger);
        _ = Task.Run(writer.RunAsync);
    }

    private async Task RunAsync()
    {
        try
        {
            var dir = Path.GetDirectoryName(_path);
            if (!string.IsNullOrEmpty(dir)) Directory.CreateDirectory(dir);
        }
        catch (Exception ex)
        {
            _logger.LogWarning(ex, "Failed to create host status directory");
            return;
        }
        while (true)
        {
            try
            {
                Write();
            }
            catch (Exception ex)
            {
                _logger.LogWarning(ex, "Failed to write host status");
            }
            await Task.Delay(1000);
        }
    }

    private void Write()
    {
        var modules = new List<object>();
        try
        {
            foreach (var meta in _libManager.ModuleMetadatas)
            {
                // 官方 UnifiedLibManager 的占位项：初始化提示与“没有模块”
                if (string.IsNullOrEmpty(meta.Name)
                    || meta.Name == "Initializing Modules..."
                    || meta.Name == "No Modules Loaded")
                {
                    continue;
                }
                modules.Add(new
                {
                    name = meta.Name,
                    active = meta.Active,
                    usingEye = meta.UsingEye,
                    usingExpression = meta.UsingExpression,
                });
            }
        }
        catch
        {
            // ObservableCollection 可能在初始化线程上并发修改，下一轮再试
            return;
        }
        var eye = (int)UnifiedLibManager.EyeStatus;
        var expression = (int)UnifiedLibManager.ExpressionStatus;
        var dto = new
        {
            pid = Environment.ProcessId,
            updatedAt = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(),
            eyeStatus = eye,
            expressionStatus = expression,
            eyeTrackingActive = eye == (int)ModuleState.Active,
            faceTrackingActive = expression == (int)ModuleState.Active,
            trackingActive = eye == (int)ModuleState.Active || expression == (int)ModuleState.Active,
            modules,
        };
        var temp = _path + ".tmp";
        File.WriteAllText(temp, JsonConvert.SerializeObject(dto, JsonSettings));
        File.Move(temp, _path, true);
    }
}
