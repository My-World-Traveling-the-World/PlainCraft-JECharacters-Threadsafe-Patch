package me.towdium.jecharacters.mixin;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;
import org.spongepowered.asm.transformers.TreeTransformer;
import me.towdium.jecharacters.asm.JechClassTransformer;

class MixinTransformerHook<T extends TreeTransformer & IMixinTransformer> extends MixinTransformerDelegate<T> {
    private final ThreadLocal<Deque<String>> transformationStack =
            ThreadLocal.withInitial(ArrayDeque::new);
    private final JechClassTransformer transformer;

    MixinTransformerHook(T delegate, JechClassTransformer transformer) {
        super(delegate);
        this.transformer = transformer;
    }

    @Override
    public synchronized byte[] transformClassBytes(String name, String transformedName, byte[] basicClass) {
        if (basicClass == null) {
            return super.transformClassBytes(name, transformedName, null);
        }

        Deque<String> stack = transformationStack.get();
        if (Objects.equals(stack.peek(), name)) {
            return super.transformClassBytes(name, transformedName, basicClass);
        }

        stack.push(name);
        try {
            byte[] transformedClass = super.transformClassBytes(name, transformedName, basicClass);
            String internalName = name.replace('.', '/');
            boolean shouldTransform = transformer.getTransformers().stream()
                    .anyMatch(candidate -> candidate.accept(internalName));
            if (!shouldTransform) {
                return transformedClass;
            }

            ClassNode classNode = new ClassNode();
            ClassReader classReader = new ClassReader(transformedClass);
            classReader.accept(classNode, 0);
            transformer.transform(classNode);
            ClassWriter classWriter = new ClassWriter(ClassWriter.COMPUTE_MAXS);
            classNode.accept(classWriter);
            return classWriter.toByteArray();
        } finally {
            stack.pop();
            if (stack.isEmpty()) {
                transformationStack.remove();
            }
        }
    }
}
