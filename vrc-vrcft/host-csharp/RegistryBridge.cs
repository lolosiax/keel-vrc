using Microsoft.Extensions.Logging;
using Newtonsoft.Json;
using Newtonsoft.Json.Serialization;
using VRCFaceTracking.Core.Contracts.Services;
using VRCFaceTracking.Core.Models;
using VRCFaceTracking.Core.Services;

namespace VrcftHost;

/// <summary>
/// 官方模块库桥接：复用 VRCFaceTracking.Core 的 ModuleDataService / ModuleInstaller，
/// 通过文件与 Keel 插件交换“模块列表状态”和“安装/卸载/评分命令”，不弹出任何 WinUI 窗口。
/// </summary>
internal sealed class RegistryBridge
{
    private static readonly JsonSerializerSettings JsonSettings = new()
    {
        ContractResolver = new CamelCasePropertyNamesContractResolver(),
    };

    private readonly string _dir;
    private readonly string _statusFile;
    private readonly string _commandsDir;
    private readonly IModuleDataService _moduleData;
    private readonly ILibManager _libManager;
    private readonly ModuleInstaller _installer;
    private readonly ILogger _logger;

    private List<InstallableTrackingModule> _remote = new();
    private List<InstallableTrackingModule> _all = new();
    private string _message = "";

    private RegistryBridge(
        string dir,
        IModuleDataService moduleData,
        ILibManager libManager,
        ILoggerFactory loggerFactory,
        ILogger logger)
    {
        _dir = dir;
        _statusFile = Path.Combine(dir, "registry.json");
        // 命令用唯一文件名排队，避免连续操作（如快速点赞+安装）互相覆盖
        _commandsDir = Path.Combine(dir, "commands");
        _moduleData = moduleData;
        _libManager = libManager;
        _installer = new ModuleInstaller(loggerFactory.CreateLogger<ModuleInstaller>());
        _logger = logger;
    }

    public static void Start(
        string dir,
        IModuleDataService moduleData,
        ILibManager libManager,
        ILoggerFactory loggerFactory,
        ILogger logger)
    {
        if (string.IsNullOrWhiteSpace(dir)) return;
        var bridge = new RegistryBridge(dir, moduleData, libManager, loggerFactory, logger);
        _ = Task.Run(bridge.RunAsync);
    }

    private async Task RunAsync()
    {
        try
        {
            Directory.CreateDirectory(_dir);
            Directory.CreateDirectory(_commandsDir);
            ClearStaleCommands();
            WriteStatus(loading: true, error: "");
            await RefreshAsync();
            while (true)
            {
                await Task.Delay(300);
                foreach (var file in PendingCommands())
                {
                    string command = null;
                    try
                    {
                        command = (await File.ReadAllTextAsync(file)).Trim();
                    }
                    catch (Exception ex)
                    {
                        _logger.LogWarning(ex, "Failed to read registry command {File}", file);
                    }
                    try
                    {
                        File.Delete(file);
                    }
                    catch (Exception ex)
                    {
                        _logger.LogWarning(ex, "Failed to delete registry command {File}", file);
                    }
                    if (!string.IsNullOrWhiteSpace(command)) await HandleCommandAsync(command);
                }
            }
        }
        catch (Exception ex)
        {
            _logger.LogError(ex, "Registry bridge crashed");
            WriteStatus(loading: false, error: ex.Message);
        }
    }

    /// <summary>上次运行遗留的命令不再重放，避免重启后突然安装/卸载模块。</summary>
    private void ClearStaleCommands()
    {
        try
        {
            foreach (var file in Directory.GetFiles(_commandsDir, "*.txt")) File.Delete(file);
        }
        catch (Exception ex)
        {
            _logger.LogWarning(ex, "Failed to clear stale registry commands");
        }
    }

    /// <summary>按文件名（插件用递增序号命名）顺序返回待处理命令。</summary>
    private IEnumerable<string> PendingCommands()
    {
        try
        {
            var files = Directory.GetFiles(_commandsDir, "*.txt");
            Array.Sort(files, StringComparer.Ordinal);
            return files;
        }
        catch
        {
            return Array.Empty<string>();
        }
    }

    private async Task HandleCommandAsync(string command)
    {
        var parts = command.Split('|');
        var verb = parts[0].Trim().ToLowerInvariant();
        try
        {
            switch (verb)
            {
                case "refresh":
                    await RefreshAsync();
                    break;
                case "install":
                    if (parts.Length > 1) await InstallAsync(parts[1].Trim());
                    break;
                case "installzip":
                    if (parts.Length > 1) await InstallLocalZipAsync(parts[1].Trim());
                    break;
                case "uninstall":
                    if (parts.Length > 1) await UninstallAsync(parts[1].Trim());
                    break;
                case "rate":
                    if (parts.Length > 2 && int.TryParse(parts[2].Trim(), out var rating))
                        await RateAsync(parts[1].Trim(), rating);
                    break;
            }
        }
        catch (Exception ex)
        {
            _logger.LogError(ex, "Registry command failed: {Command}", command);
            WriteStatus(loading: false, error: ex.Message);
        }
    }

