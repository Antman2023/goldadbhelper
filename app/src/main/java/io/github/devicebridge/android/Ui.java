package io.github.devicebridge.android;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

final class Ui {
    /** The Activity closes owned windows before Android tears down its window token. */
    interface DialogOwner { void ownDialog(Dialog dialog); }
    static <T extends Dialog> T own(Context context,T dialog) {
        if (context instanceof DialogOwner) ((DialogOwner)context).ownDialog(dialog);
        return dialog;
    }

    static int color(Context c,int id){return c.getResources().getColor(id);}
    static boolean dark(Context c){
        return (c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }
    static int ink(Context c){return color(c,R.color.ui_ink);}
    static int muted(Context c){return color(c,R.color.ui_muted);}
    static int accent(Context c){return color(c,R.color.ui_accent);}
    static int page(Context c){return color(c,R.color.ui_page);}
    static int surface(Context c){return color(c,R.color.ui_surface);}
    static int raised(Context c){return color(c,R.color.ui_raised);}
    static int line(Context c){return color(c,R.color.ui_divider);}
    static int selected(Context c){return color(c,R.color.ui_selected);}
    static int rippleColor(Context c){return color(c,R.color.ui_ripple);}
    static int dp(Context c,float v){return (int)(c.getResources().getDisplayMetrics().density*v+.5f);}
    static boolean compactText(Context context) {
        android.content.res.Configuration config = context.getResources().getConfiguration();
        return config.screenWidthDp < 310 * config.fontScale;
    }

    static LinearLayout col(Context c){LinearLayout v=new LinearLayout(c);v.setOrientation(LinearLayout.VERTICAL);return v;}
    static LinearLayout row(Context c){LinearLayout v=new LinearLayout(c);v.setOrientation(LinearLayout.HORIZONTAL);v.setGravity(Gravity.CENTER_VERTICAL);return v;}
    static void expanded(LinearLayout row,View v){row.addView(v,new LinearLayout.LayoutParams(0,-2,1));}
    static void fill(LinearLayout col,View v){col.addView(v,new LinearLayout.LayoutParams(-1,0,1));}
    static void inset(Activity a,View root){Compatibility.inset(root);}

    static void centerColumn(android.widget.ScrollView scroll, LinearLayout column) {
        Context c = scroll.getContext();
        FrameLayout bounds = new FrameLayout(c) {
            @Override protected void onMeasure(int width, int height) {
                int limit = Math.min(dp(c, 600), MeasureSpec.getSize(width));
                super.onMeasure(MeasureSpec.makeMeasureSpec(limit, MeasureSpec.EXACTLY), height);
            }
        };
        bounds.addView(column, new FrameLayout.LayoutParams(-1, -2));
        scroll.addView(bounds, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_HORIZONTAL));
    }

