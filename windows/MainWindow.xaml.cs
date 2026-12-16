using System.IO;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text.RegularExpressions;
using System.Windows;
using System.Windows.Interop;
using System.Windows.Media;
using Microsoft.Win32;

namespace MyRemote;

public partial class MainWindow : Window
{
    CancellationTokenSource? active;
    DesktopGuard? sharing;
    bool awake;
    bool remote, personalMode, internet;
    PersonalHost? host;
    TaskCompletionSource<bool>? approval;
    readonly string identityPath;
    string pc = "", id = "";
    IntPtr handle;
    readonly System.Windows.Threading.DispatcherTimer countdown = new() { Interval = TimeSpan.FromSeconds(1) };
    long expires;
    static Brush Ink(string color) => (Brush)new BrushConverter().ConvertFromString(color)!;

    [STAThread]
    public static void Main()
    {
        FileStream profile;
        try { profile = PersonalHost.LockProfile(PersonalHost.DefaultPath); }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            MessageBox.Show("请使用已打开的 My Remote 窗口。若没有运行中的窗口，请检查本机用户目录的访问权限。",
                "无法独占此账户的远控设置", MessageBoxButton.OK, MessageBoxImage.Warning);
            return;
        }
        using (profile) new Application().Run(new MainWindow());
    }

    public MainWindow() : this(PersonalHost.DefaultPath) {}
    internal MainWindow(string identityPath)
    {
        this.identityPath = identityPath;
        InitializeComponent();
        countdown.Tick += (_, _) => ShowRemaining();
        machine.Text = Environment.MachineName;
        adapters();
        addresses.SelectionChanged+=(_,_)=>{homeCode.Clear();if(internet && active==null)InternetGuide();};
        SwitchAuth(pairMode, null!);
        SourceInitialized += (_, _) =>
        {
            handle = new WindowInteropHelper(this).Handle;
            Desktop.SetWindowDisplayAffinity(handle, 1);
            if (!Desktop.RegisterHotKey(handle, 1, 3, 0x79)) hotkey.Text = "请用窗口按钮停止共享";
            HwndSource.FromHwnd(handle)?.AddHook(Hook);
            SystemEvents.SessionSwitch += SessionChanged;
            SystemEvents.PowerModeChanged += PowerChanged;
        };
        Closing += (_, _) => { countdown.Stop(); Stop(); };
        Closed += (_, _) =>
        {
            SystemEvents.SessionSwitch -= SessionChanged;
            SystemEvents.PowerModeChanged -= PowerChanged;
            Desktop.UnregisterHotKey(handle, 1);
            if (active == null) host?.Dispose();
        };
    }

    void adapters()
    {
        addresses.ItemsSource = Adapter.List().ToList();
        addresses.SelectedIndex = 0;
    }

    IntPtr Hook(IntPtr hwnd, int msg, IntPtr param, IntPtr data, ref bool handled)
    {
        if (msg == 0x312 && param == 1) { Stop(); handled = true; }
        return IntPtr.Zero;
    }
    void SessionChanged(object sender, SessionSwitchEventArgs e) => Dispatcher.Invoke(() =>
    {
        if (sharing != null && e.Reason is SessionSwitchReason.SessionLock or SessionSwitchReason.SessionUnlock)
        {
            sharing.SessionLock(e.Reason == SessionSwitchReason.SessionLock);
            Desktop.SetWindowDisplayAffinity(handle, 1);
            state.Text = "共享暂停";
            detail.Text = sharing.Locked ? "电脑锁屏，画面和输入已暂停。" : "请在手机上点「继续远控」。";
            return;
        }
        InvalidateAuthorization();
    });
    void ReleasePower()
    {
        if (awake) DesktopGuard.KeepAwake(false);
        awake = false;
    }
    async Task<bool> ShareDesktop(Channel channel, int height, Action<string> report, CancellationToken cancel)
    {
        var guard = new DesktopGuard(DesktopGuard.OrdinaryDesktop);
        await Dispatcher.InvokeAsync(() =>
        {
            cancel.ThrowIfCancellationRequested();
            if (!guard.CanStream()) throw new InvalidOperationException("请先正常解锁电脑，再连接。");
            sharing = guard;
            awake = DesktopGuard.KeepAwake(true);
        });
        try { return await Session.StreamDesktop(channel, height, report, cancel, guard); }
        finally
        {
            await Dispatcher.InvokeAsync(() =>
            {
                sharing = null;
                ReleasePower();
                if (guard.Locked || !DesktopGuard.OrdinaryDesktop()) InvalidateAuthorization();
            });
        }
    }
    void InvalidateAuthorization()
    {
        Stop();
        if (passwordPanel.IsVisible) ClosePassword(this, null!);
        accessKey.Clear();
        assistCode.Clear();
        homeCode.Clear();
        wakeKey.Clear();
        if (active == null) Renew(this, null!);
    }
    void ShowRemaining()
    {
        int seconds = (int)Math.Max(0, (expires - Environment.TickCount64 + 999) / 1000);
        state.Text = $"等待重连  {seconds / 60}:{seconds % 60:00}";
    }
    void OpenPassword(object sender, RoutedEventArgs e)
    {
        if (active != null) return;
        form.Visibility = toggle.Visibility = Visibility.Collapsed;
        personal.IsEnabled = refresh.IsEnabled = false;
        passwordPanel.Visibility = Visibility.Visible;
        try
        {
            passwordNote.Text = (PersonalPassword.Local.IsFactory() ? "正在使用出厂密码，建议更换。" : "已自定义密码。")
                + "请在手机上设置相同的密码。选择「个人密码连接」即可在手机退出后再次连接。";
        }
        catch { passwordNote.Text = "本机密码记录无法读取，请重新设置。"; }
        passwordHelp.Text = "最多 128 个字符，区分大小写和空格。";
        newPassword.Focus();
    }
    void ClosePassword(object sender, RoutedEventArgs e)
    {
        newPassword.Clear();
        confirm.Clear();
        passwordPanel.Visibility = Visibility.Collapsed;
        form.Visibility = toggle.Visibility = Visibility.Visible;
        personal.IsEnabled = refresh.IsEnabled = true;
    }
    void SavePassword(object sender, RoutedEventArgs e)
    {
        if (active != null) return;
        string value = newPassword.Password;
        if (value != confirm.Password) { passwordHelp.Text = "两次输入不一致，请核对。"; return; }
        if (value.Length is 0 or > 128) { passwordHelp.Text = "请输入 1 到 128 个字符。"; return; }
        try { PersonalPassword.Local.Save(value); }
        catch { passwordHelp.Text = "保存失败，请检查密码和本机存储。"; return; }
        ClosePassword(sender, e);
        detail.Text = "个人密码已保存，请在手机端设置相同密码。";
    }
    void PowerChanged(object sender, PowerModeChangedEventArgs e)
    {
        if (e.Mode is PowerModes.Suspend or PowerModes.Resume) Dispatcher.Invoke(InvalidateAuthorization);
    }

    void Stop()
    {
        approval?.TrySetResult(false);
        active?.Cancel();
        ReleasePower();
        if (active != null) toggle.IsEnabled = false;
    }
    void Renew(object sender, RoutedEventArgs e)
    {
        if (handle != IntPtr.Zero) Desktop.SetWindowDisplayAffinity(handle, 1);
        if (personalMode && host != null)
        {
            code.Text = string.Join(" ", Enumerable.Range(0,4).Select(i => host.Id.Substring(i*4,4)));
            room.Text = "使用左侧固定 ID";
            phoneStatus.Text = host.HasPhone ? "已授权 1 部手机" : "尚未授权手机";
            if(internet) InternetGuide();
            forget.IsEnabled = host.HasPhone;
            if (addresses.SelectedItem == null) adapters();
            return;
        }
        pc = Channel.Code();
        code.Text = pc.Insert(4, " ");
        id = Convert.ToHexString(RandomNumberGenerator.GetBytes(5));
        room.Text = "房间  " + id;
        phone.Clear();
        if (addresses.SelectedItem == null) adapters();
    }
    void SwitchAuth(object sender, RoutedEventArgs e)
    {
        if (active != null) return;
        bool next = sender == passwordMode;
        if (next)
        {
            try { host ??= new PersonalHost(identityPath); }
            catch { detail.Text = "电脑身份文件无法读取，未开启密码通道。"; return; }
        }
        personalMode = next;
        if(!next) internet=false;
        var selected = next ? passwordMode : pairMode;
        var other = next ? pairMode : passwordMode;
        selected.Background = Ink("#2357D9"); selected.Foreground = Brushes.White;
        other.Background = Brushes.White; other.Foreground = Ink("#657895");
        pairFields.Visibility = refresh.Visibility = next ? Visibility.Collapsed : Visibility.Visible;
        personalFields.Visibility = next ? Visibility.Visible : Visibility.Collapsed;
        identifierLabel.Text = next ? "固定电脑 ID  ·  跨网中继使用" : "电脑配对码";
        identifierHelp.Text = next ? "直连只填地址，跨网时另填此 ID。" : "将这组数字填入手机，连接后自动失效。";
        code.FontSize = next ? 22 : 35;
        toggle.Content = next ? "开启密码通道" : "允许连接";
        phone.Clear();
        Renew(this, null!);
        ChangeMode(internet ? internetTab : remote ? relay : direct, null!);
    }
    void Forget(object sender, RoutedEventArgs e)
    {
        if (active != null || host == null || !host.HasPhone) return;
        if (MessageBox.Show(this, "解除后，手机下次连接必须在这台电脑重新确认。", "解除手机授权",
            MessageBoxButton.OKCancel, MessageBoxImage.Warning) != MessageBoxResult.OK) return;
        try { host.Revoke(); assistCode.Clear(); homeCode.Clear(); Renew(this,null!); detail.Text = "已解除手机授权。"; }
        catch { detail.Text = "无法更新本机授权记录。"; }
    }
    void RejectPhone(object sender, RoutedEventArgs e) => approval?.TrySetResult(false);
    void AllowPhone(object sender, RoutedEventArgs e) => approval?.TrySetResult(true);
    async Task<bool> ConfirmPhone(string check, CancellationToken token)
    {
        token.ThrowIfCancellationRequested();
        var pending = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
        approval = pending;
        form.Visibility = Visibility.Collapsed;
        requestPanel.Visibility = Visibility.Visible;
        comparison.Text = check;
        state.Text = "待确认";
        detail.Text = "请在 60 秒内核对两端校验值。";
        try { return await pending.Task.WaitAsync(token); }
        finally
        {
            approval = null;
            comparison.Text = "";
            requestPanel.Visibility = Visibility.Collapsed;
            form.Visibility = Visibility.Visible;
        }
    }
    void PhoneChanged(object sender, RoutedEventArgs e)
    {
        if (hint != null) hint.Visibility = phone.Text.Length == 0 ? Visibility.Visible : Visibility.Collapsed;
    }
    void GenerateHomeCode(object sender, RoutedEventArgs e)
    {
        if(active!=null||!internet||host?.HasInternet!=true||addresses.SelectedItem is not Adapter a)return;
        var secret=host.CopyInternetKey();
        try{
            homeCode.Text=ReturnPath.ComputerCode(secret,DirectRoute.Detect(a),DateTimeOffset.UtcNow.ToUnixTimeSeconds());
            homeCode.Focus();homeCode.SelectAll();
            detail.Text="请按 Ctrl+C，只贴到已绑定手机的「直连地址」并保存。10 分钟有效。";
        }catch(InvalidOperationException ex){detail.Text=ex.Message;}
        finally{CryptographicOperations.ZeroMemory(secret);}
    }
    void InternetGuide()
    {
        bool known=host?.HasInternet==true;
        var route=addresses.SelectedItem is Adapter a ? DirectRoute.Detect(a) : null;
        internetState.Text=route?.Summary ?? "未找到家庭网络";
        assistPanel.Visibility=known?Visibility.Visible:Visibility.Collapsed;
        internetHelp.Text= !known
            ? "两端设相同的自定义密码，在家用局域网个人密码连接一次，同步直连地址。"
            : route?.Advertise.Length>0
                ? "手机接热点时保留 Wi-Fi。若连接超时，可在下方启用双向直连。"
                : "如有公网 IPv4，请设置 UDP 44230 转发。在手机填公网地址。点「跨网帮助」查看详情。";
        if(active==null)toggle.Content=known?"开启互联网直连":"转到局域网绑定";
    }
    void ChangeMode(object sender, RoutedEventArgs e)
    {
        if (active!=null)return;
        if (sender==internetTab && !personalMode) {
            SwitchAuth(passwordMode,null!);
            if(!personalMode)return;
        }
        remote = sender == relay;
        internet = sender == internetTab;
        foreach(var item in new[]{direct,internetTab,relay}){
            item.Background = item==sender ? Brushes.White : Brushes.Transparent;
            item.Foreground = Ink(item==sender ? "#2357D9" : "#657895");
        }
        toggle.Content=personalMode?"开启密码通道":"允许连接";
        internetPanel.Visibility=internet?Visibility.Visible:Visibility.Collapsed;
        addressLabel.Visibility=Visibility.Visible;
        addresses.Visibility = remote ? Visibility.Collapsed : Visibility.Visible;
        online.Visibility = remote ? Visibility.Visible : Visibility.Collapsed;
        if (personalMode) {
            identifierLabel.Text=internet?"本机身份  ·  已加密保护":"固定电脑 ID  ·  自建中继使用";
            identifierHelp.Text=internet?"仅允许已绑定的手机直连。":"局域网只填地址，自建中继另填此 ID。";
        }
        if (internet) {
            InternetGuide();
            addressLabel.Text="家庭网卡  ·  仅监听所选网络";
            detail.Text="不经过服务器或中继。可用手机流量或另一部手机的热点试连。";
            return;
        }
        addressLabel.Text = remote ? "中继地址  ·  域名:端口" : "电脑地址  ·  局域网或虚拟组网网卡";
        detail.Text = personalMode
            ? (remote ? "两端填写同一中继地址，手机使用左侧固定 ID。" : "手机只需填写此地址，两端设置相同的个人密码。")
            : (remote ? "两端填写相同中继地址，再将房间号填入手机。" : "先在电脑允许连接，再在手机上点「连接电脑」。");
    }

    void ShowNetworkHelp(object sender, RoutedEventArgs e)
    {
        var route=addresses.SelectedItem is Adapter a ? DirectRoute.Detect(a) : null;
        MessageBox.Show(this,
            "1. 首次在家用相同的自定义密码，选择「个人密码连接 → 局域网」。核对并授权，手机会加密保存地址。\n\n" +
            "2. 手机断开，电脑关闭局域网通道。两端选择「互联网」，电脑开启直连。默认按手机系统网络连接。使用 VPN 时，可在手机选择「用移动数据直连」，须系统和 VPN 允许。\n\n" +
            (route?.Instructions() ?? "未找到网卡，请连接家庭网络并重新打开程序。"),
            "家庭直连检测  ·  " + (route?.Summary ?? "网络不可用"));
    }

    async void Toggle(object sender, RoutedEventArgs e)
    {
        if (active != null) { Stop(); return; }
        if(internet && host?.HasInternet!=true){ChangeMode(direct,null!);detail.Text="请先改好两端密码，用此地址完成一次局域网连接。";return;}
        var local=addresses.SelectedItem as Adapter;
        if(local==null) { detail.Text = "没有可用网卡，请检查网络后重试。"; return; }
        if (!personalMode && !Regex.IsMatch(phone.Text, "^[0-9]{8}$")) { detail.Text = "请填入 8 位手机配对码。"; return; }
        string endpoint = remote ? server.Text.Trim() : "";
        string wake = remote ? wakeKey.Password.Trim() : "";
        string access = remote ? accessKey.Password.Trim() : "";
        if (remote && endpoint.Length == 0) { detail.Text = "请填写已部署的中继地址。"; return; }
        if (remote && !Regex.IsMatch(access, "^[a-fA-F0-9]{64}$")) { detail.Text = "请填写服务器配置的 64 位中继访问密钥。"; return; }
        if (wake.Length != 0 && wake.Equals(access, StringComparison.OrdinalIgnoreCase)) { detail.Text = "唤醒密钥与中继密钥必须分开生成。"; return; }
        if (wake != "" && !Regex.IsMatch(wake, "^[a-fA-F0-9]{64}$")) { detail.Text = "唤醒桥密钥应为 64 位十六进制字符。"; return; }
        ReturnPath? assist=null;
        if(internet&&!string.IsNullOrWhiteSpace(assistCode.Text)){
            byte[] key=host!.CopyInternetKey();
            try {assist=ReturnPath.Parse(assistCode.Text.Trim(),key,DirectRoute.Detect(local),DateTimeOffset.UtcNow.ToUnixTimeSeconds());}
            catch(InvalidOperationException ex){detail.Text=ex.Message;return;}
            finally{CryptographicOperations.ZeroMemory(key);}
        }
        var opts = new Options(local, pc, phone.Text, endpoint, id, wake, access){Internet=internet,Assist=assist};
        using var current = new CancellationTokenSource();
        active = current;
        form.IsEnabled = refresh.IsEnabled = personal.IsEnabled = false;
        toggle.Background = Ink("#C1374B");
        toggle.Content = personalMode ? "关闭密码通道" : "取消连接";
        state.Text = personalMode ? "正在开启" : "等待配对";
        dot.Fill = Ink("#E99428");
        detail.Text = "正在准备连接…";
        try
        {
            void Report(string text) => Dispatcher.BeginInvoke(() =>
            {
                if (current != active || current.IsCancellationRequested) return;
                if (text.StartsWith("共享暂停"))
                {
                    state.Text = "共享暂停";
                    dot.Fill = Ink("#E99428");
                    Desktop.SetWindowDisplayAffinity(handle, 1);
                }
                detail.Text = text;
                if (text.StartsWith("密码通道"))
                {
                    Desktop.SetWindowDisplayAffinity(handle,1);
                    state.Text = text.Contains("直连已就绪") ? "等待直连" : text.Contains("在线") ? "等待手机" : "密码通道";
                    dot.Fill = Ink("#E99428");
                    toggle.Content = "关闭密码通道";
                    Renew(this,null!);
                }
                if (text.StartsWith("等待重连"))
                {
                    if (!countdown.IsEnabled)
                    {
                        Desktop.SetWindowDisplayAffinity(handle, 1);
                        expires = Environment.TickCount64 + (long)Session.ResumeWindow.TotalMilliseconds;
                        ShowRemaining();
                        countdown.Start();
                    }
                    dot.Fill = Ink("#E99428");
                    toggle.Content = "取消重连";
                }
                if (text.StartsWith("已授权") || text.StartsWith("正在共享"))
                {
                    if (sharing?.CanStream() != true) return;
                    countdown.Stop();
                    detail.Text += awake ? " · 已阻止自动睡眠" : " · 系统未接受防睡眠请求";
                    state.Text = "共享中";
                    dot.Fill = Ink("#16AC86");
                    phone.Clear();
                    code.Text = "•••• ••••";
                    Desktop.SetWindowDisplayAffinity(handle, internet ? 1u : 0u);
                    toggle.Content = personalMode ? "停止共享并关闭通道" : "停止共享";
                }
            });
            await Task.Run(() => personalMode
                ? PersonalSession.Run(opts, host!, PersonalPassword.Local, Report,
                    (value, token) => Dispatcher.InvokeAsync(() => ConfirmPhone(value,token)).Task.Unwrap(), current.Token, ShareDesktop)
                : Session.Start(opts, Report, current.Token, ShareDesktop));
            detail.Text = "手机已断开，配对码已更新。";
        }
        catch (Exception ex)
        {
            detail.Text = current.IsCancellationRequested ? (personalMode ? "密码通道已关闭。" : "已停止，配对码已更新。") : ex switch {
                OperationCanceledException => "连接超时，请用新码重试。",
                CryptographicException => personalMode ? "本机身份或密码验证失败，请检查设置。" : "配对或验证失败，请重新交换两端的配对码。",
                EndOfStreamException => "手机已断开或配对未通过，请使用新码。",
                SocketException => "网络连接已断开，请检查地址、端口与防火墙。",
                System.Security.Authentication.AuthenticationException => "中继证书验证失败。",
                _ => ex.Message
            };
        }
        finally
        {
            active = null;
            countdown.Stop();
            form.IsEnabled = refresh.IsEnabled = toggle.IsEnabled = personal.IsEnabled = true;
            toggle.Content = internet ? "开启互联网直连" : personalMode ? "开启密码通道" : "允许连接";
            toggle.Background = Ink("#2357D9");
            state.Text = "未连接";
            dot.Fill = Ink("#899BB4");
            Renew(this, null!);
        }
    }
}
