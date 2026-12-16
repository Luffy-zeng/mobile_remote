using System.IO;
using System.Runtime.InteropServices;
using System.Text;

namespace MyRemote;

internal static class Desktop
{
    [StructLayout(LayoutKind.Sequential)] struct Mouse
    {
        public int X, Y;
        public uint Data, Flags, Time;
        public UIntPtr Extra;
    }
    [StructLayout(LayoutKind.Sequential)] struct Keyboard
    {
        public ushort Key, Scan;
        public uint Flags, Time;
        public UIntPtr Extra;
    }
    [StructLayout(LayoutKind.Explicit)] struct Payload
    {
        [FieldOffset(0)] public Mouse Mouse;
        [FieldOffset(0)] public Keyboard Keyboard;
    }
    [StructLayout(LayoutKind.Sequential)] struct Input { public uint Type; public Payload Data; }
    [StructLayout(LayoutKind.Sequential)] struct Point { public int X, Y; }
    [DllImport("user32.dll")] static extern uint SendInput(uint n, Input[] inputs, int size);
    [DllImport("user32.dll")] internal static extern int GetSystemMetrics(int index);
    [DllImport("user32.dll")] static extern bool GetCursorPos(out Point point);
    [DllImport("user32.dll")] static extern bool SetCursorPos(int x, int y);
    [DllImport("user32.dll")] internal static extern bool RegisterHotKey(IntPtr hwnd, int id, uint modifiers, uint key);
    [DllImport("user32.dll")] internal static extern bool UnregisterHotKey(IntPtr hwnd, int id);
    [DllImport("user32.dll")] internal static extern bool SetWindowDisplayAffinity(IntPtr hwnd, uint affinity);

    static void Send(params Input[] events)
    {
        if (SendInput((uint)events.Length, events, Marshal.SizeOf<Input>()) != events.Length)
            throw new IOException("系统拒绝输入，请在普通桌面上操作。");
    }
    static Input Button(uint flags) => new() {Data = new() { Mouse = new() { Flags = flags } }};
    static Input Key(ushort key, ushort scan, uint flags) => new() { Type = 1,
        Data = new() { Keyboard = new() { Key = key, Scan = scan, Flags = flags } } };
    static void Type(string text)
    {
        List<Input> inputs = [];
        foreach (char ch in text)
        {
            if (ch is '\n' or '\t')
            {
                ushort vk = ch == '\n' ? (ushort)13 : (ushort)9;
                inputs.Add(Key(vk, 0, 0)); inputs.Add(Key(vk, 0, 2));
            }
            else if (!char.IsControl(ch))
            {
                inputs.Add(Key(0, ch, 4)); inputs.Add(Key(0, ch, 6));
            }
        }
        if (inputs.Count > 0) Send(inputs.ToArray());
    }

    // Only the documented mouse and keyboard operations are accepted.
    public static void Apply(byte[] msg)
    {
        switch (msg[0])
        {
            case 10 when msg.Length == 5:
                int dx = System.Buffers.Binary.BinaryPrimitives.ReadInt16BigEndian(msg.AsSpan(1));
                int dy = System.Buffers.Binary.BinaryPrimitives.ReadInt16BigEndian(msg.AsSpan(3));
                if (GetCursorPos(out var p))
                    SetCursorPos(Math.Clamp(p.X + dx, 0, GetSystemMetrics(0)-1),
                        Math.Clamp(p.Y + dy, 0, GetSystemMetrics(1)-1));
                break;
            case 11 when msg.Length == 1: Send(Button(2), Button(4)); break;
            case 12 when msg.Length == 1: Send(Button(8), Button(16)); break;
            case 13 when msg.Length is > 1 and <= 4097:
                Type(new UTF8Encoding(false, true).GetString(msg.AsSpan(1))); break;
            case 14 when msg.Length == 1: Send(Key(8, 0, 0), Key(8, 0, 2)); break;
            case 15 when msg.Length == 1: Send(Key(13, 0, 0), Key(13, 0, 2)); break;
            default: throw new InvalidDataException("未知输入");
        }
    }
}
