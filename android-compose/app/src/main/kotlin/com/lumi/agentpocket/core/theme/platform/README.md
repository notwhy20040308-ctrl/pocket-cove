# Android 主题包宿主

[PocketPackContract.kt](PocketPackContract.kt) 定义主题包、槽位、能力和宿主动作的边界。发行协议与作者示例见 [作者 SDK](../../../../../../../../../../../theme-kit/README.md)。

- [StreamPolicy.kt](StreamPolicy.kt) 校验主题声明的信息流排布和动效，宿主约束见[聊天信息流](../../stream/README.md)。
- [包库](library/README.md) 校验归档、记录可用版本并负责恢复。
- [材质](material/README.md) 把配方和纹理画到宿主表面。
- [扩展运行时](runtime/README.md) 执行受限模块效果，向宿主提交允许的手势意图。
