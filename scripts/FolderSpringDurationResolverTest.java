package com.rikumi.colorosmod.hooks;

/**
 * Standalone unit test for {@link FolderSpringDurationResolver}.
 * Verifies obfuscated (Launcher 17.6.3) and unobfuscated (ColorOS 16) spring force probing.
 */
public final class FolderSpringDurationResolverTest {
    public static final class FakeObfuscatedForce {
        public double a = Math.sqrt(1500.0d);
        public double b = 0.5d;
        public boolean c = false;
        public float k = 0f;
        public float l = 0f;

        // setBounce
        public final void a(float bounce) {
            b(1.0f - bounce);
        }

        // setDampingRatio
        public final void b(float damping) {
            this.b = damping;
            this.c = false;
        }

        // setResponse (ColorOS 17.6.3 lp1#c)
        public final void c(float response) {
            if (response == 0f) response = 1f;
            float stiffness = (float) Math.pow((2.0d * Math.PI) / response, 2.0d);
            if (stiffness > 0f) d(stiffness);
        }

        // setStiffness (ColorOS 17.6.3 lp1#d - must NOT be selected!)
        public final void d(float stiffness) {
            if (stiffness <= 0f) return;
            this.a = Math.sqrt(stiffness);
            float period = (float) ((2.0d * Math.PI) / this.a);
            this.k = period;
            this.l = period;
            this.c = false;
        }
    }

    public static final class FakeObfuscatedSpringAnim {
        public final FakeObfuscatedForce A = new FakeObfuscatedForce();
    }

    public static final class FakeObfuscatedWrapper {
        private final FakeObfuscatedSpringAnim springAnimation;

        public FakeObfuscatedWrapper(FakeObfuscatedSpringAnim anim, android.view.View view, String tag) {
            this.springAnimation = anim;
        }
    }

    public static final class FakeUnobfuscatedForce {
        public float lastResponse = -1f;

        public void setResponse(float response) {
            this.lastResponse = response;
        }

        public void setStiffness(float stiffness) {
            throw new AssertionError("setStiffness must not be called");
        }
    }

    public static final class FakeUnobfuscatedSpringAnim {
        private final FakeUnobfuscatedForce mSpring = new FakeUnobfuscatedForce();
    }

    public static final class FakeUnobfuscatedWrapper {
        private final FakeUnobfuscatedSpringAnim springAnimation;

        public FakeUnobfuscatedWrapper(FakeUnobfuscatedSpringAnim anim, android.view.View view, String tag) {
            this.springAnimation = anim;
        }
    }

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    public static void main(String[] args) throws Exception {
        // 1. Obfuscated Launcher 17.6.3 fixture: must pick c(float), NOT d(float).
        FolderSpringDurationResolver.ResolvedSpringAccess obf =
                FolderSpringDurationResolver.resolve(FakeObfuscatedWrapper.class);
        check(obf != null, "obfuscated resolve returned null");
        check("c".equals(obf.setResponseMethod.getName()),
                "expected setResponse method 'c', got: " + obf.setResponseMethod.getName());
        check("A".equals(obf.springForceField.getName()),
                "expected springForceField 'A', got: " + obf.springForceField.getName());
        check(obf.springAnimationField != null, "expected springAnimationField");

        FakeObfuscatedSpringAnim anim = new FakeObfuscatedSpringAnim();
        FakeObfuscatedWrapper wrapper = new FakeObfuscatedWrapper(anim, null, "child-scaleAnim-1");
        check(obf.applyResponse(anim, 0.2f), "applyResponse failed");
        double expectedFreq = (2.0d * Math.PI) / 0.2d;
        check(Math.abs(anim.A.a - expectedFreq) < 0.01d,
                "unexpected natural frequency after 200ms response: " + anim.A.a);
        check(obf.applyResponseFromWrapper(wrapper, 0.45f), "applyResponseFromWrapper failed");
        double expectedFreq2 = (2.0d * Math.PI) / 0.45d;
        check(Math.abs(anim.A.a - expectedFreq2) < 0.01d,
                "unexpected natural frequency after 450ms response: " + anim.A.a);

        // 2. Unobfuscated fixture: must pick explicit setResponse(float).
        FolderSpringDurationResolver.ResolvedSpringAccess plain =
                FolderSpringDurationResolver.resolve(FakeUnobfuscatedWrapper.class);
        check(plain != null, "unobfuscated resolve returned null");
        check("setResponse".equals(plain.setResponseMethod.getName()),
                "expected setResponse, got: " + plain.setResponseMethod.getName());
        FakeUnobfuscatedSpringAnim plainAnim = new FakeUnobfuscatedSpringAnim();
        check(plain.applyResponse(plainAnim, 0.15f), "plain applyResponse failed");
        check(Math.abs(plainAnim.mSpring.lastResponse - 0.15f) < 1e-6f,
                "unexpected plain lastResponse: " + plainAnim.mSpring.lastResponse);

        System.out.println("PASS: FolderSpringDurationResolverTest (obfuscated + unobfuscated)");
    }
}
