package io.github.devicebridge.android;

import android.content.ClipboardManager;
import android.content.res.Configuration;
import android.app.*;import android.content.*;import android.content.pm.*;import android.database.Cursor;import android.graphics.*;import android.hardware.usb.*;import android.net.*;import android.os.*;import android.provider.*;import android.text.*;import android.view.*;import android.widget.*;
import io.github.devicebridge.core.*;import org.json.*;import java.io.*;import java.nio.charset.StandardCharsets;import java.security.*;import java.util.*;import java.util.concurrent.*;import java.util.function.Consumer;

public final class MainActivity extends ThemedActivity implements Ui.DialogOwner {
    private final List<Dialog> ownedDialogs=new ArrayList<>();
    @Override public void ownDialog(Dialog dialog){
        if(ownedDialogs.contains(dialog))return;
        ownedDialogs.add(dialog);
        dialog.setOnDismissListener(d->{
            ownedDialogs.remove(dialog);
            if(hasPendingAppearanceChange())BridgeRuntime.UI.post(this::refreshAppearance);
            if(!BridgeRuntime.get().transfers.isEmpty())BridgeRuntime.UI.post(transferListener);
        });
    }
    private final Consumer<AdbSession> sessionLossListener=this::onSessionLost;
    private AdbSession pendingReconnect;
    private Reconnect reconnectPage, usbRetry;
    private boolean restoringDirectory;
    // Only the live session owns its USB identity. A bus path may be reused after detach.
    private static final Map<AdbSession,String> usbIds = new WeakHashMap<>();
    private static final class Reconnect {
        final AdbSession lost;
        final int page;
        final String directory;
        Reconnect(AdbSession lost, int page, String path) {
            this.lost = lost;
            this.page = page;
            directory = page == 3 ? path : null;
        }
        boolean matches(AdbSession next) {
            if (page < 0 || next.state() != AdbSession.State.CONNECTED
                    || lost.isHostServer() != next.isHostServer() || !lost.banner().equals(next.banner())) return false;
            if (lost.target().startsWith("USB ")) {
                String id = usbIds.get(lost);
                return id != null && id.equals(usbIds.get(next));
            }
            return lost.target().equals(next.target())
                    && (!lost.requiresEncryptedReconnect() || next.isEncrypted());
        }
    }
    private AppDialog reconnectDialog;
    private boolean resumed;
    private boolean renderedDark;

