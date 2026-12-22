using System;
using System.Runtime.InteropServices;
using System.Text;

namespace NuvioRemote;

/// <summary>The few libmpv calls the player needs.</summary>
internal static class Mpv
{
    private const string Dll = "libmpv-2.dll";
    public const int FormatString = 1, FormatFlag = 3, FormatInt64 = 4, FormatDouble = 5;
    public const int EvNone = 0, EvShutdown = 1, EvLog = 2, EvEndFile = 7, EvClientMessage = 16, EvPlaybackRestart = 21, EvPropertyChange = 22;
    public const int EndEof = 0, EndError = 4;

    [StructLayout(LayoutKind.Sequential)] public struct Event { public int Id; public int Error; public ulong UserData; public IntPtr Data; }
    [StructLayout(LayoutKind.Sequential)] public struct Property { public IntPtr Name; public int Format; public IntPtr Data; }
    [StructLayout(LayoutKind.Sequential)] public struct EndFile { public int Reason; public int Error; }
    [StructLayout(LayoutKind.Sequential)] public struct ClientMessage { public int Count; public IntPtr Args; }
    [StructLayout(LayoutKind.Sequential)] public struct LogMessage { public IntPtr Prefix, Level, Text; public int LogLevel; }

    [DllImport(Dll, CallingConvention = CallingConvention.Cdecl)] public static extern IntPtr mpv_create();
    [DllImport(Dll, CallingConvention = CallingConvention.Cdecl)] public static extern int mpv_initialize(IntPtr h);
    [DllImport(Dll, CallingConvention = CallingConvention.Cdecl)] public static extern void mpv_terminate_destroy(IntPtr h);
    [DllImport(Dll, CallingConvention = CallingConvention.Cdecl)] private static extern int mpv_set_option_string(IntPtr h, byte[] name, byte[] value);
    [DllImport(Dll, CallingConvention = CallingConvention.Cdecl)] private static extern int mpv_set_property_string(IntPtr h, byte[] name, byte[] value);
    [DllImport(Dll, CallingConvention = CallingConvention.Cdecl)] private static extern int mpv_get_property(IntPtr h, byte[] name, int format, out double value);
    [DllImport(Dll, CallingConvention = CallingConvention.Cdecl)] private static extern int mpv_observe_property(IntPtr h, ulong id, byte[] name, int format);
    [DllImport(Dll, CallingConvention = CallingConvention.Cdecl)] private static extern int mpv_request_log_messages(IntPtr h, byte[] level);
    [DllImport(Dll, CallingConvention = CallingConvention.Cdecl)] private static extern int mpv_command(IntPtr h, IntPtr[] args);
    [DllImport(Dll, CallingConvention = CallingConvention.Cdecl)] public static extern IntPtr mpv_wait_event(IntPtr h, double timeout);
    [DllImport(Dll, CallingConvention = CallingConvention.Cdecl)] private static extern IntPtr mpv_error_string(int error);

    private static byte[] Z(string s) => Encoding.UTF8.GetBytes(s + "\0");
    public static string Text(IntPtr p) => Marshal.PtrToStringUTF8(p) ?? "";
    public static string Error(int e) => Text(mpv_error_string(e));
    public static int Option(IntPtr h, string name, string value) => mpv_set_option_string(h, Z(name), Z(value));
    public static int Set(IntPtr h, string name, string value) => mpv_set_property_string(h, Z(name), Z(value));
    public static double? Get(IntPtr h, string name) => mpv_get_property(h, Z(name), FormatDouble, out var d) >= 0 ? d : null;
    public static void Observe(IntPtr h, string name, int format) => mpv_observe_property(h, 0, Z(name), format);
    public static void LogLevel(IntPtr h, string level) => mpv_request_log_messages(h, Z(level));

    public static int Command(IntPtr h, params string[] args)
    {
        var p = new IntPtr[args.Length + 1];
        try
        {
            for (var i = 0; i < args.Length; i++) p[i] = Marshal.StringToCoTaskMemUTF8(args[i]);
            return mpv_command(h, p);
        }
        finally { foreach (var x in p) Marshal.FreeCoTaskMem(x); }
    }
}
