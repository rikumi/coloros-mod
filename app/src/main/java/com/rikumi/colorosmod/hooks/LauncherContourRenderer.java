package com.rikumi.colorosmod.hooks;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.*;
import android.view.View;
import java.nio.charset.StandardCharsets;

final class LauncherContourRenderer {
    private static volatile String cachedIconPathSource;
    private final RuntimeShader nativeCurve;
    private final UniformState nativeUniforms = new UniformState();
    private Bitmap inputMask;
    private int inputGeneration;
    private BitmapShader maskInput;
    private final Matrix inputScale = new Matrix();
    private final Matrix shadeScale = new Matrix();
    private float inputWidth, inputHeight;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint iconShadePaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private Bitmap shadedMask;
    private int shadedGeneration;
    private float shadedWidth, shadedHeight;
    private RenderNode iconNode;
    private Bitmap iconNodeMask;
    private int iconNodeGeneration;
    private float iconNodeWidth, iconNodeHeight, iconNodeDensity;
    private boolean iconNodeNight;
    private final RectF localBounds = new RectF();
    private final float[] edgeParams = new float[16];
    private final float[] shadowParams = new float[16];

    LauncherContourRenderer(View view) throws Exception { this(view.getContext()); }
    LauncherContourRenderer(Context context) throws Exception {
        ensureSource(context);
        nativeCurve = new RuntimeShader(cachedIconPathSource);
    }

    private static void ensureSource(Context context) throws Exception {
        if (cachedIconPathSource != null) return;
        synchronized (LauncherContourRenderer.class) {
            if (cachedIconPathSource != null) return;
            Context module = context.createPackageContext("com.rikumi.colorosmod", 0);
            cachedIconPathSource = source(module, "contour_icon_path");
        }
    }

