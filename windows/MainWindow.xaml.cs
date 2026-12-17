using System.IO;
using System.Net.Sockets;
using System.Security.Cryptography;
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
    bool internet;
    PersonalHost? host;
    TaskCompletionSource<bool>? approval;
    IntPtr handle;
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
        InitializeComponent();
        machine.Text=Environment.MachineName;
        try {host=new PersonalHost(identityPath);}
        catch {detail.Text="无法读取本机授权记录。已停止连接，请检查账户与文件权限。";toggle.IsEnabled=false;}
        internet=host?.HasInternet==true;
        RefreshStatus();
        SourceInitialized += (_, _) =>
        {
            handle = new WindowInteropHelper(this).Handle;
            Desktop.SetWindowDisplayAffinity(handle, 1);
            if (!Desktop.RegisterHotKey(handle, 1, 3, 0x79)) hotkey.Text = "请用窗口按钮停止共享";
            HwndSource.FromHwnd(handle)?.AddHook(Hook);
            SystemEvents.SessionSwitch += SessionChanged;
            SystemEvents.PowerModeChanged += PowerChanged;
        };
        Closing += (_, _) => { Stop(); };
        Closed += (_, _) =>
        {
            SystemEvents.SessionSwitch -= SessionChanged;
            SystemEvents.PowerModeChanged -= PowerChanged;
            Desktop.UnregisterHotKey(handle, 1);
            if (active == null) host?.Dispose();
        };
    }

    void RefreshStatus()
    {
        bool known=host?.HasInternet==true;
        trustTitle.Text=host?.HasPhone==true?"已授权一部手机":"等待首次授权";
        forget.Visibility=host?.HasPhone==true ? Visibility.Visible : Visibility.Collapsed;
        try {phoneStatus.Text=PersonalPassword.Local.IsFactory()?"请设置个人密码":"个人密码已设置";}
        catch {phoneStatus.Text="请重新设置密码";}
        direct.Background=internetTab.Foreground=Ink(internet?"#EFF4FC":"#2357D9");
        direct.Foreground=internetTab.Background=Ink(internet?"#2357D9":"#EFF4FC");
        modeHelp.Text=!known?"首次连接时，两端设置相同的个人密码，接入同一局域网。在手机点「连接电脑」后，核对提示并授权。"
            :internet?"优先局域网。跨网时通过公共服务交换加密地址，服务可见出口 IP 和访问时间。画面和操作始终直连。"
            :"仅允许同一局域网连接。手机会自动查找这台电脑，不访问公共发现服务。";
    }
    void ChangeMode(object sender,RoutedEventArgs e)
    {
        if(active!=null)return;
        internet=sender==internetTab && host?.HasInternet==true;
        if(sender==internetTab && !internet)detail.Text="先在局域网授权手机，再开启互联网连接。";
        else detail.Text="开启后，在手机端点「连接电脑」。";
        RefreshStatus();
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
    }
    void OpenPassword(object sender, RoutedEventArgs e)
    {
        if (active != null) return;
        form.Visibility = toggle.Visibility = Visibility.Collapsed;
        personal.IsEnabled = false;
        passwordPanel.Visibility = Visibility.Visible;
        try
        {
            passwordNote.Text = (PersonalPassword.Local.IsFactory() ? "出厂密码无法连接，请更换。" : "已自定义密码。")
                + "请在手机上设置相同的密码。建议使用独立的长密码。";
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
        personal.IsEnabled = true;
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
        RefreshStatus();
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
    void Forget(object sender, RoutedEventArgs e)
    {
        if (active != null || host == null || !host.HasPhone) return;
        if (MessageBox.Show(this, "解除后，手机下次连接必须在这台电脑重新确认。", "解除手机授权",
            MessageBoxButton.OKCancel, MessageBoxImage.Warning) != MessageBoxResult.OK) return;
        try { host.Revoke(); internet=false; RefreshStatus(); detail.Text = "已解除手机授权。"; }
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
    async void Toggle(object sender, RoutedEventArgs e)
    {
        if(active!=null){Stop();return;}
        if(host==null)return;
        try {if(PersonalPassword.Local.IsFactory()){OpenPassword(sender,e);return;}}
        catch {OpenPassword(sender,e);return;}
        var local=Adapter.List().FirstOrDefault();
        if(local==null){detail.Text="没有可用网卡，请检查网络后重试。";return;}
        var opts=new Options(local,"","","","","",""){Internet=internet,Auto=true};
        using var current=new CancellationTokenSource();
        active=current;
        form.IsEnabled=personal.IsEnabled=false;
        toggle.Background=Ink("#C1374B");
        toggle.Content="停止连接";
        state.Text="正在开启";
        detail.Text="正在准备连接…";
        dot.Fill=Ink("#E99428");
        try {
            void Report(string text)=>Dispatcher.BeginInvoke(()=>{
                if(active!=current || current.IsCancellationRequested)return;
                if(text.StartsWith("正在共享") || text.StartsWith("已授权")){
                    if(sharing?.CanStream()!=true)return;
                    RefreshStatus();
                    state.Text="共享中";
                    detail.Text=text+(awake?" · 已阻止自动睡眠":" · 系统未接受防睡眠请求");
                    dot.Fill=Ink("#16AC86");
                    return;
                }
                dot.Fill=Ink("#E99428");
                if(text.StartsWith("共享暂停"))state.Text="共享暂停";
                else if(approval==null)state.Text=text.Contains("正在核验")?"验证中":"等待手机";
                if(text.StartsWith("密码通道") && text.Contains("就绪"))text="正在连接自动发现服务…";
                detail.Text=text.Replace("密码通道 · ","");
            });
            await Task.Run(()=>PersonalSession.Run(opts,host,PersonalPassword.Local,Report,
                (value,token)=>Dispatcher.InvokeAsync(()=>ConfirmPhone(value,token)).Task.Unwrap(),current.Token,ShareDesktop));
        } catch(Exception ex) {
            detail.Text=current.IsCancellationRequested?"已关闭连接。":ex switch {
                InvalidOperationException=>ex.Message,
                CryptographicException=>"身份验证失败，请检查本机授权和密码。",
                _=>"连接已停止，请检查网络或重新开启连接。"
            };
        } finally {
            active=null;
            form.IsEnabled=toggle.IsEnabled=personal.IsEnabled=true;
            toggle.Content="开启连接";
            toggle.Background=Ink("#2357D9");
            state.Text="未连接";
            dot.Fill=Ink("#899BB4");
            RefreshStatus();
        }
    }
}
