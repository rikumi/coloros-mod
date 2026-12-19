package com.rikumi.colorosmod.hooks;

import android.graphics.RuntimeShader;

/**
 * ColorOS 17 contour + inner-shadow parameter center for launcher icons and widgets.
 */
final class ContourInnerLight {
    static final int SCENE_LAUNCHER_CARD = 3;
    static final int SCENE_LAUNCHER_ICON = 4;

    private ContourInnerLight() {}

    static float cardMaskDepth(float density) {
        return Math.max(1f, density) * 2.2f;
    }

    static float unit(float density) {
        return Math.max(1f, density) * 0.34f;
    }

    static void configure(RuntimeShader shader, float density, boolean night, int scene,
                          float[] edgeScratch, float[] shadowScratch) {
        float u = unit(density);
        float[] edge = edgeScratch != null && edgeScratch.length == 16 ? edgeScratch : new float[16];
        float[] shadow = shadowScratch != null && shadowScratch.length == 16 ? shadowScratch : new float[16];
        fillEdge(edge, u, night, scene);
        fillShadow(shadow, u, night, scene);
        shader.setFloatUniform("u_edgeArray", edge);
        shader.setFloatUniform("u_shadowArray", shadow);
    }

    static void fillEdge(float[] out, float u, boolean night, int scene) {
        out[0] = 1.0f;
        out[1] = 1.0f;
        out[2] = 1.0f;
        if (scene == SCENE_LAUNCHER_ICON) {
            packEdge(out, 0.9f * u, 2.2f * u, 1.0f * u, 2.5f * u,
                    night ? 0.16f : 0.30f, night ? 0.16f : 0.28f,
                    0.12f, 0.34f, 0.12f, 0.34f, 0.0f, 3.0f, 0.68f);
        } else {
            packEdge(out, 1.2f * u, 3.2f * u, 1.3f * u, 3.6f * u,
                    night ? 0.12f : 0.22f, night ? 0.13f : 0.22f,
                    0.16f, 0.30f, 0.16f, 0.30f, 0.0f, 2.8f, 0.68f);
        }
    }

    static void fillShadow(float[] out, float u, boolean night, int scene) {
        out[0] = 1.0f;
        out[1] = 1.0f;
        out[2] = 1.0f;
        if (scene == SCENE_LAUNCHER_ICON) {
            packShadow(out,
                    night ? 0.06f : 0.10f, 0.0f, night ? 0.01f : 0.02f,
                    22.0f * u, 0.0f, 24.0f * u, 1.2f, 1.5f, 10.0f, 0.50f,
                    6.0f * u, 4.0f, 0.50f);
        } else {
            packShadow(out,
                    night ? 0.065f : 0.10f, 0.0f, night ? 0.01f : 0.02f,
                    30.0f * u, 0.0f, 55.0f * u, 1.2f, 1.7f, 10.0f, 0.50f,
                    9.0f * u, 4.0f, 0.50f);
        }
    }

    private static void packEdge(float[] out, float nearSolid, float nearFade, float farSolid, float farFade,
                                 float alphaNear, float alphaFar,
                                 float transNearSolid, float transNearFade,
                                 float transFarSolid, float transFarFade,
                                 float angle, float pow, float mix) {
        out[3] = nearSolid;
        out[4] = nearSolid + nearFade;
        out[5] = farSolid;
        out[6] = farSolid + farFade;
        out[7] = alphaNear;
        out[8] = alphaFar;
        out[9] = transNearSolid;
        out[10] = transNearSolid + transNearFade;
        out[11] = transFarSolid;
        out[12] = transFarSolid + transFarFade;
        out[13] = angle;
        out[14] = pow;
        out[15] = mix;
    }

    private static void packShadow(float[] out, float offsetMaxAlpha, float offsetMinAlpha, float noOffsetAlpha,
                                   float offsetRange, float offsetX, float offsetY,
                                   float scaleX, float scaleY, float offsetPow, float offsetMix,
                                   float noOffsetRange, float noOffsetPow, float noOffsetMix) {
        out[3] = offsetMaxAlpha;
        out[4] = offsetMinAlpha;
        out[5] = noOffsetAlpha;
        out[6] = offsetRange;
        out[7] = offsetX;
        out[8] = offsetY;
        out[9] = scaleX;
        out[10] = scaleY;
        out[11] = offsetPow;
        out[12] = offsetMix;
        out[13] = noOffsetRange;
        out[14] = noOffsetPow;
        out[15] = noOffsetMix;
    }
}
