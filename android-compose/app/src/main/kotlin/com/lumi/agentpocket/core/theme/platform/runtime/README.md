# 受限扩展运行时

[PocketModuleEffects.kt](PocketModuleEffects.kt) 将绘制、手势和布局预设交给 [受限 Wasm 解释器](../../../../../../../../../../../theme-sdk/src/main/java/com/lumi/pocket/theme/ScalarWasm.java)。[PocketModuleModifier.kt](PocketModuleModifier.kt) 接入 Compose 帧时钟、减少动效和指针输入，最终业务动作由宿主检查并执行。
