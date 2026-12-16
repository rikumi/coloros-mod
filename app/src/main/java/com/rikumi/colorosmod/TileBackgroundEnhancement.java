package com.rikumi.colorosmod;

import android.graphics.Color;
import android.graphics.RuntimeShader;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/** Replace native luminosity+dodge tile layers with clean frosted glass and a saturation filter. */
public final class TileBackgroundEnhancement {
    public static final String ENABLED = "qs_bg_enhancement_enabled";
    public static final String VALUE = "qs_bg_enhancement_percent";
    public static final int MIN = 100;
    public static final int DEFAULT = 200;
    public static final int MAX = 300;
    public static final String EFFECT = "colorosmodQsTileSaturationV4";
    private static final String UNIFORM = "u_cmQsTileGlass";
    private static final String HEADER_UNIFORM = "\nuniform float4 " + UNIFORM + ";\n";
    private static final String CORRECTION = """

            {
                if (u_cmQsTileGlass.z > 0.5) {
                    float3 cmPanel = clamp(float3(outputCol.rgb), 0.0, 1.0);
                    float cmPanelLuma = dot(cmPanel, float3(0.2126, 0.7152, 0.0722));
                    float3 cmPanelSat = clamp(mix(float3(cmPanelLuma), cmPanel, u_cmQsTileGlass.w), 0.0, 1.0);
                    outputCol.rgb = half3(clamp(cmPanelSat * u_cmQsTileGlass.x + float3(u_cmQsTileGlass.y), 0.0, 1.0));
                    float3 cmRawPanel = clamp(float3(rawCol.rgb), 0.0, 1.0);
                    float cmRawLuma = dot(cmRawPanel, float3(0.2126, 0.7152, 0.0722));
                    float3 cmRawSat = clamp(mix(float3(cmRawLuma), cmRawPanel, u_cmQsTileGlass.w), 0.0, 1.0);
                    rawCol.rgb = half3(clamp(cmRawSat * u_cmQsTileGlass.x + float3(u_cmQsTileGlass.y), 0.0, 1.0));
                }
            }
            """;

    public static int clamp(int percent) {
        return Math.max(MIN, Math.min(MAX, percent));
    }

    /** 100% = 1.0x, 200% = 2.0x (default), 300% = 3.0x. */
    public static float saturationGain(int percent) {
        return clamp(percent) / 100f;
    }

    /**
     * Compute the neutral-gray affine transfer (A * panel + B) matching native
     * layer2 (LUMINOSITY) + layer3 (DODGE_BG) luminance & opacity curves without color distortion.
     */
    public static float[] computeGlassAffine(int topLayerColor, int bottomLayerColor) {
        float a2 = Color.alpha(topLayerColor) / 255f;
        float c2 = luma(topLayerColor);
        float a3 = Color.alpha(bottomLayerColor) / 255f;
        float c3 = Math.min(0.95f, luma(bottomLayerColor));
        float k = 1.0f + a3 * (c3 / (1.0f - c3));
        float scale = (1.0f - a2) * k;
        float bias = a2 * c2 * k;
        return new float[]{scale, bias};
    }

    private static float luma(int color) {
        return (0.2126f * Color.red(color)
                + 0.7152f * Color.green(color)
                + 0.0722f * Color.blue(color)) / 255f;
    }

    public static Object createEffect(Class<?> effectInterface, float scale, float bias,
            boolean active, int percent) {
        return Proxy.newProxyInstance(
                effectInterface.getClassLoader(),
                new Class<?>[]{effectInterface},
                new GlassFilterEffect(effectInterface, scale, bias, active, percent));
    }

    public static boolean isOwnEffect(Object effect) {
        return effect != null
                && Proxy.isProxyClass(effect.getClass())
                && Proxy.getInvocationHandler(effect) instanceof GlassFilterEffect;
    }

    public static boolean matches(Object effect, float scale, float bias,
            boolean active, int percent) {
        if (!isOwnEffect(effect)) return false;
        GlassFilterEffect state = (GlassFilterEffect) Proxy.getInvocationHandler(effect);
        int clamped = clamp(percent);
        return state.active == active
                && state.percent == clamped
                && Math.abs(state.scale - scale) < 1e-4f
                && Math.abs(state.bias - bias) < 1e-4f;
    }

    public static boolean updateEffect(Object effect, float scale, float bias,
            boolean active, int percent) {
        if (!isOwnEffect(effect)) return false;
        GlassFilterEffect state = (GlassFilterEffect) Proxy.getInvocationHandler(effect);
        state.scale = scale;
        state.bias = bias;
        state.active = active;
        state.percent = clamp(percent);
        return true;
    }

    public static Object copyEffect(Class<?> effectInterface, Object effect) {
        GlassFilterEffect state = (GlassFilterEffect) Proxy.getInvocationHandler(effect);
        return createEffect(effectInterface, state.scale, state.bias, state.active, state.percent);
    }

    private static final class GlassFilterEffect implements InvocationHandler {
        private final Class<?> effectInterface;
        private float scale;
        private float bias;
        private boolean active;
        private int percent;

        GlassFilterEffect(Class<?> effectInterface, float scale, float bias,
                boolean active, int percent) {
            this.effectInterface = effectInterface;
            this.scale = scale;
            this.bias = bias;
            this.active = active;
            this.percent = clamp(percent);
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            return switch (method.getName()) {
                case "getEffectName", "getStructuralKey", "toString" -> EFFECT;
                // Run after the 2 panel underlay layers and SDF early-exit, before native
                // gradient stroke (200), inner shadow (300) and optics (400).
                case "getOrder" -> 0;
                case "getUniformStateKey" ->
                        (active ? 1 : 0) + ":" + percent + ":" + Float.floatToIntBits(scale)
                                + ":" + Float.floatToIntBits(bias);
                case "isEnabled" -> true;
                case "hashCode" -> System.identityHashCode(proxy);
                case "equals" -> args != null && args.length > 0 && proxy == args[0];
                case "createCopy" -> createEffect(effectInterface, scale, bias, active, percent);
                case "copyFrom" -> {
                    if (args != null && args.length > 0 && isOwnEffect(args[0])) {
                        GlassFilterEffect other =
                                (GlassFilterEffect) Proxy.getInvocationHandler(args[0]);
                        scale = other.scale;
                        bias = other.bias;
                        active = other.active;
                        percent = other.percent;
                    }
                    yield null;
                }
                case "appendHeaderUniforms" -> {
                    ((StringBuilder) args[0]).append(HEADER_UNIFORM);
                    yield null;
                }
                case "appendMainAfterPublicMainMethod" -> {
                    ((StringBuilder) args[0]).append(CORRECTION);
                    yield null;
                }
                case "pushUniforms" -> {
                    ((RuntimeShader) args[0]).setFloatUniform(
                            UNIFORM, scale, bias, active ? 1.0f : 0.0f, saturationGain(percent));
                    yield null;
                }
                default -> null;
            };
        }
    }

    private TileBackgroundEnhancement() {}
}
