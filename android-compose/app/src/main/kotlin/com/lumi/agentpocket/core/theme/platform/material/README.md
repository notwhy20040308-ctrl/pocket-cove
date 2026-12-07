# 主题材质绘制

[PocketMaterialRecipe.kt](PocketMaterialRecipe.kt) 按槽位和昼夜配置选取配方。[DefaultPocketSurfaceRenderer.kt](DefaultPocketSurfaceRenderer.kt) 将配方接入宿主表面，未指定配方的槽位按主题约定使用原生底版。

[PocketMaterialLayers.kt](PocketMaterialLayers.kt) 解码并缓存栅格纹理，按配方顺序绘制填色、渐变、颗粒与边缘。
