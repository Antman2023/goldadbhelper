package io.github.devicebridge.android;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Full-screen local picker, styled from the original app's icon/name/package row hierarchy. */
final class LocalAppPickerDialog extends Dialog {
    private final Activity activity;
    private final BooleanSupplier validTarget;
    private final Consumer<String> choose;
    private final Runnable help;
    private final int surface, primary, secondary, line, accent, selectedSurface;
    private final ExecutorService workers = Executors.newFixedThreadPool(2);
    private final List<LocalApps.Entry> all = new ArrayList<>(), shown = new ArrayList<>();
    private final Set<String> loadingIcons = new HashSet<>();
    private final LruCache<String, Bitmap> icons = new LruCache<String, Bitmap>(2 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) { return value.getAllocationByteCount(); }
    };
    private final Adapter adapter = new Adapter();
    private Future<?> query;
    private int epoch;
    private boolean closed, loading;
    private String failure = "", selectedPackage;
    private LocalApps.Entry selectedEntry;
    private InputField search;
    private TextView count, emptyTitle, emptyDetail, selectedLabel, selectedDetail;
    private ScrollView emptyState;
    private MeterView progress;
    private ActionButton retry, confirm, inlineConfirm;
    private ListView list;
    private Dialog details;

    LocalAppPickerDialog(Activity activity, BooleanSupplier validTarget, Consumer<String> choose, Runnable help) {
        super(activity, R.style.AppTheme);
        this.activity = activity; this.validTarget = validTarget; this.choose = choose; this.help = help;
        surface = Ui.surface(activity);
        primary = Ui.ink(activity); secondary = Ui.muted(activity);
        line = Ui.line(activity); accent = Ui.accent(activity);
        selectedSurface = Ui.selected(activity);
    }
    /** Use the actual inset-adjusted height: a landscape keyboard can leave just 134dp. */
    private final class PickerLayout extends LinearLayout {
        final LinearLayout toolbar = Ui.row(getContext()), footer = Ui.row(getContext());
        final View footerLine = divider();
        final IconView shortBack = new IconView(getContext(), IconView.Kind.BACK, primary,
                "返回应用管理", LocalAppPickerDialog.this::cancel);
        final IconView searchIcon = new IconView(getContext(), IconView.Kind.SEARCH, secondary, null, null);

        PickerLayout() {
            super(LocalAppPickerDialog.this.getContext());
            setOrientation(VERTICAL);
        }

        @Override protected void onMeasure(int width, int height) {
            int available = MeasureSpec.getSize(height) - getPaddingTop() - getPaddingBottom();
            boolean compact = MeasureSpec.getMode(height) != MeasureSpec.UNSPECIFIED && available < dp(288);
            int room = MeasureSpec.getSize(width) - getPaddingLeft() - getPaddingRight();
            boolean narrow = room < dp(330);
            boolean inline = compact && (!narrow || available < dp(196));
            int normal = compact ? GONE : VISIBLE;
            toolbar.setVisibility(normal);
            searchIcon.setVisibility(normal);
            count.setVisibility(normal);
            footerLine.setVisibility(inline ? GONE : VISIBLE);
            footer.setVisibility(inline ? GONE : VISIBLE);
            shortBack.setVisibility(compact && !(inline && narrow) ? VISIBLE : GONE);
            inlineConfirm.setVisibility(inline ? VISIBLE : GONE);
            super.onMeasure(width, height);
        }
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);requestWindowFeature(Window.FEATURE_NO_TITLE);
        PickerLayout root = new PickerLayout();
        root.setBackgroundColor(surface);
        root.setFocusableInTouchMode(true);
        LinearLayout toolbar = root.toolbar;
        IconView back = new IconView(getContext(), IconView.Kind.BACK, primary, "返回应用管理", this::cancel);
        toolbar.addView(back, new LinearLayout.LayoutParams(dp(52), dp(56)));
        TextView title = Ui.toolbarTitle(getContext(), "本机应用", "应用", 20);
        toolbar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        TextView permissions = action("权限说明", "查看本机应用权限说明");permissions.setTextSize(13);
        permissions.setPadding(dp(12), 0, dp(16), 0);permissions.setTextColor(accent);
        permissions.setOnClickListener(v -> { if (validTarget.getAsBoolean()) { dismiss();help.run(); } });
        toolbar.addView(permissions, new LinearLayout.LayoutParams(-2, dp(56)));root.addView(toolbar);

        LinearLayout searchBox = new LinearLayout(getContext());searchBox.setGravity(Gravity.CENTER_VERTICAL);
        searchBox.setBackground(Ui.rounded(Ui.raised(activity), dp(13)));
        searchBox.addView(root.searchIcon, new LinearLayout.LayoutParams(dp(44), dp(48)));
        searchBox.addView(root.shortBack, new LinearLayout.LayoutParams(dp(48), dp(48)));
        search = Ui.edit(getContext(), Ui.compactText(activity) ? "名称或包名" : "搜索应用名称或包名");
        search.inSearchBar();
        search.setOnFocusChangeListener((view, focused) -> searchBox.setBackground(focused
                ? Ui.outline(activity, surface, 13, accent, 2) : Ui.rounded(Ui.raised(activity), dp(13))));
        search.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        search.setOnEditorActionListener((v, action, event) -> {
            if (action != android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) return false;
            hideKeyboard();
            return true;
        });
        searchBox.addView(search, new LinearLayout.LayoutParams(0, -2, 1));
        IconView clear = new IconView(getContext(), IconView.Kind.CLOSE, secondary, "清除搜索", () -> search.setText(""));
        searchBox.addView(clear, new LinearLayout.LayoutParams(dp(48), dp(48)));
        LinearLayout searchRow = Ui.row(getContext());
        Ui.expanded(searchRow, searchBox);
        inlineConfirm = prepareButton(Ui.compactText(activity) ? "准备" : "准备安装");
        LinearLayout.LayoutParams inlineSize = new LinearLayout.LayoutParams(-2, -2);
        inlineSize.leftMargin = dp(8);
        searchRow.addView(inlineConfirm, inlineSize);
        LinearLayout.LayoutParams searchParams = new LinearLayout.LayoutParams(-1, -2);
        searchParams.setMargins(dp(16), dp(4), dp(16), dp(8));
        root.addView(searchRow, searchParams);
        count = text("正在读取本机应用…", 12, secondary);count.setPadding(dp(18), dp(2), dp(16), dp(10));root.addView(count);
        root.addView(divider());

        FrameLayout body = new FrameLayout(getContext());root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        list = new ListView(getContext());Ui.prepareList(list);list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> select(shown.get(position)));
        list.setOnItemLongClickListener((parent, view, position, id) -> { showDetails(shown.get(position));return true; });
        body.addView(list, new FrameLayout.LayoutParams(-1, -1));
        emptyState = new ScrollView(getContext());
        emptyState.setFillViewport(true);
        LinearLayout empty = column();
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(dp(22), dp(10), dp(22), dp(10));
        emptyState.addView(empty);
        progress = new MeterView(getContext());empty.addView(progress, new LinearLayout.LayoutParams(dp(128), dp(12)));
        emptyTitle = text("正在读取应用", 18, primary);emptyTitle.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams heading = new LinearLayout.LayoutParams(-1, -2);heading.topMargin = dp(18);empty.addView(emptyTitle, heading);
        emptyDetail = text("应用列表仅在本机处理", 14, secondary);emptyDetail.setGravity(Gravity.CENTER);
        emptyDetail.setLineSpacing(dp(3), 1);LinearLayout.LayoutParams description = new LinearLayout.LayoutParams(-1, -2);
        description.topMargin = dp(8);empty.addView(emptyDetail, description);
        retry = button("重新读取");retry.setOnClickListener(v -> load());
        LinearLayout.LayoutParams retryParams = new LinearLayout.LayoutParams(-2, -2);retryParams.topMargin = dp(20);
        empty.addView(retry, retryParams);body.addView(emptyState, new FrameLayout.LayoutParams(-1, -1));

        root.addView(root.footerLine);
        LinearLayout footer = root.footer;
        footer.setPadding(dp(16), dp(12), dp(16), dp(12));LinearLayout selectedText = column();
        selectedLabel = text("请选择一个应用", 14, primary);selectedLabel.setMaxLines(2);selectedLabel.setEllipsize(TextUtils.TruncateAt.END);
        selectedDetail = text("长按可查看完整名称与包名", 12, secondary);selectedDetail.setSingleLine(true);selectedDetail.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        selectedText.addView(selectedLabel);selectedText.addView(selectedDetail);footer.addView(selectedText, new LinearLayout.LayoutParams(0, -2, 1));
        confirm = prepareButton("准备安装");
        LinearLayout.LayoutParams confirmParams = new LinearLayout.LayoutParams(-2, -2);
        confirmParams.leftMargin = dp(12);
        footer.addView(confirm, confirmParams);
        root.addView(footer);
        Compatibility.inset(root);
        setContentView(root);
        Window window = getWindow();if(window!=null){window.setLayout(-1,-1);window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE|WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);}
        search.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int st,int c,int a){}public void onTextChanged(CharSequence s,int st,int before,int count){filter();}public void afterTextChanged(Editable s){}});
        root.requestFocus();load();
    }
    private ActionButton prepareButton(String label) {
        ActionButton action = Ui.button(getContext(), label, () -> {
            if (selectedPackage == null || !validTarget.getAsBoolean()) return;
            String pkg = selectedPackage;
            dismiss();
            choose.accept(pkg);
        }).primary();
        action.setContentDescription("准备安装");
        action.setTextSize(14);
        action.setEnabled(false);
        return action;
    }

    private void hideKeyboard() {
        android.view.inputmethod.InputMethodManager ime = (android.view.inputmethod.InputMethodManager)
                activity.getSystemService(Activity.INPUT_METHOD_SERVICE);
        if (ime != null) ime.hideSoftInputFromWindow(search.getWindowToken(), 0);
    }

    private void load() {
        if(closed)return;if(query!=null)query.cancel(true);final int request=++epoch;
        loading=true;failure="";all.clear();shown.clear();selectedPackage=null;selectedEntry=null;
        icons.evictAll();loadingIcons.clear();updateSelection();filter();
        query=workers.submit(()->{
            try{LocalApps.Catalog result=LocalApps.load(activity.getPackageManager());
                activity.runOnUiThread(()->{if(closed||request!=epoch)return;loading=false;failure=result.failure;all.addAll(result.entries);filter();});
            }catch(java.io.InterruptedIOException cancelled){Thread.currentThread().interrupt();}
        });
    }
    private void filter() {
        if(search==null)return;String term=search.getText().toString().trim().toLowerCase(Locale.ROOT);shown.clear();
        shown.addAll(LocalApps.filter(all,term));
        adapter.notifyDataSetChanged();count.setText(loading?"正在读取本机应用…":failure.isEmpty()
                ?(term.isEmpty()?"共 "+all.size()+" 个应用": "匹配 "+shown.size()+" / "+all.size()+" 个应用")
                :"读取失败 · 可重试或查看权限说明");
        boolean noItems=loading||shown.isEmpty();emptyState.setVisibility(noItems?View.VISIBLE:View.GONE);list.setVisibility(noItems?View.GONE:View.VISIBLE);
        progress.setVisibility(loading?View.VISIBLE:View.GONE);retry.setVisibility(!loading&&(all.isEmpty()||!failure.isEmpty())?View.VISIBLE:View.GONE);
        emptyTitle.setText(loading?"正在读取应用":!failure.isEmpty()?"暂时无法读取":all.isEmpty()?"未读取到本机应用":"没有匹配的应用");
        emptyDetail.setText(loading?"应用列表仅在本机处理":!failure.isEmpty()?failure:all.isEmpty()
                ?"系统返回空列表。可重新读取，或在右上角查看权限说明。":"试试应用名称或包名的其他关键词");
    }
    private void select(LocalApps.Entry entry) {
        selectedEntry = entry;
        selectedPackage = entry.packageName;
        updateSelection();
        adapter.notifyDataSetChanged();
        if (search.hasFocus()) hideKeyboard();
    }
    private void updateSelection(){
        selectedLabel.setText(selectedEntry==null?"请选择应用":"已选 "+selectedEntry.label);
        selectedDetail.setText(selectedEntry==null?(Ui.compactText(activity)?"长按看详情":"长按可查看完整名称与包名"):selectedEntry.packageName);
        confirm.setEnabled(selectedEntry!=null);
        inlineConfirm.setEnabled(selectedEntry!=null);
        inlineConfirm.setContentDescription(selectedEntry == null ? "准备安装" : "准备安装 " + selectedEntry.label);
    }
    private void showDetails(LocalApps.Entry entry){
        TextView full=text(entry.label+"\n\n"+entry.packageName,16,primary);full.setTextIsSelectable(true);full.setPadding(dp(24),dp(16),dp(24),dp(16));
        details=new AppDialog.Builder(getContext()).setTitle("应用信息").setView(full).setNegativeButton("关闭",null)
                .setPositiveButton("选择此应用",(d,w)->select(entry)).show();
    }
    @Override protected void onStop(){
        closed=true;epoch++;if(query!=null)query.cancel(true);workers.shutdownNow();icons.evictAll();loadingIcons.clear();
        if(details!=null)details.dismiss();super.onStop();
    }
    private LinearLayout column(){LinearLayout view=new LinearLayout(getContext());view.setOrientation(LinearLayout.VERTICAL);return view;}
    private TextView text(String value,int size,int color){TextView view=new TextView(getContext());view.setText(value);view.setTextSize(size);view.setTextColor(color);return view;}
    private TextView action(String value,String description){TextView view=text(value,18,primary);view.setGravity(Gravity.CENTER);view.setContentDescription(description);view.setBackground(Compatibility.ripple(Ui.rippleColor(activity),null,null));return view;}
    private ActionButton button(String value){return Ui.button(getContext(),value,()->{});}
    private View divider(){View view=new View(getContext());view.setBackgroundColor(line);view.setLayoutParams(new LinearLayout.LayoutParams(-1,Math.max(1,dp(.5f))));return view;}
    private int dp(float value){return Math.round(activity.getResources().getDisplayMetrics().density*value);}

    private final class Adapter extends BaseAdapter {
        public int getCount(){return shown.size();}public Object getItem(int position){return shown.get(position);}public long getItemId(int position){return position;}
        public View getView(int position,View old,ViewGroup parent){
            Row row=old instanceof Row?(Row)old:new Row();LocalApps.Entry entry=shown.get(position);
            boolean selected=entry.packageName.equals(selectedPackage);row.name.setText(entry.label);row.packageName.setText(entry.packageName);
            row.setBackground(Compatibility.ripple(Ui.rippleColor(activity),new ColorDrawable(selected?selectedSurface:surface),null));
            row.indicator.selected=selected;row.indicator.invalidate();row.icon.bind(icons.get(entry.packageName),false,false,true);
            if(icons.get(entry.packageName)==null){loadIcon(entry.packageName);}
            row.setContentDescription(entry.label+"，"+entry.packageName+(selected?"，已选择":"，未选择")+"。长按查看完整信息");row.setSelected(selected);return row;
        }
    }
    private final class Row extends LinearLayout {
        final TextView name,packageName;final AppEntryAdapter.AppIcon icon;final Indicator indicator;
        Row(){super(LocalAppPickerDialog.this.getContext());setOrientation(VERTICAL);setLayoutParams(new AbsListView.LayoutParams(-1,-2));setMinimumHeight(dp(74));
            LinearLayout content=new LinearLayout(getContext());content.setGravity(Gravity.CENTER_VERTICAL);content.setPadding(dp(16),dp(13),dp(16),dp(13));
            icon=new AppEntryAdapter.AppIcon(getContext());content.addView(icon,new LinearLayout.LayoutParams(dp(42),dp(42)));
            LinearLayout labels=column();name=text("",16,primary);name.setMaxLines(2);name.setEllipsize(TextUtils.TruncateAt.END);name.setLineSpacing(0,1.05f);
            packageName=text("",12,secondary);packageName.setSingleLine(true);packageName.setEllipsize(TextUtils.TruncateAt.MIDDLE);packageName.setPadding(0,dp(3),0,0);
            labels.addView(name);labels.addView(packageName);LinearLayout.LayoutParams labelParams=new LinearLayout.LayoutParams(0,-2,1);labelParams.leftMargin=dp(16);labelParams.rightMargin=dp(12);content.addView(labels,labelParams);
            indicator=new Indicator();content.addView(indicator,new LinearLayout.LayoutParams(dp(22),dp(22)));addView(content,new LinearLayout.LayoutParams(-1,-2));
            View rule=divider();LinearLayout.LayoutParams ruleParams=new LinearLayout.LayoutParams(-1,Math.max(1,dp(.5f)));ruleParams.leftMargin=dp(74);ruleParams.rightMargin=dp(16);addView(rule,ruleParams);
        }
    }
    private final class Indicator extends View {
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);boolean selected;
        Indicator(){super(LocalAppPickerDialog.this.getContext());}
        @Override protected void onDraw(Canvas canvas){super.onDraw(canvas);float x=getWidth()/2f,y=getHeight()/2f,r=dp(9);paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(dp(1.5f));paint.setColor(selected?accent:secondary);canvas.drawCircle(x,y,r,paint);if(selected){paint.setStyle(Paint.Style.FILL);canvas.drawCircle(x,y,dp(5),paint);}}
    }
    private void loadIcon(String packageName){
        if(closed||!loadingIcons.add(packageName))return;final int request=epoch;
        workers.submit(()->{
            Bitmap result=null;
            try{if(Thread.currentThread().isInterrupted())return;Drawable drawable=activity.getPackageManager().getApplicationIcon(packageName);
                int size=Math.max(42,Math.min(128,dp(42)));result=Bitmap.createBitmap(size,size,Bitmap.Config.ARGB_8888);
                drawable.setBounds(0,0,size,size);drawable.draw(new Canvas(result));
            }catch(android.content.pm.PackageManager.NameNotFoundException|RuntimeException unavailable){}
            catch(OutOfMemoryError lowMemory){}
            final Bitmap bitmap=result;activity.runOnUiThread(()->{if(closed||request!=epoch)return;if(bitmap!=null){icons.put(packageName,bitmap);loadingIcons.remove(packageName);}adapter.notifyDataSetChanged();});
        });
    }
}
