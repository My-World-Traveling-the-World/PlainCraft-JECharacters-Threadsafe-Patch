package me.towdium.jecharacters.mixin;

import com.google.gson.JsonObject;
import com.google.gson.JsonArray;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import me.towdium.jecharacters.asm.JechClassTransformer;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;
import org.spongepowered.asm.mixin.transformer.ext.IExtensionRegistry;
import org.spongepowered.asm.transformers.TreeTransformer;

public final class ThreadSafetySmokeTest {
    private ThreadSafetySmokeTest() {
    }

    public static void main(String[] args) throws Exception {
        MixinTransformerHook<StubTransformer> hook = new MixinTransformerHook<>(
                new StubTransformer(),
                new JechClassTransformer(List.of(), transformerConfig()));
        Field field = MixinTransformerHook.class.getDeclaredField("transformationStack");
        field.setAccessible(true);
        if (!ThreadLocal.class.equals(field.getType())) {
            throw new AssertionError("transformationStack is not thread-local");
        }
        Method entrypoint = MixinTransformerHook.class.getDeclaredMethod(
                "transformClassBytes", String.class, String.class, byte[].class);
        if (!Modifier.isSynchronized(entrypoint.getModifiers())) {
            throw new AssertionError("transformClassBytes is not serialized");
        }

        verifyExceptionCleanup(hook, field);
        verifyConcurrentPassThrough(hook, field);
        verifySerializedDelegateCalls();
        verifyReentrantNestedTransform();
        System.out.println("JECharacters transformer thread-safety smoke test passed");
    }

    private static void verifySerializedDelegateCalls() throws Exception {
        TrackingTransformer delegate = new TrackingTransformer();
        MixinTransformerHook<TrackingTransformer> hook = new MixinTransformerHook<>(
                delegate,
                new JechClassTransformer(List.of(), transformerConfig()));
        int threadCount = Math.min(16, Math.max(8, Runtime.getRuntime().availableProcessors()));
        int iterations = 200;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CountDownLatch ready = new CountDownLatch(threadCount);
        CountDownLatch start = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();

        for (int threadIndex = 0; threadIndex < threadCount; threadIndex++) {
            int worker = threadIndex;
            executor.execute(() -> {
                ready.countDown();
                try {
                    start.await();
                    for (int iteration = 0; iteration < iterations; iteration++) {
                        String name = "plaincraft.serial.worker" + worker + ".class" + iteration;
                        hook.transformClassBytes(name, name, new byte[] {(byte) iteration});
                    }
                } catch (Throwable throwable) {
                    failure.compareAndSet(null, throwable);
                }
            });
        }

        if (!ready.await(30, TimeUnit.SECONDS)) {
            throw new AssertionError("serialized workers did not become ready");
        }
        start.countDown();
        executor.shutdown();
        if (!executor.awaitTermination(120, TimeUnit.SECONDS)) {
            executor.shutdownNow();
            throw new AssertionError("serialized workers did not finish");
        }
        if (failure.get() != null) {
            throw new AssertionError("serialized transformer call failed", failure.get());
        }
        if (delegate.maxActive.get() != 1) {
            throw new AssertionError("delegate concurrency reached " + delegate.maxActive.get());
        }
    }

    private static void verifyReentrantNestedTransform() {
        AtomicReference<MixinTransformerHook<ReentrantTransformer>> hookReference = new AtomicReference<>();
        ReentrantTransformer delegate = new ReentrantTransformer(hookReference);
        MixinTransformerHook<ReentrantTransformer> hook = new MixinTransformerHook<>(
                delegate,
                new JechClassTransformer(List.of(), transformerConfig()));
        hookReference.set(hook);
        byte[] input = new byte[] {42};
        byte[] output = hook.transformClassBytes("plaincraft.outer", "plaincraft.outer", input);
        if (output != input || delegate.nestedCalls.get() != 1) {
            throw new AssertionError("reentrant nested transformation failed");
        }
    }

    private static JsonObject transformerConfig() {
        JsonObject config = new JsonObject();
        config.add("removals", new JsonArray());
        config.addProperty("suffixClassName", "net/minecraft/client/searchtree/SuffixArray");
        return config;
    }

    private static void verifyExceptionCleanup(
            MixinTransformerHook<StubTransformer> hook,
            Field field) throws Exception {
        try {
            hook.transformClassBytes("plaincraft.throw_once", "plaincraft.throw_once", new byte[] {1});
            throw new AssertionError("expected delegate exception");
        } catch (IllegalStateException expected) {
            verifyEmptyStack(hook, field);
        }
    }

