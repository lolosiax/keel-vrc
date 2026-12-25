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
        for (var i = 0; i < args.Length; i++)
        {
            if (args[i] == "--log-file" && i + 1 < args.Length)
            {
                logFile = args[++i];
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

            var settings = new HostLocalSettingsService();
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
}
