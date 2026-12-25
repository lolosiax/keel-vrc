using Microsoft.Extensions.Logging;

namespace VrcftHost;

/// <summary>最小日志工厂：UTC+本地时间写入日志文件（可选），同时输出到控制台便于开发调试。</summary>
internal sealed class HostLoggerFactory : ILoggerFactory
{
    private readonly object _gate = new();
    private readonly StreamWriter _file;
    private readonly LogLevel _minLevel;

    public HostLoggerFactory(string logFile, LogLevel minLevel = LogLevel.Information)
    {
        _minLevel = minLevel;
        if (!string.IsNullOrWhiteSpace(logFile))
        {
            try
            {
                var dir = Path.GetDirectoryName(logFile);
                if (!string.IsNullOrEmpty(dir)) Directory.CreateDirectory(dir);
                _file = new StreamWriter(new FileStream(logFile, FileMode.Create, FileAccess.Write, FileShare.ReadWrite))
                {
                    AutoFlush = true,
                };
            }
            catch
            {
                _file = null;
            }
        }
    }

    public ILogger CreateLogger(string categoryName) => new HostLogger(this, categoryName);

    public ILogger<T> CreateLogger<T>() => new HostLogger<T>(this, typeof(T).FullName ?? typeof(T).Name);

    public void AddProvider(ILoggerProvider provider)
    {
    }

    public void Dispose()
    {
        lock (_gate)
        {
            _file?.Dispose();
        }
    }

    internal bool IsEnabled(LogLevel level) => level >= _minLevel && level != LogLevel.None;

    internal void Write(string category, LogLevel level, string message, Exception exception)
    {
        var line = $"[{DateTime.Now:yyyy-MM-dd HH:mm:ss.fff}] [{category}] {LevelName(level)}: {message}";
        if (exception != null)
        {
            line += Environment.NewLine + exception;
        }
        lock (_gate)
        {
            _file?.WriteLine(line);
            try
            {
                Console.WriteLine(line);
            }
            catch
            {
                // 无控制台时忽略
            }
        }
    }

    private static string LevelName(LogLevel level) => level switch
    {
        LogLevel.Trace => "Trace",
        LogLevel.Debug => "Debug",
        LogLevel.Information => "Info",
        LogLevel.Warning => "Warn",
        LogLevel.Error => "Error",
        LogLevel.Critical => "Critical",
        _ => level.ToString(),
    };
}

/// <summary>非泛型日志实现。</summary>
internal sealed class HostLogger : ILogger
{
    private readonly HostLoggerFactory _factory;
    private readonly string _category;

    public HostLogger(HostLoggerFactory factory, string category)
    {
        _factory = factory;
        _category = category;
    }

    public IDisposable BeginScope<TState>(TState state) => null;

    public bool IsEnabled(LogLevel logLevel) => _factory.IsEnabled(logLevel);

    public void Log<TState>(LogLevel logLevel, EventId eventId, TState state, Exception exception, Func<TState, Exception, string> formatter)
    {
        if (!IsEnabled(logLevel)) return;
        var message = formatter != null ? formatter(state, exception) : state?.ToString() ?? string.Empty;
        _factory.Write(_category, logLevel, message, exception);
    }
}

/// <summary>泛型日志实现（满足 ILogger&lt;T&gt; 构造参数）。</summary>
internal sealed class HostLogger<T> : ILogger<T>
{
    private readonly HostLogger _inner;

    public HostLogger(HostLoggerFactory factory, string category)
    {
        _inner = new HostLogger(factory, category);
    }

    public IDisposable BeginScope<TState>(TState state) => _inner.BeginScope(state);

    public bool IsEnabled(LogLevel logLevel) => _inner.IsEnabled(logLevel);

    public void Log<TState>(LogLevel logLevel, EventId eventId, TState state, Exception exception, Func<TState, Exception, string> formatter)
    {
        _inner.Log(logLevel, eventId, state, exception, formatter);
    }
}
