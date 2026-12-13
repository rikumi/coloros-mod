package com.rikumi.colorosmod.hooks;

import android.graphics.Rect;

/**
 * Pure geometry and eligibility rules for ColorOS 17's native SurfaceFlinger
 * {@code DecorNavBarBg-OverlayLayer} color-pick fill, matching
 * {@code ViewRootImplExtImpl#fillDecorNavBarBgCrop} and
 * {@code ViewRootImplExtImpl#isWindowCommonAttrNotSupportPickFill} while bypassing
 * the "app already draws an immersive navigation bar" checks.
 */
final class AppNavigationDecision {
    static final int CROP_HEIGHT_OFFSET_PX = 2;
    static final int TYPE_BASE_APPLICATION = 1;
    static final int TYPE_APPLICATION = 2;
    static final int TYPE_APPLICATION_PANEL = 1000;
    static final int WINDOWING_MODE_FULLSCREEN = 1;

    static boolean isSupportedWindowType(int type) {
        return type == TYPE_BASE_APPLICATION
                || type == TYPE_APPLICATION
                || type == TYPE_APPLICATION_PANEL;
    }

    static boolean isEligibleWindow(
            boolean featureEnabled,
            boolean packageSelected,
            boolean nativeSupportColorPickFill,
            boolean deviceColorPickSupported,
            boolean gestureMode,
            boolean navbarHandleHidden,
            boolean gameMode,
            boolean hasBottomNavBar,
            boolean imeVisible,
            boolean windowVisible,
            int windowType,
            int windowingMode,
            boolean navBarRequestedVisible,
            boolean navBarInsetVisible,
            int navBarHeight,
            Rect appBounds,
            Rect winBounds,
            Rect winFrame) {
        if (!featureEnabled || !packageSelected || nativeSupportColorPickFill) return false;
        if (!deviceColorPickSupported || !gestureMode || navbarHandleHidden || gameMode) return false;
        if (!hasBottomNavBar || imeVisible || !windowVisible) return false;
        if (!isSupportedWindowType(windowType) || windowingMode != WINDOWING_MODE_FULLSCREEN) return false;
        if (!navBarRequestedVisible || !navBarInsetVisible || navBarHeight <= 0) return false;
        if (winFrame == null || winFrame.isEmpty() || winBounds == null || winBounds.isEmpty()) return false;
        if (appBounds != null && !appBounds.isEmpty()
                && winFrame.width() > 0 && appBounds.width() > 0
                && winFrame.width() + 2 < appBounds.width()) {
            return false;
        }
        int navBarTop = winBounds.bottom - navBarHeight;
        return winFrame.bottom >= navBarTop && winFrame.bottom <= winBounds.bottom;
    }

    /**
     * Computes the overlay crop rect in client {@code VRI-} surface local coordinates,
     * matching {@code ViewRootImplExtImpl#fillDecorNavBarBgCrop}.
     */
    static Rect computeOverlayCrop(Rect winBounds, Rect winFrame, Rect surfaceInsets, int navBarHeight) {
        if (winBounds == null || winFrame == null || navBarHeight <= 0 || winFrame.isEmpty()) {
            return new Rect();
        }
        int insetLeft = surfaceInsets != null ? surfaceInsets.left : 0;
        int insetTop = surfaceInsets != null ? surfaceInsets.top : 0;
        int offsetBottom = winBounds.bottom - winFrame.bottom;
        int offsetTop = insetTop + Math.max(offsetBottom, 0);
        int left = insetLeft;
        int top = Math.max(0, (winFrame.height() - navBarHeight) + offsetTop - CROP_HEIGHT_OFFSET_PX);
        int right = winFrame.width() + insetLeft;
        int bottom = winFrame.height() + offsetTop;
        if (right <= left || bottom <= top) {
            return new Rect();
        }
        return new Rect(left, top, right, bottom);
    }

    private AppNavigationDecision() {}
}