    private static final String[] TABS={"设备信息","实用工具","远程控制","文件管理","应用管理","进程管理","运行命令"};
    private static final int PICK_UPLOAD=10,PICK_DOWNLOAD=11,PICK_INSTALL=12;
    private LinearLayout root,content,bar;private TextView title,status;private SharedPreferences prefs;private int page=-1,generation;private String path="/sdcard";
    private final Map<OperationScope,AppDialog> progressDialogs=new IdentityHashMap<>();
    private final List<Future<?>> tasks=new ArrayList<>();private final List<OperationScope> scopes=new ArrayList<>();private final Set<String> selected=new LinkedHashSet<>();private List<SyncClient.Entry> fileEntries=new ArrayList<>();private AdbSession fileDataSession,appDataSession,viewSession;private int fileDataGeneration=-1,appDataGeneration=-1;private List<String> clipboard=new ArrayList<>();private boolean cut;private AdbSession clipboardSession;private SessionBinding<AdbSession> clipboardBinding;
    private final List<String> commandHistory=new ArrayList<>();private int historyIndex;private TextView terminal;private InputField command;private Future<?> terminalTask;private volatile InteractiveShell interactiveShell;private volatile AdbSession terminalTarget;private final ExecutorService terminalExecutor=Executors.newSingleThreadExecutor();private final Object terminalLock=new Object();private int terminalEpoch;private boolean hidden;private int sortMode;private BaseAdapter fileAdapter;private TextView fileCount;
    private TerminalRenderer terminalRenderer;private volatile TerminalRenderer.Output terminalOutput;private volatile Object terminalRenderToken;private boolean terminalExitRequested;
    private final RetainedModuleState<AdbSession> moduleState=new RetainedModuleState<>();
    private final ModulePage[] modulePages=new ModulePage[TABS.length];
    private RetainedModulePager modulePager;private HorizontalScrollView moduleTabs;private LinearLayout moduleTabIcons;
    private ModulePage buildingPage;private RotationState pendingRotation;private TerminalTranscript.Text restoredTerminalText;private String restoredCommand="";
    private final ModuleScrollState[] restoredScroll=new ModuleScrollState[TABS.length];
    private static final class ModulePage {
        final LinearLayout view;final Object token;boolean ready,loading;Runnable initialRead;ModuleScrollState scroll;private Object initialAttempt;
        ModulePage(LinearLayout view,Object token){this.view=view;this.token=token;}
        Object beginInitialRead(){initialAttempt=new Object();ready=false;loading=true;return initialAttempt;}
        boolean ownsInitialRead(Object attempt){return attempt!=null&&initialAttempt==attempt;}
        void finishInitialRead(Object attempt,boolean success){if(!ownsInitialRead(attempt))return;initialAttempt=null;ready=success;loading=false;}
    }
    /** Only scalars, immutable text and the Application-owned session cross a configuration change. */
    private static final class RotationState {
        final AdbSession session;final Bundle values;final ModuleScrollState[] scroll;final TerminalTranscript.Text transcript;
        RotationState(AdbSession session,Bundle values,ModuleScrollState[] scroll,TerminalTranscript.Text transcript){this.session=session;this.values=values;this.scroll=scroll;this.transcript=transcript;}
    }
    private List<SyncClient.Entry> pendingDownloads;private AdbSession pendingTarget;private String pendingRemoteDirectory;private String pendingPickerId;private int pendingPickerGeneration=-1;private String pendingUsbName;private int pendingUsbGeneration=-1;private int pendingInstallGeneration=-1;
    private final BroadcastReceiver usbReceiver=new BroadcastReceiver(){public void onReceive(Context c,Intent i){
        UsbDevice device=i.getParcelableExtra(UsbManager.EXTRA_DEVICE);if(device==null)return;
        if("io.github.devicebridge.USB_PERMISSION".equals(i.getAction())){
            if(!device.getDeviceName().equals(pendingUsbName))return;
            boolean current=pendingUsbGeneration==generation;
            pendingUsbName=null;pendingUsbGeneration=-1;
            Reconnect retry=usbRetry;usbRetry=null;
            if(current){
                if(i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED,false))connectUsb(device,retry);
                else Ui.message(MainActivity.this,"USB授权被拒绝","未连接设备。可重新选择设备并授权。");
            }
            BridgeRuntime.UI.post(MainActivity.this::refreshAppearance);
        }
        else if(UsbManager.ACTION_USB_DEVICE_DETACHED.equals(i.getAction())){
            if(device.getDeviceName().equals(pendingUsbName)){
                pendingUsbName=null;pendingUsbGeneration=-1;usbRetry=null;
                BridgeRuntime.UI.post(MainActivity.this::refreshAppearance);
            }
            String target="USB "+device.getDeviceName();
            AdbSession session=BridgeRuntime.session();
            if(session!=null&&target.equals(session.target())&&(session==viewSession||session==pendingReconnect)){
                // Keep the selected session until the user resolves its disconnect dialog.
                BridgeRuntime.CLOSERS.execute(session::close);
            }else BridgeRuntime.get().disconnect(target);
        }
    }};
    @Override public void onCreate(Bundle saved){super.onCreate(saved);renderedDark=Ui.dark(this);prefs=getSharedPreferences("settings",MODE_PRIVATE);hidden=prefs.getBoolean("show_hidden",false);
        IntentFilter f=new IntentFilter("io.github.devicebridge.USB_PERMISSION");f.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);if(Build.VERSION.SDK_INT>=33)registerReceiver(usbReceiver,f,Context.RECEIVER_NOT_EXPORTED);else registerReceiver(usbReceiver,f);
        Object retained=getLastNonConfigurationInstance();if(retained instanceof RotationState&&((RotationState)retained).session==BridgeRuntime.session()){
            pendingRotation=(RotationState)retained;page=pendingRotation.values.getInt("page",0);
        }else if(saved!=null)page=saved.getInt("page",-1);
        AdbSession session=BridgeRuntime.session();
        if(retained instanceof Reconnect && ((Reconnect)retained).lost==session){reconnectPage=(Reconnect)retained;pendingReconnect=session;}
        boolean restoreConnections=page<0&&saved!=null&&saved.containsKey("page");
        if(!restoreConnections&&session!=null&&session.state()==AdbSession.State.CONNECTED)showDevice(Math.max(0,page));
        else{
            if(connectionLost(session)&&(page>=0||(saved!=null&&saved.getBoolean("reconnect_pending")))){
                pendingReconnect=session;
                if(reconnectPage==null && page>=0)reconnectPage=new Reconnect(session,page,saved!=null?saved.getString("path","/sdcard"):path);
            }
            showConnections();
        }
        if(!prefs.getBoolean("policy_v1",false))new AppDialog.Builder(this).setTitle("欢迎使用金甲虫ADB助手").setMessage("金甲虫ADB助手是独立开发的设备管理工具。仅管理你拥有或获准管理的设备。ADB可读取和修改设备数据；删除、清除数据、刷写等可能造成不可恢复损失。连接密钥只保存在本机私有目录，配对码不保存，不接入原应用的账号、授权或付费服务。\n\n当前为开发验证版，功能与兼容性仍在逐项测试。").setCancelable(false).setNegativeButton("拒绝并退出",(d,w)->finish()).setPositiveButton("同意并继续",(d,w)->prefs.edit().putBoolean("policy_v1",true).apply()).show();
    }
    @Override protected void onSaveInstanceState(Bundle b){super.onSaveInstanceState(b);b.putString("path",path);b.putInt("page",page);b.putBoolean("reconnect_pending",pendingReconnect!=null);}

    @Override public void onConfigurationChanged(Configuration configuration){
        super.onConfigurationChanged(configuration);
        refreshAppearance();
    }

    @Override public void onWindowFocusChanged(boolean hasFocus){
        super.onWindowFocusChanged(hasFocus);
        if(hasFocus)refreshAppearance();
    }

    @Override boolean hasPendingAppearanceChange(){
        return super.hasPendingAppearanceChange()||renderedDark!=Ui.dark(this);
    }

    @Override boolean canRecreateForAppearance(){
        if(!resumed||!hasWindowFocus()||!scopes.isEmpty()||!ownedDialogs.isEmpty())return false;
        if(pendingUsbName!=null&&pendingUsbGeneration==generation)return false;
        InteractiveShell shell=interactiveShell;
        return page!=6||((terminalTask==null||terminalTask.isDone())&&(shell==null||shell.isClosed()));
    }
    private void layout(){
        generation++;
        root=new CollapsingRoot(this);
        root.setBackgroundColor(Ui.page(this));
        Ui.inset(this,root);
        setContentView(root);
        bar=Ui.row(this);
        bar.setMinimumHeight(dp(56));
        bar.setPadding(dp(4),0,dp(4),0);
        root.addView(bar);
    }
    private void navigation(){
        if(page<0){menu();return;}
        final Dialog drawer=new Dialog(this,R.style.AppModal);
        LinearLayout panel=Ui.col(this);
        panel.setBackgroundColor(Ui.surface(this));
        AdbSession session=BridgeRuntime.session();
        TextView header=Ui.heading(this,session==null?"设备":session.target(),18);
        header.setMaxLines(2);
        header.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        header.setPadding(dp(20),dp(22),dp(20),dp(18));
        panel.addView(header);
        panel.addView(Ui.divider(this));
        String[] values=Arrays.copyOf(TABS,10);
        values[7]="设置";values[8]="离开设备";values[9]="断开设备";
        ListView list=MenuRows.list(this);
        list.setAdapter(MenuRows.navigation(values,page));
        list.setOnItemClickListener((a,v,w,id)->{
            drawer.dismiss();
            if(w<7)selectModule(w);
            else if(w==7)startActivity(new Intent(this,SettingsActivity.class));
            else if(w==8)showConnections();
            else{if(session!=null)BridgeRuntime.get().disconnect(session);showConnections();}
        });
        Ui.fill(panel,list);
        drawer.setContentView(panel);
        Window window=drawer.getWindow();
        if(window!=null){
            window.setGravity(Gravity.START|Gravity.TOP);
            window.setDimAmount(.42f);
            window.setLayout(Math.min(dp(304),getResources().getDisplayMetrics().widthPixels-dp(24)),-1);
        }
        drawer.show();
        ownDialog(drawer);
    }
    private ExternalAdbController externalAdbController(){return externalAdbController(null);}
    private ExternalAdbController externalAdbController(Reconnect retry){
        final int homeGeneration=generation;
        return new ExternalAdbController(this,new ExternalAdbController.Host(){
            public boolean current(){return page<0&&generation==homeGeneration&&!isFinishing()&&!isDestroyed();}
            public <T> void run(String heading,ExternalAdbController.Job<T> job,Consumer<T> done){if(current())workScoped(heading,job::run,done);}
            public void open(AdbSession session){if(!current()){BridgeRuntime.CLOSERS.execute(session::close);return;}BridgeRuntime.get().add(session);connected(session,retry);}
            public void refreshHome(){if(current())showConnections();}
            public void chooseUsb(){if(current())MainActivity.this.chooseUsb();}
        });
    }
    private void menu(){if(page<0){final ExternalAdbController controller=externalAdbController();final int homeGeneration=generation;AppDialog dialog=new AppDialog.Builder(this).setTitle("连接选项").setItems(new String[]{"刷新设备列表","重启ADB服务","设置"},(d,w)->{if(page>=0||generation!=homeGeneration||isDestroyed())return;if(w==0)controller.refresh();else if(w==1)controller.manage();else startActivity(new Intent(this,SettingsActivity.class));}).show();ownDialog(dialog);}
        else if(page==2)new AppDialog.Builder(this).setItems(new String[]{"高级设置","控制帮助","开源组件"},(d,w)->{if(w==0)RemoteSettingsView.showAdvanced(this);else if(w==1)RemoteSettingsView.showHelp(this);else RemoteSettingsView.showProvenance(this);}).show();else if(page==3)fileMenu();else if(page==4)appMenu();else if(page==6)terminalMenu();else new AppDialog.Builder(this).setItems(new String[]{"刷新","设置","离开设备"},(d,w)->{if(w==0)showDevice(page);else if(w==1)startActivity(new Intent(this,SettingsActivity.class));else showConnections();}).show();}
    private void showConnections(){disposeModules();closeTerminal();fileEntries.clear();packages.clear();selected.clear();fileDataSession=null;appDataSession=null;viewSession=null;page=-1;generation++;
        root=Ui.col(this);
        root.setBackgroundColor(Ui.page(this));
        root.setFocusableInTouchMode(true);
        Ui.inset(this,root);
        setContentView(root);
        bar=Ui.row(this);
        bar.setPadding(dp(16),dp(6),dp(6),dp(6));
        ImageView icon=new ImageView(this);
        icon.setImageResource(R.drawable.ic_beetle);
        bar.addView(icon,new LinearLayout.LayoutParams(dp(38),dp(38)));
        boolean narrow=getResources().getConfiguration().screenWidthDp<312
                ||getResources().getConfiguration().fontScale>1.25f;
        TextView brand=Ui.toolbarTitle(this,"金甲虫 ADB 助手","金甲虫",18);
        brand.setPadding(dp(10),0,0,0);
        Ui.expanded(bar,brand);
        bar.addView(new IconView(this,IconView.Kind.HELP,Ui.muted(this),"连接帮助",this::connectionHelp),
                new LinearLayout.LayoutParams(dp(48),dp(48)));
        bar.addView(new IconView(this,IconView.Kind.MORE,Ui.ink(this),"更多选项",this::menu),
                new LinearLayout.LayoutParams(dp(48),dp(48)));
        root.addView(bar);
        ScrollView scroll=new ScrollView(this);
        scroll.setId(R.id.connection_scroll);
        content=Ui.col(this);
        content.setPadding(dp(16),dp(8),dp(16),dp(24));
        Ui.centerColumn(scroll,content);
        Ui.fill(root,scroll);
        content.addView(new ConnectionForm(this,historyValues(),this::connectTcp,this::history,this::scanNetwork));
        LinearLayout shortcuts=narrow?Ui.col(this):Ui.row(this);
        Ui.block(content,shortcuts,12);
        shortcut(shortcuts,IconView.Kind.LINK,"无线配对",R.color.ui_accent,this::pairing);
        shortcut(shortcuts,IconView.Kind.USB,"USB 连接",R.color.ui_teal,this::chooseUsb);
        shortcut(shortcuts,IconView.Kind.BOLT,"Fastboot",R.color.ui_warning,()->startActivity(new Intent(this,FastbootActivity.class)));

        List<AdbSession> sessions=BridgeRuntime.get().sessions();
        status=Ui.heading(this,"设备列表",17);
        status.setPadding(dp(4),0,0,0);
        Ui.block(content,status,24);
        if(sessions.isEmpty()){
            LinearLayout empty=Ui.card(this,16);
            empty.setGravity(Gravity.CENTER);
            empty.addView(new IconView(this,IconView.Kind.DEVICE,Ui.muted(this),null,null),
                    new LinearLayout.LayoutParams(dp(36),dp(36)));
            TextView hint=Ui.label(this,"暂无已连接设备",15,Ui.ink(this));
            hint.setGravity(Gravity.CENTER);
            Ui.block(empty,hint,4);
            TextView detail=Ui.label(this,"使用无线调试或 USB 连接后，设备会显示在这里。",13,Ui.muted(this));
            detail.setGravity(Gravity.CENTER);
            Ui.block(empty,detail,4);
            Ui.block(content,empty,10);
        }
        for(AdbSession session:sessions)sessionCard(session);
        if(resumed&&hasPendingAppearanceChange())BridgeRuntime.UI.post(this::refreshAppearance);
    }

    private int dp(float size){return Ui.dp(this,size);}

    private void connectionHelp(){
        Ui.message(this,"连接帮助","无线调试\nAndroid 11 及以上可先点「无线配对」，填写配对地址和配对码。配对成功后，回到首页输入设备的连接地址与端口。配对端口与连接端口不同。\n\nUSB 连接\n在目标设备开启 USB 调试，通过 OTG 连接后点「USB 连接」，按提示授权。\n\n旧式 TCP 连接不加密，请只在可信网络中使用。");
    }

    private void shortcut(LinearLayout group,IconView.Kind icon,String name,int color,Runnable action){
        boolean stacked=group.getOrientation()==LinearLayout.VERTICAL;
        LinearLayout tile=stacked?Ui.row(this):Ui.col(this);
        tile.setGravity(stacked?Gravity.CENTER_VERTICAL:Gravity.CENTER);
        tile.setPadding(dp(6),dp(stacked?4:10),dp(6),dp(stacked?4:12));
        tile.setBackground(Ui.touch(this,Ui.surface(this),16));
        tile.addView(new IconView(this,icon,Ui.color(this,color),null,null),
                new LinearLayout.LayoutParams(dp(40),dp(40)));
        TextView label=Ui.label(this,name,14,Ui.ink(this));
        label.setGravity(stacked?Gravity.START:Gravity.CENTER);
        if(stacked){
            Ui.expanded(tile,label);
            tile.addView(new IconView(this,IconView.Kind.NEXT,Ui.muted(this),null,null),
                    new LinearLayout.LayoutParams(dp(32),dp(32)));
        }else tile.addView(label);
        tile.setFocusable(true);
        tile.setOnClickListener(v->action.run());
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(stacked?-1:0,-2,stacked?0:1);
        if(group.getChildCount()!=0){
            if(stacked)params.topMargin=dp(6);
            else params.setMarginStart(dp(10));
        }
        group.addView(tile,params);
    }

    private void sessionCard(AdbSession session){
        boolean connected=session.state()==AdbSession.State.CONNECTED;
        String connection=session.isHostServer()?"外部 ADB 服务 "+session.serverEndpoint()+"（设备链路加密未验证）":
                session.target().startsWith("USB ")?"USB":session.isEncrypted()?"TLS 加密":"明文 TCP";
        LinearLayout row=Ui.row(this);
        row.setBackground(Ui.touch(this,Ui.surface(this),16));
        row.setPadding(dp(10),dp(14),dp(10),dp(14));
        int color=Ui.color(this,connected?R.color.ui_success:R.color.ui_danger);
        row.addView(new IconView(this,IconView.Kind.DEVICE,color,null,null),new LinearLayout.LayoutParams(dp(40),dp(40)));
        LinearLayout info=Ui.col(this);
        info.addView(Ui.heading(this,session.target(),16));
        Ui.block(info,Ui.label(this,stateText(session.state())+(connected?" · "+connection:""),13,color),4);
        Ui.expanded(row,info);
        row.addView(new IconView(this,IconView.Kind.NEXT,Ui.muted(this),null,null),new LinearLayout.LayoutParams(dp(28),dp(32)));
        row.setFocusable(true);
        row.setOnClickListener(v->{
            if((session.state()==AdbSession.State.CONNECTED||connectionLost(session))&&BridgeRuntime.get().select(session))
                showDevice(prefs.getInt("default_page",0));
            else Ui.message(this,"设备未连接","请重新连接设备。");
        });
        row.setOnLongClickListener(v->{
            Ui.confirm(this,"断开设备",session.target(),()->{
                if(!BridgeRuntime.get().disconnect(session))Ui.message(this,"会话已改变","此前选择已失效，没有断开新的同名会话。");
                showConnections();
            });
            return true;
        });
        Ui.block(content,row,10);
    }
    private static String stateText(AdbSession.State s){switch(s){case CONNECTED:return "已连接 · 点击进入";case AUTHENTICATING:return "等待目标设备授权";case CONNECTING:return "连接中";case FAILED:return "连接失败";default:return "已断开";}}
    private static String[] endpoint(String value){String v=value.trim().replace('：',':');if(v.isEmpty()||v.indexOf(' ')>=0||v.indexOf('/')>=0)throw new IllegalArgumentException("请输入有效地址");String host,port="5555";if(v.startsWith("[")){int at=v.indexOf(']');if(at<0)throw new IllegalArgumentException("IPv6地址需用[]括起");host=v.substring(1,at);if(at+1<v.length()){if(v.charAt(at+1)!=':')throw new IllegalArgumentException("地址无效");port=v.substring(at+2);}}else{int a=v.indexOf(':'),b=v.lastIndexOf(':');if(a>=0&&a==b){host=v.substring(0,a);port=v.substring(a+1);}else host=v;}int p;try{p=Integer.parseInt(port);}catch(NumberFormatException invalid){throw new IllegalArgumentException("请输入 1 到 65535 之间的端口号");}if(host.isEmpty()||p<1||p>65535)throw new IllegalArgumentException("地址或端口无效");return new String[]{host,port};}
    private void connectTcp(String address){connectTcp(address,false,null);}
    private void connectTcp(String address,boolean requireTls,Reconnect retry){
        if(page>=0||!scopes.isEmpty())return;
        final String[] ep;
        try{ep=endpoint(address);}catch(IllegalArgumentException invalid){
            InputField field=findViewById(R.id.connection_address);
            if(retry==null&&field!=null&&address.equals(field.getText().toString().trim()))field.invalid(invalid.getMessage());
            else Ui.message(this,"地址无效",invalid.getMessage());
            return;
        }
        String host=ep[0],label=host+":"+ep[1];
        int port=Integer.parseInt(ep[1]);
        boolean encryptedOnly=requireTls||prefs.getStringSet("tls_required_hosts",Collections.emptySet()).contains(host);
        for(AdbSession session:BridgeRuntime.get().sessions()){
            if(session.target().equals(label)&&session.state()==AdbSession.State.CONNECTED
                    &&(!encryptedOnly||session.isEncrypted())&&BridgeRuntime.get().select(session)){
                connected(session,retry);
                return;
            }
        }
        connectSession(label, retry, address, scope -> {
            Transport transport=scope.own(createTcpTransport(host,port));
            AdbSession session=scope.own(new AdbSession(transport,BridgeRuntime.get().identity(),null));
            if(encryptedOnly)session.requireEncryption();
            handshake(session,scope);
            scope.release(transport);
            return session;
        });
    }
    private void handshake(AdbSession session,OperationScope scope)throws IOException{
        session.setListener((state,detail)->BridgeRuntime.UI.post(()->{
            AppDialog dialog=progressDialogs.get(scope);
            if(dialog==null||scope.isCancelled()||isDestroyed()||page>=0)return;
            String message=(state==AdbSession.State.CONNECTED?"已连接":stateText(state))+" · "+session.target();
            dialog.setMessage(message);
        }));
        try{session.connect();scope.checkActive();}
        finally{session.setListener(null);}
    }
    private void connectSession(String label,Reconnect retry,String address,ScopedJob<AdbSession> job){
        workScoped("正在连接 "+label,scope->{
            try{
                scope.checkActive();
                AdbSession session=job.call(scope);
                scope.checkActive();
                scope.release(session);
                return session;
            }catch(Exception e){
                throw new IOException(connectionFailure(e,address==null),e);
            }
        },session->{
            BridgeRuntime.get().add(session);
            if(address!=null)saveHistory(address);
            connected(session,retry);
        });
    }
    private static String connectionFailure(Exception failure,boolean usb){
        String detail=String.valueOf(failure.getMessage());
        String lower=detail.toLowerCase(Locale.ROOT);
        String hint;
        if(lower.contains("authentication")||lower.contains("unauthorized"))
            hint="设备未授权，请解锁目标设备并允许 USB 调试。";
        else if(lower.contains("tls")||lower.contains("ssl"))
            hint="加密连接失败，请检查无线调试配对状态和连接端口。";
        else if(lower.contains("timed out")||lower.contains("timeout")||failure instanceof java.net.SocketTimeoutException)
            hint=usb?"USB 连接超时，请检查数据线和授权提示。":"连接超时，请检查网络、连接端口及目标设备上的授权提示。";
        else if(usb)hint="USB 设备不可用，请重新插入数据线，检查 OTG 和调试授权。";
        else if(failure instanceof java.net.ConnectException||lower.contains("refused"))
            hint="目标拒绝连接，请确认已开启调试并使用连接端口而非配对端口。";
        else hint="设备离线或地址不可用，请核对地址和网络。";
        return hint+"\n\n"+detail;
    }
    private void connected(AdbSession session,Reconnect retry){
        if(BridgeRuntime.session()!=session)return;
        boolean restore=retry!=null&&retry.matches(session);
        if(session.state()==AdbSession.State.CONNECTED)
            Ui.notice(this, restore?"已重新连接":retry==null?"已连接":"未能确认原设备，已打开默认页面");
        showDevice(restore?retry.page:prefs.getInt("default_page",0),restore?retry.directory:null);
    }
    private static boolean connectionLost(AdbSession session){
        if(session==null)return false;
        AdbSession.State state=session.state();
        return state==AdbSession.State.FAILED||state==AdbSession.State.CLOSED;
    }
    private void onSessionLost(AdbSession session){
        if(viewSession==session)offerReconnect(session);
    }
    private void offerReconnect(AdbSession session){
        if(!connectionLost(session)||BridgeRuntime.session()!=session||isFinishing()||isDestroyed())return;
        if(page>=0&&viewSession==session)reconnectPage=new Reconnect(session,page,path);
        pendingReconnect=session;
        if(transferResult!=null){transferResult.dismiss();transferResult=null;}
        if(!resumed||reconnectDialog!=null)return;
        if(page>=0||root==null){
            showConnections();
            for(Dialog dialog:new ArrayList<>(ownedDialogs))if(dialog.isShowing())dialog.cancel();
        }
        String message="目标："+session.target()+"\n\n是否重新连接？";
        if(session.isHostServer())message+="\n请重新选择外部 ADB 设备。";
        else if(session.target().startsWith("USB "))message+="\n如已拔出 USB 设备，请重新插入后选择。";
        reconnectDialog=new AppDialog.Builder(this).setTitle("设备连接已断开").setMessage(message)
                .setNegativeButton("取消",(d,w)->resolveReconnect(session,false))
                .setPositiveButton("重新连接",(d,w)->resolveReconnect(session,true))
                .setOnCancelListener(d->resolveReconnect(session,false)).show();
        ownDialog(reconnectDialog);
    }
    private void resolveReconnect(AdbSession session,boolean reconnect){
        if(pendingReconnect!=session)return;
        Reconnect retry=reconnectPage!=null&&reconnectPage.lost==session?reconnectPage:null;
        reconnectPage=null;reconnectDialog=null;pendingReconnect=null;
        if(BridgeRuntime.session()!=session||!BridgeRuntime.get().disconnect(session))return;
        showConnections();
        if(!reconnect)return;
        String target=session.target();
        if(session.isHostServer())externalAdbController(retry).refresh();
        else if(target.startsWith("USB "))chooseUsb(retry);
        else{
            int separator=target.lastIndexOf(':');
            String host=target.substring(0,separator);
            String address=host.indexOf(':')>=0?"["+host+"]"+target.substring(separator):target;
            connectTcp(address,session.requiresEncryptedReconnect(),retry);
        }
    }
    private Transport createTcpTransport(String host,int port)throws Exception{return new TlsTcpTransport(host,port,20000);}
    private void chooseUsb(){chooseUsb(null);}
    private void chooseUsb(Reconnect retry){final int gen=generation;UsbManager m=(UsbManager)getSystemService(USB_SERVICE);List<UsbDevice> ds=new ArrayList<>();for(UsbDevice d:m.getDeviceList().values())if(UsbTransport.find(d,1)!=null)ds.add(d);if(ds.isEmpty()){Ui.message(this,"USB设备","没有发现ADB接口。请使用OTG线连接已开启USB调试的设备。");return;}String[] labels=new String[ds.size()];for(int i=0;i<ds.size();i++)labels[i]=ds.get(i).getDeviceName()+" · "+Compatibility.usbProductName(ds.get(i));ownDialog(new AppDialog.Builder(this).setTitle("选择USB设备").setItems(labels,(x,w)->{if(gen!=generation||page>=0)return;UsbDevice d=ds.get(w);if(m.hasPermission(d))connectUsb(d,retry);else{usbRetry=retry;Intent intent=new Intent("io.github.devicebridge.USB_PERMISSION").setPackage(getPackageName());pendingUsbName=d.getDeviceName();pendingUsbGeneration=generation;m.requestPermission(d,PendingIntent.getBroadcast(this,0,intent,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE));}}).show());}
    private void connectUsb(UsbDevice device,Reconnect retry){
        if(page>=0||!scopes.isEmpty())return;
        String label="USB "+device.getDeviceName();
        for(AdbSession existing:BridgeRuntime.get().sessions()){
            if(existing.target().equals(label)&&existing.state()==AdbSession.State.CONNECTED&&BridgeRuntime.get().select(existing)){
                connected(existing,retry);return;
            }
        }
        connectSession(label,retry,null,scope->{
            Transport transport=scope.own(new UsbTransport((UsbManager)getSystemService(USB_SERVICE),device));
            AdbSession session=scope.own(new AdbSession(transport,BridgeRuntime.get().identity(),null));
            handshake(session,scope);
            try{
                String serial=Compatibility.usbSerial(device);
                if(serial!=null&&!serial.trim().isEmpty()){
                    String id=device.getVendorId()+"/"+device.getProductId()+"/"+serial;
                    BridgeRuntime.UI.post(()->usbIds.put(session,id));
                }
            }catch(RuntimeException unavailable){ /* Optional, never infer identity from bus address. */ }
            scope.release(transport);
            return session;
        });
    }
    private void pairing(){
        LinearLayout form=Ui.col(this);
        form.setPadding(dp(20),0,dp(20),0);
        InputField code=Ui.edit(this,"6 位配对码");
        code.setInputType(InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        code.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_NEXT);
        code.setSaveEnabled(false);
        form.addView(code);
        InputField address=Ui.edit(this,"配对地址:端口");
        address.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        address.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        Ui.block(form,address,10);
        Ui.block(form,Ui.label(this,"目标设备需运行 Android 11 或更高版本。配对后，请回到首页使用无线调试的连接端口。",13,Ui.muted(this)),12);
        AppDialog dialog=new AppDialog.Builder(this).setTitle("无线调试配对").setView(form)
                .setNegativeButton("取消",null).setPositiveButton("配对",null).create();
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(v->{
            if(code.length()!=6||!TextUtils.isDigitsOnly(code.getText())){
                code.invalid("请输入 6 位数字配对码");
                return;
            }
            final String[] ep;
            try{ep=endpoint(address.getText().toString());}
            catch(IllegalArgumentException invalid){address.invalid(invalid.getMessage());return;}
            char[] pin=new char[6];
            code.getText().getChars(0,6,pin,0);
            code.setText("");
            dialog.dismiss();
            Ui.confirm(this,"授权金甲虫 ADB 助手","目标："+ep[0]+":"+ep[1]
                    +"\n配对会在目标设备上保存本应用的 ADB 公钥，允许之后连接。可在目标无线调试设置中撤销。",
                    ()->workScoped("安全配对",scope->{
                        try(PairingClient client=scope.own(new PairingClient(BridgeRuntime.get().identity()))){
                            scope.checkActive();
                            return client.pair(ep[0],Integer.parseInt(ep[1]),pin,30000);
                        }finally{Arrays.fill(pin,'\0');}
                    },result->{
                        Set<String> hosts=new HashSet<>(prefs.getStringSet("tls_required_hosts",Collections.emptySet()));
                        hosts.add(ep[0]);
                        prefs.edit().putStringSet("tls_required_hosts",hosts).apply();
                        Ui.message(this,"配对完成","设备身份："+result.deviceGuid+
                                "\n请回主界面使用无线调试页面的连接端口建立连接。连接端口通常不同于配对端口。此地址之后要求 TLS 加密连接。");
                    }),()->Arrays.fill(pin,'\0'));
        });
        dialog.show();
    }
    private void scanNetwork(){Ui.prompt(this,"扫描自有局域网（IPv4 /24前3段，请核对）",LocalNetworkPrefix.suggest(),prefix->{if(!prefix.matches("(?:\\d{1,3}\\.){2}\\d{1,3}")){Ui.message(this,"网段无效",prefix);return;}for(String octet:prefix.split("\\.")){if(Integer.parseInt(octet)>255){Ui.message(this,"网段无效","IPv4每段必须为0–255");return;}}Ui.confirm(this,"扫描局域网", "仅扫描你拥有或获准访问的网络："+prefix+".1–254，端口5555。",()->work("扫描 "+prefix+".0/24",()->{List<String> found=Collections.synchronizedList(new ArrayList<>());ExecutorService pool=Executors.newFixedThreadPool(16);try{List<Future<?>> fs=new ArrayList<>();for(int i=1;i<255;i++){final String ip=prefix+"."+i;fs.add(pool.submit(()->{try(java.net.Socket sock=new java.net.Socket()){sock.connect(new java.net.InetSocketAddress(ip,5555),350);found.add(ip+":5555");}catch(IOException ignored){}}));}for(Future<?> f:fs)f.get();return found;}finally{pool.shutdownNow();}},found->{if(found.isEmpty())Ui.message(this,"扫描结果","没有发现开放的5555端口。Android11+无线调试通常使用随机端口。");else new AppDialog.Builder(this).setTitle("发现的地址（连接后验证身份）").setItems(found.toArray(new String[0]),(d,w)->connectTcp(found.get(w))).show();}));});}
    private List<String> historyValues(){List<String> a=new ArrayList<>();try{JSONArray j=new JSONArray(prefs.getString("history","[]"));for(int i=0;i<j.length();i++)a.add(j.getString(i));}catch(JSONException ignored){}return a;}
    private void saveHistory(String s){List<String> a=historyValues();a.remove(s);a.add(0,s);if(a.size()>50)a=a.subList(0,50);prefs.edit().putString("history",new JSONArray(a).toString()).apply();}
    private void history(ConnectionForm form){
        List<String> entries=historyValues();
        if(entries.isEmpty()){
            Ui.message(this,"连接历史","还没有成功连接的地址。");
            return;
        }
        new AppDialog.Builder(this).setTitle("连接历史")
                .setItems(entries.toArray(new String[0]),(d,w)->connectTcp(entries.get(w)))
                .setNeutralButton("清除历史",(d,w)->{
                    prefs.edit().remove("history").apply();
                    form.clearHistory();
                    Ui.notice(this,"已清除连接历史");
                }).setNegativeButton("取消",null).show();
    }
    private boolean deviceFrameCurrent(){AdbSession session=BridgeRuntime.session();return modulePager!=null&&viewSession==session&&session!=null&&session.state()==AdbSession.State.CONNECTED&&!isFinishing()&&!isDestroyed();}
    private ModulePage modulePage(int index){
        ModulePage entry=modulePages[index];if(entry==null){
            final AdbSession bound=viewSession;final Object token=moduleState.pageToken(index);
            LinearLayout view=new LinearLayout(this){
                @Override public boolean dispatchTouchEvent(MotionEvent event){return currentModule(bound,index,token)&&super.dispatchTouchEvent(event);}
                @Override public boolean dispatchKeyEvent(KeyEvent event){return currentModule(bound,index,token)&&super.dispatchKeyEvent(event);}
                @Override protected boolean onRequestFocusInDescendants(int direction,Rect rect){return currentModule(bound,index,token)&&super.onRequestFocusInDescendants(direction,rect);}
            };view.setOrientation(LinearLayout.VERTICAL);view.setTag(index);view.setBackgroundColor(Ui.page(this));
            entry=new ModulePage(view,token);entry.scroll=restoredScroll[index];restoredScroll[index]=null;modulePages[index]=entry;
            // Build the actual neighboring view without activating it, redirecting content, or running I/O.
            entry.ready=true;buildingPage=entry;
            try{switch(index){case 0:information(view);break;case 1:tools(view);break;case 2:remote(view);break;case 3:files(view);break;case 4:apps(view);break;case 5:processes(view);break;case 6:terminal(view);break;}}
            finally{buildingPage=null;}
        }return entry;
    }
    private void selectModule(int index){if(index<0||index>=TABS.length||index==page||!deviceFrameCurrent()||!scopes.isEmpty())return;modulePager.select(index,true);}
    /** Explicit refresh rebuilds only this module. Tab/drawer selection uses selectModule instead. */
    private void showDevice(int index){showDevice(index,null);}
    private void showDevice(int index,String restoredDirectory){
        index=Math.max(0,Math.min(TABS.length-1,index));final AdbSession session=BridgeRuntime.session();
        if(session==null||session.state()!=AdbSession.State.CONNECTED){
            if(connectionLost(session))offerReconnect(session);else showConnections();
            return;
        }
        if(modulePager==null||viewSession!=session){
            disposeModules();viewSession=session;page=index;moduleState.bind(session,TABS.length,index);restoreRotation(session);
            if(index==3&&restoredDirectory!=null){path=restoredDirectory;restoringDirectory=!"/sdcard".equals(path);}
            layout();
            final CollapsingRoot frame=(CollapsingRoot)root;
            modulePager=new RetainedModulePager(this,TABS.length,new RetainedModulePager.Pages(){
                public View view(int value){return modulePage(value).view;}
                public boolean canNavigate(){return root==frame&&deviceFrameCurrent()&&scopes.isEmpty();}
                public void committed(int value){if(root==frame&&deviceFrameCurrent())activateModule(value);}
            });
            moduleTabs=new ModuleIconView.Strip(this);moduleTabIcons=Ui.row(this);
            for(int i=0;i<TABS.length;i++){final int value=i;moduleTabIcons.addView(new ModuleIconView(this,i,i==index,()->selectModule(value)),new LinearLayout.LayoutParams(Ui.dp(this,72),Ui.dp(this,56)));}
            moduleTabs.addView(moduleTabIcons);root.addView(moduleTabs,1);Ui.fill(root,modulePager);frame.tabs(moduleTabs);
            frame.modules(modulePager,new CollapsingRoot.Modules(){
                public boolean enabled(){return root==frame&&deviceFrameCurrent()&&scopes.isEmpty()&&!modulePager.settling();}
                public int current(){return page;}public int count(){return TABS.length;}public long revision(){RetainedModuleState.Snapshot<AdbSession> value=moduleState.snapshot();return value==null?-1:value.activation();}
                public void drag(float distance){modulePager.drag(distance);}public void release(int next){modulePager.release(next);}public void cancel(){if(modulePager!=null)modulePager.cancelMotion();}
            });
        }else{
            if(page==6)closeTerminal();moduleState.refresh(index);modulePages[index]=null;
            if(index==3){selected.clear();fileEntries.clear();fileAdapter=null;fileCount=null;fileDataSession=null;}
            if(index==4){packages.clear();appDataSession=null;}
            if(index==6){terminal=null;command=null;terminalRenderer=null;}
            modulePager.replace(index);
        }
        modulePager.show(index);activateModule(index);
    }
    private void activateModule(int index){
        if(!deviceFrameCurrent())return;
        if(page==6&&index!=6){TerminalRenderer.Output output=terminalOutput;if(output!=null)output.flush();closeTerminal();
            if(terminalRenderer!=null)terminalRenderer.append(TerminalTranscript.Text.plain("\n[已离开终端，连接已关闭。回到本页将建立新终端；已执行命令不会撤销。]\n",TerminalTranscript.NORMAL));
        }
        if(content!=null)content.clearFocus();
        android.view.inputmethod.InputMethodManager input=(android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE);
        if(input!=null&&modulePager.getWindowToken()!=null)input.hideSoftInputFromWindow(modulePager.getWindowToken(),0);
        generation++;moduleState.activate(index);page=index;ModulePage entry=modulePage(index);content=entry.view;moduleToolbar();
        for(int i=0;i<moduleTabIcons.getChildCount();i++)moduleTabIcons.getChildAt(i).setSelected(i==index);
        final int activation=generation;
        moduleTabs.post(()->{
            if(isDestroyed()||generation!=activation||moduleTabs==null)return;
            View tab=moduleTabIcons.getChildAt(index);
            moduleTabs.smoothScrollTo(Math.max(0,(tab.getLeft()+tab.getRight()-moduleTabs.getWidth())/2),0);
        });
        if(index==3&&entry.ready&&fileDataSession==viewSession)fileDataGeneration=generation;
        if(index==4&&entry.ready&&appDataSession==viewSession)appDataGeneration=generation;
        startModuleRead(entry);
        if(index==6){terminalExitRequested=false;sendTerminal(null);}
        restoreModuleScroll(entry);modulePager.requestFocus();
        if(hasPendingAppearanceChange())BridgeRuntime.UI.post(this::refreshAppearance);
    }
    private void startModuleRead(ModulePage entry){
        if(page<0||modulePages[page]!=entry||!currentModule(viewSession,page,entry.token))return;
        if(!entry.ready&&!entry.loading&&entry.initialRead!=null){
            // Preview construction stores the read; only a committed activation may start/retry it.
            buildingPage=entry;try{entry.initialRead.run();}finally{buildingPage=null;}
        }
    }
    private void toolbarAction(IconView.Kind kind,String name,Runnable click){
        IconView icon=new IconView(this,kind,kind==IconView.Kind.PLUS?Ui.accent(this):Ui.muted(this),name,click);
        bar.addView(icon,new LinearLayout.LayoutParams(dp(48),dp(48)));
    }
    private void moduleToolbar(){
        bar.removeAllViews();
        toolbarAction(IconView.Kind.MENU,"打开导航菜单",this::navigation);
        title=Ui.toolbarTitle(this,TABS[page],ModuleIconView.shortLabel(page),19);
        title.setPadding(dp(6),0,dp(4),0);
        Ui.expanded(bar,title);
        if(page==2)toolbarAction(IconView.Kind.HELP,"控制帮助",()->RemoteSettingsView.showHelp(this));
        if(page==3)toolbarAction(IconView.Kind.PLUS,"上传或新建",this::fileCreateMenu);
        if(page==4){
            Configuration config=getResources().getConfiguration();
            if(config.screenWidthDp>=260+96*config.fontScale){
                toolbarAction(IconView.Kind.FILTER,"应用筛选",this::appFilters);
                toolbarAction(IconView.Kind.SORT,"应用排序",this::appSorting);
            }
            toolbarAction(IconView.Kind.PLUS,"安装应用",this::installMenu);
        }
        if(page==6)toolbarAction(IconView.Kind.BOOKMARK,"快捷命令",this::quickCommands);
        if(page!=0)toolbarAction(IconView.Kind.MORE,"更多选项",this::menu);
    }
    private boolean currentModule(AdbSession session,int index,Object token){return deviceFrameCurrent()&&moduleState.snapshotForView(session,index,token)!=null;}
    private void restoreModuleScroll(ModulePage entry){if(entry.ready&&entry.scroll!=null){ModuleScrollState saved=entry.scroll;entry.scroll=null;entry.view.post(()->{if(!isDestroyed()&&page>=0&&modulePages[page]==entry)saved.restore(entry.view);});}}
    /** Settings can change while another retained module is active. Do not navigate or query here. */
    private void invalidateFileModule(){
        if(modulePager==null)return;
        moduleState.refresh(3);modulePages[3]=null;
        selected.clear();fileEntries.clear();fileAdapter=null;fileCount=null;fileDataSession=null;fileDataGeneration=-1;
        modulePager.replace(3);
    }
    private void disposeModules(){
        generation++;moduleState.invalidate();closeTerminal();if(modulePager!=null)modulePager.dispose();modulePager=null;moduleTabs=null;moduleTabIcons=null;
        Arrays.fill(modulePages,null);buildingPage=null;terminal=null;command=null;terminalRenderer=null;
        if(page>=0)cancelScopedWork();
        restoringDirectory=false;path="/sdcard";appSearch="";appSystem=appUser=appEnabled=appDisabled=true;appSort=0;sortMode=0;selected.clear();fileEntries.clear();packages.clear();fileAdapter=null;fileCount=null;fileDataSession=null;appDataSession=null;
        clipboard.clear();clipboardSession=null;clipboardBinding=null;pendingTarget=null;pendingDownloads=null;pendingRemoteDirectory=null;pendingPickerId=null;
        commandHistory.clear();historyIndex=0;restoredCommand="";restoredTerminalText=null;Arrays.fill(restoredScroll,null);
    }
    @Override public Object onRetainNonConfigurationInstance(){
        if(pendingReconnect!=null)return reconnectPage;
        if(connectionLost(viewSession)&&viewSession==BridgeRuntime.session())return new Reconnect(viewSession,page,path);
        if(!deviceFrameCurrent())return null;TerminalRenderer.Output output=terminalOutput;if(output!=null)output.flush();Bundle values=new Bundle();
        values.putInt("page",page);values.putString("path",path);values.putStringArrayList("selected",new ArrayList<>(selected));values.putInt("sort",sortMode);
        if(clipboardSession==viewSession&&clipboardBinding!=null){
            values.putStringArrayList("clipboard",new ArrayList<>(clipboard));
            values.putBoolean("cut",cut);
        }
        values.putBoolean("appSystem",appSystem);values.putBoolean("appUser",appUser);values.putBoolean("appEnabled",appEnabled);values.putBoolean("appDisabled",appDisabled);values.putBoolean("quickPackages",quickPackages);values.putString("appSearch",appSearch);values.putInt("appSort",appSort);
        values.putString("command",command==null?restoredCommand:command.getText().toString());values.putStringArrayList("history",new ArrayList<>(commandHistory.subList(Math.max(0,commandHistory.size()-100),commandHistory.size())));
        ModuleScrollState[] scroll=new ModuleScrollState[TABS.length];for(int i=0;i<TABS.length;i++)if(modulePages[i]!=null)scroll[i]=modulePages[i].ready?ModuleScrollState.capture(modulePages[i].view):modulePages[i].scroll;else scroll[i]=restoredScroll[i];
        return new RotationState(viewSession,values,scroll,terminalRenderer==null?restoredTerminalText:terminalRenderer.snapshot());
    }
    private void restoreRotation(AdbSession session){
        RotationState saved=pendingRotation;pendingRotation=null;if(saved==null||saved.session!=session)return;Bundle values=saved.values;
        path=values.getString("path","/sdcard");ArrayList<String> selection=values.getStringArrayList("selected");if(selection!=null)selected.addAll(selection);sortMode=values.getInt("sort",0);
        ArrayList<String> copied=values.getStringArrayList("clipboard");
        if(copied!=null&&!copied.isEmpty()){
            clipboard.addAll(copied);cut=values.getBoolean("cut");
            clipboardSession=session;clipboardBinding=new SessionBinding<>(session,copied);
        }
        appSystem=values.getBoolean("appSystem",true);appUser=values.getBoolean("appUser",true);appEnabled=values.getBoolean("appEnabled",true);appDisabled=values.getBoolean("appDisabled",true);quickPackages=values.getBoolean("quickPackages",false);appSearch=values.getString("appSearch","");appSort=values.getInt("appSort",0);
        restoredCommand=values.getString("command","");ArrayList<String> history=values.getStringArrayList("history");if(history!=null)commandHistory.addAll(history);restoredTerminalText=saved.transcript;System.arraycopy(saved.scroll,0,restoredScroll,0,TABS.length);
    }
    private LinearLayout scrolling(LinearLayout body){ScrollView s=new ScrollView(this);LinearLayout l=Ui.col(this);s.addView(l);body.addView(s,new LinearLayout.LayoutParams(-1,-1));return l;}
    private void information(LinearLayout body){TextView loading=Ui.text(this,"正在读取设备信息…",15);body.addView(loading);body.addView(new DeviceInfoView(this,Collections.emptyMap(),()->showDevice(0)),new LinearLayout.LayoutParams(-1,-1));AdbSession target=viewSession;initialModuleRead("读取设备信息",()->{ShellClient sh=new ShellClient(target);Map<String,String> snapshots=new LinkedHashMap<>();String[][] probes={{"properties",DeviceCommands.properties()},{"size",DeviceCommands.displaySize()},{"density",DeviceCommands.displayDensity()},{"cpu",DeviceCommands.cpu()},{"memory",DeviceCommands.memory()},{"storage",DeviceCommands.storage()},{"battery",DeviceCommands.battery()},{"network",DeviceCommands.network()},{"wifi",DeviceCommands.wifi()},{"display","dumpsys display"}};for(String[] probe:probes){if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("读取已取消");try{ShellClient.Result r=sh.run(probe[1],15000);snapshots.put(probe[0],r.text()+(r.error().isEmpty()?"":"\n读取提示："+r.error()));}catch(IOException e){snapshots.put(probe[0],"读取失败："+e.getMessage());}}return snapshots;},snapshots->{body.removeAllViews();body.addView(new DeviceInfoView(this,snapshots,()->showDevice(0)),new LinearLayout.LayoutParams(-1,-1));});}
    private void tools(LinearLayout body){LinearLayout l=scrolling(body);l.setPadding(0,0,0,dp(16));wirelessTool(l);tool(l,IconView.Kind.CAMERA,"屏幕截图","预览并保存当前设备画面",this::screenshot);
        tool(l,IconView.Kind.POWER,"高级重启","正常 / Recovery / Bootloader",()->new AppDialog.Builder(this).setTitle("重启模式").setItems(new String[]{"正常重启","Recovery","Bootloader / Fastboot"},(d,w)->service(new String[]{"reboot:","reboot:recovery","reboot:bootloader"}[w],"重启设备","设备会立即重启，未保存的数据可能丢失。")).show());
        tool(l,IconView.Kind.GRID,"激活应用","Shizuku、冰箱、黑阈、小黑屋、权限狗、安装狮、Scene5",this::activation);
        tool(l,IconView.Kind.SEARCH,"修改DPI","读取、修改或恢复默认密度",()->new AppDialog.Builder(this).setItems(new String[]{"读取当前DPI","修改DPI","恢复默认"},(d,w)->{if(w==0)readCommand("当前DPI",DeviceCommands.displayDensity());else if(w==1)Ui.prompt(this,"DPI（72–1280）","420",v->guard(()->mutate("修改DPI",DeviceCommands.setDisplayDensity(Integer.parseInt(v)),"显示大小会改变。若界面难以操作，可恢复默认。")));else mutate("恢复默认DPI",DeviceCommands.resetDisplayDensity(),"取消自定义密度。");}).show());
        tool(l,IconView.Kind.EXPAND,"修改分辨率","读取、修改或恢复默认尺寸",()->new AppDialog.Builder(this).setItems(new String[]{"读取当前分辨率","修改分辨率","恢复默认"},(d,w)->{if(w==0)readCommand("当前分辨率",DeviceCommands.displaySize());else if(w==1)Ui.prompt(this,"分辨率，如1080x1920","1080x1920",v->guard(()->{String[] a=v.toLowerCase().split("x");if(a.length!=2)throw new IllegalArgumentException("格式需为宽x高");mutate("修改分辨率",DeviceCommands.setDisplaySize(Integer.parseInt(a[0]),Integer.parseInt(a[1])),"可能导致界面不可用，请记录当前分辨率以便恢复。");}));else mutate("恢复默认分辨率",DeviceCommands.resetDisplaySize(),"取消自定义分辨率。");}).show());
        tool(l,IconView.Kind.MOTION,"动画缩放","窗口 / 过渡 / Animator",()->new AppDialog.Builder(this).setItems(new String[]{"窗口动画","过渡动画","Animator时长"},(d,w)->Ui.prompt(this,"动画比例（0–10）","1",v->guard(()->mutate("修改动画比例",DeviceCommands.setAnimation(DeviceCommands.Animation.values()[w],Double.parseDouble(v)),"改变目标设备的系统动画设置。")))).show());
        tool(l,IconView.Kind.MOON,"熄屏待机","熄灭或点亮物理屏幕，尽量不锁屏",this::displayPower);
        tool(l,IconView.Kind.PAUSE,"墓碑模式 / 缓存应用冻结","Android版本和厂商支持情况不同",()->new AppDialog.Builder(this).setItems(new String[]{"查看当前状态","设备默认","启用","禁用"},(d,w)->{if(w==0)readCommand("缓存应用冻结",DeviceCommands.freezer());else mutate("缓存应用冻结",DeviceCommands.setFreezer(DeviceCommands.FreezerMode.values()[w-1]),"修改开发者设置，部分系统可能需要重启才生效。");}).show());}
    private void wirelessTool(LinearLayout list){
        final AdbSession bound=viewSession;final Object moduleToken=moduleState.pageToken(1);final boolean[] measured={false},on={false},binding={false};
        Runnable choices=()->{if(!currentModule(bound,1,moduleToken))return;final int activeGeneration=generation;new AppDialog.Builder(this).setTitle("无线ADB调试").setItems(new String[]{"开启 TCP 5555","关闭，切回 USB"},(d,w)->{if(sameView(bound,activeGeneration))service(w==0?"tcpip:5555":"usb:",w==0?"开启无线调试":"关闭无线调试","会重启ADB服务并中断当前连接。旧式无线ADB流量未加密，只在受信网络使用。");}).show();};
        LinearLayout row=tool(list,IconView.Kind.SIGNAL,"无线ADB调试","正在读取目标状态…",choices);TextView detail=(TextView)((LinearLayout)row.getChildAt(1)).getChildAt(1);ToggleView toggle=new ToggleView(this,ToggleView.Kind.SWITCH,null);toggle.setContentDescription("无线ADB调试开关");toggle.setEnabled(false);row.addView(toggle,new LinearLayout.LayoutParams(-2,-2));
        toggle.setOnCheckedChangeListener((button,checked)->{if(binding[0])return;binding[0]=true;toggle.setChecked(on[0]);binding[0]=false;if(!measured[0]||!currentModule(bound,1,moduleToken))return;service(checked?"tcpip:5555":"usb:",checked?"开启无线调试":"关闭无线调试","会重启ADB服务并中断当前连接。旧式无线ADB流量未加密，只在受信网络使用。");});
        initialModuleRead("读取无线ADB状态",()->{ShellClient shell=new ShellClient(bound);ShellClient.Result r=shell.run("getprop service.adb.tcp.port",10000);if(!r.success())throw new IOException(r.text()+r.error());String value=r.text().trim();if(value.isEmpty()){ShellClient.Result fallback=shell.run("getprop persist.adb.tcp.port",10000);if(!fallback.success())throw new IOException(fallback.text()+fallback.error());value=fallback.text().trim();}return value;},value->{if(!currentModule(bound,1,moduleToken))return;int port=Integer.MIN_VALUE;try{port=Integer.parseInt(value);}catch(NumberFormatException ignored){}measured[0]=port>=-1&&port<=65535;on[0]=port>0&&port<=65535;binding[0]=true;toggle.setChecked(on[0]);binding[0]=false;toggle.setEnabled(measured[0]);detail.setText(!measured[0]?"未报告TCP端口 · 点此选择操作":on[0]?"已打开 · TCP "+port:"已关闭");});
    }
    private LinearLayout tool(LinearLayout list,IconView.Kind kind,String name,String description,Runnable action){
        LinearLayout row=Ui.row(this);
        row.setPadding(dp(12),dp(14),dp(12),dp(14));
        row.setBackground(Ui.touch(this,Ui.surface(this),16));
        boolean power=kind==IconView.Kind.POWER,wireless=kind==IconView.Kind.SIGNAL;
        int color=power?Ui.color(this,R.color.ui_warning):wireless?Ui.color(this,R.color.ui_teal):Ui.accent(this);
        IconView icon=new IconView(this,kind,color,null,null);
        icon.setBackground(Ui.rounded(wireless?Ui.color(this,R.color.ui_teal_container):power?Ui.raised(this):Ui.selected(this),dp(13)));
        row.addView(icon,new LinearLayout.LayoutParams(dp(40),dp(40)));
        LinearLayout text=Ui.col(this);
        text.setPadding(dp(12),0,dp(8),0);
        text.addView(Ui.heading(this,name,16));
        Ui.block(text,Ui.label(this,description,13,Ui.muted(this)),3);
        Ui.expanded(row,text);
        if(!wireless)row.addView(new IconView(this,IconView.Kind.NEXT,Ui.muted(this),null,null),
                new LinearLayout.LayoutParams(dp(24),dp(32)));
        row.setFocusable(true);
        row.setOnClickListener(v->action.run());
        LinearLayout.LayoutParams margins=new LinearLayout.LayoutParams(-1,-2);
        margins.setMargins(dp(14),dp(10),dp(14),0);
        list.addView(row,margins);
        return row;
    }
    private void displayPower(){final AdbSession target=BridgeRuntime.session();new AppDialog.Builder(this).setTitle("熄屏待机").setItems(new String[]{"熄灭物理屏幕","点亮物理屏幕"},(dialog,which)->Ui.confirm(this,which==0?"熄灭物理屏幕":"点亮物理屏幕","目标："+target.target()+"\n通过公开开源组件调用物理屏幕电源接口，不发送锁屏按键。部分设备不支持；熄灭后可能需按电源键或再次点亮恢复显示。",()->workScoped("设置物理屏幕",scope->setPhysicalScreenPower(target,which!=0,scope),result->Ui.message(this,"熄屏待机结果",result)))).setNegativeButton("取消",null).show();}
    private String setPhysicalScreenPower(AdbSession target,boolean on,OperationScope scope)throws Exception{
        ScreenServerWorkspace workspace=new ScreenServerWorkspace(this,target);
        StringBuilder report=new StringBuilder();Exception failure=null;boolean commandStarted=false,commandReturned=false;
        try{
            scope.checkActive();
            workspace.deploy((done,total)->!scope.isCancelled());
            scope.checkActive();
            commandStarted=true;
            ShellClient.Result result=new ShellClient(target).run("CLASSPATH="+DeviceCommands.quote(workspace.serverJar())+" app_process / io.github.devicebridge.server.DisplayPowerCommand "+(on?"on":"off"),30000);
            commandReturned=true;
            String outcome=result.success()&&result.text().contains("POWER_REQUEST_SUBMITTED")?"系统已接收物理屏幕请求，请核对实际显示状态。":"请求未确认成功，设备可能不支持该接口。";
            report.append(outcome).append("\n").append(result.text()).append(result.error());scope.record(outcome);
        }catch(Exception e){failure=e;}
        finally{
            for(String warning:workspace.cleanup(!commandStarted||commandReturned)){
                report.append("\n").append(warning);scope.record(warning);
                // Keep the warning available if cancellation/navigation hides this dialog.
                BridgeRuntime.get().report("目标："+target.target()+"\n物理屏幕临时文件清理提醒："+warning);
            }
        }
        if(failure!=null)throw new IOException(String.valueOf(failure.getMessage())+(report.length()==0?"":"\n"+report),failure);
        return report.toString();
    }
    private void activation(){List<ActivationPresets.Preset> presets=ActivationPresets.all();String[] labels=new String[presets.size()];for(int i=0;i<labels.length;i++)labels[i]=presets.get(i).name+(presets.get(i).isSupported()?"":" · 待适配");new AppDialog.Builder(this).setTitle("激活需要ADB权限的应用").setItems(labels,(d,w)->{ActivationPresets.Preset preset=presets.get(w);if(!preset.isSupported()){Ui.message(this,preset.name,preset.unavailableReason+"\n未自动执行历史脚本。官方资料："+preset.sourceUrl);return;}AdbSession target=BridgeRuntime.session();work("检查 "+preset.name,()->{ShellClient sh=new ShellClient(target);ShellClient.Result pkg=sh.run(preset.packageProbeCommand(),15000);ActivationPresets.PackagePresence presence=ActivationPresets.parsePackageProbe(preset,pkg.exitCode,pkg.text(),pkg.error());ActivationPresets.ScriptPresence script=ActivationPresets.ScriptPresence.NOT_REQUIRED;if(!preset.scriptProbeCommand().isEmpty()){ShellClient.Result r=sh.run(preset.scriptProbeCommand(),15000);script=ActivationPresets.parseScriptProbe(r.exitCode,r.text(),r.error());}return preset.buildCommand(presence,script,true);},command->{if(BridgeRuntime.session()!=target){Ui.message(this,"设备已改变","请重新检查当前目标设备。");return;}Ui.confirm(this,"确认激活条件", "目标："+target.target()+"\n应用："+preset.packageName+"\n"+preset.versionScope+"\n\n"+String.join("\n",preset.requiredConditions)+"\n\n"+preset.consequence+"\n\n命令："+command+"\n来源："+preset.sourceUrl,()->work("启动 "+preset.name,()->new ShellClient(target).run(command,60000),result->Ui.message(this,preset.assessShellResult(result.exitCode)==ActivationPresets.ShellOutcome.COMPLETED_SERVICE_UNVERIFIED?"启动命令完成，服务状态待核对":"启动未确认成功",result.text()+result.error()+"\n"+preset.verificationInstructions)));});}).show();}
    private void remote(LinearLayout body){body.addView(new RemoteSettingsView(this,()->startActivity(new Intent(this,ScreenActivity.class).putExtra(RemoteSettingsView.CONNECT_IMMEDIATELY,true))),new LinearLayout.LayoutParams(-1,-1));}
    private void files(LinearLayout body){
        LinearLayout pathRow=Ui.row(this);
        pathRow.setBackground(Ui.rounded(Ui.surface(this),dp(14)));
        TextView location=Ui.text(this,path.endsWith("/")?path:path+"/",15);
        location.setSingleLine(true);
        location.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        location.setMinimumHeight(dp(48));
        location.setGravity(Gravity.CENTER_VERTICAL);
        location.setFocusable(true);
        location.setBackground(Ui.touch(this,0,14));
        location.setContentDescription("当前目录 "+path+"，点击输入路径，长按复制");
        location.setOnLongClickListener(v->{
            ClipboardManager clipboard=(ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
            clipboard.setPrimaryClip(ClipData.newPlainText("目录",path));
            Ui.notice(this,"已复制目录路径");
            return true;
        });
        location.setOnClickListener(v->Ui.prompt(this,"转到目录",path,x->guard(()->{
            path=DeviceCommands.remotePath(x);
            showDevice(3);
        })));
        Ui.expanded(pathRow,location);
        IconView up=new IconView(this,IconView.Kind.UP,Ui.accent(this),"返回上一级",()->{path=parent(path);showDevice(3);});
        pathRow.addView(up,new LinearLayout.LayoutParams(dp(48),dp(48)));
        LinearLayout.LayoutParams bounds=new LinearLayout.LayoutParams(-1,-2);
        bounds.setMargins(dp(12),dp(8),dp(12),dp(8));
        body.addView(pathRow,bounds);
        fileCount=Ui.text(this,"正在读取目录…",13);
        fileCount.setTextColor(Ui.muted(this));
        body.addView(fileCount);
        ListView list=new RefreshListView(this,()->showDevice(3));
        Ui.prepareList(list);
        Ui.fill(body,list);
        AdbSession target=viewSession;
        String directory=path;
        boolean restored=restoringDirectory;restoringDirectory=false;
        initialModuleRead("读取目录",()->{
            try(SyncClient sync=new SyncClient(target,20000)){
                List<SyncClient.Entry> entries=sync.list(directory);
                // Some adbd versions return an empty LIST even for a missing directory.
                if(restored&&entries.isEmpty()){
                    String quoted=DeviceCommands.quote(directory);
                    if(!new ShellClient(target).run("test -d "+quoted+" && test -r "+quoted,10000).success())return null;
                }
                return entries;
            }catch(IOException e){
                if(!restored||target.state()!=AdbSession.State.CONNECTED||Thread.currentThread().isInterrupted())throw e;
                return null;
            }
        },entries->{
            if(entries==null){
                path="/sdcard";showDevice(3);
                Ui.notice(this, "无法读取原目录，已返回 /sdcard");
                return;
            }
            fileDataSession=target;fileDataGeneration=generation;fileEntries=new ArrayList<>();for(SyncClient.Entry e:entries)if(hidden||!e.name.startsWith("."))fileEntries.add(e);Comparator<SyncClient.Entry> comparator=Comparator.comparing((SyncClient.Entry e)->!e.isDirectory);switch(sortMode){case 1:comparator=comparator.thenComparing(e->extension(e.name)).thenComparing(e->e.name);break;case 2:comparator=comparator.thenComparingLong(e->-e.mtime);break;case 3:comparator=comparator.thenComparingLong(e->-e.size);break;default:comparator=comparator.thenComparing(e->e.name.toLowerCase(Locale.ROOT));}fileEntries.sort(comparator);Set<String> present=new HashSet<>();for(SyncClient.Entry entry:fileEntries)present.add(entry.path);selected.retainAll(present);fileAdapter=new FileEntryAdapter(this,fileEntries,selected);list.setAdapter(fileAdapter);fileCount.setText(fileEntries.isEmpty()?"目录为空":"");fileCount.setVisibility(fileEntries.isEmpty()?View.VISIBLE:View.GONE);if(!selected.isEmpty())refreshFileSelection();list.setOnItemClickListener((a,v,pos,id)->{if(fileDataSession!=BridgeRuntime.session()||fileDataGeneration!=generation)return;SyncClient.Entry e=fileEntries.get(pos);if(!selected.isEmpty()){toggleSelection(e);refreshFileSelection();}else if(e.isDirectory){path=e.path;showDevice(3);}else fileAction(e);});list.setOnItemLongClickListener((a,v,pos,id)->{if(fileDataSession!=BridgeRuntime.session()||fileDataGeneration!=generation)return true;toggleSelection(fileEntries.get(pos));refreshFileSelection();return true;});});}
    private void refreshFileSelection(){if(fileAdapter!=null)fileAdapter.notifyDataSetChanged();if(fileCount!=null){fileCount.setText(selected.isEmpty()?"":"已选择 "+selected.size()+" 项");fileCount.setVisibility(selected.isEmpty()?View.GONE:View.VISIBLE);}}
    private void openLocalPicker(int request,int mode){pendingPickerGeneration=generation;pendingPickerId=UUID.randomUUID().toString();startActivityForResult(LocalFilesActivity.intent(this,mode,pendingPickerId),request);}
    private void systemPicker(int request){if(request==PICK_DOWNLOAD){if(!Compatibility.supportsDocumentTree()){Ui.message(this,"系统目录选择不可用","此Android版本不支持系统目录树选择，请使用本机文件浏览器。");openLocalPicker(request,LocalFilesActivity.MODE_DIRECTORY);return;}startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE),request);return;}startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType(request==PICK_INSTALL?"application/vnd.android.package-archive":"*/*").addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true),request);}
    private void pickUpload(){pendingTarget=BridgeRuntime.session();pendingRemoteDirectory=path;openLocalPicker(PICK_UPLOAD,LocalFilesActivity.MODE_FILES);}
    private void fileCreateMenu(){if(fileDataSession!=BridgeRuntime.session()||fileDataGeneration!=generation){Ui.message(this,"目录尚未加载","请刷新当前设备目录后操作。");return;}final AdbSession bound=BridgeRuntime.session();final int gen=generation;new AppDialog.Builder(this).setTitle("上传或新建").setItems(new String[]{"上传文件","新建文件夹","新建空文件"},(d,w)->{if(!sameView(bound,gen))return;if(w==0)pickUpload();else createEntry(w==1);}).show();}
    private void createEntry(boolean folder){final AdbSession bound=BridgeRuntime.session();final int gen=generation;final String directory=path;Ui.prompt(this,folder?"新建文件夹":"新建空文件","",name->guard(()->{if(!sameView(bound,gen))return;String destination=DeviceCommands.childPath(directory,name);if(folder)mutate("新建文件夹",DeviceCommands.mkdir(destination),"新建目录："+destination+"\n不覆盖已有同名项目。");else Ui.confirm(this,"新建空文件","目标："+bound.target()+"\n文件："+destination+"\n不覆盖已有同名项目。",()->{if(!sameView(bound,gen))return;workScoped("新建空文件",scope->{scope.checkActive();File empty=File.createTempFile("empty-",".tmp",getCacheDir());try{FileTransferManager.Report report=new FileTransferManager(this,bound).upload(empty,destination,(done,total)->!scope.isCancelled());scope.record("已创建："+destination+"\nSHA256："+report.sha256);for(String warning:report.cleanupWarnings)scope.record("清理提醒："+warning);}catch(FileTransferManager.TransferException e){scope.record("结果："+e.outcome+"\n"+e.getMessage()+(e.outcome==FileTransferManager.Outcome.UNKNOWN?"\n请检查目标文件，勿盲目重试。":""));}finally{if(!empty.delete())scope.record("本机空文件快照清理未确认："+empty.getName());}return scope.progressSummary();},result->{showDevice(3);Ui.message(this,"文件创建结果",result);});});}));}
    private List<String> fileLabels(){List<String> a=new ArrayList<>();for(SyncClient.Entry e:fileEntries)a.add((selected.contains(e.path)?"☑ ":"")+(e.isDirectory?"▸ ":"  ")+e.name+"\n"+(e.isDirectory?"文件夹":human(e.size))+" · "+new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm",Locale.getDefault()).format(new Date(e.mtime*1000)));return a;}
    private void toggleSelection(SyncClient.Entry e){if(!selected.remove(e.path))selected.add(e.path);}
    private List<SyncClient.Entry> selectedFiles(){List<SyncClient.Entry> out=new ArrayList<>();if(fileDataSession!=BridgeRuntime.session()||fileDataGeneration!=generation)return out;for(SyncClient.Entry e:fileEntries)if(selected.contains(e.path))out.add(e);return out;}
    private void fileAction(SyncClient.Entry e){final AdbSession bound=BridgeRuntime.session();final int gen=generation;new AppDialog.Builder(this).setTitle(e.name).setItems(new String[]{"打开","下载","复制","剪切","重命名","详情","删除"},(d,w)->{if(!sameView(bound,gen))return;selected.clear();selected.add(e.path);switch(w){case 0:openRemote(e);break;case 1:downloadChoice();break;case 2:clipboard=new ArrayList<>(selected);clipboardSession=BridgeRuntime.session();clipboardBinding=new SessionBinding<>(clipboardSession,clipboard);cut=false;Ui.notice(this, "已复制到选择剪贴板");break;case 3:clipboard=new ArrayList<>(selected);clipboardSession=BridgeRuntime.session();clipboardBinding=new SessionBinding<>(clipboardSession,clipboard);cut=true;break;case 4:rename(e);break;case 5:fileDetails(e);break;case 6:deleteSelected();}}).show();}
    private void fileMenu(){if(fileDataSession!=BridgeRuntime.session()||fileDataGeneration!=generation){Ui.message(this,"目录尚未加载","请刷新当前设备目录后操作。");return;}final AdbSession bound=BridgeRuntime.session();final int gen=generation;String[] items={"上传文件","新建文件夹","新建空文件",hidden?"隐藏点文件":"显示隐藏文件","排序","全选","反选","取消选择","下载所选","复制所选","剪切所选","粘贴","重命名","详情","删除所选","返回sdcard"};new AppDialog.Builder(this).setItems(items,(d,w)->guard(()->{if(!sameView(bound,gen))return;switch(w){case 0:pickUpload();break;case 1:case 2:createEntry(w==1);break;case 3:hidden=!hidden;prefs.edit().putBoolean("show_hidden",hidden).apply();showDevice(3);break;case 4:new AppDialog.Builder(this).setItems(new String[]{"名称","类型","时间","大小"},(x,n)->{sortMode=n;showDevice(3);}).show();break;case 5:for(SyncClient.Entry e:fileEntries)selected.add(e.path);refreshFileSelection();break;case 6:for(SyncClient.Entry e:fileEntries)toggleSelection(e);refreshFileSelection();break;case 7:selected.clear();refreshFileSelection();break;case 8:downloadChoice();break;case 9:case 10:clipboard=new ArrayList<>(selected);clipboardSession=BridgeRuntime.session();clipboardBinding=new SessionBinding<>(clipboardSession,clipboard);cut=w==10;Ui.notice(this, "已记录 "+clipboard.size()+" 项");break;case 11:paste();break;case 12:if(selectedFiles().size()!=1)throw new IllegalArgumentException("重命名只能选择一个项目");rename(selectedFiles().get(0));break;case 13:if(selectedFiles().size()!=1)throw new IllegalArgumentException("详情只能选择一个项目");fileDetails(selectedFiles().get(0));break;case 14:deleteSelected();break;case 15:path="/sdcard";showDevice(3);break;}})).show();}
    private void fileDetails(SyncClient.Entry entry){AdbSession target=BridgeRuntime.session();final int detailGeneration=generation;work("读取文件属性",()->{ShellClient.Result result=new ShellClient(target).run(DeviceCommands.stat(entry.path),15000);if(result.success())try{return DeviceParsers.stat(result.text());}catch(IllegalArgumentException unsupported){}return MetadataQuery.stat(this,target,entry.path);},value->{String type=value.isDirectory()?"文件夹":value.isSymbolicLink()?"符号链接":value.isRegularFile()?"普通文件":"特殊文件";String detail="路径："+entry.path+"\n类型："+type+"\n大小："+human(value.sizeBytes)+" ("+value.sizeBytes+"字节)\n修改时间："+new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",Locale.getDefault()).format(new Date(value.modifiedEpochSeconds*1000))+"\n权限："+Long.toOctalString(value.mode&07777)+"\n所有者UID："+value.uid+"\n所属组GID："+value.gid;TextView text=Ui.text(this,detail,15);text.setTextIsSelectable(true);ScrollView scroll=new ScrollView(this);scroll.addView(text);new AppDialog.Builder(this).setTitle(entry.name).setView(scroll).setPositiveButton("确定",null).setNeutralButton("原始属性",(d,w)->{if(sameView(target,detailGeneration))readCommand(entry.name,DeviceCommands.stat(entry.path));}).show();});}
    private void rename(SyncClient.Entry e){final AdbSession bound=BridgeRuntime.session();final int gen=generation;Ui.prompt(this,"重命名",e.name,name->guard(()->{if(sameView(bound,gen)){String destination=DeviceCommands.childPath(parent(e.path),name);requireMoveCapability(bound,gen,()->moveEntries("重命名",bound,gen,Collections.singletonList(e.path),Collections.singletonList(destination),false));}}));}
    private void paste(){
        if(clipboardBinding==null||clipboardSession!=BridgeRuntime.session()){Ui.message(this,"无法粘贴","剪贴板来自另一个设备会话。请返回源设备，或重新选择文件；不会操作当前设备的同名路径。");return;}
        if(clipboard.isEmpty()){Ui.message(this,"粘贴","选择剪贴板为空");return;}
        final AdbSession target=clipboardBinding.require(BridgeRuntime.session());final int gen=generation;
        if(!sameView(target,gen))return;
        final List<String> source=new ArrayList<>(clipboardBinding.objects());final String directory=path;
        if(cut){List<String> destinations=new ArrayList<>();for(String src:source)destinations.add(DeviceCommands.childPath(directory,src.substring(src.lastIndexOf('/')+1)));requireMoveCapability(target,gen,()->moveEntries("移动项目",target,gen,source,destinations,true));return;}
        final SessionBinding<AdbSession> binding=new SessionBinding<>(target,source);
        Ui.confirm(this,"复制项目","目标："+target.target()+"\n"+String.join("\n",source)+"\n\n目标目录："+directory+"\n逐项复制普通文件和目录，不覆盖已有同名项目。链接和特殊文件会明确失败；不保留所有权、权限或时间戳。取消或失败保留已创建的内容，结果未知时需先检查目标。",()->{
            if(!sameView(target,gen))return;
            workScoped("复制项目",scope->{
                binding.require(BridgeRuntime.session());FileCopyManager manager=new FileCopyManager(this,target);boolean all=true;
                try{
                    for(int index=0;index<source.size();index++){
                        if(scope.isCancelled()||Thread.currentThread().isInterrupted()){all=false;for(int j=index;j<source.size();j++)scope.record("未执行（未向设备发出）："+source.get(j));break;}
                        String src=source.get(index),dest=DeviceCommands.childPath(directory,src.substring(src.lastIndexOf('/')+1));
                        try{FileCopyManager.Report report=manager.copy(src,dest);all&=report.complete;for(FileCopyManager.Item item:report.items)scope.record(item.summary());if(!report.warning.isEmpty())scope.record("复制提醒："+report.warning);}
                        catch(Exception failure){all=false;scope.record("未开始复制："+src+"\n"+failure.getMessage());}
                    }
                }finally{manager.close();for(String warning:manager.cleanupWarnings())scope.record("清理提醒："+warning);}
                return new CopyUiResult(all,scope.progressSummary());
            },result->{if(result.complete){clipboard.clear();clipboardBinding=null;}showDevice(3);Ui.message(this,result.complete?"复制已完成":"复制逐项结果",result.summary);});
        });
    }
    private static final class CopyUiResult {final boolean complete;final String summary;CopyUiResult(boolean complete,String summary){this.complete=complete;this.summary=summary;}}
    private void moveEntries(String action,AdbSession target,int gen,List<String> sources,List<String> destinations,boolean clearClipboard){
        final SessionBinding<AdbSession> binding=new SessionBinding<>(target,sources);final List<String> outputs=Collections.unmodifiableList(new ArrayList<>(destinations));
        StringBuilder review=new StringBuilder("目标：").append(target.target());for(int i=0;i<sources.size();i++)review.append("\n\n").append(sources.get(i)).append("\n→ ").append(outputs.get(i));
        review.append("\n\n不覆盖同名目标。完成后核验源消失及精确目标身份；普通文件同时核验SHA256。跨文件系统、取消或无法核验时显示结果未知，需检查两处路径。");
        Ui.confirm(this,action,review.toString(),()->{if(!sameView(target,gen))return;workScoped(action,scope->{
            binding.require(BridgeRuntime.session());FileCopyManager manager=new FileCopyManager(this,target);boolean all=true;
            try{for(int i=0;i<binding.objects().size();i++){
                if(scope.isCancelled()||Thread.currentThread().isInterrupted()){all=false;for(int j=i;j<binding.objects().size();j++)scope.record("未执行（未向设备发出）："+binding.objects().get(j));break;}
                String source=binding.objects().get(i),destination=outputs.get(i);
                try{FileCopyManager.MoveReport report=manager.move(source,destination);all&=report.verified();scope.record(report.summary(source,destination));}
                catch(Exception failure){all=false;scope.record("未开始移动："+source+"\n"+failure.getMessage());}
            }}finally{manager.close();for(String warning:manager.cleanupWarnings())scope.record("清理提醒："+warning);}
            return new CopyUiResult(all,scope.progressSummary());
        },result->{if(result.complete&&clearClipboard){clipboard.clear();clipboardBinding=null;}showDevice(3);Ui.message(this,result.complete?action+"已核验":action+"逐项结果",result.summary);});});
    }
    private void requireMoveCapability(AdbSession target,int gen,Runnable next){work("检查移动兼容性",()->{ShellClient.Result result=new ShellClient(target).run(DeviceCommands.property("ro.build.version.sdk"),10000);if(!result.success())throw new IOException("未能读取目标系统版本，未执行移动");try{return Integer.parseInt(result.text().trim());}catch(NumberFormatException invalid){throw new IOException("目标系统版本未知，未执行移动",invalid);}},sdk->{if(!sameView(target,gen))return;if(sdk<23){Ui.message(this,"此设备暂不支持安全移动","旧系统的mv没有可用的无覆盖能力。移动和重命名尚未完成兼容，未执行命令；可先使用已校验复制。不会退回可能覆盖目标的mv。");return;}next.run();});}
    private void deleteSelected(){List<String> paths=new ArrayList<>(selected);if(paths.isEmpty()){Ui.message(this,"删除","请先选择项目");return;}List<String> commands=new ArrayList<>();for(String p:paths)commands.add(DeviceCommands.delete(p,true));batch("永久删除",paths,commands,"这些文件及文件夹内容可能无法恢复。",()->showDevice(3));}
    private void downloadChoice(){pendingDownloads=selectedFiles();if(pendingDownloads.isEmpty()){Ui.message(this,"下载","请先选择文件");return;}pendingTarget=BridgeRuntime.session();openLocalPicker(PICK_DOWNLOAD,LocalFilesActivity.MODE_DIRECTORY);}
    private void openRemote(SyncClient.Entry e){AdbSession s=BridgeRuntime.session();work("下载后打开 "+e.name,()->{File dir=new File(getCacheDir(),"exports");dir.mkdirs();File out=new File(dir,"open-"+System.currentTimeMillis()+"-"+safeName(e.name));boolean verified=false;try(FileOutputStream dest=new FileOutputStream(out)){new FileTransferManager(this,s).download(e.path,dest,(done,total)->!Thread.currentThread().isInterrupted());verified=true;}finally{if(!verified)out.delete();}return out;},out->{Uri uri=new Uri.Builder().scheme("content").authority("io.github.devicebridge.goldenbeetle.files").appendPath(out.getName()).build();Intent i=new Intent(Intent.ACTION_VIEW).setDataAndType(uri,getContentResolver().getType(uri)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);try{startActivity(i);}catch(ActivityNotFoundException ex){Ui.message(this,"无法打开","本机没有可查看此文件的应用。可改用下载保存。");}});}
    private static String parent(String path){int at=path.lastIndexOf('/');return at<=0?"/":path.substring(0,at);}
    private static String extension(String name){int at=name.lastIndexOf('.');return at<0?"":name.substring(at).toLowerCase(Locale.ROOT);}
    private static String safeName(String s){return s.replace('/','_').replace('\\','_').replace('\0','_');}
    private static String human(long size){return TransferBatch.size(size);}
    private List<JSONObject> packages=new ArrayList<>();private boolean appSystem=true,appUser=true,appEnabled=true,appDisabled=true,quickPackages;private String appSearch="";private int appSort;
    private void apps(LinearLayout body){body.addView(Ui.text(this,"正在读取应用…",14));appList(body,Collections.emptyList());AdbSession target=viewSession;initialModuleRead("读取应用列表",()->loadPackages(target),all->{appDataSession=target;appDataGeneration=generation;packages=all;renderApps(body);});}
    private List<JSONObject> loadPackages(AdbSession target)throws Exception{List<JSONObject> result=new ArrayList<>();ShellClient shell=new ShellClient(target);String fallbackReason="";if(!quickPackages){String workspace="/data/local/tmp/goldenbeetle-metadata-"+UUID.randomUUID();String remote=workspace+"/metadata-server.jar";boolean reserved=false;try{ShellClient.Result reserve=shell.run("umask 077; mkdir "+DeviceCommands.quote(workspace),10000);if(!reserve.success())throw new IOException("无法预留元数据工作目录："+reserve.text()+reserve.error());reserved=true;try(InputStream asset=getAssets().open("metadata-server.jar");SyncClient sync=new SyncClient(target,30000)){byte[] bytes=readAll(asset,4*1024*1024);sync.push(remote,new ByteArrayInputStream(bytes),bytes.length,0600,System.currentTimeMillis()/1000,(done,total)->!Thread.currentThread().isInterrupted());}ShellClient.Result permissions=shell.run("chmod 0400 "+DeviceCommands.quote(remote),10000);if(!permissions.success())throw new IOException("无法保护元数据组件");ShellClient.Result output=shell.run("CLASSPATH="+DeviceCommands.quote(remote)+" app_process / io.github.devicebridge.server.MetadataServer icons",60000);for(String line:output.text().split("\\r?\\n"))if(line.startsWith("{"))result.add(new JSONObject(line));if(!result.isEmpty())return result;fallbackReason=output.error().isEmpty()?"设备元数据服务未返回可读条目":output.error();}catch(Exception e){if(Thread.currentThread().isInterrupted())throw e;fallbackReason=String.valueOf(e.getMessage());}finally{if(reserved)for(String warning:FileTransferManager.cleanupWorkspace(target,workspace))BridgeRuntime.get().report("目标："+target.target()+"\n元数据临时文件清理提醒："+warning);}}

        Set<String> systems=readPackageSet(shell,DeviceCommands.PackageFilter.SYSTEM),disabled=readPackageSet(shell,DeviceCommands.PackageFilter.DISABLED);for(String name:readPackageSet(shell,DeviceCommands.PackageFilter.ALL)){JSONObject j=new JSONObject();j.put("packageName",name);j.put("label",name);j.put("system",systems.contains(name));j.put("enabled",!disabled.contains(name));j.put("metadataUnavailable",true);j.put("metadataWarning",quickPackages?"已选择只加载包名":fallbackReason);result.add(j);}return result;}
    private Set<String> readPackageSet(ShellClient shell,DeviceCommands.PackageFilter filter)throws IOException{ShellClient.Result result=shell.run(DeviceCommands.listPackages(filter,0),30000);Set<String> found=packageSet(result.text());if(!result.success()||found.isEmpty()){result=shell.run(DeviceCommands.listPackagesLegacy(filter,0),30000);found=packageSet(result.text());}if(!new DeviceOperations.Result(result.text(),result.error(),result.exitCode).isSuccess()||(!result.text().trim().isEmpty()&&found.isEmpty()))throw new IOException("应用列表读取未完成："+result.text()+result.error());return found;}
    private Set<String> packageSet(String s){Set<String> a=new TreeSet<>();for(String l:s.split("\\r?\\n"))if(l.startsWith("package:")){String p=l.substring(8).trim();int eq=p.lastIndexOf('=');if(eq>=0)p=p.substring(eq+1);int space=p.indexOf(' ');if(space>0)p=p.substring(0,space);a.add(p);}return a;}
    private void renderApps(){if(appDataSession!=BridgeRuntime.session()||appDataGeneration!=generation){Ui.message(this,"应用尚未加载","请先刷新当前设备的应用列表。");return;}renderApps(content);}
    private void renderApps(LinearLayout body){body.removeAllViews();List<JSONObject> shown=new ArrayList<>();for(JSONObject j:packages){boolean sys=j.optBoolean("system"),en=j.optBoolean("enabled",true);if((sys&&!appSystem)||(!sys&&!appUser)||(en&&!appEnabled)||(!en&&!appDisabled))continue;if(!(j.optString("label")+j.optString("packageName")).toLowerCase(Locale.ROOT).contains(appSearch.toLowerCase(Locale.ROOT)))continue;shown.add(j);}shown.sort((a,b)->{if(appSort==2){int c=Boolean.compare(a.optBoolean("enabled"),b.optBoolean("enabled"));if(c!=0)return c;}return a.optString(appSort==0?"packageName":"label").compareToIgnoreCase(b.optString(appSort==0?"packageName":"label"));});if(!appSearch.isEmpty()||shown.isEmpty())body.addView(Ui.text(this,shown.size()+" 个应用"+(appSearch.isEmpty()?"":" · 搜索："+appSearch),12));if(!packages.isEmpty()&&packages.get(0).optBoolean("metadataUnavailable")){TextView warning=Ui.text(this,quickPackages?"当前仅加载包名":"完整元数据不可用，当前显示包名。点击查看原因。",12);warning.setTextColor(Ui.color(this,R.color.ui_warning));warning.setOnClickListener(v->Ui.message(this,"元数据状态",packages.get(0).optString("metadataWarning","目标系统没有返回详细信息")));body.addView(warning);}appList(body,shown);}
    private void appList(LinearLayout body,List<JSONObject> shown){
        ListView list=new RefreshListView(this,()->showDevice(4));
        Ui.prepareList(list);
        list.setAdapter(new AppEntryAdapter(this,shown));
        list.setOnItemClickListener((a,v,pos,id)->appDetails(shown.get(pos)));
        Ui.fill(body,list);
    }
    private void installMenu(){
        new AppDialog.Builder(this).setTitle("安装应用").setItems(new String[]{"安装APK文件","选择本机应用"},
                (d,w)->{if(w==0)installPicker();else localAppPicker();}).show();
    }
    private void appFilters(){boolean[] checked={appSystem,appUser,appEnabled,appDisabled};new AppDialog.Builder(this).setTitle("应用筛选").setMultiChoiceItems(new String[]{"系统","第三方","启用","禁用"},checked,(d,n,b)->checked[n]=b).setPositiveButton("确定",(d,n)->{appSystem=checked[0];appUser=checked[1];appEnabled=checked[2];appDisabled=checked[3];renderApps();}).setNegativeButton("取消",null).show();}
    private void appSorting(){new AppDialog.Builder(this).setTitle("应用排序").setSingleChoiceItems(new String[]{"包名","名称","启用状态"},appSort,(d,n)->{appSort=n;renderApps();d.dismiss();}).setNegativeButton("取消",null).show();}
    private void appMenu(){String[] options={"搜索名称或包名","清除搜索","筛选","排序","只加载包名："+(quickPackages?"开":"关"),"刷新","安装APK文件","选择本机应用","恢复已移除的系统应用"};new AppDialog.Builder(this).setItems(options,(d,w)->{switch(w){case 0:Ui.prompt(this,"搜索名称或包名",appSearch,term->{appSearch=term;renderApps();});break;case 1:appSearch="";renderApps();break;case 2:appFilters();break;case 3:appSorting();break;case 4:quickPackages=!quickPackages;showDevice(4);break;case 5:showDevice(4);break;case 6:installPicker();break;case 7:localAppPicker();break;case 8:restorePicker();break;}}).show();}
    private void appDetails(JSONObject j){if(appDataSession!=BridgeRuntime.session()||appDataGeneration!=generation){Ui.message(this,"设备已改变","请重新加载当前设备的应用。");return;}final AdbSession bound=BridgeRuntime.session();final int gen=generation;String pkg=j.optString("packageName");new AppDialog.Builder(this).setTitle(j.optString("label",pkg)).setItems(new String[]{"应用详情","启动应用",j.optBoolean("enabled",true)?"停用应用":"启用应用","强制停止","清除数据","卸载","卸载并尝试保留数据","导出APK"},(d,w)->guard(()->{if(!sameView(bound,gen))return;switch(w){case 0:showPackageDetails(j);break;case 1:if(!j.optBoolean("enabled",true)){Ui.message(this,"无法启动","该应用已停用。请先明确启用后再启动。");break;}if(!j.optString("launchComponent").isEmpty()){mutate("启动应用",DeviceCommands.startComponent(j.optString("launchComponent"),0),pkg);break;}AdbSession s=BridgeRuntime.session();work("解析启动Activity",()->new ShellClient(s).run(DeviceCommands.resolveLauncher(pkg,0),20000).text(),text->{String component=DeviceParsers.launcherComponent(text);if(component==null)Ui.message(this,"无法启动","没有可启动的Activity，或应用已停用。");else mutate("启动应用",DeviceCommands.startComponent(component,0),pkg);});break;case 2:mutate(j.optBoolean("enabled",true)?"停用应用":"启用应用",j.optBoolean("enabled",true)?DeviceCommands.disable(pkg,0):DeviceCommands.enable(pkg,0),pkg+(j.optBoolean("system")?"\n系统应用停用可能影响设备功能。":""));break;case 3:mutate("强制停止应用",DeviceCommands.forceStop(pkg,0),pkg+"\n未保存的数据可能丢失。");break;case 4:mutate("清除应用数据",DeviceCommands.clearData(pkg,0),pkg+"\n永久删除当前用户的该应用数据，无法撤销。");break;case 5:case 6:uninstallPackage(bound,gen,pkg,w==6,j.optBoolean("system"));break;case 7:exportApk(pkg);break;}})).show();}
    private void showPackageDetails(JSONObject app){String pkg=app.optString("packageName");StringBuilder details=new StringBuilder();String[][] fields={{"应用名称","label"},{"包名","packageName"},{"版本名称","versionName"},{"版本号","versionCode"},{"最低API","minSdk"},{"目标API","targetSdk"},{"安装位置","sourceDir"},{"启动Activity","launchComponent"}};for(String[] field:fields)details.append(field[0]).append("：").append(app.has(field[1])?app.optString(field[1]):"未提供").append('\n');details.append("状态：").append(app.optBoolean("enabled",true)?"启用":"停用").append("\n类型：").append(app.optBoolean("system")?"系统应用":"用户应用");if(app.has("size"))details.append("\n基础APK大小：").append(human(app.optLong("size")));for(String[] field:new String[][]{{"首次安装","firstInstallTime"},{"最近更新","lastUpdateTime"}})if(app.optLong(field[1])>0)details.append("\n").append(field[0]).append("：").append(new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",Locale.getDefault()).format(new Date(app.optLong(field[1]))));TextView text=Ui.text(this,details.toString(),15);text.setTextIsSelectable(true);ScrollView scroll=new ScrollView(this);scroll.addView(text);new AppDialog.Builder(this).setTitle("应用详情").setView(scroll).setPositiveButton("确定",null).setNeutralButton("完整系统信息",(d,w)->readCommand("应用详情\n"+pkg,DeviceCommands.packageDetails(pkg))).show();}
    private void installPicker(){pendingTarget=BridgeRuntime.session();pendingInstallGeneration=generation;openLocalPicker(PICK_INSTALL,LocalFilesActivity.MODE_APK);}
    private void localAppPicker(){
        final AdbSession target=BridgeRuntime.session();final int gen=generation;
        if(!sameView(target,gen))return;
        LocalAppPickerDialog picker=new LocalAppPickerDialog(this,()->sameView(target,gen),
                packageName->installLocalApp(target,packageName,gen),()->localAppHelp(target,gen));
        picker.show();ownDialog(picker);
    }
    private void localAppHelp(AdbSession target,int gen){
        if(!sameView(target,gen))return;
        String status="";
        if(Build.VERSION.SDK_INT>=30){
            try{status="\n系统报告应用列表权限："+(getPackageManager().checkPermission("android.permission.QUERY_ALL_PACKAGES",getPackageName())==PackageManager.PERMISSION_GRANTED?"已授予":"未授予")+"。";}
            catch(RuntimeException unavailable){status="\n当前无法读取系统权限状态。";}
        }
        String explanation="本机应用列表只在本机读取，不会上传。\n\nAndroid 11 及以上的应用可见性权限已在安装包中声明，它是安装时权限，不会弹出常规的运行时授权窗口。"+status
                +"\n\n部分系统可能另外限制应用列表。可打开系统应用信息；若存在“读取应用列表”等开关，请允许后返回重试。各品牌设置不同，尚未逐一验证。工作资料或其他用户中的应用也可能不可见。"
                +"\n\n此功能不需要相册或所有文件访问权限。仅当你选择一个应用并确认安装目标后，才会传输该应用的固定 APK 快照。";
        AppDialog dialog=new AppDialog.Builder(this).setTitle("本机应用权限说明").setMessage(explanation)
                .setPositiveButton("打开应用设置",(d,w)->{
                    try{startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+getPackageName())));}
                    catch(ActivityNotFoundException|SecurityException unavailable){Ui.message(this,"无法打开应用信息","请手动前往系统设置 → 应用 → 本应用，检查权限设置后返回重试。");}
                }).setNeutralButton("重试",(d,w)->{if(sameView(target,gen))localAppPicker();})
                .setNegativeButton("关闭",null).show();ownDialog(dialog);
    }
    private void installLocalApp(AdbSession target,String packageName,int gen){
        if(!sameView(target,gen))return;
        workScoped("正在固定本机应用 APK…",scope->{
            LocalAppSelection selected=LocalApps.read(getPackageManager(),packageName);
            List<Uri> uris=new ArrayList<>();Map<String,String> tokens=new LinkedHashMap<>();
            for(String path:selected.apkPaths){
                scope.checkActive();Uri uri=Uri.fromFile(new File(path));uris.add(uri);
                try{tokens.put(uri.toString(),Compatibility.sourceToken(new File(path)));}
                catch(IOException unavailable){throw new IOException("无法读取所选本机应用的 APK。系统可能限制读取，或应用正在更新。请重试或检查本机应用权限说明。原因："+unavailable.getMessage(),unavailable);}
            }
            selected.requireUnchanged(LocalApps.read(getPackageManager(),packageName));
            return prepareInstall(target,uris,tokens,gen,selected,scope);
        },this::reviewInstall);
    }
    private PackageCommandStrategy packageStrategy(AdbSession target)throws Exception {
        ShellClient.Result sdk=new ShellClient(target).run(DeviceCommands.property("ro.build.version.sdk"),15000);
        if(!sdk.success())throw new IOException("无法读取目标 Android API："+sdk.text()+sdk.error());
        return PackageCommandStrategy.fromSdkOutput(sdk.text());
    }
    private void confirmPackageCommand(String action,AdbSession target,int gen,PackageCommandStrategy.CommandPlan plan,String consequence){
        if(!sameView(target,gen))return;
        Ui.confirm(this,action,"目标："+target.target()+"\n"+plan.scopeDescription()+"\n"+consequence+"\n\n命令："+plan.command,()->{
            if(!sameView(target,gen))return;
            work(action,()->new ShellClient(target).run(plan.command,60000),r->Ui.message(this,r.success()?"命令执行完成":"执行结果需检查",r.text()+"\n"+r.error()+"\n退出码："+r.exitCode+"\n需读取目标状态验证实际效果。"));
        });
    }
    private void uninstallPackage(AdbSession target,int gen,String pkg,boolean keepData,boolean system){
        if(!sameView(target,gen))return;
        work("检查卸载兼容性",()->packageStrategy(target).uninstall(pkg,0,keepData),plan->{
            String consequence=pkg+"\n"+(keepData?"尝试保留上述范围内的数据，不保证系统支持或之后可恢复。":"会删除上述范围内的应用及其数据。");
            if(system)consequence+="\n系统应用操作可能影响设备功能；旧版全用户卸载可能移除更新并回退系统版本。";
            confirmPackageCommand("卸载应用",target,gen,plan,consequence);
        });
    }
    private static final class RestoreCandidates {
        final PackageCommandStrategy strategy;final List<String> packages;
        RestoreCandidates(PackageCommandStrategy strategy,Set<String> packages){this.strategy=strategy;this.packages=Collections.unmodifiableList(new ArrayList<>(packages));}
    }
    private void restorePicker(){final AdbSession target=BridgeRuntime.session();final int gen=generation;if(!sameView(target,gen))return;
        work("读取可恢复应用",()->{PackageCommandStrategy strategy=packageStrategy(target);strategy.requireRestoreExisting();ShellClient sh=new ShellClient(target);
            ShellClient.Result all=sh.run(DeviceCommands.listSystemPackagesIncludingUninstalled(0),30000),installed=sh.run(DeviceCommands.listPackagesLegacy(DeviceCommands.PackageFilter.SYSTEM,0),30000);
            if(!all.success()||!installed.success())throw new IOException("无法读取目标系统应用列表："+all.text()+all.error()+installed.text()+installed.error());
            Set<String> candidates=packageSet(all.text());candidates.removeAll(packageSet(installed.text()));return new RestoreCandidates(strategy,candidates);
        },result->{if(!sameView(target,gen))return;if(result.packages.isEmpty())Ui.message(this,"恢复系统应用","没有找到可恢复的系统应用。");
            else new AppDialog.Builder(this).setTitle("恢复系统应用（不恢复数据）").setItems(result.packages.toArray(new String[0]),(d,w)->guard(()->{
                if(!sameView(target,gen))return;String pkg=result.packages.get(w);confirmPackageCommand("恢复应用",target,gen,result.strategy.restore(pkg,0),pkg+"\n仅恢复仍保留在目标设备中的系统应用；不会恢复已删除的数据。");
            })).show();
        });
    }
    private void exportApk(String pkg){AdbSession s=BridgeRuntime.session();work("读取APK路径",()->{ShellClient.Result r=new ShellClient(s).run(DeviceCommands.packagePaths(pkg,0),20000);return DeviceParsers.packagePaths(r.text());},paths->{if(paths.isEmpty()){Ui.message(this,"导出APK","没有可读取的APK路径。");return;}pendingTarget=s;pendingDownloads=new ArrayList<>();for(String p:paths)pendingDownloads.add(remoteFileEntry(p));openLocalPicker(PICK_DOWNLOAD,LocalFilesActivity.MODE_DIRECTORY);});}
    private SyncClient.Entry remoteFileEntry(String path){try{return SyncClient.syntheticEntry(path,0100644,0,0);}catch(Exception e){throw new IllegalArgumentException(e);}}
    private static final class ProcessSnapshot {String memory;List<DeviceParsers.ProcessInfo> processes;Map<String,JSONObject> apps=new HashMap<>();}
    private void processes(LinearLayout body){LinearLayout layout=Ui.col(this);body.addView(layout,new LinearLayout.LayoutParams(-1,-1));MemoryUsageView memory=new MemoryUsageView(this);ExpandableListView list=new RefreshProcessListView(this,()->showDevice(5));list.addHeaderView(memory,null,false);list.setGroupIndicator(null);Ui.prepareList(list);Ui.fill(layout,list);AdbSession target=viewSession;initialModuleRead("读取进程",()->{ShellClient shell=new ShellClient(target);ShellClient.Result result=shell.run(DeviceCommands.processes(),20000);if(!result.success()||DeviceParsers.processes(result.text()).isEmpty())result=shell.run(DeviceCommands.processesLegacy(),20000);ProcessSnapshot snapshot=new ProcessSnapshot();snapshot.memory=shell.run(DeviceCommands.memory(),15000).text();snapshot.processes=DeviceParsers.processes(result.text());for(JSONObject app:loadPackages(target))snapshot.apps.put(app.optString("packageName"),app);return snapshot;},snapshot->{DeviceParsers.MemoryInfo ram=DeviceParsers.memory(snapshot.memory);if(ram.availableBytes==null)for(JSONObject app:snapshot.apps.values()){if(app.has("frameworkAvailableBytes")){ram=ram.withFrameworkAvailable(app.optLong("frameworkAvailableBytes",-1));break;}}memory.bind(ram);Map<String,List<DeviceParsers.ProcessInfo>> groups=new TreeMap<>();for(DeviceParsers.ProcessInfo process:snapshot.processes){String name=process.name.split(":",2)[0];if(!groups.containsKey(name))groups.put(name,new ArrayList<>());groups.get(name).add(process);}List<String> names=new ArrayList<>(groups.keySet());List<JSONObject> headers=new ArrayList<>();for(String name:names){long resident=0;boolean known=false;for(DeviceParsers.ProcessInfo process:groups.get(name))if(process.residentBytes!=null){resident+=process.residentBytes;known=true;}JSONObject original=snapshot.apps.get(name);JSONObject header=new JSONObject();try{header.put("packageName",name);header.put("label",original==null?name:original.optString("label",name));header.put("icon",original==null?"":original.optString("icon"));header.put("system",original!=null&&original.optBoolean("system"));header.put("enabled",true);header.put("detail",groups.get(name).size()+" 个进程 · "+(known?human(resident):"内存未知"));}catch(JSONException impossible){throw new IllegalStateException(impossible);}headers.add(header);}AppEntryAdapter headerRows=new AppEntryAdapter(this,headers);list.setAdapter(new BaseExpandableListAdapter(){public int getGroupCount(){return names.size();}public int getChildrenCount(int group){return groups.get(names.get(group)).size();}public Object getGroup(int group){return names.get(group);}public Object getChild(int group,int child){return groups.get(names.get(group)).get(child);}public long getGroupId(int group){return group;}public long getChildId(int group,int child){return ((DeviceParsers.ProcessInfo)getChild(group,child)).pid;}public boolean hasStableIds(){return false;}public boolean isChildSelectable(int group,int child){return true;}public View getGroupView(int group,boolean expanded,View old,ViewGroup parent){View view=headerRows.getView(group,old,parent);view.setContentDescription((expanded?"收起 ":"展开 ")+headers.get(group).optString("label")+"，"+headers.get(group).optString("detail"));return view;}public View getChildView(int group,int child,boolean last,View old,ViewGroup parent){DeviceParsers.ProcessInfo process=(DeviceParsers.ProcessInfo)getChild(group,child);TextView row=old instanceof TextView?(TextView)old:Ui.text(MainActivity.this,"",14);row.setText("PID "+process.pid+" · "+process.name+"\n"+(process.residentBytes==null?"内存未知":human(process.residentBytes)));row.setPadding(Ui.dp(MainActivity.this,44),Ui.dp(MainActivity.this,14),Ui.dp(MainActivity.this,16),Ui.dp(MainActivity.this,14));row.setBackgroundColor(Ui.raised(MainActivity.this));return row;}});if(names.isEmpty())layout.addView(Ui.text(this,"系统未返回可识别进程条目。请下拉刷新或检查目标权限。",13),1);list.setOnChildClickListener((a,v,group,child,id)->{String pkg=names.get(group);if(!snapshot.apps.containsKey(pkg)){Ui.message(this,"系统进程","该进程没有可确认的应用包名，不提供任意PID终止。");return true;}if(BridgeRuntime.session()!=target){Ui.message(this,"会话已改变","请重新刷新进程列表。");return true;}mutate("强制停止应用",DeviceCommands.forceStop(pkg,0),pkg+"\n将结束该应用所有进程，未保存数据可能丢失；系统可能自动重启它。");return true;});});}
    private void terminal(LinearLayout body){
        LinearLayout controls=Ui.col(this);
        controls.setPadding(dp(12),dp(8),dp(12),dp(10));
        command=Ui.edit(this,"输入 shell 命令");
        command.setTypeface(Typeface.MONOSPACE);
        command.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_GO);command.setOnEditorActionListener((v,action,event)->{if(event!=null){if(event.getKeyCode()!=KeyEvent.KEYCODE_ENTER)return false;if(event.getAction()==KeyEvent.ACTION_DOWN&&event.getRepeatCount()==0)runTerminal();return true;}if(action==android.view.inputmethod.EditorInfo.IME_ACTION_GO){runTerminal();return true;}return false;});
        controls.addView(command);
        LinearLayout actions=Ui.row(this);
        IconView previous=new IconView(this,IconView.Kind.UP,Ui.accent(this),"上一条命令",()->browseHistory(-1));
        IconView next=new IconView(this,IconView.Kind.UP,Ui.accent(this),"下一条命令",()->browseHistory(1));
        next.setRotation(180);
        actions.addView(previous,new LinearLayout.LayoutParams(dp(48),dp(48)));
        actions.addView(next,new LinearLayout.LayoutParams(dp(48),dp(48)));
        Ui.expanded(actions,Ui.button(this,"运行",this::runTerminal).primary());
        Ui.block(controls,actions,8);
        body.addView(controls);
        ScrollView scroll=new ScrollView(this);
        scroll.setBackground(Ui.outline(this,Ui.surface(this),14,Ui.line(this),1));
        terminal=Ui.text(this,"",13);terminal.setTypeface(Typeface.MONOSPACE);terminal.setTextIsSelectable(true);terminalRenderer=new TerminalRenderer(terminal);if(restoredTerminalText!=null){terminalRenderer.append(restoredTerminalText);terminalRenderer.append(TerminalTranscript.Text.plain("\n[页面已重建，将建立新终端；不会重发历史命令。]\n",TerminalTranscript.NORMAL));restoredTerminalText=null;}if(!restoredCommand.isEmpty()){command.setText(restoredCommand);command.setSelection(command.length());restoredCommand="";}terminalExitRequested=false;scroll.addView(terminal);LinearLayout.LayoutParams outputParams=new LinearLayout.LayoutParams(-1,0,1);outputParams.setMargins(Ui.dp(this,12),0,Ui.dp(this,12),Ui.dp(this,12));body.addView(scroll,outputParams);historyIndex=commandHistory.size();}
    private void browseHistory(int step){if(commandHistory.isEmpty())return;historyIndex=Math.max(0,Math.min(commandHistory.size(),historyIndex+step));command.setText(historyIndex==commandHistory.size()?"":commandHistory.get(historyIndex));command.setSelection(command.length());}
    private void runTerminal(){String cmd=command.getText().toString().trim();if(cmd.startsWith("adb shell "))cmd=cmd.substring(10).trim();if(cmd.isEmpty()){command.invalid("请输入命令");return;}if(!"clear".equalsIgnoreCase(cmd)&&terminalExitRequested&&(interactiveShell==null||!interactiveShell.isClosed())){command.invalid("终端正在退出，请等待结束后再运行命令");return;}commandHistory.add(cmd);historyIndex=commandHistory.size();command.setText("");if("clear".equalsIgnoreCase(cmd)){clearTerminal();return;}terminalExitRequested="exit".equals(cmd);sendTerminal(cmd);}
    private void clearTerminal(){TerminalRenderer.Output output=terminalOutput;if(output!=null)output.flush();terminalRenderer.clearKeepingLastLine();}
    private void sendTerminal(String cmd){final AdbSession target=BridgeRuntime.session();final int gen=generation;final int epoch=terminalEpoch;final TerminalRenderer renderer=terminalRenderer;TerminalRenderer.Output previous=terminalOutput;if(previous!=null)previous.flush();
        terminalTask=terminalExecutor.submit(()->{TerminalRenderer.Output output=null;try{InteractiveShell shell; synchronized(terminalLock){if(terminalEpoch!=epoch||generation!=gen||isDestroyed()||BridgeRuntime.session()!=target)return;shell=interactiveShell;output=terminalOutput;}
            if(shell==null||shell.isClosed()||terminalTarget!=target){final Object token=new Object();TerminalRenderer.Output freshOutput=new TerminalRenderer.Output(BridgeRuntime.UI,()->!isDestroyed()&&generation==gen&&terminalEpoch==epoch&&BridgeRuntime.session()==target&&terminalRenderToken==token,renderer,this::refreshAppearance);output=freshOutput;
                synchronized(terminalLock){if(terminalEpoch!=epoch||generation!=gen||isDestroyed()||BridgeRuntime.session()!=target)return;terminalRenderToken=token;terminalOutput=freshOutput;}
                if(shell!=null&&!shell.isClosed())shell.close();InteractiveShell fresh=new InteractiveShell(target,freshOutput);
                boolean stale;synchronized(terminalLock){stale=terminalEpoch!=epoch||generation!=gen||isDestroyed()||BridgeRuntime.session()!=target;if(!stale){interactiveShell=fresh;terminalTarget=target;shell=fresh;}}if(stale){fresh.close();return;}
            }
            if(cmd!=null){synchronized(terminalLock){if(terminalEpoch!=epoch||generation!=gen||BridgeRuntime.session()!=target)return;}shell.line(cmd);}
        }catch(Exception e){if(output!=null)output.error(e);final TerminalRenderer.Output failedOutput=output;BridgeRuntime.UI.post(()->{if(!isDestroyed()&&generation==gen&&terminalEpoch==epoch&&BridgeRuntime.session()==target&&terminalOutput==failedOutput)terminalExitRequested=false;});}});tasks.add(terminalTask);
    }
    private void stopTerminal(){InteractiveShell shell=interactiveShell;final int epoch=terminalEpoch;final AdbSession target=terminalTarget;if(shell!=null)BridgeRuntime.IO.submit(()->{if(terminalEpoch!=epoch||interactiveShell!=shell||BridgeRuntime.session()!=target)return;try{shell.interrupt();}catch(IOException error){TerminalRenderer.Output output=terminalOutput;if(output!=null&&terminalEpoch==epoch)output.error(error);}});}
    private void closeTerminal(){InteractiveShell old;synchronized(terminalLock){terminalEpoch++;terminalRenderToken=null;terminalOutput=null;old=interactiveShell;interactiveShell=null;terminalTarget=null;}if(old!=null)BridgeRuntime.CLOSERS.execute(old::close);}
    private void terminalMenu(){new AppDialog.Builder(this).setTitle("终端选项").setItems(new String[]{"清空输出","重启终端","保存当前快捷命令","停止当前命令"},(d,w)->{if(w==0)clearTerminal();else if(w==1){closeTerminal();terminalRenderer.reset();terminalExitRequested=false;sendTerminal(null);}else if(w==3)stopTerminal();else Ui.prompt(this,"保存快捷命令",command.getText().toString(),s->{List<String> q=quickValues();q.add(s);prefs.edit().putString("quick_commands",new JSONArray(q).toString()).apply();});}).show();}
    private List<String> quickValues(){List<String> a=new ArrayList<>();try{JSONArray j=new JSONArray(prefs.getString("quick_commands","[]"));for(int i=0;i<j.length();i++)a.add(j.getString(i));}catch(JSONException ignored){}return a;}
    private void quickCommands(){List<String> q=quickValues();ListView list=MenuRows.list(this);List<String> labels=new ArrayList<>(q);labels.add("＋ 添加命令");list.setAdapter(new MenuRows(labels.toArray(new String[0])));AppDialog dialog=new AppDialog.Builder(this).setTitle("快捷命令 · 长按删除").setView(list).setNegativeButton("取消",null).create();list.setOnItemClickListener((a,v,pos,id)->{dialog.dismiss();if(pos<q.size())command.setText(q.get(pos));else Ui.prompt(this,"添加快捷命令","",s->{q.add(s);prefs.edit().putString("quick_commands",new JSONArray(q).toString()).apply();});});list.setOnItemLongClickListener((a,v,pos,id)->{if(pos>=q.size())return false;q.remove(pos);prefs.edit().putString("quick_commands",new JSONArray(q).toString()).apply();dialog.dismiss();quickCommands();return true;});dialog.show();}
    private void screenshot(){AdbSession target=BridgeRuntime.session();workScoped("屏幕截图",scope->{ScreenshotCapture capture=scope.own(new ScreenshotCapture(target));try{ScreenshotCapture.Result result=capture.capture(30000,32*1024*1024);return result;}finally{capture.close();if(!capture.cleanupWarning().isEmpty())scope.record("截图临时文件清理提醒："+capture.cleanupWarning());}},result->{byte[] bytes=result.png;Bitmap bitmap=BitmapFactory.decodeByteArray(bytes,0,bytes.length);if(bitmap==null){Ui.message(this,"截图失败","设备返回的图像无法解码。"+result.cleanupWarning);return;}ImageView image=new ImageView(this);image.setAdjustViewBounds(true);image.setImageBitmap(bitmap);AppDialog.Builder dialog=new AppDialog.Builder(this).setTitle("屏幕截图").setView(image);if(!result.cleanupWarning.isEmpty())dialog.setMessage("临时文件清理提醒："+result.cleanupWarning);dialog.setPositiveButton("保存",(d,w)->{if(ScreenshotStore.hasDirectory(this)){work("保存截图",()->ScreenshotStore.saveConfigured(this,bytes),uri->Ui.message(this,"截图已保存","已保存到设置中的截图目录。"));return;}cachedScreenshot=bytes;startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("image/png").addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE,"金甲虫ADB助手-"+System.currentTimeMillis()+".png"),13);}).setNegativeButton("关闭",null).show();});}
    private byte[] cachedScreenshot;
    private void readCommand(String heading,String cmd){AdbSession s=BridgeRuntime.session();work(heading,()->new ShellClient(s).run(cmd,30000),r->Ui.message(this,heading,r.text()+(r.error().isEmpty()?"":"\n"+r.error())+"\n退出码："+r.exitCode));}
    private void mutate(String action,String cmd,String consequence){AdbSession s=BridgeRuntime.session();if(s==null)return;Ui.confirm(this,action,"目标："+s.target()+"\n"+consequence+"\n\n命令："+cmd,()->work(action,()->new ShellClient(s).run(cmd,60000),r->{Ui.message(this,r.success()?"命令执行完成":"执行结果需检查",r.text()+"\n"+r.error()+"\n退出码："+r.exitCode+"\n需读取目标状态验证实际效果。");}));}
    private void service(String name,String action,String consequence){AdbSession s=BridgeRuntime.session();Ui.confirm(this,action,"目标："+s.target()+"\n"+consequence,()->work(action,()->{try(AdbStream st=s.open(name,20000)){return new String(readAll(st.input(),1024*1024),StandardCharsets.UTF_8);}finally{s.close();}},result->{Ui.message(this,"已发送请求",result+"\n请重新检查目标设备状态。");showConnections();}));}
    private void batch(String action,List<String> objects,List<String> commands,String consequence,Runnable after){AdbSession s=BridgeRuntime.session();SessionBinding<AdbSession> binding=new SessionBinding<>(s,objects);List<String> boundCommands=Collections.unmodifiableList(new ArrayList<>(commands));Ui.confirm(this,action,"目标："+s.target()+"\n"+String.join("\n",binding.objects())+"\n\n"+consequence,()->workScoped(action,scope->{binding.require(BridgeRuntime.session());StringBuilder result=new StringBuilder();ShellClient sh=new ShellClient(s);int i=0;for(;i<boundCommands.size();i++){
        if(scope.isCancelled()||Thread.currentThread().isInterrupted())break;
        String row;try{ShellClient.Result r=sh.run(boundCommands.get(i),60000);row=(r.success()?"成功：":"失败/未知：")+binding.objects().get(i)+"\n"+r.text()+r.error();}catch(IOException e){row="失败或结果未知："+binding.objects().get(i)+"\n"+e.getMessage();}
        result.append(row).append('\n');scope.record(row);
    }for(;i<boundCommands.size();i++){String row="未执行："+binding.objects().get(i);result.append(row).append('\n');scope.record(row);}return result.toString();},result->{after.run();Ui.message(this,"逐项结果",result);}));}
    private boolean sameView(AdbSession bound,int gen){if(SessionBinding.matchesView(bound,BridgeRuntime.session(),viewSession,gen,generation,bound!=null&&bound.state()==AdbSession.State.CONNECTED&&!isDestroyed()))return true;Ui.message(this,"操作已失效","设备会话或页面已改变，请在当前设备重新选择对象。");return false;}
    private void guard(Runnable r){try{r.run();}catch(Exception e){Ui.message(this,"无法执行",String.valueOf(e.getMessage()));}}
    private interface ScopedJob<T>{T call(OperationScope scope)throws Exception;}
    /** View construction registers only. No device work, progress dialog, or activation is started. */
    private <T> void initialModuleRead(String text,Callable<T> job,Consumer<T> done){
        if(buildingPage==null)throw new IllegalStateException("Missing module view owner");
        buildingPage.ready=false;buildingPage.initialRead=()->work(text,job,done);
    }
    private <T> void work(String text,Callable<T> job,Consumer<T> done){workScoped(text,scope->job.call(),done);}
    /** Detach UI ownership synchronously: a Future cancelled in the queue has no completion callback. */
    private void cancelScopedWork(){
        List<OperationScope> cancelledScopes=new ArrayList<>(scopes);List<Future<?>> cancelledTasks=new ArrayList<>(tasks);List<AppDialog> cancelledDialogs=new ArrayList<>(progressDialogs.values());
        scopes.clear();tasks.clear();progressDialogs.clear();
        for(OperationScope scope:cancelledScopes)scope.cancelAsync(BridgeRuntime.CLOSERS);
        for(Future<?> task:cancelledTasks)if(!task.isDone())task.cancel(true);
        for(AppDialog dialog:cancelledDialogs)if(dialog.isShowing())dialog.dismiss();
    }
    private void finishScopedWork(OperationScope scope,Future<?> task,AppDialog dialog){
        scopes.remove(scope);tasks.remove(task);progressDialogs.remove(scope);if(dialog.isShowing())dialog.dismiss();
    }
    private <T> void workScoped(String text,ScopedJob<T> job,Consumer<T> done){
        final int gen=generation;final AdbSession captured=BridgeRuntime.session();final RetainedModuleState.Snapshot<AdbSession> activation=page>=0?moduleState.snapshot():null;final ModulePage initial=buildingPage;final Object attempt=initial==null?null:initial.beginInitialRead();final OperationScope scope=new OperationScope();scopes.add(scope);
        AppDialog dialog=AppDialog.busy(this,text);progressDialogs.put(scope,dialog);final Future<?>[] handle=new Future<?>[1];
        dialog.setButton(DialogInterface.BUTTON_NEGATIVE,"取消",(d,w)->{scope.cancelAsync(BridgeRuntime.CLOSERS);if(handle[0]!=null)handle[0].cancel(true);finishScopedWork(scope,handle[0],dialog);if(initial!=null)initial.finishInitialRead(attempt,false);Ui.notice(this, text.contains("配对")?"已请求取消。目标可能已保存授权，请在无线调试设置检查或撤销。":"已请求取消。已完成的设备修改不会自动撤销。");});dialog.show();ownDialog(dialog);
        handle[0]=BridgeRuntime.IO.submit(()->{try{scope.checkActive();T value=job.call(scope);BridgeRuntime.UI.post(()->{
            finishScopedWork(scope,handle[0],dialog);boolean valid=!scope.isCancelled()&&!isFinishing()&&!isDestroyed()&&generation==gen&&BridgeRuntime.session()==captured&&(activation==null||moduleState.isCurrent(activation))&&(initial==null||initial.ownsInitialRead(attempt));
            if(valid){try{done.accept(value);if(initial!=null){initial.finishInitialRead(attempt,true);restoreModuleScroll(initial);}}catch(RuntimeException e){if(initial!=null)initial.finishInitialRead(attempt,false);Ui.message(this,"处理结果失败",String.valueOf(e.getMessage()));}}else{if(initial!=null)initial.finishInitialRead(attempt,false);if(value instanceof AutoCloseable){try{((AutoCloseable)value).close();}catch(Exception ignored){}}}if(scope.isCancelled()&&!scope.progressSummary().isEmpty()){String report=text+"\n目标："+(captured==null?"连接/本机":captured.target())+"\n"+scope.progressSummary();if(!isFinishing()&&!isDestroyed()&&generation==gen)Ui.message(this,"取消后的逐项状态",report);else BridgeRuntime.get().report(report);}scope.cancelAsync(BridgeRuntime.CLOSERS);});}
            catch(Exception e){BridgeRuntime.UI.post(()->{boolean currentInitial=initial==null||initial.ownsInitialRead(attempt);if(initial!=null)initial.finishInitialRead(attempt,false);finishScopedWork(scope,handle[0],dialog);if(!scope.isCancelled()&&!isFinishing()&&!isDestroyed()&&generation==gen&&BridgeRuntime.session()==captured&&(activation==null||moduleState.isCurrent(activation))&&currentInitial)Ui.message(this,"操作未完成",String.valueOf(e.getMessage()));if(scope.isCancelled()&&!scope.progressSummary().isEmpty()){String report=text+"\n目标："+(captured==null?"连接/本机":captured.target())+"\n"+scope.progressSummary();if(!isFinishing()&&!isDestroyed()&&generation==gen)Ui.message(this,"取消后的逐项状态",report);else BridgeRuntime.get().report(report);}scope.cancelAsync(BridgeRuntime.CLOSERS);});}});tasks.add(handle[0]);
    }
    static byte[] readAll(InputStream in,int limit)throws IOException{ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] b=new byte[16384];int n;while((n=in.read(b))>=0){if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Cancelled");if(out.size()+n>limit)throw new IOException("数据超过处理上限");out.write(b,0,n);}return out.toByteArray();}
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(data==null)return;
        if(request==13&&result==RESULT_OK){
            if(cachedScreenshot==null){
                Ui.message(this,"截图已失效","页面重建后截图缓存不可用，请重新截图再保存。");return;
            }
            byte[] png=cachedScreenshot;cachedScreenshot=null;
            Uri uri=data.getData();
            work("保存截图",()->{
                try(OutputStream out=getContentResolver().openOutputStream(uri,"wt")){
                    if(out==null)throw new IOException("无法写入所选位置");
                    out.write(png);
                }
                return png.length;
            },n->Ui.message(this,"已保存",human(n)));
            return;
        }
        if(request!=PICK_UPLOAD&&request!=PICK_DOWNLOAD&&request!=PICK_INSTALL)return;
        if(result!=RESULT_OK&&result!=LocalFilesActivity.RESULT_USE_SAF)return;
        if(data.hasExtra(LocalFilesActivity.EXTRA_REQUEST_ID)
                &&!Objects.equals(pendingPickerId,data.getStringExtra(LocalFilesActivity.EXTRA_REQUEST_ID))){
            Ui.message(this,"文件选择已失效","返回结果不属于当前操作，请重新选择。没有执行设备操作。");return;
        }
        AdbSession target=pendingTarget;
        if(target==null||target!=BridgeRuntime.session()||target!=viewSession
                ||pendingPickerGeneration!=generation||target.state()!=AdbSession.State.CONNECTED){
            Ui.message(this,"操作已失效","设备会话或页面已改变，请重新选择文件。没有改用其他设备执行。");return;
        }
        if(result==LocalFilesActivity.RESULT_USE_SAF){systemPicker(request);return;}
        pendingTarget=null;pendingPickerId=null;
        Map<String,String> tokens=sourceTokens(data);
        if(request==PICK_DOWNLOAD){
            Uri tree=data.getData();
            if(tree==null||pendingDownloads==null){Ui.message(this,"未选择目录","请重新选择下载目录。");return;}
            List<SyncClient.Entry> entries=new ArrayList<>(pendingDownloads);
            pendingDownloads=null;
            downloadSelected(target,entries,tree,tokens.get(tree.toString()));
            return;
        }
        List<Uri> uris=new ArrayList<>();
        if(data.getClipData()!=null){
            for(int i=0;i<data.getClipData().getItemCount();i++)uris.add(data.getClipData().getItemAt(i).getUri());
        }else if(data.getData()!=null)uris.add(data.getData());
        if(uris.isEmpty()){Ui.message(this,"未选择文件","选择器未返回有效文件，请重新选择。");return;}
        if(request==PICK_INSTALL)installUris(target,uris,tokens,pendingInstallGeneration);
        else uploadUris(target,pendingRemoteDirectory,uris,tokens);
    }
    private interface TransferWork { void run() throws Exception; }

    private final Runnable transferListener=this::showTransferResult;
    private AppDialog transferResult;
    private void showTransferResult(){
        BridgeRuntime runtime=BridgeRuntime.get();
        if(!resumed||isDestroyed()||isFinishing()||pendingReconnect!=null||!scopes.isEmpty()
                ||transferResult!=null||runtime.transfers.isEmpty())return;
        TransferBatch batch=runtime.transfers.peek();
        transferResult=TransferPanel.result(this,batch,()->{
            if(runtime.transfers.peek()==batch)runtime.transfers.remove();
            transferResult=null;
            BridgeRuntime.UI.post(transferListener);
        });
    }

    private void startTransfer(AdbSession target,TransferBatch batch,TransferWork job,UploadBundle snapshots){
        if(!sameView(target,snapshots==null?generation:snapshots.generation)){
            if(snapshots!=null)snapshots.close();
            return;
        }
        int gen=generation;
        scopes.add(batch.scope);
        TransferPanel panel=new TransferPanel(this,batch);
        BridgeRuntime.IO.execute(()->{
            try{
                batch.scope.own(batch::interrupt);
                batch.bindWorker();
                job.run();
            }catch(Exception failure){
                String reason=batch.scope.isCancelled()?"操作已取消":TransferBatch.reason(failure);
                if(!batch.scope.isCancelled())batch.warning(reason);
                batch.skipRemaining(reason);
            }finally{
                batch.detachWorker();
                if(snapshots!=null)snapshots.close();
                BridgeRuntime.UI.post(()->{
                    batch.scope.cancelAsync(BridgeRuntime.CLOSERS);
                    scopes.remove(batch.scope);
                    panel.dismiss();
                    if(batch.upload&&resumed&&!isDestroyed()&&!isFinishing()&&generation==gen&&page==3
                            &&viewSession==target&&BridgeRuntime.session()==target&&target.state()==AdbSession.State.CONNECTED)
                        showDevice(3);
                    BridgeRuntime runtime=BridgeRuntime.get();
                    runtime.transfers.add(batch);
                    if(runtime.transferListener!=null)runtime.transferListener.run();
                });
            }
        });
    }

    private void downloadSelected(AdbSession target,List<SyncClient.Entry> entries,Uri tree,String token){
        List<String> names=new ArrayList<>();
        for(SyncClient.Entry entry:entries)names.add(entry.name);
        TransferBatch batch=new TransferBatch(false,target.target(),names);
        startTransfer(target,batch,()->{
            boolean local="file".equals(tree.getScheme());
            if(!local&&!Compatibility.supportsDocumentTree())throw new IOException("此 Android 版本不支持系统目录树，请选择本机目录");
            Uri root=local?tree:DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree));
            try(Compatibility.Directory directory=local?Compatibility.bindDirectory(new File(tree.getPath()),token):null){
                FileTransferManager transfer=new FileTransferManager(this,target);
                batch.run(()->target.state()==AdbSession.State.CONNECTED,index->{
                    SyncClient.Entry entry=entries.get(index);
                    try(SyncClient sync=entry.isDirectory?new SyncClient(target,60000):null){
                        downloadEntry(sync,transfer,entry,directory,root,0,batch);
                    }
                });
            }
        },null);
    }

    private void downloadEntry(SyncClient sync,FileTransferManager transfer,SyncClient.Entry entry,
                               Compatibility.Directory local,Uri parent,int depth,TransferBatch batch)throws Exception{
        batch.scope.checkActive();
        if(depth>64)throw new IOException("目录嵌套超过64层");
        batch.preparing(entry.path);
        if(entry.isDirectory){
            Uri dir=local!=null?Uri.withAppendedPath(parent,Uri.encode(entry.name)):
                    DocumentsContract.createDocument(getContentResolver(),parent,DocumentsContract.Document.MIME_TYPE_DIR,entry.name);
            if(dir==null)throw new IOException("无法创建目录");
            try(Compatibility.Directory child=local!=null?local.createDirectory(entry.name):null){
                try{
                    for(SyncClient.Entry item:sync.list(entry.path))downloadEntry(sync,transfer,item,child,dir,depth+1,batch);
                }catch(Exception failure){
                    batch.warning("目录可能仅下载了部分内容，请检查："+dir);
                    throw failure;
                }
            }
            return;
        }
        Uri doc=local!=null?Uri.withAppendedPath(parent,Uri.encode(entry.name)):
                DocumentsContract.createDocument(getContentResolver(),parent,"application/octet-stream",entry.name);
        if(doc==null)throw new IOException("无法创建文件");
        boolean created=false;
        FileTransferManager.Report report;
        try(OutputStream out=local!=null?local.createExclusive(entry.name):getContentResolver().openOutputStream(doc,"wt")){
            if(out==null)throw new IOException("无法写入文件");
            created=true;
            report=transfer.download(entry.path,out,batch::progress);
        }catch(Exception failure){
            if(local!=null){
                if(created)batch.warning("本机部分文件已保留，请检查："+doc.getPath());
            }else try{
                if(!DocumentsContract.deleteDocument(getContentResolver(),doc))batch.warning("本机部分文件清理未确认："+doc);
            }catch(Exception cleanup){batch.warning("本机部分文件清理失败："+doc+" · "+TransferBatch.reason(cleanup));}
            throw failure;
        }
        batch.verified(entry.path,report);
    }
    private String uriName(Uri u){if("file".equals(u.getScheme()))return new File(u.getPath()).getName();try(Cursor c=getContentResolver().query(u,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){if(c!=null&&c.moveToFirst())return c.getString(0);}return "upload-"+System.currentTimeMillis();}
    private static Map<String,String> sourceTokens(Intent result){Map<String,String> tokens=new HashMap<>();ArrayList<String> paths=result.getStringArrayListExtra(LocalFilesActivity.EXTRA_PATHS),values=result.getStringArrayListExtra("local_picker_source_tokens");if(paths!=null&&values!=null&&paths.size()==values.size())for(int i=0;i<paths.size();i++)tokens.put(Uri.fromFile(new File(paths.get(i))).toString(),values.get(i));return Collections.unmodifiableMap(tokens);}
    private File cacheUri(Uri uri)throws IOException{return cacheUri(uri,null);}
    private File cacheUri(Uri uri,String expectedToken)throws IOException{return LocalSnapshot.create(this,uri,expectedToken).file;}
    private final List<UploadBundle> preparedUploads=new ArrayList<>();
    private static final class UploadBundle implements Closeable {
        final AdbSession target;
        final String directory;
        final int generation;
        final List<File> files=new ArrayList<>();
        final List<String> names=new ArrayList<>(),hashes=new ArrayList<>();
        private boolean closed;
        UploadBundle(AdbSession target,String directory,int gen){this.target=target;this.directory=directory;generation=gen;}
        synchronized void add(String name,LocalSnapshot snapshot)throws InterruptedIOException{
            if(closed){
                LocalSnapshot.dispose(snapshot.file);
                throw new InterruptedIOException("上传准备已取消");
            }
            files.add(snapshot.file);names.add(name);hashes.add(snapshot.sha256);
        }
        @Override public synchronized void close(){
            if(closed)return;
            closed=true;
            for(File file:files)LocalSnapshot.dispose(file);
            files.clear();
        }
    }
    private void uploadUris(AdbSession target,String directory,List<Uri> uris,Map<String,String> tokens){
        int gen=generation;
        workScoped("准备上传快照",scope->{
            UploadBundle bundle=scope.own(new UploadBundle(target,directory,gen));
            for(Uri uri:uris){
                scope.checkActive();
                String name=uriName(uri);
                DeviceCommands.childPath(directory,name);
                bundle.add(name,LocalSnapshot.create(this,uri,tokens.get(uri.toString())));
            }
            scope.release(bundle);
            return bundle;
        },bundle->{
            preparedUploads.add(bundle);
            StringBuilder review=new StringBuilder("目标：").append(bundle.target.target()).append("\n目录：").append(bundle.directory);
            for(int i=0;i<bundle.files.size();i++){
                review.append("\n\n").append(bundle.names.get(i)).append(" · ").append(human(bundle.files.get(i).length()))
                        .append("\nSHA256：").append(bundle.hashes.get(i));
            }
            review.append("\n\n上传上述固定快照，排他创建，不覆盖同名文件。提交中断可能留下需检查的部分目标文件。");
            Ui.confirm(this,"上传文件",review.toString(),()->uploadPrepared(bundle),()->{bundle.close();preparedUploads.remove(bundle);});
        });
    }
    private void uploadPrepared(UploadBundle bundle){
        if(!preparedUploads.remove(bundle))return;
        TransferBatch batch=new TransferBatch(true,bundle.target.target(),bundle.names);
        startTransfer(bundle.target,batch,()->{
            FileTransferManager transfer=new FileTransferManager(this,bundle.target);
            batch.run(()->bundle.target.state()==AdbSession.State.CONNECTED,index->{
                String name=bundle.names.get(index);
                File file=bundle.files.get(index);
                LocalSnapshot.verify(file,bundle.hashes.get(index));
                batch.scope.checkActive();
                FileTransferManager.Report report=transfer.upload(file,
                        DeviceCommands.childPath(bundle.directory,name),batch::progress);
                if(!report.sha256.equals(bundle.hashes.get(index)))throw new IOException("上传摘要与已确认快照不符，请核对目标");
                batch.verified(name,report);
            });
        },bundle);
    }
    private final List<InstallBundle> preparedInstalls=new ArrayList<>();
    private static final class InstallBundle implements Closeable {
        final AdbSession target;final int generation;final PackageCommandStrategy.InstallPlan plan;final List<File> files=new ArrayList<>();final List<String> hashes=new ArrayList<>();private boolean closed;String review="";
        InstallBundle(AdbSession target,int generation,PackageCommandStrategy.InstallPlan plan){this.target=target;this.generation=generation;this.plan=plan;}
        synchronized void addSnapshot(LocalSnapshot snapshot)throws IOException{if(closed){LocalSnapshot.dispose(snapshot.file);throw new InterruptedIOException("安装准备已取消");}files.add(snapshot.file);hashes.add(snapshot.sha256);}
        public synchronized void close(){if(closed)return;closed=true;for(File f:files)LocalSnapshot.dispose(f);}
    }
    private void installUris(AdbSession target,List<Uri> uris){installUris(target,uris,Collections.emptyMap(),generation);}
    private void installUris(AdbSession target,List<Uri> uris,Map<String,String> tokens,int gen){if(uris.isEmpty()||!sameView(target,gen))return;
        final List<Uri> selected=Collections.unmodifiableList(new ArrayList<>(uris));
        workScoped("检查所选APK",scope->prepareInstall(target,selected,tokens,gen,null,scope),this::reviewInstall);
    }
    private InstallBundle prepareInstall(AdbSession target,List<Uri> selected,Map<String,String> tokens,int gen,LocalAppSelection localApp,OperationScope scope)throws Exception{
        PackageCommandStrategy.InstallPlan plan=packageStrategy(target).install(selected.size(),0,true);
        scope.checkActive();InstallBundle bundle=scope.own(new InstallBundle(target,gen,plan));
        StringBuilder review=new StringBuilder();
        if(localApp!=null){
            localApp.requireUnchanged(LocalApps.read(getPackageManager(),localApp.packageName));
            review.append("本机应用：").append(localApp.label).append("\n包名：").append(localApp.packageName)
                    .append("\n版本：").append(localApp.versionName).append(" (").append(localApp.versionCode).append(")")
                    .append("\n安装包：基础 APK + ").append(selected.size()-1).append(" 个分包\n\n");
        }
        for(int index=0;index<selected.size();index++){
            scope.checkActive();Uri uri=selected.get(index);String token=tokens.get(uri.toString());
            if(localApp!=null&&(token==null||token.isEmpty()))throw new IOException("本机 APK 身份信息不完整，请重新选择。");
            LocalSnapshot snapshot=LocalSnapshot.create(this,uri,token);File file=snapshot.file;
            bundle.addSnapshot(snapshot);scope.checkActive();
            if(plan.sdk<21&&ApkManifestInspector.isSplit(file))throw new IOException("目标 Android API "+plan.sdk+" 不支持此分包 APK。没有上传或安装；请选择完整的单 APK。");
            PackageInfo pi=getPackageManager().getPackageArchiveInfo(file.getAbsolutePath(),0);
            if(localApp!=null&&index==0){
                if(pi==null)throw new IOException("无法核对本机基础 APK 快照的包名和版本。没有上传或安装，请重试。");
                localApp.requireBaseArchive(pi.packageName,LocalApps.versionCode(pi));
            }
            review.append(uriName(uri)).append(" · ").append(human(file.length())).append('\n');
            if(pi!=null){
                if(localApp!=null)localApp.requireBaseArchive(pi.packageName,LocalApps.versionCode(pi));
                review.append("包名：").append(pi.packageName).append("\n版本：").append(pi.versionName).append(" (").append(LocalApps.versionCode(pi)).append(")\n");
            }else review.append("分包元数据无法单独读取；安装器会验证其签名和格式。\n");
            review.append("SHA256：").append(snapshot.sha256).append("\n\n");
        }
        if(localApp!=null)localApp.requireUnchanged(LocalApps.read(getPackageManager(),localApp.packageName));
        scope.checkActive();bundle.review=review.toString();scope.release(bundle);return bundle;
    }
    private void reviewInstall(InstallBundle bundle){
        if(!sameView(bundle.target,bundle.generation)){bundle.close();return;}
        preparedInstalls.add(bundle);
        Ui.confirm(this,"安装应用","目标："+bundle.target.target()+"\n"+bundle.plan.scopeDescription()+"\n"+bundle.review
                +"\n将安装或更新以上固定快照；应用代码更新可能影响其他已安装用户。分包必须属于同一应用且签名一致。未知应用可能存在安全风险。",
                ()->installPrepared(bundle),()->{bundle.close();preparedInstalls.remove(bundle);});
    }
    private void installPrepared(InstallBundle bundle){final AdbSession target=bundle.target;
        if(!sameView(target,bundle.generation)){bundle.close();preparedInstalls.remove(bundle);return;}
        workScoped("上传并安装APK",scope->{List<String> remotes=new ArrayList<>();Integer installSession=null;ShellClient shell=new ShellClient(target);StringBuilder log=new StringBuilder();boolean success=false;
            try{bundle.plan.requireApkCount(bundle.files.size());for(int check=0;check<bundle.files.size();check++){scope.checkActive();LocalSnapshot.verify(bundle.files.get(check),bundle.hashes.get(check));}int index=0;for(File local:bundle.files){scope.checkActive();String remote="/data/local/tmp/goldenbeetle-install-"+UUID.randomUUID()+"-"+(index++)+".apk";remotes.add(remote);try(InputStream in=new FileInputStream(local);SyncClient sync=new SyncClient(target,60000)){sync.push(remote,in,local.length(),0644,System.currentTimeMillis()/1000,(d,t)->!scope.isCancelled()&&!Thread.currentThread().isInterrupted());}scope.record("上传完成："+local.length()+"字节");}
                if(remotes.size()==1){scope.checkActive();ShellClient.Result r=shell.run(bundle.plan.singleCommand(remotes.get(0)),120000);success=r.success()&&r.text().contains("Success");log.append(r.text()).append(r.error());}
                else{ShellClient.Result created=shell.run(bundle.plan.createCommand(),30000);installSession=DeviceParsers.installSession(created.text());if(installSession==null)throw new IOException("无法创建安装会话："+created.text()+created.error());for(int i=0;i<remotes.size();i++){scope.checkActive();ShellClient.Result wr=shell.run(DeviceCommands.installWrite(installSession,"split"+i+".apk",remotes.get(i)),120000);if(!wr.success()||!wr.text().contains("Success"))throw new IOException(wr.text()+wr.error());}scope.checkActive();ShellClient.Result committed=shell.run(DeviceCommands.installCommit(installSession),120000);success=committed.success()&&committed.text().contains("Success");log.append(committed.text()).append(committed.error());if(success)installSession=null;}
                scope.record(success?"安装器确认成功":"安装未确认成功："+log);
            }catch(Exception e){log.append("安装失败或结果未知：").append(e.getMessage()).append("\n取消发生在提交之后时，应用可能已经安装，请刷新列表核对。\n");scope.record(log.toString());}
            finally{boolean interrupted=Thread.interrupted();try{if(installSession!=null)try{ShellClient.Result r=shell.run(DeviceCommands.installAbandon(installSession),10000);if(!r.success())throw new IOException(r.text()+r.error());}catch(Exception e){String warning="安装会话清理未确认："+installSession+" · "+e.getMessage();log.append(warning).append('\n');scope.record(warning);}for(String remote:remotes)try{ShellClient.Result r=shell.run(DeviceCommands.delete(remote,false),10000);if(!r.success())throw new IOException(r.text()+r.error());}catch(Exception e){String warning="临时APK清理未确认："+remote+" · "+e.getMessage();log.append(warning).append('\n');scope.record(warning);}}finally{bundle.close();if(interrupted)Thread.currentThread().interrupt();}}
            return (success?"安装完成\n":"安装未确认成功\n")+log;
        },report->{preparedInstalls.remove(bundle);showDevice(4);Ui.message(this,"安装结果",report);});
    }
    @Override protected void onResume(){
        super.onResume();resumed=true;
        BridgeRuntime.get().transferListener=transferListener;
        BridgeRuntime.get().observeSessionLoss(sessionLossListener);
        AdbSession session=BridgeRuntime.session();
        boolean selectedHidden=prefs.getBoolean("show_hidden",false);boolean hiddenChanged=selectedHidden!=hidden;hidden=selectedHidden;
        if(page>=0){
            if(viewSession==session&&connectionLost(session))pendingReconnect=session;
            else if(viewSession!=session||(page==3&&hiddenChanged))showDevice(page);
            else if(hiddenChanged)invalidateFileModule();
        }
        if(pendingReconnect!=null){
            if(pendingReconnect==BridgeRuntime.session())offerReconnect(pendingReconnect);
            else {pendingReconnect=null;reconnectPage=null;}
        }
        showTransferResult();
        String reports=BridgeRuntime.get().takeReports();if(!reports.isEmpty())Ui.message(this,"操作结果",reports);
    }
    @Override protected void onPause(){
        resumed=false;
        if(BridgeRuntime.get().transferListener==transferListener)BridgeRuntime.get().transferListener=null;
        BridgeRuntime.get().stopObservingSessionLoss(sessionLossListener);
        if(reconnectDialog!=null){
            reconnectDialog.dismiss();
            reconnectDialog=null;
        }
        super.onPause();
    }
    @Override public void onBackPressed(){if(page==3&&!"/sdcard".equals(path)&&!"/".equals(path)){path=parent(path);showDevice(3);}else if(page>=0)showConnections();else super.onBackPressed();}
    @Override protected void onDestroy(){if(transferResult!=null)transferResult.dismiss();generation++;moduleState.invalidate();if(modulePager!=null)modulePager.dispose();for(Dialog dialog:new ArrayList<>(ownedDialogs))if(dialog.isShowing())dialog.cancel();ownedDialogs.clear();closeTerminal();terminalExecutor.shutdownNow();for(UploadBundle bundle:preparedUploads)bundle.close();preparedUploads.clear();for(InstallBundle b:preparedInstalls)b.close();preparedInstalls.clear();cancelScopedWork();try{unregisterReceiver(usbReceiver);}catch(Exception ignored){}super.onDestroy();}
}
