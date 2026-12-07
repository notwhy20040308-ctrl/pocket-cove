# 主题包安装与恢复

[AndroidPocketPackLibrary.kt](AndroidPocketPackLibrary.kt) 保存选用、待确认和上一版本，负责启动恢复与撤销。内置包和导入包共用 [PackInspector.kt](PackInspector.kt) 的能力、资源和签名校验。

[PackArchive.kt](PackArchive.kt) 检查 ZIP 路径和大小；[PackJson.kt](PackJson.kt) 解析有界 JSON。[PackFailure.kt](PackFailure.kt) 将失败定位到归档成员或字段。