    static void block(LinearLayout parent, View view, int space) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(parent.getContext(), space);
        parent.addView(view, params);
    }

    static LinearLayout card(Context context, int padding) {
        LinearLayout view = col(context);
        view.setBackground(outline(context, surface(context), 18, line(context), 1));
        int inset = dp(context, padding);
        view.setPadding(inset, inset, inset, inset);
        return view;
    }

    static TextView label(Context c, CharSequence text, int sp, int color) {
        TextView v = new TextView(c);
        v.setText(text);
        v.setTextSize(sp);
        v.setTextColor(color);
        return v;
    }

    static TextView text(Context c, String s, int sp) {
        TextView v = label(c, s, sp, ink(c));
        v.setPadding(dp(c,16),dp(c,10),dp(c,16),dp(c,10));
        return v;
    }

    static TextView heading(Context c, String text, int size) {
        TextView view = label(c, text, size, ink(c));
        view.setTypeface(Typeface.DEFAULT_BOLD);
        return view;
    }

    /** Keep the full spoken name when controls on either side leave only room for the short name. */
    static TextView toolbarTitle(Context c, String title, String shortName, int size) {
        TextView view = new TextView(c, null, 0) {
            @Override protected void onMeasure(int width, int height) {
                int space = MeasureSpec.getSize(width) - getPaddingLeft() - getPaddingRight();
                boolean fits = MeasureSpec.getMode(width) == MeasureSpec.UNSPECIFIED ||
                        getPaint().measureText(title) <= space;
                String label = fits ? title : shortName;
                if (!label.contentEquals(getText())) setText(label);
                super.onMeasure(width, height);
            }
        };
        view.setText(title);
        view.setTextSize(size);
        view.setTypeface(Typeface.DEFAULT_BOLD);
        view.setTextColor(ink(c));
        view.setContentDescription(title);
        view.setSingleLine(true);
        view.setEllipsize(android.text.TextUtils.TruncateAt.END);
        return view;
    }

    static ActionButton button(Context c, String s, Runnable action) {
        return new ActionButton(c, s, action);
    }

    static InputField edit(Context c, String hint) {
        return new InputField(c, hint);
    }

    static void notice(Activity activity, String text) {
        if (activity.isFinishing() || activity.isDestroyed()) {
            BridgeRuntime.get().report(text);
            return;
        }
        notice(activity.getWindow().getDecorView(), text);
    }

    static void notice(View decor, CharSequence text) {
        if (!(decor instanceof FrameLayout)) return;
        FrameLayout overlay = (FrameLayout) decor;
        Context c = decor.getContext();
        View old = overlay.findViewById(R.id.notice);
        if (old != null) overlay.removeView(old);
        TextView view = label(c, text, 14, surface(c));
        view.setId(R.id.notice);
        view.setGravity(Gravity.CENTER);
        view.setMaxWidth(dp(c, 420));
        view.setBackground(rounded(ink(c), dp(c, 16)));
        view.setPadding(dp(c, 18), dp(c, 12), dp(c, 18), dp(c, 12));
        view.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lp.setMargins(dp(c, 16), 0, dp(c, 16), dp(c, 76));
        overlay.addView(view, lp);
        view.postDelayed(() -> overlay.removeView(view), text.length() > 14 ? 4200 : 2200);
    }

    static void message(Context c, String title, String message) {
        new AppDialog.Builder(c).setTitle(title).setMessage(message).setPositiveButton("确定", null).show();
    }
    static void confirm(Context c,String title,String message,Runnable action,Runnable cancelled){
        final boolean[] resolved={false};
        Runnable reject=()->{if(!resolved[0]){resolved[0]=true;cancelled.run();}};
        new AppDialog.Builder(c).setTitle(title).setMessage(message)
                .setNegativeButton("取消",(d,w)->reject.run()).setOnCancelListener(d->reject.run())
                .setPositiveButton("确认",(d,w)->{if(!resolved[0]){resolved[0]=true;action.run();}}).show();
    }
    static void confirm(Context c,String title,String message,Runnable action){confirm(c,title,message,action,()->{});}
    interface Input {void accept(String text);}
    static void prompt(Context c, String title, String value, Input action) {
        InputField field = edit(c, title);
        field.setText(value);
        field.setSelection(field.length());
        LinearLayout form = col(c);
        form.setPadding(dp(c, 18), dp(c, 4), dp(c, 18), dp(c, 6));
        form.addView(field);
        AppDialog dialog = new AppDialog.Builder(c).setTitle(title).setView(form)
                .setNegativeButton("取消", null).setPositiveButton("确定", null).create();
        dialog.getButton(Dialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (field.getText().toString().trim().isEmpty()) { field.invalid("不能为空"); return; }
            dialog.dismiss();
            action.accept(field.getText().toString());
        });
        dialog.show();
    }

    static void prepareList(android.widget.ListView list) {
        list.setDivider(null);
        list.setDividerHeight(0);
        StateListDrawable selector = new StateListDrawable();
        selector.addState(new int[]{android.R.attr.state_pressed},
                new android.graphics.drawable.ColorDrawable(rippleColor(list.getContext())));
        selector.addState(new int[]{android.R.attr.state_focused},
                outline(list.getContext(), 0, 10, accent(list.getContext()), 2));
        selector.addState(new int[]{}, new android.graphics.drawable.ColorDrawable(0));
        list.setSelector(selector);
        list.setDrawSelectorOnTop(true);
        list.setCacheColorHint(0);
    }

    static View divider(Context c) {
        View v = new View(c);
        v.setBackgroundColor(line(c));
        v.setLayoutParams(new LinearLayout.LayoutParams(-1, 1));
        return v;
    }
    static GradientDrawable rounded(int color,int radius){GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(radius);return d;}

    static GradientDrawable outline(Context c, int fill, int radius, int color, int stroke) {
        GradientDrawable d = rounded(fill, dp(c, radius));
        d.setStroke(stroke == 1 ? 1 : dp(c, stroke), color);
        return d;
    }

    static Drawable touch(Context c, int color, int radius) {
        int r = dp(c, radius);
        return Compatibility.ripple(rippleColor(c), rounded(color, r), rounded(0xffffffff, r));
    }

    static Drawable rowBackground(Context c, boolean checked) {
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_selected}, outline(c, selected(c), 12, accent(c), 1));
        states.addState(new int[]{}, touch(c, checked ? selected(c) : 0, 12));
        return states;
    }
}
