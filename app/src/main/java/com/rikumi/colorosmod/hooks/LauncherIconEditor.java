package com.rikumi.colorosmod.hooks;

import android.app.Dialog;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.ArrayAdapter;
import android.widget.BaseAdapter;
import android.widget.Checkable;
import android.widget.ListView;
import android.widget.PopupWindow;
import android.view.LayoutInflater;
import com.rikumi.colorosmod.xposed.XposedHelpers;
import android.widget.EditText;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

final class LauncherIconEditor {
    interface FileChooser {
        void choose(java.util.function.Consumer<android.net.Uri> result);
        void cancel();
    }
    interface Selection { void select(String pack, String drawable, Bitmap bitmap); }
    private final Context ctx;
    private final ColorOsIconPackCatalog catalog;
    private final FileChooser files;
    private final BiConsumer<String, Throwable> log;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newFixedThreadPool(2);
    private final ExecutorService images = new ThreadPoolExecutor(2, 2, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(32), new ThreadPoolExecutor.DiscardOldestPolicy());
    private final int foreground, muted, background;
    private Dialog activePicker;
    private PopupWindow packPopup;
    private boolean closed;
    private final LauncherIconEditorContour contours = new LauncherIconEditorContour();

    LauncherIconEditor(Context ctx, ColorOsIconPackCatalog catalog, BiConsumer<String, Throwable> log, FileChooser files) {
        this.ctx = ctx; this.catalog = catalog; this.log = log; this.files = files;
        boolean dark = (ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        background = dark ? Color.BLACK : Color.WHITE;
        foreground = dark ? Color.WHITE : Color.BLACK;
        muted = themeColor("couiColorLabelSecondary", android.R.attr.textColorSecondary, dark ? 0x99FFFFFF : 0x99000000);
    }

    void show(String component, String previousPack, Selection selection) {
        worker.execute(() -> {
            try {
                List<ColorOsIconPackCatalog.Pack> packs = catalog.packs(ctx);
                main.post(() -> {
                    if (closed) return;
                    if (packs.isEmpty()) {
                        Toast.makeText(ctx, string(com.rikumi.colorosmod.R.string.icon_editor_no_packs), Toast.LENGTH_SHORT).show();
                        dismiss(); return;
                    }
                    try { picker(packs, component, previousPack, selection); }
                    catch (Exception error) { error(string(com.rikumi.colorosmod.R.string.icon_editor_open_error), error); dismiss(); }
                });
            } catch (Exception error) { error(string(com.rikumi.colorosmod.R.string.icon_editor_pack_error), error); }
        });
    }

    private void picker(List<ColorOsIconPackCatalog.Pack> available, String applicationComponent, String previousPack, Selection selection) throws ReflectiveOperationException, android.content.pm.PackageManager.NameNotFoundException {
        Dialog dialog = new Dialog(ctx);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout root = column();
        root.setFocusableInTouchMode(true);
        root.setBackgroundColor(background);
        View toolbar = component("toolbar.COUIToolbar", View.class);
        XposedHelpers.callMethod(toolbar, "setTitle", string(com.rikumi.colorosmod.R.string.icon_editor_choose));
        XposedHelpers.callMethod(toolbar, "setTitleTextColor", foreground);
        int back = resource("coui_back_arrow", "drawable");
        if (back == 0) throw new IllegalStateException("Missing COUI back icon");
        XposedHelpers.callMethod(toolbar, "setNavigationIcon", ctx.getDrawable(back));
        XposedHelpers.callMethod(toolbar, "setNavigationContentDescription", ctx.getText(android.R.string.cancel));
        toolbar.setMinimumHeight(dp(56));
        XposedHelpers.callMethod(toolbar, "setNavigationOnClickListener", (View.OnClickListener) view -> dialog.dismiss());
        toolbar.setBackgroundColor(background);
        root.addView(toolbar, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout body = column();
        body.setPadding(dp(12), 0, dp(12), dp(8));
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout packRow = new LinearLayout(ctx);
        packRow.setGravity(Gravity.CENTER_VERTICAL);
        packRow.setMinimumHeight(dp(56));
        packRow.setPadding(0, dp(4), 0, dp(4));
        packRow.setClipChildren(false);
        packRow.setClipToPadding(false);
        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(-1, -2);
        rowParams.leftMargin = dp(16); rowParams.rightMargin = dp(16);
        body.addView(packRow, rowParams);
        TextView packs = component("textview.COUITextView", TextView.class);
        packs.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        packs.setSingleLine(true);
        packs.setEllipsize(android.text.TextUtils.TruncateAt.END);
        packs.setMinimumHeight(dp(48));
        packs.setTextColor(foreground);
        packs.setTextSize(16);
        packs.setPaddingRelative(dp(16), 0, dp(16), 0);
        int selector = resource("coui_list_selector_background", "drawable");
        if (selector != 0) packs.setBackgroundResource(selector);
        int arrow = resource("ic_arrow_down_24dp", "drawable");
        if (arrow != 0) {
            android.graphics.drawable.Drawable drawable = ctx.getDrawable(arrow).mutate();
            drawable.setTint(foreground); drawable.setBounds(0, 0, dp(24), dp(24));
            packs.setCompoundDrawablesRelative(null, null, drawable, null);
            packs.setCompoundDrawablePadding(dp(8));
        }
        LinearLayout.LayoutParams packParams = new LinearLayout.LayoutParams(0, -2, 1);
        packParams.setMarginStart(-dp(16));
        packRow.addView(packs, packParams);
        TextView applyMask = component("checkbox.COUICheckBox", TextView.class);
        applyMask.setText(string(com.rikumi.colorosmod.R.string.icon_editor_mask));
        applyMask.setTextColor(foreground);
        applyMask.setTextSize(14);
        applyMask.setMaxLines(1);
        applyMask.setEllipsize(android.text.TextUtils.TruncateAt.END);
        applyMask.setMinimumHeight(dp(48));
        applyMask.setGravity(Gravity.CENTER_VERTICAL);
        applyMask.setPaddingRelative(0, dp(6), 0, dp(6));
        ((Checkable) applyMask).setChecked(true);
        android.view.Menu menu = (android.view.Menu) XposedHelpers.callMethod(toolbar, "getMenu");
        android.view.MenuItem importFile = menu.add(android.view.Menu.NONE, 0x434946, android.view.Menu.NONE,
                string(com.rikumi.colorosmod.R.string.icon_editor_choose_file));
        android.graphics.drawable.Drawable folder = ctx.createPackageContext("com.rikumi.colorosmod", 0)
                .getDrawable(com.rikumi.colorosmod.R.drawable.icon_editor_coui_folder).mutate();
        folder.setTint(foreground);
        importFile.setIcon(folder);
        importFile.setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_ALWAYS);
        importFile.setOnMenuItemClickListener(item -> {
            if (closed) return true;
            Toast.makeText(ctx, string(com.rikumi.colorosmod.R.string.icon_editor_file_advice), Toast.LENGTH_SHORT).show();
            importFile.setEnabled(false);
            try {
                files.choose(uri -> {
                    if (closed) return;
                    if (uri == null) { importFile.setEnabled(true); return; }
                    boolean mask = ((Checkable) applyMask).isChecked();
                    worker.execute(() -> {
                        try {
                            Bitmap decoded = android.graphics.ImageDecoder.decodeBitmap(
                                    android.graphics.ImageDecoder.createSource(ctx.getContentResolver(), uri), (decoder, info, source) -> {
                                        decoder.setAllocator(android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE);
                                        int width = info.getSize().getWidth(), height = info.getSize().getHeight();
                                        float scale = Math.min(1f, 512f / Math.max(width, height));
                                        decoder.setTargetSize(Math.max(1, Math.round(width * scale)), Math.max(1, Math.round(height * scale)));
                                    });
                            int size = Math.min(512, Math.max(256, dp(96)));
                            Bitmap square = ColorOsIconPackCatalog.render(new android.graphics.drawable.BitmapDrawable(ctx.getResources(), decoded), size);
                            square.setDensity(ctx.getResources().getDisplayMetrics().densityDpi);
                            Bitmap bitmap = catalog.maskBitmap(ctx, square, size, mask);
                            main.post(() -> {
                                if (closed || !dialog.isShowing()) return;
                                selection.select("coloros-file-icon", "selected-file", bitmap);
                                dialog.dismiss();
                            });
                        } catch (Exception error) {
                            main.post(() -> { if (!closed) importFile.setEnabled(true); });
                            error(string(com.rikumi.colorosmod.R.string.icon_editor_load_error), error);
                        }
                    });
                });
            } catch (Exception error) {
                importFile.setEnabled(true);
                error(string(com.rikumi.colorosmod.R.string.icon_editor_open_error), error);
            }
            return true;
        });
        LinearLayout.LayoutParams maskParams = new LinearLayout.LayoutParams(-2, -2);
        maskParams.setMarginStart(dp(8));
        packRow.addView(applyMask, maskParams);
        // Keep room for the selector at narrow widths and large font scales.
        packRow.addOnLayoutChangeListener((view,l,t,r,b,ol,ot,or,ob) -> {
            int maximum = Math.max(dp(120), (r - l) * 3 / 5);
            if (applyMask.getMaxWidth() != maximum) applyMask.setMaxWidth(maximum);
        });
        EditText search = component("edittext.COUIEditText", EditText.class);
        search.setSingleLine(true);
        search.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
                | android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        search.setMinimumHeight(dp(48));
        search.setTextColor(foreground); search.setHintTextColor(muted);
        search.setHint(string(com.rikumi.colorosmod.R.string.icon_editor_search));
        LinearLayout.LayoutParams searchParams = new LinearLayout.LayoutParams(-1, -2);
        searchParams.leftMargin = dp(16); searchParams.rightMargin = dp(16);
        body.addView(search, searchParams);
        TextView status = text(string(com.rikumi.colorosmod.R.string.icon_editor_loading), 14, muted);
        status.setGravity(Gravity.CENTER);
        body.addView(status, new LinearLayout.LayoutParams(-1, -2));
        ColorOsIconPackCatalog.Entry originalEntry = new ColorOsIconPackCatalog.Entry(
                ColorOsSystemThemeCatalog.ORIGINAL + applicationComponent,
                string(com.rikumi.colorosmod.R.string.icon_editor_original));
        GridView grid = new GridView(ctx);
        grid.setColumnWidth(dp(68));
        grid.setNumColumns(4);
        IconAdapter adapter = new IconAdapter(dialog, true);
        grid.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            int availableWidth = right - left - grid.getPaddingLeft() - grid.getPaddingRight();
            int columns = Math.max(4, (availableWidth + dp(8)) / dp(76));
            if (grid.getNumColumns() != columns) grid.setNumColumns(columns);
            if (adapter.columns != columns) { adapter.columns = columns; adapter.notifyDataSetChanged(); }
        });
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setVerticalSpacing(dp(12)); grid.setHorizontalSpacing(dp(8));
        grid.setPadding(dp(8), dp(8), dp(8), dp(16));
        grid.setClipToPadding(false);
        grid.setAdapter(adapter);
        body.addView(grid, new LinearLayout.LayoutParams(-1, 0, 1));
        dialog.setContentView(root);
        dialog.show();
        activePicker = dialog;
        dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(background));
        dialog.getWindow().getDecorView().setPadding(0, 0, 0, 0);
        android.graphics.Rect windowBounds = ctx.getSystemService(android.view.WindowManager.class).getCurrentWindowMetrics().getBounds();
        dialog.getWindow().setLayout(Math.min(windowBounds.width(), dp(840)), ViewGroup.LayoutParams.MATCH_PARENT);
        dialog.getWindow().setDecorFitsSystemWindows(false);
        dialog.getWindow().setStatusBarColor(Color.TRANSPARENT);
        dialog.getWindow().setNavigationBarColor(Color.TRANSPARENT);
        android.view.WindowInsetsController controller = dialog.getWindow().getInsetsController();
        if (controller != null) {
            int light = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            boolean dark = (ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                    == Configuration.UI_MODE_NIGHT_YES;
            controller.setSystemBarsAppearance(dark ? 0 : light, light);
        }
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            android.graphics.Insets safe = insets.getInsets(android.view.WindowInsets.Type.systemBars()
                    | android.view.WindowInsets.Type.displayCutout() | android.view.WindowInsets.Type.ime());
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            boolean typing = insets.isVisible(android.view.WindowInsets.Type.ime());
            toolbar.setVisibility(typing ? View.GONE : View.VISIBLE);
            packRow.setVisibility(typing ? View.GONE : View.VISIBLE);

            return android.view.WindowInsets.CONSUMED;
        });
        root.requestApplyInsets();

        dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        applyMask.setOnClickListener(view -> {
            adapter.mask = ((Checkable) applyMask).isChecked(); adapter.notifyDataSetChanged();
        });
        int[] generation = {0};
        List<ColorOsIconPackCatalog.Entry>[] all = new List[]{List.of()};
        java.util.Set<String>[] preferred = new java.util.Set[]{java.util.Set.of()};
        Runnable filter = () -> {
            String query = search.getText().toString().trim().toLowerCase(Locale.ROOT);
            List<ColorOsIconPackCatalog.Entry> visible = all[0].stream().filter(entry -> entry.matches(query))
                    .collect(java.util.stream.Collectors.toList());
            // A single scrollable grid keeps matching icons first without consuming a
            // separate, fixed-height area on small screens or with the keyboard open.
            adapter.entries = new java.util.ArrayList<>();
            visible.stream().filter(entry -> preferred[0].contains(entry.drawable())).forEach(adapter.entries::add);
            visible.stream().filter(entry -> !preferred[0].contains(entry.drawable())).forEach(adapter.entries::add);
            if (adapter.pack != null && ColorOsSystemThemeCatalog.PACK.equals(adapter.pack.pkg()))
                adapter.entries.add(0, originalEntry);
            adapter.notifyDataSetChanged();
            status.setText(adapter.entries.isEmpty() ? string(com.rikumi.colorosmod.R.string.icon_editor_no_icons)
                    : string(com.rikumi.colorosmod.R.string.icon_editor_count, adapter.entries.size()));
        };
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                main.removeCallbacks(filter); main.postDelayed(filter, 120);
            }
            @Override public void afterTextChanged(Editable value) {}
        });
        dialog.setOnDismissListener(ignored -> {
            generation[0]++; activePicker = null; dismiss();
        });
        java.util.function.Consumer<ColorOsIconPackCatalog.Entry> select = entry -> {
            if (adapter.pack == null) return;
            ColorOsIconPackCatalog.Pack pack = adapter.pack;
            boolean mask = ((Checkable) applyMask).isChecked();
            grid.setEnabled(false);
            worker.execute(() -> {
                try {
                    Bitmap bitmap = catalog.bitmap(ctx, pack.pkg(), entry.drawable(), Math.min(512, Math.max(256, dp(96))), mask);
                    main.post(() -> {
                        if (!closed && dialog.isShowing()) {
                            selection.select(pack.pkg(), entry.drawable(), bitmap); dialog.dismiss();
                        }
                    });
                } catch (Exception error) {
                    main.post(() -> { if (!closed) { grid.setEnabled(true); } });
                    error(string(com.rikumi.colorosmod.R.string.icon_editor_load_error), error);
                }
            });
        };
        grid.setOnItemClickListener((parent, view, position, id) -> {
            ColorOsIconPackCatalog.Entry entry = adapter.getItem(position);
            if (entry != null) select.accept(entry);
        });
        java.util.function.IntConsumer loadPack = position -> {
            if (closed) return;
            int load = ++generation[0];
            ColorOsIconPackCatalog.Pack pack = available.get(position);
            packs.setText(pack.name());
            adapter.pack = pack; adapter.entries = List.of(); all[0] = List.of(); preferred[0] = java.util.Set.of();
            adapter.notifyDataSetChanged(); status.setText(string(com.rikumi.colorosmod.R.string.icon_editor_loading));
            filter.run();
            status.setText(string(com.rikumi.colorosmod.R.string.icon_editor_loading));
            worker.execute(() -> {
                try {
                    List<ColorOsIconPackCatalog.Entry> loaded = catalog.entries(ctx, pack.pkg());
                    java.util.Set<String> featured = ColorOsIconPackCatalog.matching(loaded, applicationComponent);
                    main.post(() -> {
                        if (closed || !dialog.isShowing() || load != generation[0]) return;
                        all[0] = loaded; preferred[0] = featured; filter.run(); grid.setSelection(0);
                    });
                } catch (Exception error) {
                    main.post(() -> { if (!closed && dialog.isShowing() && load == generation[0])
                        status.setText(string(com.rikumi.colorosmod.R.string.icon_editor_pack_error)); });
                    error(string(com.rikumi.colorosmod.R.string.icon_editor_pack_error), error);
                }
            });
        };
        packs.setOnClickListener(view -> {
            try { choosePack(packs, available, adapter.pack, loadPack); }
            catch (Exception error) { error(string(com.rikumi.colorosmod.R.string.icon_editor_open_error), error); }
        });
        int selected = defaultPackIndex(available, ColorOsIconPackCatalog.currentPack(ctx), previousPack);
        loadPack.accept(selected);
    }

    static int defaultPackIndex(List<ColorOsIconPackCatalog.Pack> available, String currentPack, String previousPack) {
        if (currentPack != null && !currentPack.isBlank()) {
            for (int index = 0; index < available.size(); index++) {
                if (available.get(index).pkg().equals(currentPack)) return index;
            }
        }
        if (previousPack != null && !previousPack.isBlank()) {
            for (int index = 0; index < available.size(); index++) {
                if (available.get(index).pkg().equals(previousPack)) return index;
            }
        }
        return 0;
    }

    private void choosePack(View anchor, List<ColorOsIconPackCatalog.Pack> available, ColorOsIconPackCatalog.Pack selected,
            java.util.function.IntConsumer choose) throws ReflectiveOperationException {
        if (packPopup != null) packPopup.dismiss();
        PopupWindow popup = component("poplist.COUIPopupWindow", PopupWindow.class);
        // This launcher strips the short COUI list constructors; use its actual
        // four-argument constructor, as the native popup does.
        ListView list = (ListView) ctx.getClassLoader().loadClass("com.coui.appcompat.poplist.COUITouchListView")
                .getConstructor(Context.class, android.util.AttributeSet.class, int.class, int.class)
                .newInstance(ctx, null, android.R.attr.listViewStyle, 0);
        list.setDivider(null);
        list.setPadding(0, 0, 0, 0);
        int corner = resource("coui_popup_list_window_vertical_mask_radius", "dimen");
        float radius = corner == 0 ? dp(16) : ctx.getResources().getDimension(corner);
        android.graphics.drawable.GradientDrawable rounded = new android.graphics.drawable.GradientDrawable();
        rounded.setColor(themeColor("couiColorBackgroundTop", android.R.attr.colorBackground, background));
        rounded.setCornerRadius(radius);
        popup.setBackgroundDrawable(rounded);
        list.setBackground(rounded.getConstantState().newDrawable().mutate());
        list.setSelector(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        int itemLayout = resource("coui_popup_list_window_item", "layout");
        if (itemLayout == 0) throw new IllegalStateException("Missing COUI popup item layout");
        list.setAdapter(new ArrayAdapter<>(ctx, 0, available) {
            @Override public View getView(int position, View recycled, ViewGroup parent) {
                View row = recycled == null ? LayoutInflater.from(ctx).inflate(itemLayout, parent, false) : recycled;
                TextView title = row.findViewById(resource("popup_list_window_item_title", "id"));
                title.setText(available.get(position).name());
                title.setTextColor(foreground);
                int rowSelector = resource("coui_list_selector_background", "drawable");
                if (rowSelector != 0) row.setBackgroundResource(rowSelector);
                // Keep native text appearance, spacing and selection state artwork.
                for (String name : new String[]{"popup_list_window_item_icon", "popup_list_window_item_description",
                        "popup_list_window_item_hint_layout", "popup_list_window_item_title_end_gap", "popup_list_window_item_hint_end_gap"}) {
                    View child = row.findViewById(resource(name, "id"));
                    if (child != null) child.setVisibility(View.GONE);
                }
                View state = row.findViewById(resource("popup_list_window_item_state_icon", "id"));
                if (state != null) state.setVisibility(View.GONE);
                row.setClickable(false); row.setFocusable(false);
                return row;
            }
        });
        list.setOnItemClickListener((parent, view, position, id) -> { choose.accept(position); popup.dismiss(); });
        android.graphics.drawable.Drawable background = popup.getBackground();
        android.graphics.Rect padding = new android.graphics.Rect();
        if (background != null) background.getPadding(padding);
        android.graphics.Rect visible = new android.graphics.Rect(); anchor.getWindowVisibleDisplayFrame(visible);
        int width = Math.min(visible.width(), anchor.getWidth() + dp(32) + padding.left + padding.right);
        int itemsHeight = 0;
        for (int position = 0; position < available.size(); position++) {
            View item = list.getAdapter().getView(position, null, list);
            item.measure(View.MeasureSpec.makeMeasureSpec(Math.max(1, width - padding.left - padding.right), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            itemsHeight += item.getMeasuredHeight();
        }
        popup.setWidth(width);
        popup.setHeight(Math.min(visible.height() / 2, itemsHeight + padding.top + padding.bottom));
        popup.setContentView(list);
        list.setOutlineProvider(android.view.ViewOutlineProvider.BACKGROUND);
        list.setClipToOutline(true);
        popup.setFocusable(true); popup.setOutsideTouchable(true);
        popup.setInputMethodMode(PopupWindow.INPUT_METHOD_NOT_NEEDED);
        packPopup = popup;
        int offset = anchor.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL
                ? padding.right + dp(16) : -padding.left - dp(16);
        popup.showAsDropDown(anchor, offset, 0, Gravity.START);
        int index = available.indexOf(selected);
        if (index >= 0) list.setSelection(index);
    }

    private final class IconAdapter extends BaseAdapter {
        final Dialog dialog;
        List<ColorOsIconPackCatalog.Entry> entries = List.of();
        ColorOsIconPackCatalog.Pack pack;
        boolean mask;
        int columns = 4;
        private boolean hasOriginal() {
            return !entries.isEmpty() && entries.get(0).drawable().startsWith(ColorOsSystemThemeCatalog.ORIGINAL);
        }
        IconAdapter(Dialog dialog, boolean mask) { this.dialog = dialog; this.mask = mask; }
        @Override public int getCount() { return entries.size() + (hasOriginal() ? columns - 1 : 0); }
        @Override public ColorOsIconPackCatalog.Entry getItem(int position) {
            if (hasOriginal() && position > 0) {
                if (position < columns) return null;
                position -= columns - 1;
            }
            return position >= 0 && position < entries.size() ? entries.get(position) : null;
        }
        @Override public boolean areAllItemsEnabled() { return false; }
        @Override public boolean isEnabled(int position) { return getItem(position) != null; }
        @Override public int getViewTypeCount() { return 2; }
        @Override public int getItemViewType(int position) { return getItem(position) == null ? 1 : 0; }
        @Override public long getItemId(int position) { return position; }
        @Override public View getView(int position, View reused, ViewGroup parent) {
            ColorOsIconPackCatalog.Entry entry = getItem(position);
            LinearLayout cell;
            if (reused instanceof LinearLayout layout) cell = layout;
            else {
                cell = column(); cell.setGravity(Gravity.CENTER_HORIZONTAL);
                cell.setMinimumHeight(dp(92));
                ImageView image = contours.image(ctx); image.setScaleType(ImageView.ScaleType.FIT_CENTER);
                cell.addView(image, new LinearLayout.LayoutParams(dp(48), dp(48)));
                TextView label = text("", 11, muted); label.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL); label.setMaxLines(2); label.setMinLines(2);
                label.setEllipsize(android.text.TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(-1, -2);
                labelParams.topMargin = dp(6); cell.addView(label, labelParams);
            }
            // Full-height invisible cells reserve the rest of the first row and
            // retain identical row measurements under different font scales.
            cell.setVisibility(entry == null ? View.INVISIBLE : View.VISIBLE);
            cell.setImportantForAccessibility(entry == null ? View.IMPORTANT_FOR_ACCESSIBILITY_NO : View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
            if (entry == null) return cell;
            boolean useMask = mask;
            String pkg = pack.pkg(), tag = pkg + ":" + entry.drawable() + ":" + useMask;
            cell.setTag(tag);
            ImageView image = (ImageView) cell.getChildAt(0);
            image.setImageDrawable(null);
            ((TextView) cell.getChildAt(1)).setText(entry.name());
            LinearLayout target = cell;
            if (!images.isShutdown()) images.execute(() -> {
                try {
                    Bitmap bitmap = catalog.bitmap(ctx, pkg, entry.drawable(), dp(48), useMask);
                    main.post(() -> {
                        if (dialog.isShowing() && tag.equals(target.getTag())) image.setImageBitmap(bitmap);
                    });
                } catch (Exception error) { log.accept("Cannot load icon " + tag, error); }
            });
            return cell;
        }
    }

    private LinearLayout column() { LinearLayout view = new LinearLayout(ctx); view.setOrientation(LinearLayout.VERTICAL); return view; }
    void dismiss() {
        if (closed) return;
        closed = true;
        files.cancel();
        if (packPopup != null) { packPopup.dismiss(); packPopup = null; }
        if (activePicker != null) activePicker.dismiss();
        main.removeCallbacksAndMessages(null);
        worker.shutdownNow(); images.shutdownNow();
    }
    private String string(int id, Object... args) {
        try { return ctx.createPackageContext("com.rikumi.colorosmod", 0).getString(id, args); }
        catch (android.content.pm.PackageManager.NameNotFoundException error) { throw new IllegalStateException(error); }
    }
    private TextView text(String value, float size, int color) {
        try {
            TextView view = component("textview.COUITextView", TextView.class);
            view.setText(value); view.setTextSize(size); view.setTextColor(color); return view;
        } catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
    }
    private <T> T component(String name, Class<T> expected) throws ReflectiveOperationException {
        return expected.cast(ctx.getClassLoader().loadClass("com.coui.appcompat." + name).getConstructor(Context.class).newInstance(ctx));
    }
    private int resource(String name, String type) { return ctx.getResources().getIdentifier(name, type, ctx.getPackageName()); }
    private int themeColor(String name, int fallbackAttribute, int fallback) {
        int attr = resource(name, "attr");
        android.util.TypedValue value = new android.util.TypedValue();
        if (!(attr != 0 && ctx.getTheme().resolveAttribute(attr, value, true))
                && !ctx.getTheme().resolveAttribute(fallbackAttribute, value, true)) return fallback;
        if (value.resourceId != 0) return ctx.getColorStateList(value.resourceId).getDefaultColor();
        return value.data;
    }
    private int dp(float value) { return Math.round(value * ctx.getResources().getDisplayMetrics().density); }
    private void error(String operation, Exception error) {
        log.accept(operation, error);
        main.post(() -> { if (!closed) Toast.makeText(ctx, operation, Toast.LENGTH_LONG).show(); });
    }
}
