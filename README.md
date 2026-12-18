<div align="center">

# PlainCraft JECharacters Threadsafe Patch

**修复 JECharacters (`4.5.23` / MC 1.21) `MixinTransformerHook` 在多线程类加载下的共享状态竞态与递归栈泄漏问题**

![Minecraft](https://img.shields.io/badge/Minecraft-1.21.x-5D8731?style=flat-square)
![Loader](https://img.shields.io/badge/Loader-Fabric-DBD0B4?style=flat-square)
![Java](https://img.shields.io/badge/Java-21%2B-ED8B00?style=flat-square)
![Type](https://img.shields.io/badge/Type-Binary%20Class%20Patch-4A6FA5?style=flat-square)
![License](https://img.shields.io/badge/License-未声明-7A7A7A?style=flat-square)
[![GitHub Stars](https://img.shields.io/github/stars/My-World-Traveling-the-World/PlainCraft-JECharacters-Threadsafe-Patch?style=flat-square)](https://github.com/My-World-Traveling-the-World/PlainCraft-JECharacters-Threadsafe-Patch/stargazers)
[![GitHub Issues](https://img.shields.io/github/issues/My-World-Traveling-the-World/PlainCraft-JECharacters-Threadsafe-Patch?style=flat-square)](https://github.com/My-World-Traveling-the-World/PlainCraft-JECharacters-Threadsafe-Patch/issues)

</div>

---

## 简介

`jecharacters-threadsafe-transformer-patch` 是一个针对 JECharacters Fabric `4.5.23+plaincraft.1` 的**二进制类替换补丁工程**（非 Gradle 项目）。它仅重编译并替换 `me/towdium/jecharacters/mixin/MixinTransformerHook.class`，将产物版本升级为 `4.5.23+plaincraft.2`，其余上游字节码、转换目标与转换顺序均保持原样。

---

## 修复的问题与工作原理

上游 JECharacters 的 `MixinTransformerHook` 拦截 Mixin 的类字节码转换入口 `transformClassBytes`：

1. **共享非线程安全递归栈**：原实现中所有类加载线程共享同一个 `ArrayDeque` 记录正在转换的类名，渲染线程、服务端线程与后台资源线程并发加载类时会破坏队列状态，引发 `ConcurrentModificationException`、死循环或空指针异常。
2. **异常路径未清理栈帧**：若委托转换过程中抛出异常或提前返回，可能导致当前类名残留在栈顶，影响后续同类加载判断。
3. **非线程安全转换入口竞争**：多条线程同时进入下游 Mixin / ASM `JechClassTransformer` 管线存在竞态风险。

[`MixinTransformerHook.java`](src/main/java/me/towdium/jecharacters/mixin/MixinTransformerHook.java) 的修复方案：
- **线程局部递归栈**：将 `transformationStack` 改为 `ThreadLocal.withInitial(ArrayDeque::new)`，并在 `finally` 中执行 `stack.pop()`，栈空时调用 `transformationStack.remove()` 防止线程复用内存泄漏。
- **入口串行化与同线程可重入**：将 `transformClassBytes` 声明为 `synchronized` 方法——不同线程串行进入转换，而同一线程在类转换期间触发嵌套类加载时可正常重入内部监视器，不会自锁。

```mermaid
flowchart LR
    A["线程 T 调用 transformClassBytes"] --> B["获取对象级 synchronized 锁 (同线程嵌套可重入)"]
    B --> C{"ThreadLocal 栈顶 == name?"}
    C -- "是 (递归重入)" --> D["直接透传 super.transformClassBytes"]
    C -- "否" --> E["stack.push(name)"]
    E --> F["super.transformClassBytes -> 匹配时执行 ASM transform"]
    F --> G["finally: stack.pop() + 栈空时 remove()"]
```

---

## 运行环境与基线 JAR 要求

| 项目 | 要求 |
|---|---|
| **Minecraft / Loader** | 1.21.x / Fabric（对接 Sponge Mixin `0.17.3+mixin.0.8.7`） |
| **基线输入 JAR（必需）** | `[通用拼音搜索] jecharacters-1.21-fabric-4.5.23+plaincraft.1.jar` |
| **输出产物** | `build/[通用拼音搜索] jecharacters-1.21-fabric-4.5.23+plaincraft.2.jar` |
| **编译目标** | Java 21（`--release 21`） |
| **编译依赖库** | 基线 JAR、Sponge Mixin、OW2 ASM `9.10.1`（`asm` / `asm-tree` / `asm-analysis` / `asm-commons` / `asm-util`）、`gson 2.10.1`、`log4j-api/core 2.22.1` |

> 本补丁**不使用**独立配置文件或 JVM `-D` 系统属性。

---

## 构建与冒烟测试

```powershell
python build_patch.py
```

脚本将依次执行：
1. 定位基线 JAR（`4.5.23+plaincraft.1`）与依赖库，编译 `MixinTransformerHook.java`；
2. 复制基线 JAR 内除 `MixinTransformerHook.class` 与 `fabric.mod.json` 外的所有条目，写入新类并更新 `fabric.mod.json` 的 `version` 与 `description`；
3. 自动编译并运行 [`ThreadSafetySmokeTest`](src/test/java/me/towdium/jecharacters/mixin/ThreadSafetySmokeTest.java)，校验：
   - `transformationStack` 为 `ThreadLocal` 且 `transformClassBytes` 为 `synchronized`
   - 异常路径清理（`verifyExceptionCleanup`）
   - 多线程高并发透传（`verifyConcurrentPassThrough`，最高 32 线程 × 75,000 次）
   - 委托并发度严格为 `1`（`verifySerializedDelegateCalls`）
   - 同线程嵌套重入无死锁（`verifyReentrantNestedTransform`）

---

## 已知限制

1. **基线 JAR 未入库且构建脚本含本地路径**：`.gitignore` 忽略 `*.jar`，仓库内不含 `4.5.23+plaincraft.1` 基线包；且 `build_patch.py` 当前在源码顶部配置了本地实例与依赖库查找路径，在其它机器上重建时需按实际目录调整基线包与库路径。
2. **类转换入口串行化**：`synchronized` 仅作用于 `transformClassBytes` 进入阶段，会在多核并发加载大量新类时把 Mixin/JECharacters 转换段串行化，以换取并发安全性。

---

## 许可证

`未声明`（本仓库为二进制类替换补丁工程，不含独立 `LICENSE` 或 `fabric.mod.json`）。
---

## 🧩 云游四海生态

本项目属于 **[云游四海（PlainCraft）](https://github.com/My-World-Traveling-the-World)** Minecraft 1.21.1 Fabric 开源模组生态：

- 🌏 **[云游四海组织主页](https://github.com/My-World-Traveling-the-World)** — 全生态 44 个公开模组/组件索引与世界生成架构总览
- 🔌 **[PlainCraft-Worldgen-API](https://github.com/My-World-Traveling-the-World/PlainCraft-Worldgen-API)** — 公共世界生成与负载协同前置契约（`roadweaver_api`）
- 🌊 **[Streams-Reflowing](https://github.com/My-World-Traveling-the-World/Streams-Reflowing)** → 🏯 **[PlainCraft-Great-Wall](https://github.com/My-World-Traveling-the-World/PlainCraft-Great-Wall)** → 🛤️ **[Roadweaver-Remastered](https://github.com/My-World-Traveling-the-World/Roadweaver-Remastered)** — 主世界严格串行生成核心三部曲
