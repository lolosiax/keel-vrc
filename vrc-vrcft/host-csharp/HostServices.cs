using System.ComponentModel;
using System.Security.Cryptography;
using System.Text;
using Microsoft.Extensions.Logging;
using VRCFaceTracking.Core.Contracts.Services;

namespace VrcftHost;

/// <summary>无界面宿主的分发器：直接在当前线程执行（官方版是投递给 WinUI DispatcherQueue）。</summary>
internal sealed class HostDispatcherService : IDispatcherService
{
    public void Run(Action action)
    {
        try
        {
            action();
        }
        catch
        {
            // 属性变更通知等回调失败不应让跟踪线程崩溃
        }
    }
}

/// <summary>当前模型信息：由 MainStandalone 在加载 VRChat 模型配置时写入。</summary>
internal sealed class HostAvatarInfo : IAvatarInfo
{
    private string _name = string.Empty;
    private string _id = string.Empty;
    private int _currentParameters;
    private int _currentParametersLegacy;

    public string Name
    {
        get => _name;
        set => _name = value ?? string.Empty;
    }

    public string Id
    {
        get => _id;
        set => _id = value ?? string.Empty;
    }

    public int CurrentParameters
    {
        get => _currentParameters;
        set => _currentParameters = value;
    }

    public int CurrentParametersLegacy
    {
        get => _currentParametersLegacy;
        set => _currentParametersLegacy = value;
    }

    public bool HasAnyLegacy => CurrentParametersLegacy > 0;

    public bool IsLocalTest => Id.StartsWith("local:", StringComparison.Ordinal);

    public event PropertyChangedEventHandler PropertyChanged
    {
        add { }
        remove { }
    }
}

/// <summary>模块数据服务需要的用户标识；本宿主不访问远程模块市场，仅提供稳定的本机标识。</summary>
internal sealed class HostIdentityService : IIdentityService
{
    private string _id;

    public string GetUniqueUserId()
    {
        if (string.IsNullOrEmpty(_id))
        {
            var hash = SHA256.HashData(Encoding.UTF8.GetBytes(Environment.MachineName));
            _id = Convert.ToHexString(hash).ToLowerInvariant();
        }
        return _id;
    }
}
