package com.lumi.agentpocket

internal enum class PackProblem {
    ArchiveSize,
    ArchiveDirectory,
    ArchiveRecord,
    UnsupportedPath,
    DuplicatePath,
    FilePathConflict,
    EntryType,
    EntrySize,
    ArchiveBudget,
    Compression,
    EntryIntegrity,
    FileMissing,
    JsonInvalid,
    ExpectedString,
    ExpectedObject,
    ExpectedNumber,
    ExpectedArray,
    FieldValue,
    FieldLimit,
    TextureLimit,
    UnsupportedAbi,
    AppUpdateNeeded,
    UnsupportedCapability,
    ModulePath,
    UnlistedModule,
    ModuleCapability,
    ImageInvalid,
    ImageBudget,
    AssetMissing,
    RecipeMissing,
    BuiltinOrigin,
    SignatureCoverage,
    SignatureDigest,
    SignatureEncoding,
    SignatureDer,
    SignatureTrust,
    PreviewChanged,
    CatalogLimit,
    StorageFailed,
    BuiltinUnavailable,
}

internal class PackFailure(
    val problem: PackProblem,
    val details: List<String>,
    cause: Throwable? = null,
    private val format: ((PackProblem, List<String>) -> String)? = null
) : IllegalArgumentException((listOf(problem.name) + details).joinToString(": "), cause) {
    override fun getLocalizedMessage(): String = format?.invoke(problem, details) ?: message.orEmpty()

    fun localizedBy(format: (PackProblem, List<String>) -> String): PackFailure =
        PackFailure(problem, details, this, format)
}

internal fun failPack(problem: PackProblem, vararg details: String, cause: Throwable? = null): Nothing =
    throw PackFailure(problem, details.toList(), cause)

internal fun requirePack(condition: Boolean, problem: PackProblem, vararg details: String) {
    if (!condition) failPack(problem, *details)
}