    private static void verifyConcurrentPassThrough(
            MixinTransformerHook<StubTransformer> hook,
            Field field) throws Exception {
        int threadCount = Math.min(32, Math.max(8, Runtime.getRuntime().availableProcessors()));
        int iterations = 75_000;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CountDownLatch ready = new CountDownLatch(threadCount);
        CountDownLatch start = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();

        for (int threadIndex = 0; threadIndex < threadCount; threadIndex++) {
            int worker = threadIndex;
            executor.execute(() -> {
                ready.countDown();
                try {
                    start.await();
                    for (int iteration = 0; iteration < iterations; iteration++) {
                        byte[] input = new byte[] {(byte) iteration};
                        String name = "plaincraft.worker" + worker + ".class" + (iteration & 255);
                        byte[] output = hook.transformClassBytes(name, name, input);
                        if (output != input) {
                            throw new AssertionError("pass-through result changed");
                        }
                    }
                    verifyEmptyStack(hook, field);
                } catch (Throwable throwable) {
                    failure.compareAndSet(null, throwable);
                }
            });
        }

        if (!ready.await(30, TimeUnit.SECONDS)) {
            throw new AssertionError("workers did not become ready");
        }
        start.countDown();
        executor.shutdown();
        if (!executor.awaitTermination(120, TimeUnit.SECONDS)) {
            executor.shutdownNow();
            throw new AssertionError("workers did not finish");
        }
        if (failure.get() != null) {
            throw new AssertionError("concurrent transformer call failed", failure.get());
        }
    }

    @SuppressWarnings("unchecked")
    private static void verifyEmptyStack(
            MixinTransformerHook<StubTransformer> hook,
            Field field) throws Exception {
        ThreadLocal<Deque<String>> local = (ThreadLocal<Deque<String>>) field.get(hook);
        Deque<String> stack = local.get();
        try {
            if (!stack.isEmpty()) {
                throw new AssertionError("transformation stack leaked " + stack.size() + " entries");
            }
        } finally {
            local.remove();
        }
    }

    private static class StubTransformer extends TreeTransformer implements IMixinTransformer {
        @Override
        public void audit(MixinEnvironment environment) {
        }

        @Override
        public List<String> reload(String mixinClass, ClassNode classNode) {
            return List.of();
        }

        @Override
        public boolean computeFramesForClass(
                MixinEnvironment environment,
                String name,
                ClassNode classNode) {
            return false;
        }

        @Override
        public byte[] transformClassBytes(String name, String transformedName, byte[] basicClass) {
            if ("plaincraft.throw_once".equals(name)) {
                throw new IllegalStateException("expected test exception");
            }
            return basicClass;
        }

        @Override
        public byte[] transformClass(MixinEnvironment environment, String name, byte[] basicClass) {
            return basicClass;
        }

        @Override
        public boolean transformClass(
                MixinEnvironment environment,
                String name,
                ClassNode classNode) {
            return false;
        }

        @Override
        public boolean couldTransformClass(MixinEnvironment environment, String name) {
            return false;
        }

        @Override
        public byte[] generateClass(MixinEnvironment environment, String name) {
            return null;
        }

        @Override
        public boolean generateClass(
                MixinEnvironment environment,
                String name,
                ClassNode classNode) {
            return false;
        }

        @Override
        public IExtensionRegistry getExtensions() {
            return null;
        }

        @Override
        public String getName() {
            return "PlainCraft JECharacters test delegate";
        }

        @Override
        public boolean isDelegationExcluded() {
            return false;
        }
    }

    private static final class TrackingTransformer extends StubTransformer {
        private final AtomicInteger active = new AtomicInteger();
        private final AtomicInteger maxActive = new AtomicInteger();

        @Override
        public byte[] transformClassBytes(String name, String transformedName, byte[] basicClass) {
            int current = active.incrementAndGet();
            maxActive.accumulateAndGet(current, Math::max);
            try {
                LockSupport.parkNanos(200_000L);
                return basicClass;
            } finally {
                active.decrementAndGet();
            }
        }
    }

    private static final class ReentrantTransformer extends StubTransformer {
        private final AtomicReference<MixinTransformerHook<ReentrantTransformer>> hookReference;
        private final AtomicInteger nestedCalls = new AtomicInteger();

        private ReentrantTransformer(
                AtomicReference<MixinTransformerHook<ReentrantTransformer>> hookReference) {
            this.hookReference = hookReference;
        }

        @Override
        public byte[] transformClassBytes(String name, String transformedName, byte[] basicClass) {
            if ("plaincraft.outer".equals(name)) {
                nestedCalls.incrementAndGet();
                hookReference.get().transformClassBytes(
                        "plaincraft.inner", "plaincraft.inner", new byte[] {7});
            }
            return basicClass;
        }
    }
}
