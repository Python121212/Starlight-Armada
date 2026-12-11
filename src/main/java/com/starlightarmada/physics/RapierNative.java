package com.starlightarmada.physics;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Raw JNI surface of the bundled {@code starlight_rapier} native library —
 * an independent binding of the Apache-2.0 Rapier rigid-body engine.
 *
 * <p>All arrays are {@code double}: poses are {@code [x, y, z, qx, qy, qz, qw]},
 * inertia tensors are row-major 3x3. Body/collider ids are opaque longs
 * returned by the {@code nativeAdd*} calls; {@code 0} is reserved.</p>
 */
public final class RapierNative {

    private static boolean loaded;

    private RapierNative() {
    }

    /** Loads the platform native, extracting it from the mod jar if needed. */
    public static synchronized void load() {
        if (loaded) {
            return;
        }
        String os = System.getProperty("os.name", "").toLowerCase();
        String arch = System.getProperty("os.arch", "").toLowerCase();
        boolean arm = arch.contains("aarch64") || arch.contains("arm64");
        // Android runs Linux-named JVMs (ZalithLauncher/Pojav report "Linux")
        // but its bionic linker cannot load glibc builds - the dedicated
        // NDK build targets bionic instead.
        boolean android = System.getenv("ANDROID_ROOT") != null
                || System.getenv("ANDROID_DATA") != null
                || new java.io.File("/system/build.prop").exists();
        String name;
        if (android) {
            if (!arm) {
                throw new UnsatisfiedLinkError("starlight_rapier has no android-x86 natives");
            }
            name = "starlight_rapier_aarch64_android.so";
        } else if (os.contains("win")) {
            name = "starlight_rapier_x86_64_windows.dll";
        } else if (os.contains("mac") || os.contains("darwin")) {
            name = arm ? "starlight_rapier_aarch64_macos.dylib" : "starlight_rapier_x86_64_macos.dylib";
        } else {
            name = arm ? "starlight_rapier_aarch64_linux.so" : "starlight_rapier_x86_64_linux.so";
        }
        try {
            String resource = "/natives/" + name;
            Path dir = Files.createTempDirectory("starlight_rapier");
            Path out = dir.resolve(name);
            try (InputStream in = RapierNative.class.getResourceAsStream(resource)) {
                if (in == null) {
                    throw new UnsatisfiedLinkError("missing native resource " + resource);
                }
                Files.copy(in, out, StandardCopyOption.REPLACE_EXISTING);
            }
            System.load(out.toAbsolutePath().toString());
            loaded = true;
        } catch (IOException e) {
            throw new UnsatisfiedLinkError("failed to extract starlight_rapier natives: " + e);
        }
    }

    // world -----------------------------------------------------------------
    public static native long nativeCreateWorld();
    public static native void nativeDestroyWorld(long world);
    public static native void nativeConfigure(long world, double dt, int solverIterations);
    public static native void nativeSetGravity(long world, double x, double y, double z);
    public static native void nativeStep(long world);

    // bodies ----------------------------------------------------------------
    public static native long nativeAddBody(long world, double[] pose7, double[] linvel3,
                                            double[] angvel3, double mass, double[] com3,
                                            double[] inertia9, double linDamp, double angDamp,
                                            boolean canSleep);
    public static native void nativeRemoveBody(long world, long body);
    public static native void nativeSetPose(long world, long body, double[] pose7, boolean wake);
    public static native void nativeGetPose(long world, long body, double[] outPose7);
    public static native void nativeSetVel(long world, long body, double[] lin3, double[] ang3, boolean wake);
    public static native void nativeGetVel(long world, long body, double[] outLin3, double[] outAng3);
    public static native void nativeApplyImpulse(long world, long body, double[] impulse3, boolean wake);
    public static native void nativeApplyImpulseAtPoint(long world, long body, double[] impulse3,
                                                        double[] point3, boolean wake);
    public static native void nativeApplyTorqueImpulse(long world, long body, double[] torque3, boolean wake);
    public static native void nativeWake(long world, long body);
    public static native boolean nativeIsSleeping(long world, long body);
    public static native void nativeSetDamping(long world, long body, double linDamp, double angDamp);
    public static native void nativeSetMassProps(long world, long body, double mass, double[] com3,
                                                 double[] inertia9, boolean wake);

    // colliders -------------------------------------------------------------
    public static native long nativeAddBox(long world, long body, double[] half3, double[] offset3,
                                           double friction, double restitution);
    public static native void nativeRemoveCollider(long world, long collider);
}
