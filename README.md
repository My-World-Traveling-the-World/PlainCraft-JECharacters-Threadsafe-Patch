# JECharacters 线程安全转换器修补

该工程修补 JECharacters 4.5.23 的 `MixinTransformerHook`：

- 将所有类加载线程共享的 `ArrayDeque` 改为线程独立状态。
- 使用 `finally` 保证无需转换和异常路径都会清理递归栈。
- 串行化完整的类转换入口，避免渲染、服务端和后台资源线程同时进入 Mixin/JECharacters 转换过程。
- 保持同一线程的递归类加载可重入，不会因串行锁自锁。
- 保持 JECharacters 的转换目标、转换顺序和其他 JAR 内容不变。

运行 `python build_patch.py` 会编译 Java 21 类、重建 JAR，并执行并发与异常清理测试。