    private async Task RefreshAsync()
    {
        try
        {
            var remote = (await _moduleData.GetRemoteModules()).ToList();
            var installed = _moduleData.GetInstalledModules().Concat(_moduleData.GetLegacyModules()).ToList();
            var local = new List<InstallableTrackingModule>();
            foreach (var item in installed)
            {
                item.InstallationState = InstallState.Installed;
                var remoteMatch = remote.FirstOrDefault(x => x.ModuleId == item.ModuleId);
                if (remoteMatch == null)
                {
                    local.Add(item);
                }
                else
                {
                    remoteMatch.InstallationState = remoteMatch.Version != item.Version
                        ? InstallState.Outdated
                        : InstallState.Installed;
                }
            }
            // 与官方 ModuleRegistryViewModel 相同：VRCFT Team 的模块置顶，其余按名称排序，本地模块最前
            var ordered = remote
                .OrderBy(x => x.ModuleName)
                .OrderBy(x => x.AuthorName != "VRCFT Team")
                .ToList();
            _remote = ordered;
            _all = local.Concat(ordered).ToList();
            WriteStatus(loading: false, error: "");
        }
        catch (Exception ex)
        {
            _logger.LogWarning(ex, "Failed to fetch module registry");
            WriteStatus(loading: false, error: "获取官方模块库失败：" + ex.Message);
        }
    }

    private async Task InstallAsync(string moduleId)
    {
        var module = _all.FirstOrDefault(x => x.ModuleId.ToString() == moduleId);
        if (module == null || module.ModuleId == Guid.Empty)
        {
            WriteStatus(loading: false, error: "未找到要安装的模块");
            return;
        }
        _message = $"正在安装 {module.ModuleName}…";
        WriteStatus(loading: false, error: "");
        _libManager.TeardownAllAndResetAsync();
        var path = await _installer.InstallRemoteModule(module);
        if (path == null)
        {
            _message = "";
            WriteStatus(loading: false, error: $"安装 {module.ModuleName} 失败");
            return;
        }
        await _moduleData.IncrementDownloadsAsync(module);
        _libManager.Initialize();
        _message = $"已安装 {module.ModuleName}";
        await RefreshAsync();
    }

    private async Task InstallLocalZipAsync(string zipPath)
    {
        if (string.IsNullOrWhiteSpace(zipPath) || !File.Exists(zipPath))
        {
            _message = "";
            WriteStatus(loading: false, error: "未找到拖入的模块压缩包");
            return;
        }
        var displayName = Path.GetFileNameWithoutExtension(zipPath);
        _message = $"正在安装 {displayName}…";
        WriteStatus(loading: false, error: "");
        _libManager.TeardownAllAndResetAsync();
        string dllPath = null;
        try
        {
            dllPath = await _installer.InstallLocalModule(zipPath);
        }
        catch (Exception ex)
        {
            _logger.LogError(ex, "Failed to install local module zip {Zip}", zipPath);
        }
        try { File.Delete(zipPath); } catch { }
        if (dllPath == null)
        {
            _message = "";
            WriteStatus(loading: false, error: $"安装 {displayName} 失败：压缩包缺少 module.json 或可加载的 DLL");
            return;
        }
        _libManager.Initialize();
        _message = $"已安装本地模块 {displayName}";
        await RefreshAsync();
    }

    private async Task UninstallAsync(string moduleId)
    {
        var module = _all.FirstOrDefault(x => x.ModuleId.ToString() == moduleId);
        if (module == null || module.ModuleId == Guid.Empty)
        {
            WriteStatus(loading: false, error: "未找到要卸载的模块");
            return;
        }
        _libManager.TeardownAllAndResetAsync();
        _installer.MarkModuleForDeletion(module);
        _libManager.Initialize();
        _message = $"已卸载 {module.ModuleName}（重启宿主后完全生效）";
        await RefreshAsync();
    }

    private async Task RateAsync(string moduleId, int rating)
    {
        var module = _all.FirstOrDefault(x => x.ModuleId.ToString() == moduleId);
        if (module == null || module.ModuleId == Guid.Empty) return;
        await _moduleData.SetMyRatingAsync(module, Math.Clamp(rating, 1, 5));
        module.Rating = rating;
        _message = $"已为 {module.ModuleName} 评分 {rating} 星";
        WriteStatus(loading: false, error: "");
    }

    private void WriteStatus(bool loading, string error)
    {
        try
        {
            Directory.CreateDirectory(_dir);
            var dto = new
            {
                loading,
                error = error ?? "",
                message = _message,
                modules = _all.Select(module => new
                {
                    moduleId = module.ModuleId.ToString(),
                    moduleName = module.ModuleName ?? "",
                    authorName = module.AuthorName ?? "",
                    version = module.Version ?? "",
                    lastUpdated = module.LastUpdated.ToString("yyyy-MM-dd"),
                    downloads = module.Downloads,
                    ratings = module.Ratings,
                    rating = module.Rating,
                    moduleDescription = module.ModuleDescription ?? "",
                    usageInstructions = module.UsageInstructions ?? "",
                    modulePageUrl = module.ModulePageUrl ?? "",
                    downloadUrl = module.DownloadUrl ?? "",
                    installationState = (int)module.InstallationState,
                    local = module.ModuleId == Guid.Empty,
                }),
            };
            var temp = _statusFile + ".tmp";
            File.WriteAllText(temp, JsonConvert.SerializeObject(dto, JsonSettings));
            File.Move(temp, _statusFile, true);
        }
        catch (Exception ex)
        {
            _logger.LogWarning(ex, "Failed to write registry status");
        }
    }
}
