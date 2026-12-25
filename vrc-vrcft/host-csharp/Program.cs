using System.Runtime.Loader;
using Microsoft.Extensions.Logging;
using VRCFaceTracking;
using VRCFaceTracking.Core.Library;
using VRCFaceTracking.Core.OSC;
using VRCFaceTracking.Core.OSC.DataTypes;
using VRCFaceTracking.Core.Services;

namespace VrcftHost;

/// <summary>
/// VRCFaceTracking.Core.dll 的薄无头宿主：复用官方核心的追踪模块加载、参数映射与 OSC 收发，
/// 不加载 WinUI/WindowsAppSDK，也不创建任何窗口（控制入口在 Keel 控制台）。
/// </summary>
internal static class Program
{
    private static async Task<int> Main(string[] args)
    {
        string logFile = null;
        string imageDir = null;
        int? outPort = null;
        int? inPort = null;
        string address = null;
        string registryDir = null;
        for (var i = 0; i < args.Length; i++)
        {
            if (args[i] == "--log-file" && i + 1 < args.Length)
            {
                logFile = args[++i];
            }
            else if (args[i] == "--image-dir" && i + 1 < args.Length)
            {
                imageDir = args[++i];
            }
            else if (args[i] == "--out-port" && i + 1 < args.Length && int.TryParse(args[++i], out var op))
            {
                outPort = op;
            }
            else if (args[i] == "--in-port" && i + 1 < args.Length && int.TryParse(args[++i], out var ip))
            {
                inPort = ip;
            }
            else if (args[i] == "--address" && i + 1 < args.Length)
            {
                address = args[++i];
            }
            else if (args[i] == "--registry-dir" && i + 1 < args.Length)
            {
                registryDir = args[++i];
            }
        }

        using var loggerFactory = new HostLoggerFactory(logFile);
        var logger = loggerFactory.CreateLogger("VrcftHost");
        AppDomain.CurrentDomain.UnhandledException += (_, e) =>
            logger.LogCritical(e.ExceptionObject as Exception, "Unhandled exception on background thread");
        TaskScheduler.UnobservedTaskException += (_, e) =>
            logger.LogError(e.Exception, "Unobserved task exception");
        try
        {
            logger.LogInformation("VRC VRCFT headless host starting, base={Base}", AppContext.BaseDirectory);

            var settings = new HostLocalSettingsService(outPort, inPort, address);
            await settings.PreloadAsync();

            var dispatcher = new HostDispatcherService();
            var avatar = new HostAvatarInfo();
            var supervisor = new ParamSupervisor(dispatcher);
            var configParser = new ConfigParser(loggerFactory.CreateLogger<ConfigParser>());
            var osc = new OscMain(settings, loggerFactory, configParser, supervisor);
            var identity = new HostIdentityService();
            var moduleData = new ModuleDataService(identity, loggerFactory.CreateLogger<ModuleDataService>());
            var libManager = new UnifiedLibManager(loggerFactory, dispatcher, moduleData);
            var mutator = new UnifiedTrackingMutator(loggerFactory.CreateLogger<UnifiedTrackingMutator>(), dispatcher, settings);
            var main = new MainStandalone(loggerFactory, osc, avatar, libManager, mutator);

            var (listening, sending) = await osc.InitializeAsync();
            logger.LogInformation(
                "OSC initialized: listen={Listening} send={Sending} in={InPort} out={OutPort} addr={Address}",
                listening, sending, osc.InPort, osc.OutPort, osc.Address);

            await main.InitializeAsync();
            logger.LogInformation("Main loop started, initializing tracking modules...");
            // 追踪模块常按更新的 5.x 补丁版本编译（例如 VRCFaceTracking.Core 5.1.1.1），
            // 隔离 ALC 自动回落到默认上下文时统一绑定到本宿主已加载的 Core，避免因补丁号差异被跳过。
            var coreAssembly = typeof(ExtTrackingModule).Assembly;
            AssemblyLoadContext.Default.Resolving += (_, name) =>
                name.Name is "VRCFaceTracking" or "VRCFaceTracking.Core" ? coreAssembly : null;
            libManager.Initialize();
            ExportModuleImages(libManager, imageDir, logger);
            RegistryBridge.Start(registryDir, moduleData, libManager, loggerFactory, logger);

            using var exit = new ManualResetEventSlim(false);
            Console.CancelKeyPress += (_, e) =>
            {
                e.Cancel = true;
                exit.Set();
            };
            AppDomain.CurrentDomain.ProcessExit += (_, _) => exit.Set();
            exit.Wait();

            logger.LogInformation("VRC VRCFT headless host shutting down...");
            await main.Teardown();
            osc.Teardown();
            logger.LogInformation("VRC VRCFT headless host stopped");
            return 0;
        }
        catch (Exception ex)
        {
            logger.LogCritical(ex, "VRC VRCFT headless host crashed");
            return 1;
        }
    }

    /// <summary>
    /// 把追踪模块自带的界面图片（StaticImages，如 Pico 模块的 pico-hmd.png）导出给 Keel 面板。
    /// 薄宿主不加载 WinUI，用“模块名|base64”文本文件传递，面板据此还原原生主页卡片左侧的图片。
    /// </summary>
    private static void ExportModuleImages(UnifiedLibManager libManager, string imageDir, ILogger logger)
    {
        if (string.IsNullOrWhiteSpace(imageDir)) return;
        _ = Task.Run(async () =>
        {
            try
            {
                Directory.CreateDirectory(imageDir);
                var target = Path.Combine(imageDir, "module-images.txt");
                File.Delete(target);
                // 模块可能要等追踪软件（如 PICO Connect）启动后才初始化成功，这里持续轮询直到拿到图片
                for (var attempt = 0; attempt < 3600; attempt++)
                {
                    await Task.Delay(1000);
                    List<ModuleMetadata> withImages;
                    try
                    {
                        withImages = libManager.ModuleMetadatas?
                            .Where(meta => meta.StaticImages != null && meta.StaticImages.Count > 0)
                            .ToList();
                    }
                    catch
                    {
                        continue;
                    }
                    if (withImages == null || withImages.Count == 0) continue;
                    var builder = new System.Text.StringBuilder();
                    foreach (var meta in withImages)
                    {
                        var image = meta.StaticImages.FirstOrDefault(stream => stream != null);
                        if (image == null) continue;
                        try
                        {
                            if (image.CanSeek) image.Position = 0;
                            using var buffer = new MemoryStream();
                            image.CopyTo(buffer);
                            if (buffer.Length == 0) continue;
                            builder.Append(meta.Name)
                                .Append('|')
                                .Append(Convert.ToBase64String(buffer.ToArray()))
                                .Append('\n');
                        }
                        catch (Exception ex)
                        {
                            logger.LogWarning(ex, "Skipping image for module {Module}", meta.Name);
                        }
                    }
                    if (builder.Length == 0) continue;
                    File.WriteAllText(target, builder.ToString(), new System.Text.UTF8Encoding(false));
                    logger.LogInformation("Exported module images: {Count}", withImages.Count);
                    return;
                }
            }
            catch (Exception ex)
            {
                logger.LogWarning(ex, "Failed to export module images");
            }
        });
    }
}
