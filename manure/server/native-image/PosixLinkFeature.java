package manure.build;

import com.oracle.svm.core.jdk.JNIPlatformNativeLibrarySupport;
import com.oracle.svm.core.jdk.NativeLibrarySupport;
import com.oracle.svm.core.jni.access.JNINativeLinkage;
import com.oracle.svm.hosted.c.NativeLibraries;
import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.hosted.Feature;
import org.graalvm.nativeimage.hosted.RuntimeJNIAccess;

/** Build-only adapter for the pinned Linux Graal CE 25.6.5.1; never on the JVM application classpath.
 * These SVM APIs are internal: upgrade only with actual static-musl probe acceptance.
 * See lib/svm/builder/svm.src.zip: JNIPlatformNativeLibrarySupport.addBuiltinNatives,
 * JNINativeLinkage.getShortSymbol/isBuiltInFunction and NativeLibraries.addStaticLibrary.
 * Public JNI registration alone does not select static symbol dispatch. The bridge has no
 * OnLoad state and linked() does not load a DSO.
 */
public final class PosixLinkFeature implements Feature {
    @Override
    public void beforeAnalysis(BeforeAnalysisAccess access) {
        Class<?> bridge = access.findClassByName("manure.storage.PosixNative");
        if (bridge == null) throw new IllegalStateException("missing PosixNative");
        var symbols = new java.util.LinkedHashSet<String>();
        for (java.lang.reflect.Method method : bridge.getDeclaredMethods()) {
            if (java.lang.reflect.Modifier.isNative(method.getModifiers())) {
                String symbol = JNINativeLinkage.getShortSymbol("Lmanure/storage/PosixNative;", method.getName());
                if (!symbols.add(symbol)) throw new IllegalStateException("duplicate POSIX JNI symbol " + symbol);
                RuntimeJNIAccess.register(method);
            }
        }
        JNIPlatformNativeLibrarySupport.singleton().addBuiltinNatives(symbols);
        NativeLibrarySupport.singleton().registerUninitializedBuiltinLibrary("manure_posix");
        ImageSingletons.lookup(NativeLibraries.class).addStaticLibrary("manure_posix", "jvm");
        try {
            Class<?> failure = access.findClassByName("manure.storage.NativeFailure");
            if (failure == null) throw new IllegalStateException("missing NativeFailure");
            RuntimeJNIAccess.register(failure.getConstructor(int.class, String.class));
            RuntimeJNIAccess.register(OutOfMemoryError.class.getConstructor(String.class));
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("POSIX JNI exception ABI mismatch", error);
        }
        // C entries() uses FindClass("[B") to construct byte[][].
        RuntimeJNIAccess.register(byte[].class);
    }
}