    private static String source(Context context, String name) throws Exception {
        try (java.io.InputStream input = context.getAssets().open("launcher_contour/" + name + ".agsl")) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    void drawIcon(View view, Canvas canvas, RectF bounds, float alpha, Bitmap mask) {
        drawIcon(view.getContext(), canvas, bounds, alpha, mask);
    }

    void drawIcon(Context context, Canvas canvas, RectF bounds, float alpha, Bitmap mask) {
        if (bounds.isEmpty() || alpha <= 0 || mask == null) return;
        float clampedAlpha = Math.max(0f, Math.min(1f, alpha));
        float width = bounds.width(), height = bounds.height();
        if (canvas.isHardwareAccelerated()) {
            float density = context.getResources().getDisplayMetrics().density;
            boolean night = (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                    == Configuration.UI_MODE_NIGHT_YES;
            int generation = mask.getGenerationId();
            if (iconNode == null || !iconNode.hasDisplayList() || iconNodeMask != mask || iconNodeGeneration != generation
                    || iconNodeWidth != width || iconNodeHeight != height
                    || iconNodeDensity != density || iconNodeNight != night) {
                if (iconNode == null) {
                    iconNode = new RenderNode("LauncherIconContour");
                    iconNode.setUseCompositingLayer(true, null);
                }
                int nodeW = Math.max(1, Math.round(width));
                int nodeH = Math.max(1, Math.round(height));
                iconNode.setPosition(0, 0, nodeW, nodeH);
                RecordingCanvas recording = iconNode.beginRecording(nodeW, nodeH);
                try {
                    localBounds.set(0f, 0f, width, height);
                    drawIconDirect(context, recording, localBounds, 1f, mask);
                } finally {
                    iconNode.endRecording();
                }
                iconNodeMask = mask;
                iconNodeGeneration = generation;
                iconNodeWidth = width;
                iconNodeHeight = height;
                iconNodeDensity = density;
                iconNodeNight = night;
            }
            iconNode.setAlpha(clampedAlpha);
            int saved = canvas.save();
            canvas.translate(bounds.left, bounds.top);
            try { canvas.drawRenderNode(iconNode); }
            finally { canvas.restoreToCount(saved); }
            return;
        }
        drawIconDirect(context, canvas, bounds, clampedAlpha, mask);
    }

    private void drawIconDirect(Context context, Canvas canvas, RectF bounds, float alpha, Bitmap mask) {
        if (shadedMask != mask || shadedGeneration != mask.getGenerationId()
                || shadedWidth != bounds.width() || shadedHeight != bounds.height()) {
            BitmapShader silhouette = new BitmapShader(mask, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            shadeScale.setScale(bounds.width() / mask.getWidth(), bounds.height() / mask.getHeight());
            silhouette.setLocalMatrix(shadeScale);
            Shader gradient = new LinearGradient(0, 0, 0, bounds.height(),
                    Color.TRANSPARENT, 0x1f000000, Shader.TileMode.CLAMP);
            // Mask the gradient to the icon, including transparent holes, before drawing its light.
            iconShadePaint.setShader(new ComposeShader(gradient, silhouette, BlendMode.DST_IN));
            shadedMask = mask; shadedGeneration = mask.getGenerationId();
            shadedWidth = bounds.width(); shadedHeight = bounds.height();
        }
        iconShadePaint.setAlpha(Math.round(255f * alpha));
        int saved = canvas.save();
        canvas.translate(bounds.left, bounds.top);
        try { canvas.drawRect(0, 0, bounds.width(), bounds.height(), iconShadePaint); }
        finally { canvas.restoreToCount(saved); }
        draw(context, canvas, bounds, 0f, alpha, mask, true);
    }

    void draw(View view, Canvas canvas, RectF bounds, float radius, float alpha, Bitmap mask) {
        draw(view.getContext(), canvas, bounds, radius, alpha, mask);
    }

    void draw(Context context, Canvas canvas, RectF bounds, float radius, float alpha, Bitmap mask) {
        draw(context, canvas, bounds, radius, alpha, mask, false);
    }

    private void draw(Context context, Canvas canvas, RectF bounds, float radius, float alpha, Bitmap mask, boolean iconStroke) {
        if (bounds.isEmpty() || alpha <= 0 || mask == null) return;
        RuntimeShader shader = nativeCurve;
        boolean changed = inputMask != mask || inputGeneration != mask.getGenerationId();
        if (changed) {
            inputMask = mask; inputGeneration = mask.getGenerationId();
            maskInput = new BitmapShader(mask, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        }
        if (changed || inputWidth != bounds.width() || inputHeight != bounds.height()) {
            inputWidth = bounds.width(); inputHeight = bounds.height();
            inputScale.setScale(inputWidth / mask.getWidth(), inputHeight / mask.getHeight());
            maskInput.setLocalMatrix(inputScale);
            shader.setInputBuffer("uMask", maskInput);
        }
        float width = bounds.width(), height = bounds.height();
        radius = Math.min(radius, Math.min(width, height) / 2f);
        float density = context.getResources().getDisplayMetrics().density;
        boolean night = (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        UniformState state = nativeUniforms;
        if (!state.ready || state.width != width || state.height != height || state.radius != radius
                || state.density != density || state.night != night || state.iconStroke != iconStroke) {
            shader.setFloatUniform("u_size", width, height);
            shader.setFloatUniform("u_fadeDistance", 0f);
            shader.setFloatUniform("u_corner", radius);
            shader.setFloatUniform("u_weight", .2f);
            shader.setFloatUniform("uMaskDepth", iconStroke ? 2f * density : ContourInnerLight.cardMaskDepth(density));
            int scene = iconStroke ? ContourInnerLight.SCENE_LAUNCHER_ICON : ContourInnerLight.SCENE_LAUNCHER_CARD;
            ContourInnerLight.configure(shader, density, night, scene, edgeParams, shadowParams);
            state.width = width; state.height = height; state.radius = radius;
            state.density = density; state.night = night; state.iconStroke = iconStroke; state.ready = true;
        }
        paint.setShader(shader);
        paint.setAlpha(Math.round(255f * Math.max(0f, Math.min(1f, alpha))));
        int save = canvas.save();
        canvas.translate(bounds.left, bounds.top);
        try { canvas.drawRect(0, 0, width, height, paint); }
        finally { canvas.restoreToCount(save); }
    }

    private static final class UniformState {
        boolean ready, night, iconStroke;
        float width, height, radius, density;
    }
}
