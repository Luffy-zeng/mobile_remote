using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text;

namespace MyRemote;

// One guard per authenticated stream. No power or desktop access while listening.
internal sealed class DesktopGuard(Func<bool> ordinaryDesktop)
{
    readonly object sync = new();
    bool locked, paused;
    byte[]? challenge;
    CancellationTokenSource? capture;

    [DllImport("user32.dll")] static extern IntPtr OpenInputDesktop(uint flags, bool inherit, uint access);
    [DllImport("user32.dll")] static extern bool CloseDesktop(IntPtr desktop);
    [DllImport("user32.dll", CharSet=CharSet.Unicode)]
    static extern bool GetUserObjectInformation(IntPtr obj, int index, StringBuilder name, int length, out int needed);
    [DllImport("kernel32.dll")] static extern uint SetThreadExecutionState(uint flags);

    // Set and clear on the same WPF thread. Leave display timeout and explicit sleep alone.
    public static bool KeepAwake(bool enabled) =>
        SetThreadExecutionState(enabled ? 0x80000001u : 0x80000000u) != 0;

    public static bool OrdinaryDesktop()
    {
        var handle = OpenInputDesktop(0, false, 1); // DESKTOP_READOBJECTS
        if (handle == IntPtr.Zero) return false;
        try
        {
            var name = new StringBuilder(64);
            return GetUserObjectInformation(handle, 2, name, name.Capacity * 2, out _) &&
                string.Equals(name.ToString(), "Default", StringComparison.OrdinalIgnoreCase);
        }
        finally { CloseDesktop(handle); }
    }

    public bool Locked { get { lock (sync) return locked; } }
    public void SessionLock(bool value)
    {
        lock (sync)
        {
            locked = value;
            Pause();
        }
    }
    void Pause()
    {
        paused = true;
        challenge = null;
        if (capture != null) _ = capture.CancelAsync();
    }
    bool Check()
    {
        if (locked || !ordinaryDesktop()) { Pause(); return false; }
        return true;
    }
    public bool CanStream()
    {
        lock (sync) return Check() && !paused;
    }
    public bool Begin(CancellationTokenSource encoder)
    {
        lock (sync)
        {
            if (!Check() || paused) return false;
            capture = encoder;
            return true;
        }
    }
    public void End() { lock (sync) capture = null; }

    // A fresh challenge is issued only on the normal desktop after the old encoder stopped.
    public byte[]? Status()
    {
        lock (sync)
        {
            if (!Check()) return [0];
            if (!paused) return null;
            challenge ??= RandomNumberGenerator.GetBytes(16);
            return [1, ..challenge];
        }
    }
    public void Command(byte[] msg, Action<byte[]> apply)
    {
        lock (sync)
        {
            if (!Check()) return;
            if (msg[0] == 19)
            {
                if (paused && challenge != null && msg.Length == 17 &&
                    CryptographicOperations.FixedTimeEquals(msg.AsSpan(1), challenge))
                {
                    challenge = null;
                    paused = false;
                }
                return;
            }
            if (!paused) apply(msg);
        }
    }
}
